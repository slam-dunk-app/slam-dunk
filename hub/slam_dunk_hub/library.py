"""The library on disk: recordings, the runs made from them, and the worker.

    recordings/<id>/
      recording.json   what the hub knows about the recording (see Recording)
      data/            the recording itself (recording.yaml, bag/)
      upload/          while it is uploaded from the browser or fetched from a phone
      viewer/          its camera images for the viewer, made when first asked for
                       (see viewer_file.py)
    runs/<id>/
      run.json         what the hub knows about the run (see Run)
      output/          the backend's output (bag/, result.json), see slam_dunk_bringup/launch/run.launch.py
      log.txt          the backend's log

A recording comes in by upload or from a paired phone, and is checked once
it is complete. Processing it with a backend (backends.py) makes a run, the
recording's result from that backend; processing it with the same backend
again replaces it. Deleting a recording deletes its runs. Runs are processed
one at a time: a backend needs the whole computer to keep up with the
recording.

The viewer opens a recording's images and each run's output bag as they are,
so the images are downloaded once however many backends ran on them.
"""

from __future__ import annotations

import contextlib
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

from slam_dunk_hub import backends

# How fast the recording is played to the backend (1.0 = as recorded). OpenVINS
# only gets good results if it keeps up; on a slow computer, lower it.
RATE = float(os.environ.get("SLAM_DUNK_HUB_RATE", "1.0"))

_ID = re.compile(r"^[0-9]{8}-[0-9]{6}-[0-9a-f]{4}$")


def new_id() -> str:
    return time.strftime("%Y%m%d-%H%M%S") + "-" + secrets.token_hex(2)


@dataclass
class Recording:
    id: str
    name: str
    created: float
    # uploading (from the browser) or receiving (from a phone) -> checking ->
    # ready, or failed
    status: str = "uploading"
    progress: float | None = None
    message: str | None = None
    # Where it came from: {"kind": "upload"} or {"kind": "phone", "phone_id",
    # "phone_name", "phone_recording": the recording's id on the phone}.
    source: dict[str, Any] = field(default_factory=lambda: {"kind": "upload"})
    # The summary from the check: device, duration_s, images, imu, warnings.
    info: dict[str, Any] = field(default_factory=dict)


@dataclass
class Run:
    id: str
    recording_id: str
    created: float
    # The backend that made it (backends.py): its id, and its name as it was then, so that a
    # run still says what made it if the backend is gone. Runs from before there was a choice
    # are OpenVINS's.
    backend: str = "openvins"
    backend_name: str = "OpenVINS"
    # Whether the backend used the IMU: then the run's world z points up and positions are in
    # metres; otherwise orientation and scale are arbitrary (backends.Backend.inertial).
    inertial: bool = True
    # queued -> processing -> done, or failed
    status: str = "queued"
    # While processing: "playing", "finishing" (backend catching up).
    phase: str | None = None
    progress: float | None = None
    message: str | None = None
    stats: dict[str, Any] = field(default_factory=dict)
    # Whether log.txt exists; set when read, not stored.
    has_log: bool = False
    # How many files the output bag has (rosbag2 may split a bag); set when read, not stored.
    outputs: int = 0


