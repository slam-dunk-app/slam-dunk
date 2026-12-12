"""The library of runs on disk, and the worker that processes them.

Each run is a directory in the library:

    <id>/
      run.json       what the hub knows about the run (see Run)
      recording/     the uploaded recording (recording.yaml, bag/)
      output/        the backend's output (bag/, result.json), see demo.launch.py
      viewer/        the file the viewer opens (see viewer_file.py)
      log.txt        the backend's log

Deleting a run deletes its directory. Runs are processed one at a time: the
backend needs the whole computer to keep up with the recording.
"""

from __future__ import annotations

import json
import os
import queue
import re
import secrets
import shutil
import signal
import subprocess
import threading
import time
import traceback
import zipfile
from dataclasses import asdict, dataclass, field
from pathlib import Path
from typing import Any

import yaml

# How fast the recording is played to the backend (1.0 = as recorded). OpenVINS
# only gets good results if it keeps up; on a slow computer, lower it.
RATE = float(os.environ.get("VAMR_HUB_RATE", "1.0"))

_ID = re.compile(r"^[0-9]{8}-[0-9]{6}-[0-9a-f]{4}$")


@dataclass
class Run:
    id: str
    name: str
    created: float
    # uploading -> checking -> queued -> processing -> done, or failed
    status: str = "uploading"
    # While processing: "playing", "finishing" (backend catching up), "preparing"
    # (making the viewer file).
    phase: str | None = None
    progress: float | None = None
    message: str | None = None
    recording: dict[str, Any] = field(default_factory=dict)
    stats: dict[str, Any] = field(default_factory=dict)
    # Whether log.txt exists; set when read, not stored.
    has_log: bool = False


