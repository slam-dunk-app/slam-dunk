"""Tests for the hub's library: uploads, finding the recording, runs, deleting."""

import json
import zipfile
from pathlib import Path

import pytest

from slam_dunk_hub.library import Library

REPO_ROOT = Path(__file__).resolve().parents[2]
EXAMPLE = (REPO_ROOT / "docs" / "examples" / "recording-android.yaml").read_text(encoding="utf-8")

# JPEG images, as the app records by default.
BAG_METADATA = """rosbag2_bagfile_information:
  duration: {nanoseconds: 2500000000}
  storage_identifier: mcap
  topics_with_message_count:
  - message_count: 50
    topic_metadata: {name: /camera/image_raw/compressed, type: sensor_msgs/msg/CompressedImage}
  - message_count: 1000
    topic_metadata: {name: /imu/data_raw, type: sensor_msgs/msg/Imu}
"""


def _upload(lib: Library, rec_id: str, files: dict[str, bytes]) -> None:
    for name, data in files.items():
        lib.upload_path(rec_id, name).write_bytes(data)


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
    rec = lib.create("my walk")
    _upload(lib, rec.id, _recording("2026-11-13_walk/"))
    rec = lib.finish(rec.id)
    assert rec.status == "ready", rec.message
    assert rec.info["duration_s"] == 2.5
    assert rec.info["images"] == 50
    assert (lib.recording_dir(rec.id) / "data" / "recording.yaml").is_file()
    assert not (lib.recording_dir(rec.id) / "upload").exists()


def test_lossless_images_are_counted_too(lib: Library) -> None:
    rec = lib.create("lossless")
    files = _recording()
    files["recording.yaml"] = EXAMPLE.replace("  jpeg_quality: 90\n", "").encode()
    files["bag/metadata.yaml"] = (
        BAG_METADATA.replace("/camera/image_raw/compressed", "/camera/image_raw")
        .replace("CompressedImage", "Image")
        .encode()
    )
    _upload(lib, rec.id, files)
    rec = lib.finish(rec.id)
    assert rec.status == "ready", rec.message
    assert rec.info["images"] == 50


def test_recording_with_both_image_topics_is_refused(lib: Library) -> None:
    rec = lib.create("both")
    files = _recording()
    lossless = "  - message_count: 50\n    topic_metadata: {name: /camera/image_raw, type: sensor_msgs/msg/Image}\n"
    files["bag/metadata.yaml"] = (BAG_METADATA + lossless).encode()
    _upload(lib, rec.id, files)
    rec = lib.finish(rec.id)
    assert rec.status == "failed"
    assert "twice" in (rec.message or "")


def test_zip_upload_is_extracted(lib: Library, tmp_path: Path) -> None:
    z = tmp_path / "walk.zip"
    with zipfile.ZipFile(z, "w") as f:
        for name, data in _recording("walk/").items():
            f.writestr(name, data)
    rec = lib.create("walk")
    lib.upload_path(rec.id, "walk.zip").write_bytes(z.read_bytes())
    rec = lib.finish(rec.id)
    assert rec.status == "ready", rec.message


def test_something_else_is_refused_with_a_reason(lib: Library) -> None:
    rec = lib.create("photos")
    _upload(lib, rec.id, {"holiday/photo.jpg": b"..."})
    rec = lib.finish(rec.id)
    assert rec.status == "failed"
    assert "recording.yaml" in (rec.message or "")


def test_recording_without_camera_images_is_refused(lib: Library) -> None:
    rec = lib.create("imu only")
    files = _recording()
    files["bag/metadata.yaml"] = BAG_METADATA.replace("/camera/image_raw/compressed", "/other").encode()
    _upload(lib, rec.id, files)
    rec = lib.finish(rec.id)
    assert rec.status == "failed"
    assert "camera images" in (rec.message or "")


def test_upload_paths_cannot_leave_the_recording(lib: Library) -> None:
    rec = lib.create("x")
    for bad in ["../escape", "a/../../escape", "", "/"]:
        with pytest.raises(ValueError):
            lib.upload_path(rec.id, bad)
    assert lib.upload_path(rec.id, "/a/./b").relative_to(lib.recording_dir(rec.id) / "upload") == Path("a/b")


def test_zip_with_bad_names_is_refused(lib: Library, tmp_path: Path) -> None:
    z = tmp_path / "evil.zip"
    with zipfile.ZipFile(z, "w") as f:
        f.writestr("../evil.txt", b"x")
    rec = lib.create("evil")
    lib.upload_path(rec.id, "evil.zip").write_bytes(z.read_bytes())
    rec = lib.finish(rec.id)
    assert rec.status == "failed"
    assert not (tmp_path / "library" / "evil.txt").exists()


def test_a_recording_is_checked_only_once(lib: Library) -> None:
    rec = lib.create("x")
    _upload(lib, rec.id, _recording())
    assert lib.finish(rec.id).status == "ready"
    with pytest.raises(PermissionError):
        lib.finish(rec.id)
    with pytest.raises(PermissionError):
        lib.upload_path(rec.id, "late.txt")


def test_only_ready_recordings_are_processed(lib: Library) -> None:
    rec = lib.create("x")
    with pytest.raises(PermissionError):
        lib.process(rec.id)
    _upload(lib, rec.id, _recording())
    lib.finish(rec.id)
    first = lib.process(rec.id)
    assert first.status == "queued"
    # Once at a time: a second click doesn't queue it again.
    with pytest.raises(PermissionError):
        lib.process(rec.id)
    lib._update_run(first.id, status="done")
    # Processing again replaces the result.
    second = lib.process(rec.id)
    [entry] = lib.overview()
    assert [r["id"] for r in entry["runs"]] == [second.id]
    with pytest.raises(KeyError):
        lib.run(first.id)