class Library:
    def __init__(self, root: Path) -> None:
        self.root = root
        self.root.mkdir(parents=True, exist_ok=True)
        (self.root / "recordings").mkdir(exist_ok=True)
        (self.root / "runs").mkdir(exist_ok=True)
        self._lock = threading.Lock()
        self._queue: queue.Queue[str] = queue.Queue()
        self._process: subprocess.Popen[str] | None = None
        self._processing: str | None = None
        # Viewer files are made one at a time.
        self._viewer_lock = threading.Lock()
        # Held while a backend runs, and while a viewer file is made that encodes images: both
        # take the whole computer, and a backend that falls behind gets worse results.
        self._machine = threading.Lock()
        _migrate(self.root)
        self._recover()
        threading.Thread(target=self._work, daemon=True, name="worker").start()

    # -- on disk ----------------------------------------------------------------

    def recording_dir(self, recording_id: str) -> Path:
        if not _ID.match(recording_id):
            raise KeyError(recording_id)
        return self.root / "recordings" / recording_id

    def thumbnail(self, recording_id: str) -> Path:
        """The recording's picture for the library, made the first time it's asked for."""
        rec = self.recording(recording_id)
        path = self.recording_dir(recording_id) / "thumbnail.jpg"
        if not path.is_file():
            if rec.status != "ready":
                raise KeyError(recording_id)
            from slam_dunk_hub.viewer_file import make_thumbnail  # needs ROS and OpenCV

            make_thumbnail(self.recording_dir(recording_id) / "data", path)
        return path

    def run_dir(self, run_id: str) -> Path:
        if not _ID.match(run_id):
            raise KeyError(run_id)
        return self.root / "runs" / run_id

    def recording(self, recording_id: str) -> Recording:
        path = self.recording_dir(recording_id) / "recording.json"
        try:
            return Recording(**json.loads(path.read_text(encoding="utf-8")))
        except FileNotFoundError:
            raise KeyError(recording_id) from None

    def run(self, run_id: str) -> Run:
        path = self.run_dir(run_id) / "run.json"
        try:
            run = Run(**json.loads(path.read_text(encoding="utf-8")))
        except FileNotFoundError:
            raise KeyError(run_id) from None
        run.has_log = (path.parent / "log.txt").is_file()
        run.outputs = len(_segments(path.parent / "output" / "bag")) if run.status == "done" else 0
        return run

    def recordings(self) -> list[Recording]:
        return sorted(self._all("recordings", self.recording), key=lambda r: r.created, reverse=True)

    def runs(self) -> list[Run]:
        return sorted(self._all("runs", self.run), key=lambda r: r.created, reverse=True)

    def _all(self, kind: str, read: Any) -> list[Any]:
        items = []
        for d in (self.root / kind).iterdir():
            if _ID.match(d.name):
                try:
                    items.append(read(d.name))
                except (KeyError, ValueError, TypeError):
                    continue
        return items

    def overview(self) -> list[dict[str, Any]]:
        """All recordings, newest first, each with its runs, newest first."""
        runs: dict[str, list[dict[str, Any]]] = {}
        for run in self.runs():
            runs.setdefault(run.recording_id, []).append(asdict(run))
        return [{**asdict(rec), "runs": runs.get(rec.id, [])} for rec in self.recordings()]

    def recording_overview(self, recording_id: str) -> dict[str, Any]:
        """One recording with its runs, newest first."""
        rec = self.recording(recording_id)
        runs = [asdict(r) for r in self.runs() if r.recording_id == recording_id]
        return {**asdict(rec), "runs": runs}

    def _save(self, item: Recording | Run) -> None:
        if isinstance(item, Recording):
            path = self.recording_dir(item.id) / "recording.json"
        else:
            path = self.run_dir(item.id) / "run.json"
        data = asdict(item)
        data.pop("has_log", None)
        data.pop("outputs", None)
        tmp = path.with_suffix(".tmp")
        tmp.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")
        tmp.replace(path)

    def update_recording(self, recording_id: str, **changes: Any) -> Recording:
        with self._lock:
            rec = self.recording(recording_id)
            for k, v in changes.items():
                setattr(rec, k, v)
            self._save(rec)
            return rec

    def _update_run(self, run_id: str, **changes: Any) -> Run:
        with self._lock:
            run = self.run(run_id)
            for k, v in changes.items():
                setattr(run, k, v)
            self._save(run)
            return run

    def _recover(self) -> None:
        """What the hub was busy with when it stopped."""
        for trash in self.root.glob("*/.deleting-*"):
            shutil.rmtree(trash, ignore_errors=True)
        for tmp in self.root.glob("recordings/*/viewer.tmp"):
            shutil.rmtree(tmp, ignore_errors=True)
        # Runs from before the images were kept per recording had a viewer file with the images
        # and the output together: the output is now read from output/, so it only takes space.
        for old in self.root.glob("runs/*/viewer"):
            shutil.rmtree(old, ignore_errors=True)
        for rec in self.recordings():
            # A phone's recording resumes when the phone is back; the rest can't.
            if rec.status in ("uploading", "checking"):
                shutil.rmtree(self.recording_dir(rec.id) / "upload", ignore_errors=True)
                self.update_recording(
                    rec.id, status="failed", progress=None,
                    message="The hub stopped during the upload.",
                )
        for run in sorted(self.runs(), key=lambda r: r.created):
            if run.status == "queued":
                self._queue.put(run.id)
            elif run.status == "processing":
                self._update_run(
                    run.id, status="failed", phase=None, progress=None,
                    message="The hub stopped during the processing.",
                )

    # -- adding recordings ------------------------------------------------------

    def create(self, name: str, source: dict[str, Any] | None = None) -> Recording:
        """A new recording, ready to receive its files (see upload_path)."""
        rec_id = new_id()
        (self.recording_dir(rec_id) / "upload").mkdir(parents=True)
        phone = source is not None and source.get("kind") == "phone"
        rec = Recording(
            id=rec_id, name=name.strip() or "Recording", created=time.time(),
            status="receiving" if phone else "uploading",
            source=source or {"kind": "upload"},
        )
        with self._lock:
            self._save(rec)
        return rec

    def upload_path(self, recording_id: str, relative: str) -> Path:
        """Where a file of the recording goes; refuses paths that leave the upload."""
        if self.recording(recording_id).status not in ("uploading", "receiving"):
            raise PermissionError("This recording isn't being uploaded.")
        parts = [p for p in relative.replace("\\", "/").split("/") if p not in ("", ".")]
        if not parts or any(p == ".." for p in parts):
            raise ValueError(f"Bad file name: {relative!r}")
        path = self.recording_dir(recording_id) / "upload" / Path(*parts)
        path.parent.mkdir(parents=True, exist_ok=True)
        return path

    def finish(self, recording_id: str) -> Recording:
        """All files are there: find the recording among them and check it."""
        with self._lock:
            # Atomically, so that a second finish (or a late upload) is refused.
            rec = self.recording(recording_id)
            if rec.status not in ("uploading", "receiving"):
                raise PermissionError("This recording isn't being uploaded.")
            rec.status = "checking"
            rec.progress = None
            self._save(rec)
        rec_dir = self.recording_dir(recording_id)
        upload = rec_dir / "upload"
        try:
            for z in list(upload.rglob("*.zip")):
                _extract(z, z.parent)
                z.unlink()
            found = _find_recording(upload)
            found.rename(rec_dir / "data")
            shutil.rmtree(upload, ignore_errors=True)
            info = _describe(rec_dir / "data")
        except Exception as exc:  # noqa: BLE001 - shown to the user
            shutil.rmtree(upload, ignore_errors=True)
            return self.update_recording(recording_id, status="failed", message=str(exc))
        return self.update_recording(recording_id, status="ready", info=info, message=None)

    def fail(self, recording_id: str, message: str) -> Recording:
        shutil.rmtree(self.recording_dir(recording_id) / "upload", ignore_errors=True)
        return self.update_recording(recording_id, status="failed", progress=None, message=message)

    # -- processing -------------------------------------------------------------

    def process(self, recording_id: str, backend_id: str | None = None) -> Run:
        """Queue a new run of the recording with a backend (the default one if not given). It
        replaces the run before with that backend: a recording has at most one result from each."""
        available = backends.backends()
        if backend_id is None:
            if not available:
                raise PermissionError("This hub has no backend installed.")
            backend = available[0]
        else:
            backend = backends.find(backend_id)
        with self._lock:
            rec = self.recording(recording_id)
            if rec.status != "ready":
                raise PermissionError("This recording isn't ready to be processed.")
            has_imu = bool(rec.info.get("imu"))
            if backend.imu == "required" and not has_imu:
                raise PermissionError(f"{backend.name} needs IMU data, and this recording has none.")
            before = [
                r for r in self.runs() if r.recording_id == recording_id and r.backend == backend.id
            ]
            if any(r.status in ("queued", "processing") for r in before):
                raise PermissionError(f"This recording is already being processed with {backend.name}.")
            run = Run(
                id=new_id(), recording_id=recording_id, created=time.time(),
                backend=backend.id, backend_name=backend.name, inertial=backend.inertial(has_imu),
            )
            self.run_dir(run.id).mkdir(parents=True)
            self._save(run)
        for old in before:
            try:
                self.delete_run(old.id)
            except KeyError:
                pass
        self._queue.put(run.id)
        return run

    def _work(self) -> None:
        while True:
            run_id = self._queue.get()
            try:
                if self.run(run_id).status != "queued":
                    continue
                self._processing = run_id
                with self._machine:
                    self._process_run(run_id)
            except KeyError:
                pass  # deleted meanwhile
            except Exception as exc:  # noqa: BLE001 - keep the worker alive
                trace = traceback.format_exc()
                print(trace, flush=True)
                try:
                    with open(self.run_dir(run_id) / "log.txt", "a", encoding="utf-8") as log:
                        log.write("\nThe hub failed:\n" + trace)
                    self._update_run(run_id, status="failed", phase=None, progress=None,
                                     message=f"The hub failed: {exc}")
                except (KeyError, OSError):
                    pass
            finally:
                self._processing = None
                self._process = None

    def _process_run(self, run_id: str) -> None:
        run_dir = self.run_dir(run_id)
        run = self._update_run(run_id, status="processing", phase="playing", progress=0.0)
        rec = self.recording(run.recording_id)
        data = self.recording_dir(rec.id) / "data"
        duration = float(rec.info.get("duration_s") or 0.0)
        shutil.rmtree(run_dir / "output", ignore_errors=True)

        try:
            backend = backends.find(run.backend)
        except ValueError:
            self._update_run(run_id, status="failed", phase=None, progress=None,
                             message=f"This hub can't run {run.backend_name} (it isn't installed).")
            return
        cmd = backend.command(data, run_dir / "output", RATE)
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
                    self._update_run(run_id, phase="finishing", progress=None)
                    started = None
                now = time.monotonic()
                if started is not None and duration > 0 and now - last_update > 0.5:
                    last_update = now
                    self._update_run(run_id, progress=min(1.0, (now - started) * RATE / duration))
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
            self._update_run(run_id, status="failed", phase=None, progress=None, message=message)
            return

        from slam_dunk_hub.viewer_file import run_stats  # needs ROS

        stats = run_stats(data, run_dir / "output" / "bag")
        self._update_run(run_id, status="done", phase=None, progress=None, message=None, stats=stats)

    def shutdown(self) -> None:
        """Stop the backend if it is running; the run is marked failed on restart."""
        process = self._process
        if process is not None:
            _stop(process)

    def output_file(self, run_id: str, part: int = 0) -> Path:
        """A file of the run's output bag (MCAP), which the viewer reads as it is: there is one
        unless rosbag2 split the bag (Run.outputs says how many)."""
        if self.run(run_id).status != "done":
            raise KeyError(run_id)
        files = _segments(self.run_dir(run_id) / "output" / "bag")
        if not 0 <= part < len(files):
            raise KeyError(run_id)
        return files[part]

    def viewer_file(self, recording_id: str, make: bool = True) -> Path:
        """The recording's camera images for the viewer, made the first time it's asked for
        (see viewer_file.py) unless `make` is false. That takes a few seconds, longer for
        lossless images; one is made at a time."""
        if self.recording(recording_id).status != "ready":
            raise KeyError(recording_id)
        rec_dir = self.recording_dir(recording_id)
        files = sorted((rec_dir / "viewer").glob("*.mcap"))
        if files:
            return files[0]
        if not make:
            raise KeyError(recording_id)
        # Lossless images are encoded as JPEG, which mustn't slow down a backend that is running:
        # that waits for it. A recording's JPEG images are only copied.
        machine = self._machine if _lossless(rec_dir / "data") else contextlib.nullcontext()
        with self._viewer_lock, machine:
            files = sorted((rec_dir / "viewer").glob("*.mcap"))
            if files:
                return files[0]
            from slam_dunk_hub.viewer_file import make_viewer_file  # needs ROS and OpenCV

            tmp = rec_dir / "viewer.tmp"
            shutil.rmtree(tmp, ignore_errors=True)
            make_viewer_file(rec_dir / "data", tmp)
            tmp.rename(rec_dir / "viewer")
            return sorted((rec_dir / "viewer").glob("*.mcap"))[0]

    # -- deleting ---------------------------------------------------------------

    def delete_run(self, run_id: str) -> None:
        self._trash(self.run_dir(run_id))

    def delete_recording(self, recording_id: str) -> None:
        """The recording and all its runs."""
        rec_dir = self.recording_dir(recording_id)
        if not rec_dir.exists():
            raise KeyError(recording_id)
        for run in self.runs():
            if run.recording_id == recording_id:
                try:
                    self.delete_run(run.id)
                except KeyError:
                    pass
        self._trash(rec_dir)

    def _trash(self, path: Path) -> None:
        trash = path.parent / f".deleting-{path.name}"
        # Move it out of the way first: from then on it's gone for everyone,
        # including the worker if it is processing or about to process it.
        with self._lock:
            if not path.exists():
                raise KeyError(path.name)
            path.rename(trash)
        process = self._process
        if self._processing == path.name and process is not None:
            _stop(process)
        shutil.rmtree(trash, ignore_errors=True)