class Library:
    def __init__(self, root: Path) -> None:
        self.root = root
        self.root.mkdir(parents=True, exist_ok=True)
        self._lock = threading.Lock()
        self._queue: queue.Queue[str] = queue.Queue()
        self._process: subprocess.Popen[str] | None = None
        self._processing: str | None = None
        self._recover()
        threading.Thread(target=self._work, daemon=True, name="worker").start()

    # -- runs on disk -----------------------------------------------------------

    def dir(self, run_id: str) -> Path:
        if not _ID.match(run_id):
            raise KeyError(run_id)
        return self.root / run_id

    def get(self, run_id: str) -> Run:
        path = self.dir(run_id) / "run.json"
        try:
            run = Run(**json.loads(path.read_text(encoding="utf-8")))
        except FileNotFoundError:
            raise KeyError(run_id) from None
        run.has_log = (path.parent / "log.txt").is_file()
        return run

    def list(self) -> list[Run]:
        runs = []
        for d in self.root.iterdir():
            if _ID.match(d.name) and (d / "run.json").is_file():
                try:
                    runs.append(self.get(d.name))
                except (KeyError, ValueError, TypeError):
                    continue
        return sorted(runs, key=lambda r: r.created, reverse=True)

    def _save(self, run: Run) -> None:
        path = self.dir(run.id) / "run.json"
        tmp = path.with_suffix(".tmp")
        tmp.write_text(json.dumps(asdict(run), indent=2) + "\n", encoding="utf-8")
        tmp.replace(path)

    def _update(self, run_id: str, **changes: Any) -> Run:
        with self._lock:
            run = self.get(run_id)
            for k, v in changes.items():
                setattr(run, k, v)
            self._save(run)
            return run

    def _recover(self) -> None:
        """Runs the hub was busy with when it stopped."""
        for trash in self.root.glob(".deleting-*"):
            shutil.rmtree(trash, ignore_errors=True)
        for run in self.list():
            if run.status == "queued":
                self._queue.put(run.id)
            elif run.status in ("uploading", "checking", "processing"):
                what = "processing" if run.status == "processing" else "upload"
                self._update(
                    run.id, status="failed", phase=None, progress=None,
                    message=f"The hub stopped during the {what}.",
                )

    # -- upload -----------------------------------------------------------------

    def create(self, name: str) -> Run:
        run_id = time.strftime("%Y%m%d-%H%M%S") + "-" + secrets.token_hex(2)
        (self.root / run_id / "upload").mkdir(parents=True)
        run = Run(id=run_id, name=name.strip() or "Recording", created=time.time())
        with self._lock:
            self._save(run)
        return run

    def upload_path(self, run_id: str, relative: str) -> Path:
        """Where an uploaded file goes; refuses paths that leave the upload."""
        if self.get(run_id).status != "uploading":
            raise PermissionError("This run isn't being uploaded.")
        parts = [p for p in relative.replace("\\", "/").split("/") if p not in ("", ".")]
        if not parts or any(p == ".." for p in parts):
            raise ValueError(f"Bad file name: {relative!r}")
        path = self.dir(run_id) / "upload" / Path(*parts)
        path.parent.mkdir(parents=True, exist_ok=True)
        return path

    def start(self, run_id: str) -> Run:
        """The upload is complete: find the recording in it, check it and queue it."""
        with self._lock:
            # Atomically, so that a second start (or a late upload) is refused.
            run = self.get(run_id)
            if run.status != "uploading":
                raise PermissionError("This run isn't being uploaded.")
            run.status = "checking"
            self._save(run)
        run_dir = self.dir(run_id)
        upload = run_dir / "upload"
        try:
            for z in list(upload.rglob("*.zip")):
                _extract(z, z.parent)
                z.unlink()
            recording = _find_recording(upload)
            recording.rename(run_dir / "recording")
            shutil.rmtree(upload, ignore_errors=True)
            info = _describe(run_dir / "recording")
        except Exception as exc:  # noqa: BLE001 - shown to the user
            shutil.rmtree(upload, ignore_errors=True)
            return self._update(run_id, status="failed", message=str(exc))
        run = self._update(run_id, status="queued", recording=info, message=None)
        self._queue.put(run_id)
        return run

    # -- delete -----------------------------------------------------------------

    def delete(self, run_id: str) -> None:
        run_dir = self.dir(run_id)
        trash = self.root / f".deleting-{run_id}"
        # Move it out of the way first: from then on it's gone for everyone,
        # including the worker if it is processing or about to process it.
        with self._lock:
            if not run_dir.exists():
                raise KeyError(run_id)
            run_dir.rename(trash)
        process = self._process
        if self._processing == run_id and process is not None:
            _stop(process)
        shutil.rmtree(trash, ignore_errors=True)

    # -- processing -------------------------------------------------------------

    def _work(self) -> None:
        while True:
            run_id = self._queue.get()
            try:
                if self.get(run_id).status != "queued":
                    continue
                self._processing = run_id
                self._process_run(run_id)
            except KeyError:
                pass  # deleted meanwhile
            except Exception as exc:  # noqa: BLE001 - keep the worker alive
                trace = traceback.format_exc()
                print(trace, flush=True)
                try:
                    with open(self.dir(run_id) / "log.txt", "a", encoding="utf-8") as log:
                        log.write("\nThe hub failed:\n" + trace)
                    self._update(run_id, status="failed", phase=None, progress=None,
                                 message=f"The hub failed: {exc}")
                except (KeyError, OSError):
                    pass
            finally:
                self._processing = None
                self._process = None

    def _process_run(self, run_id: str) -> None:
        run_dir = self.dir(run_id)
        run = self._update(run_id, status="processing", phase="playing", progress=0.0)
        duration = float(run.recording.get("duration_s") or 0.0)
        shutil.rmtree(run_dir / "output", ignore_errors=True)

        cmd = [
            "ros2", "launch", "vamr_openvins", "demo.launch.py",
            f"dataset_dir:={run_dir / 'recording'}",
            f"record:={run_dir / 'output'}",
            "exit_at_end:=true",
            "bridge:=false",
            f"rate:={RATE}",
        ]
        with open(run_dir / "log.txt", "w", encoding="utf-8") as log:
            log.write("$ " + " ".join(cmd) + "\n")
            log.flush()
            self._process = subprocess.Popen(
                cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
                bufsize=1, start_new_session=True,
            )
            started: float | None = None
            last_update = 0.0
            assert self._process.stdout is not None
            for line in self._process.stdout:
                log.write(line)
                log.flush()
                if "Starting MCAP playback" in line:
                    started = time.monotonic()
                elif "Input ended" in line:
                    self._update(run_id, phase="finishing", progress=None)
                    started = None
                now = time.monotonic()
                if started is not None and duration > 0 and now - last_update > 0.5:
                    last_update = now
                    self._update(run_id, progress=min(1.0, (now - started) * RATE / duration))
            self._process.wait()
        # Nothing of the run may outlive it: a leftover backend would still be
        # subscribed and process the next recording too.
        _kill_group(self._process)

        if not run_dir.exists():
            return  # deleted
        result = _read_json(run_dir / "output" / "result.json")
        if not result or not result.get("ok"):
            message = (result or {}).get("message") or _last_error(run_dir / "log.txt") or (
                "The backend stopped before it finished (see the log)."
            )
            self._update(run_id, status="failed", phase=None, progress=None, message=message)
            return

        self._update(run_id, phase="preparing", progress=0.0)
        from vamr_hub.viewer_file import make_viewer_file  # needs ROS

        shutil.rmtree(run_dir / "viewer", ignore_errors=True)
        stats = make_viewer_file(
            run_dir / "recording",
            run_dir / "output" / "bag",
            run_dir / "viewer",
            progress=lambda f: self._update(run_id, progress=f),
        )
        self._update(run_id, status="done", phase=None, progress=None, message=None, stats=stats)

    def shutdown(self) -> None:
        """Stop the backend if it is running; the run is marked failed on restart."""
        process = self._process
        if process is not None:
            _stop(process)

    def viewer_file(self, run_id: str) -> Path:
        files = sorted((self.dir(run_id) / "viewer").glob("*.mcap"))
        if not files:
            raise KeyError(run_id)
        return files[0]


