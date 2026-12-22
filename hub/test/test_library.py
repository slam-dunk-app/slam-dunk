"""Tests for the hub's library: uploads, finding the recording, runs, deleting."""

import json
import zipfile
from pathlib import Path

import pytest

from slam_dunk_hub.library import Library, Recording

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


def test_the_default_backend_is_the_first(lib: Library) -> None:
    rec = _ready(lib)
    run = lib.process(rec.id)
    assert (run.backend, run.backend_name, run.inertial) == ("openvins", "OpenVINS", True)


def test_each_backend_has_its_own_result(lib: Library) -> None:
    rec = _ready(lib)
    openvins = lib.process(rec.id, "openvins")
    # Another backend can be queued while the first is still waiting.
    orb = lib.process(rec.id, "orbslam3")
    mono = lib.process(rec.id, "orbslam3-mono")
    with pytest.raises(PermissionError):
        lib.process(rec.id, "orbslam3")
    assert (orb.backend_name, orb.inertial) == ("ORB-SLAM3", True)
    # Without the IMU, the world has no up and no scale.
    assert mono.inertial is False
    lib._update_run(orb.id, status="done")
    again = lib.process(rec.id, "orbslam3")
    runs = lib.recording_overview(rec.id)["runs"]
    assert sorted(r["id"] for r in runs) == sorted([openvins.id, again.id, mono.id])


def test_unknown_backends_are_refused(lib: Library) -> None:
    rec = _ready(lib)
    with pytest.raises(ValueError):
        lib.process(rec.id, "nope")


def test_a_backend_that_needs_the_imu_refuses_a_recording_without(lib: Library) -> None:
    rec = lib.create("no imu")
    files = _recording()
    files["bag/metadata.yaml"] = BAG_METADATA.split("  - message_count: 1000")[0].encode()
    _upload(lib, rec.id, files)
    rec = lib.finish(rec.id)
    assert rec.status == "ready" and rec.info["imu"] is False
    with pytest.raises(PermissionError):
        lib.process(rec.id, "openvins")
    assert lib.process(rec.id, "orbslam3").inertial is False


def test_imu_data_counts_only_with_its_details_and_samples(lib: Library) -> None:
    no_section = lib.create("no imu section")
    files = _recording()
    files["recording.yaml"] = EXAMPLE.split("\nimu:")[0].encode()
    _upload(lib, no_section.id, files)
    assert lib.finish(no_section.id).info["imu"] is False
    no_samples = lib.create("no imu samples")
    files = _recording()
    files["bag/metadata.yaml"] = BAG_METADATA.replace("message_count: 1000", "message_count: 0").encode()
    _upload(lib, no_samples.id, files)
    assert lib.finish(no_samples.id).info["imu"] is False
    assert lib.process(no_samples.id, "orbslam3").inertial is False


def test_runs_from_before_the_choice_are_openvins(lib: Library) -> None:
    rec = _ready(lib)
    run_dir = lib.run_dir("20261120-101010-abcd")
    run_dir.mkdir(parents=True)
    (run_dir / "run.json").write_text(json.dumps({
        "id": run_dir.name, "recording_id": rec.id, "created": 1.0, "status": "done",
        "phase": None, "progress": None, "message": None, "stats": {},
    }))
    run = lib.run(run_dir.name)
    assert (run.backend, run.backend_name, run.inertial) == ("openvins", "OpenVINS", True)


def test_old_viewer_files_of_runs_are_removed_on_start(tmp_path: Path) -> None:
    lib = Library(tmp_path / "library")
    old = lib.run_dir("20261120-101010-abcd") / "viewer"
    old.mkdir(parents=True)
    (old / "viewer_0.mcap").write_bytes(b"images and output")
    Library(tmp_path / "library")
    assert not old.exists() and old.parent.is_dir()


def test_only_finished_runs_have_output(lib: Library) -> None:
    rec = _ready(lib)
    run = lib.process(rec.id)
    bag = lib.run_dir(run.id) / "output" / "bag"
    bag.mkdir(parents=True)
    (bag / "bag_0.mcap").write_bytes(b"output")
    with pytest.raises(KeyError):
        lib.output_file(run.id)
    lib._update_run(run.id, status="done")
    assert lib.output_file(run.id).read_bytes() == b"output"
    assert lib.run(run.id).outputs == 1
    with pytest.raises(KeyError):
        lib.output_file(run.id, 1)


def test_a_split_output_is_served_in_its_order(lib: Library) -> None:
    rec = _ready(lib)
    run = lib.process(rec.id)
    bag = lib.run_dir(run.id) / "output" / "bag"
    bag.mkdir(parents=True)
    for n in (0, 1, 2, 10):
        (bag / f"bag_{n}.mcap").write_bytes(str(n).encode())
    lib._update_run(run.id, status="done")
    assert lib.run(run.id).outputs == 4
    # By number, not by name: bag_10 comes last.
    assert [lib.output_file(run.id, k).read_bytes() for k in range(4)] == [b"0", b"1", b"2", b"10"]
    # The metadata's order wins where there is one.
    (bag / "metadata.yaml").write_text(
        "rosbag2_bagfile_information:\n  relative_file_paths: [bag_10.mcap, bag_0.mcap, bag_1.mcap, bag_2.mcap]\n"
    )
    assert lib.output_file(run.id, 0).read_bytes() == b"10"


def test_viewer_files_of_lossless_recordings_wait_for_a_running_backend(lib: Library, monkeypatch: pytest.MonkeyPatch) -> None:
    import sys
    import threading
    import types

    made: list[str] = []
    fake = types.ModuleType("slam_dunk_hub.viewer_file")

    def make_viewer_file(recording: Path, out: Path) -> None:
        out.mkdir()
        (out / "viewer_0.mcap").write_bytes(b"images")
        made.append(recording.parent.name)

    fake.make_viewer_file = make_viewer_file  # type: ignore[attr-defined]
    monkeypatch.setitem(sys.modules, "slam_dunk_hub.viewer_file", fake)
    jpeg = _ready(lib)
    lossless = lib.create("lossless")
    files = _recording()
    files["bag/metadata.yaml"] = BAG_METADATA.replace("/camera/image_raw/compressed", "/camera/image_raw").replace("CompressedImage", "Image").encode()
    _upload(lib, lossless.id, files)
    assert lib.finish(lossless.id).status == "ready"

    with lib._machine:  # a backend is running
        # JPEG images are only copied: no waiting.
        assert lib.viewer_file(jpeg.id).read_bytes() == b"images"
        waiting = threading.Thread(target=lib.viewer_file, args=(lossless.id,))
        waiting.start()
        waiting.join(0.3)
        assert waiting.is_alive() and made == [jpeg.id]
    waiting.join(5)
    assert made == [jpeg.id, lossless.id]


def _ready(lib: Library) -> Recording:
    rec = lib.create("x")
    _upload(lib, rec.id, _recording())
    rec = lib.finish(rec.id)
    assert rec.status == "ready", rec.message
    return rec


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
    # The viewer file had the images too; the viewer reads the output and the recording now.
    assert not (lib.run_dir(old.name) / "viewer").exists()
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
    assert not old.exists()