def _migrate(root: Path) -> None:
    """Libraries from before recordings and runs were separate: <id>/run.json
    with the recording in <id>/recording/. Each becomes a recording and a run.

    Safe to interrupt: each step only moves what is still in the old place, and
    the old directory, with its run.json, goes last. A restart finishes the job.
    An entry that can't be migrated (a broken run.json) stays where it is, and
    the others are migrated all the same.
    """
    for old in root.iterdir():
        if not (_ID.match(old.name) and (old / "run.json").is_file()):
            continue
        try:
            _migrate_one(root, old)
        except Exception as exc:  # noqa: BLE001 - one broken entry mustn't stop the library
            print(f"Can't migrate {old.name}, left as it is: {exc!r}", flush=True)


def _migrate_one(root: Path, old: Path) -> None:
    data = json.loads((old / "run.json").read_text(encoding="utf-8"))
    if not isinstance(data, dict):
        raise ValueError("run.json isn't an object")
    rec_dir = root / "recordings" / old.name
    run_dir = root / "runs" / old.name
    rec_dir.mkdir(parents=True, exist_ok=True)
    if (old / "recording").is_dir() and not (rec_dir / "data").exists():
        (old / "recording").rename(rec_dir / "data")
    has_data = (rec_dir / "data").is_dir()
    status = data.get("status")
    created = data.get("created") or time.time()
    if has_data and status in ("queued", "processing", "done", "failed"):
        run_dir.mkdir(parents=True, exist_ok=True)
        for part in ("output", "viewer", "log.txt"):
            if (old / part).exists() and not (run_dir / part).exists():
                (old / part).rename(run_dir / part)
        run = asdict(Run(
            id=old.name, recording_id=old.name, created=created, status=status,
            phase=data.get("phase"), progress=data.get("progress"), message=data.get("message"),
            stats=_dict(data.get("stats")),
        ))
        run.pop("has_log")
        run.pop("outputs")
        _write_json(run_dir / "run.json", run)
    rec = Recording(
        id=old.name, name=data.get("name") or "Recording", created=created,
        status="ready" if has_data and status not in ("uploading", "checking") else "failed",
        message=None if has_data else data.get("message") or "The upload didn't finish.",
        info=_dict(data.get("recording")),
    )
    _write_json(rec_dir / "recording.json", asdict(rec))
    # Never delete a recording that wasn't moved (its new place was taken).
    if (old / "recording").exists():
        raise RuntimeError(f"{rec_dir / 'data'} exists already")
    shutil.rmtree(old)