def _stop(process: subprocess.Popen[str]) -> None:
    """Stop the backend: ROS shuts down cleanly on SIGINT."""
    try:
        os.killpg(process.pid, signal.SIGINT)
        process.wait(timeout=10)
    except (ProcessLookupError, subprocess.TimeoutExpired):
        try:
            os.killpg(process.pid, signal.SIGKILL)
        except ProcessLookupError:
            pass


def _kill_group(process: subprocess.Popen[str]) -> None:
    try:
        os.killpg(process.pid, signal.SIGKILL)
    except ProcessLookupError:
        pass


def _extract(zip_path: Path, dest: Path) -> None:
    try:
        with zipfile.ZipFile(zip_path) as z:
            for member in z.infolist():
                parts = Path(member.filename).parts
                if member.filename.startswith("/") or ".." in parts:
                    raise ValueError(f"The zip has a bad file name: {member.filename!r}")
            z.extractall(dest)
    except zipfile.BadZipFile:
        raise ValueError(f"{zip_path.name} isn't a valid zip file.") from None


def _find_recording(upload: Path) -> Path:
    """The directory with recording.yaml: the upload itself or one level down."""
    if (upload / "recording.yaml").is_file():
        return upload
    candidates = [d for d in upload.iterdir() if (d / "recording.yaml").is_file()]
    if len(candidates) == 1:
        return candidates[0]
    if len(candidates) > 1:
        raise ValueError("That's more than one recording; add them one at a time.")
    raise ValueError(
        "That isn't a recording: there's no recording.yaml in it. Add a recording "
        "folder or the zip the recording app shares."
    )


def _describe(recording: Path) -> dict[str, Any]:
    """Check a recording as the dataset player will, and summarize it."""
    from vamr_player.validation import load_and_validate_dataset  # needs the ROS packages

    info = load_and_validate_dataset(recording)
    rec = info.recording
    meta = yaml.safe_load((recording / "bag" / "metadata.yaml").read_text(encoding="utf-8"))
    bag = meta.get("rosbag2_bagfile_information", {})
    topics = {
        t["topic_metadata"]["name"]: t["message_count"]
        for t in bag.get("topics_with_message_count", [])
    }
    if "/camera/image_raw" not in topics:
        raise ValueError("The recording has no camera images (/camera/image_raw).")
    device = rec.get("device", {})
    return {
        "device": " ".join(str(device.get(k)) for k in ("manufacturer", "model") if device.get(k)) or None,
        "duration_s": round(bag.get("duration", {}).get("nanoseconds", 0) / 1e9, 2),
        "images": topics.get("/camera/image_raw", 0),
        "imu": "/imu/data_raw" in topics,
        "warnings": list(info.warnings),
    }


def _read_json(path: Path) -> dict[str, Any] | None:
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (FileNotFoundError, ValueError):
        return None


def _last_error(log: Path) -> str | None:
    """The last error a node logged, without ROS's prefix."""
    try:
        lines = log.read_text(encoding="utf-8", errors="replace").splitlines()
    except FileNotFoundError:
        return None
    for line in reversed(lines):
        m = re.search(r"\[ERROR\] \[[0-9.]+\] \[[^\]]+\]: (.*)", line)
        if m:
            return m.group(1).strip()
    return None
