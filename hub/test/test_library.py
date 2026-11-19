"""Tests for the hub's library: uploads, finding the recording, deleting."""

import zipfile
from pathlib import Path

import pytest

from vamr_hub.library import Library

REPO_ROOT = Path(__file__).resolve().parents[2]
EXAMPLE = (REPO_ROOT / "docs" / "examples" / "recording-android.yaml").read_text(encoding="utf-8")

BAG_METADATA = """rosbag2_bagfile_information:
  duration: {nanoseconds: 2500000000}
  storage_identifier: mcap
  topics_with_message_count:
  - message_count: 50
    topic_metadata: {name: /camera/image_raw, type: sensor_msgs/msg/Image}
  - message_count: 1000
    topic_metadata: {name: /imu/data_raw, type: sensor_msgs/msg/Imu}
"""


def _upload(lib: Library, run_id: str, files: dict[str, bytes]) -> None:
    for name, data in files.items():
        lib.upload_path(run_id, name).write_bytes(data)


def _recording(prefix: str = "") -> dict[str, bytes]:
    return {
        f"{prefix}recording.yaml": EXAMPLE.encode(),
        f"{prefix}bag/metadata.yaml": BAG_METADATA.encode(),
        f"{prefix}bag/bag.mcap": b"not checked here",
    }


@pytest.fixture
def lib(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> Library:
    library = Library(tmp_path / "library")
    # Don't process anything: these tests are about the library.
    monkeypatch.setattr(library._queue, "put", lambda run_id: None)
    return library


def test_folder_upload_is_found_one_level_down(lib: Library) -> None:
    run = lib.create("my walk")
    _upload(lib, run.id, _recording("2026-11-13_walk/"))
    run = lib.start(run.id)
    assert run.status == "queued", run.message
    assert run.recording["duration_s"] == 2.5
    assert run.recording["images"] == 50
    assert (lib.dir(run.id) / "recording" / "recording.yaml").is_file()
    assert not (lib.dir(run.id) / "upload").exists()


def test_zip_upload_is_extracted(lib: Library, tmp_path: Path) -> None:
    z = tmp_path / "walk.zip"
    with zipfile.ZipFile(z, "w") as f:
        for name, data in _recording("walk/").items():
            f.writestr(name, data)
    run = lib.create("walk")
    lib.upload_path(run.id, "walk.zip").write_bytes(z.read_bytes())
    run = lib.start(run.id)
    assert run.status == "queued", run.message


def test_something_else_is_refused_with_a_reason(lib: Library) -> None:
    run = lib.create("photos")
    _upload(lib, run.id, {"holiday/photo.jpg": b"..."})
    run = lib.start(run.id)
    assert run.status == "failed"
    assert "recording.yaml" in (run.message or "")


def test_recording_without_camera_images_is_refused(lib: Library) -> None:
    run = lib.create("imu only")
    files = _recording()
    files["bag/metadata.yaml"] = BAG_METADATA.replace("/camera/image_raw", "/other").encode()
    _upload(lib, run.id, files)
    run = lib.start(run.id)
    assert run.status == "failed"
    assert "camera images" in (run.message or "")


def test_upload_paths_cannot_leave_the_run(lib: Library) -> None:
    run = lib.create("x")
    for bad in ["../escape", "a/../../escape", "", "/"]:
        with pytest.raises(ValueError):
            lib.upload_path(run.id, bad)
    assert lib.upload_path(run.id, "/a/./b").relative_to(lib.dir(run.id) / "upload") == Path("a/b")


def test_zip_with_bad_names_is_refused(lib: Library, tmp_path: Path) -> None:
    z = tmp_path / "evil.zip"
    with zipfile.ZipFile(z, "w") as f:
        f.writestr("../evil.txt", b"x")
    run = lib.create("evil")
    lib.upload_path(run.id, "evil.zip").write_bytes(z.read_bytes())
    run = lib.start(run.id)
    assert run.status == "failed"
    assert not (tmp_path / "library" / "evil.txt").exists()


def test_delete_removes_the_run(lib: Library) -> None:
    run = lib.create("x")
    lib.delete(run.id)
    assert lib.list() == []
    with pytest.raises(KeyError):
        lib.get(run.id)
    with pytest.raises(KeyError):
        lib.delete(run.id)


def test_ids_are_checked(lib: Library) -> None:
    with pytest.raises(KeyError):
        lib.dir("../../etc")


def test_interrupted_runs_are_marked_failed_on_restart(tmp_path: Path) -> None:
    lib = Library(tmp_path / "library")
    run = lib.create("x")
    lib._update(run.id, status="processing")
    again = Library(tmp_path / "library")
    assert again.get(run.id).status == "failed"


def test_a_run_starts_only_once(lib: Library) -> None:
    run = lib.create("x")
    _upload(lib, run.id, _recording())
    assert lib.start(run.id).status == "queued"
    with pytest.raises(PermissionError):
        lib.start(run.id)
    with pytest.raises(PermissionError):
        lib.upload_path(run.id, "late.txt")