def _dict(value: Any) -> dict[str, Any]:
    return value if isinstance(value, dict) else {}


def _write_json(path: Path, data: dict[str, Any]) -> None:
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")
    tmp.replace(path)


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
    from slam_dunk_player.validation import load_and_validate_dataset  # needs the ROS packages

    info = load_and_validate_dataset(recording)
    rec = info.recording
    meta = yaml.safe_load((recording / "bag" / "metadata.yaml").read_text(encoding="utf-8"))
    bag = meta.get("rosbag2_bagfile_information", {})
    topics = {
        t["topic_metadata"]["name"]: t["message_count"]
        for t in bag.get("topics_with_message_count", [])
    }
    # Lossless or JPEG (docs/dataset-format.md, "Images").
    image_topics = [t for t in ("/camera/image_raw", "/camera/image_raw/compressed") if t in topics]
    if not image_topics:
        raise ValueError("The recording has no camera images (/camera/image_raw or /camera/image_raw/compressed).")
    if len(image_topics) > 1:
        raise ValueError(
            "The recording has camera images twice, lossless and JPEG; a recording stores them one way."
        )
    device = rec.get("device", {})
    return {
        "device": " ".join(str(device.get(k)) for k in ("manufacturer", "model") if device.get(k)) or None,
        "duration_s": round(bag.get("duration", {}).get("nanoseconds", 0) / 1e9, 2),
        "images": topics[image_topics[0]],
        # As the backends see it: they read the IMU's details from recording.yaml, and need samples.
        "imu": bool(rec.get("imu")) and topics.get("/imu/data_raw", 0) > 0,
        "warnings": list(info.warnings),
    }