def test_deleting_a_recording_deletes_its_runs(lib: Library) -> None:
    rec = lib.create("x")
    _upload(lib, rec.id, _recording())
    lib.finish(rec.id)
    run = lib.process(rec.id)
    lib.delete_recording(rec.id)
    assert lib.overview() == []
    with pytest.raises(KeyError):
        lib.run(run.id)
    with pytest.raises(KeyError):
        lib.delete_recording(rec.id)


def test_deleting_a_run_keeps_the_recording(lib: Library) -> None:
    rec = lib.create("x")
    _upload(lib, rec.id, _recording())
    lib.finish(rec.id)
    lib.delete_run(lib.process(rec.id).id)
    [entry] = lib.overview()
    assert entry["status"] == "ready" and entry["runs"] == []


def test_ids_are_checked(lib: Library) -> None:
    with pytest.raises(KeyError):
        lib.recording_dir("../../etc")
    with pytest.raises(KeyError):
        lib.run_dir("../../etc")


def test_interrupted_work_is_marked_failed_on_restart(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    lib = Library(tmp_path / "library")
    monkeypatch.setattr(lib._queue, "put", lambda run_id: None)
    uploading = lib.create("x")
    receiving = lib.create("y", {"kind": "phone", "phone_id": "p", "phone_recording": "r"})
    ready = lib.create("z")
    _upload(lib, ready.id, _recording())
    lib.finish(ready.id)
    run = lib.process(ready.id)
    lib._update_run(run.id, status="processing")
    again = Library(tmp_path / "library")
    assert again.recording(uploading.id).status == "failed"
    # A phone's recording continues when the phone is back.
    assert again.recording(receiving.id).status == "receiving"
    assert again.run(run.id).status == "failed"


def test_old_libraries_are_migrated(tmp_path: Path) -> None:
    root = tmp_path / "library"
    old = root / "20261120-101010-abcd"
    (old / "recording" / "bag").mkdir(parents=True)
    (old / "recording" / "recording.yaml").write_text(EXAMPLE)
    (old / "viewer").mkdir()
    (old / "viewer" / "x.mcap").write_bytes(b"v")
    (old / "log.txt").write_text("log")
    (old / "run.json").write_text(json.dumps({
        "id": old.name, "name": "walk", "created": 1.0, "status": "done",
        "recording": {"duration_s": 3.0}, "stats": {"poses": 5},
    }))
    failed = root / "20261120-101011-abcd"
    failed.mkdir()
    (failed / "run.json").write_text(json.dumps({
        "id": failed.name, "name": "junk", "created": 2.0, "status": "failed", "message": "not a recording",
    }))
    lib = Library(root)
    rec = lib.recording(old.name)
    assert rec.status == "ready" and rec.info == {"duration_s": 3.0}
    assert (lib.recording_dir(old.name) / "data" / "recording.yaml").is_file()
    run = lib.run(old.name)
    assert run.status == "done" and run.stats == {"poses": 5} and run.has_log
    assert lib.viewer_file(old.name).read_bytes() == b"v"
    assert lib.recording(failed.name).status == "failed"
    assert lib.recording(failed.name).message == "not a recording"
    assert not old.exists() and not failed.exists()


def test_a_broken_old_entry_is_left_alone_and_the_rest_migrated(tmp_path: Path) -> None:
    root = tmp_path / "library"
    broken = root / "20261120-101009-abcd"
    (broken / "recording").mkdir(parents=True)
    (broken / "recording" / "recording.yaml").write_text(EXAMPLE)
    (broken / "run.json").write_text('{"id": "20261120-1')
    odd = root / "20261120-101012-abcd"
    (odd / "recording").mkdir(parents=True)
    (odd / "run.json").write_text(json.dumps(["not", "an", "object"]))
    good = root / "20261120-101010-abcd"
    (good / "recording").mkdir(parents=True)
    (good / "recording" / "recording.yaml").write_text(EXAMPLE)
    (good / "run.json").write_text(json.dumps({
        "id": good.name, "name": "walk", "created": 1.0, "status": "done", "recording": "oops", "stats": 3,
    }))
    lib = Library(root)
    assert lib.recording(good.name).status == "ready" and lib.recording(good.name).info == {}
    assert lib.run(good.name).stats == {}
    # Nothing of the broken ones is lost: they stay where they were.
    assert (broken / "recording" / "recording.yaml").is_file() and (broken / "run.json").is_file()
    assert (odd / "run.json").is_file()


def test_an_interrupted_migration_finishes_on_the_next_start(tmp_path: Path) -> None:
    root = tmp_path / "library"
    old = root / "20261120-101010-abcd"
    (old / "recording").mkdir(parents=True)
    (old / "recording" / "recording.yaml").write_text(EXAMPLE)
    (old / "viewer").mkdir()
    (old / "log.txt").write_text("log")
    (old / "run.json").write_text(json.dumps({"id": old.name, "name": "walk", "created": 1.0, "status": "done"}))
    # Stopped after moving the recording, before the run.
    (root / "recordings" / old.name).mkdir(parents=True)
    (old / "recording").rename(root / "recordings" / old.name / "data")
    lib = Library(root)
    assert lib.recording(old.name).status == "ready"
    assert lib.run(old.name).status == "done" and lib.run(old.name).has_log
    assert (lib.run_dir(old.name) / "viewer").is_dir()
    assert not old.exists()