def _segments(bag_dir: Path) -> list[Path]:
    """A rosbag2 bag's MCAP files in order: as its metadata lists them, else by their number."""
    try:
        meta = yaml.safe_load((bag_dir / "metadata.yaml").read_text(encoding="utf-8"))
        names = meta["rosbag2_bagfile_information"]["relative_file_paths"]
        files = [bag_dir / Path(n).name for n in names]
        if files and all(f.is_file() and f.suffix == ".mcap" for f in files):
            return files
    except (OSError, KeyError, TypeError, ValueError, yaml.YAMLError):
        pass

    def number(f: Path) -> int:
        m = re.search(r"_(\d+)\.mcap$", f.name)
        return int(m.group(1)) if m else 0

    return sorted(bag_dir.glob("*.mcap"), key=lambda f: (number(f), f.name))


def _lossless(recording: Path) -> bool:
    """Whether a recording's images are lossless (docs/dataset-format.md, "Images")."""
    try:
        meta = yaml.safe_load((recording / "bag" / "metadata.yaml").read_text(encoding="utf-8"))
        topics = [t["topic_metadata"]["name"] for t in meta["rosbag2_bagfile_information"]["topics_with_message_count"]]
    except (OSError, KeyError, TypeError, yaml.YAMLError):
        return True  # can't tell: be careful
    return "/camera/image_raw/compressed" not in topics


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
