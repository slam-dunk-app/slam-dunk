from __future__ import annotations

import math
from pathlib import Path

import numpy as np
import pytest
from rosbags.rosbag2 import Reader
from ruamel.yaml import YAML

from vamr_dataset import (
    BAG_DIR,
    FRAME_METADATA_TOPIC,
    GPS_TOPIC,
    IMU_TOPIC,
    METADATA_FILE,
    DatasetWriter,
    RecordingError,
    validate_recording,
)
from vamr_dataset.check import check_dataset, main
from vamr_dataset.format import FRAME_METADATA_MSG
from vamr_dataset.writer import TYPESTORE

REPO = Path(__file__).resolve().parents[2]
IMG = np.zeros((4, 6), dtype=np.uint8)
GRAVITY = (0.0, 0.0, 9.81)
BASE_NS = 1_000_000_000_000  # keep all stamps positive


def ms(values):
    return [BASE_NS + int(v * 1_000_000) for v in values]


GOOD_IMU = ms(np.arange(0, 1000, 5))  # 200 Hz over 1 s
GOOD_CAM = ms(np.arange(10, 990, 33.3))  # 30 Hz, inside the IMU range


def write(out, image_ns, imu_ns=(), accel=GRAVITY, recording=None, metadata=False):
    """Write images (+ IMU, + frame metadata) merged in time order."""
    events = [(t, 0, "imu") for t in imu_ns] + [(t, 1, "img") for t in image_ns]
    with DatasetWriter(out, recording or {}) as w:
        for t, _, kind in sorted(events):
            if kind == "imu":
                w.add_imu(t, (0.0, 0.0, 0.0), accel)
            else:
                w.add_image(t, IMG)
                if metadata:
                    w.add_frame_metadata(t, exposure_time_s=0.005, iso=100)
    return out


def load_yaml(path):
    return YAML(typ="safe").load(Path(path).read_text())


# recording.yaml


def test_examples_are_valid():
    for name in ("recording-android.yaml", "recording-minimal.yaml"):
        assert validate_recording(load_yaml(REPO / "docs/examples" / name)) == [], name


def test_message_definition_copy_matches_ros_package():
    msg_file = REPO / "vamr_msgs/msg/FrameMetadata.msg"
    assert FRAME_METADATA_MSG == msg_file.read_text()


@pytest.mark.parametrize(
    "change, expected",
    [
        ({"format_version": 1}, "format_version is 1"),
        ({"camera": {}}, "image_size"),
        ({"camera": {"image_size": [1, 1], "facing": "up"}}, "facing"),
        ({"camera": {"image_size": [1, 1], "facing": "external"}}, "facing"),
        ({"camera": {"image_size": [1, 1], "device": {"intrinsics": [1, 2, 3]}}}, "intrinsics"),
        (
            {"camera": {"image_size": [1, 1], "calibration": {"distortion": {"model": "equidistant", "values": [1, 2, 3, 4, 5]}}}},
            "distortion",
        ),
        (
            {"camera": {"image_size": [1, 1], "device": {"T_imu_camera": [[2, 0, 0, 0], [0, 1, 0, 0], [0, 0, 1, 0], [0, 0, 0, 1]]}}},
            "not a rotation",
        ),
        ({"camera": {"image_size": [1, 1]}, "imu": {"rate": 100}}, "imu"),
        ({"camera": {"image_size": [1, 1]}, "colour": "red"}, "colour"),
    ],
)
def test_invalid_recordings(change, expected):
    doc = {"format": "vamr-dataset", "format_version": 2, "camera": {"image_size": [1, 1]}}
    doc.update(change)
    problems = validate_recording(doc)
    assert problems and any(expected in p for p in problems), problems


# Writer + checker


def test_full_roundtrip(tmp_path):
    recording = {
        "device": {"model": "test phone"},
        "camera": {"facing": "back", "timestamp_refers_to": "start_of_exposure"},
        "imu": {"rate_hz": 200, "bias_corrected": False},
    }
    out = tmp_path / "ds"
    with DatasetWriter(out, recording) as w:
        events = sorted([(t, 0) for t in GOOD_IMU] + [(t, 1) for t in GOOD_CAM])
        for t, kind in events:
            if kind == 0:
                w.add_imu(t, (0.0, 0.0, 0.0), GRAVITY)
            else:
                w.add_image(t, IMG)
                w.add_frame_metadata(t, exposure_time_s=0.004, focus_distance_diopters=0.0)
        w.add_gps(GOOD_CAM[-1], 47.37, 8.54, 400.0)

    report = check_dataset(out)
    assert report.ok and not report.warnings, report.format()

    meta = load_yaml(out / METADATA_FILE)
    assert meta["format"] == "vamr-dataset" and meta["format_version"] == 2
    assert meta["camera"]["image_size"] == [6, 4]  # filled in from the images
    assert meta["camera"]["facing"] == "back"
    assert meta["imu"] == {"rate_hz": 200, "bias_corrected": False}

    with Reader(out / BAG_DIR) as reader:
        counts = {c.topic: c.msgcount for c in reader.connections}
        assert counts[FRAME_METADATA_TOPIC] == len(GOOD_CAM)
        assert counts[GPS_TOPIC] == 1
        conn = next(c for c in reader.connections if c.topic == FRAME_METADATA_TOPIC)
        _, t, raw = next(reader.messages(connections=[conn]))
        msg = TYPESTORE.deserialize_cdr(raw, conn.msgtype)
        assert msg.exposure_time_s == pytest.approx(0.004)
        assert math.isnan(msg.rolling_shutter_readout_s)  # not given: NaN
        assert msg.focus_distance_diopters == 0.0
    # zstd-compressed MCAP chunks
    assert b"zstd" in (out / BAG_DIR / "bag.mcap").read_bytes()


def test_images_only(tmp_path):
    out = write(tmp_path / "ds", GOOD_CAM)
    report = check_dataset(out)
    assert report.ok and not report.warnings, report.format()
    assert any("visual odometry only" in i for i in report.info)
    with Reader(out / BAG_DIR) as reader:
        assert [c.topic for c in reader.connections] == ["/camera/image_raw"]


def test_imu_section_without_imu_data_warns(tmp_path):
    out = write(tmp_path / "ds", GOOD_CAM, recording={"imu": {"rate_hz": 200}})
    report = check_dataset(out)
    assert report.ok and any("imu section" in w for w in report.warnings)


def test_writer_rejects_invalid_recording_before_writing(tmp_path):
    with pytest.raises(RecordingError, match="facing"):
        DatasetWriter(tmp_path / "ds", {"camera": {"facing": "sideways"}})
    assert not any(tmp_path.iterdir())


def test_writer_rejects_wrong_image_size(tmp_path):
    with pytest.raises(RecordingError, match="image_size"):
        write(tmp_path / "ds", GOOD_CAM, recording={"camera": {"image_size": [640, 480]}})
    assert not (tmp_path / "ds").exists()


def test_writer_refuses_existing_dir(tmp_path):
    (tmp_path / "ds").mkdir()
    with pytest.raises(FileExistsError):
        DatasetWriter(tmp_path / "ds", {})


def test_writer_rejects_changing_image_size(tmp_path):
    with pytest.raises(ValueError, match="size changed"):
        with DatasetWriter(tmp_path / "ds", {}) as w:
            w.add_image(0, IMG)
            w.add_image(1, np.zeros((5, 6), dtype=np.uint8))
    assert not (tmp_path / "ds").exists()


def test_overwrite_keeps_old_dataset_on_failure(tmp_path):
    out = write(tmp_path / "ds", GOOD_CAM, GOOD_IMU)
    with pytest.raises(RuntimeError):
        with DatasetWriter(out, {}, overwrite=True) as w:
            w.add_image(0, IMG)
            raise RuntimeError("conversion failed")
    assert check_dataset(out).ok, "the previous dataset must survive"
    assert [p.name for p in tmp_path.iterdir()] == ["ds"], "no temp dirs left"


def test_overwrite_replaces_on_success(tmp_path):
    out = write(tmp_path / "ds", GOOD_CAM, GOOD_IMU)
    write(out.parent / "ds2", GOOD_CAM[:10])  # unrelated sibling
    with DatasetWriter(out, {"device": {"model": "new"}}, overwrite=True) as w:
        w.add_image(GOOD_CAM[0], IMG)
    assert load_yaml(out / METADATA_FILE)["device"] == {"model": "new"}
    assert sorted(p.name for p in tmp_path.iterdir()) == ["ds", "ds2"]


def test_imu_not_covering_images(tmp_path):
    out = write(tmp_path / "ds", ms([-50]) + GOOD_CAM, GOOD_IMU)
    report = check_dataset(out)
    assert any("doesn't cover" in e for e in report.errors)


def test_low_imu_rate_is_error(tmp_path):
    out = write(tmp_path / "ds", GOOD_CAM, ms(np.arange(0, 1000, 40)))  # 25 Hz
    report = check_dataset(out)
    assert any("too low" in e for e in report.errors)


def test_gap_and_gravity_warnings(tmp_path):
    imu = [t for t in GOOD_IMU if not BASE_NS + 400e6 < t < BASE_NS + 500e6]
    out = write(tmp_path / "ds", GOOD_CAM, imu, accel=(0.0, 0.0, 1.0))
    report = check_dataset(out)
    assert report.ok
    assert any("gap" in w for w in report.warnings)
    assert any("gravity" in w for w in report.warnings)


def test_repeated_stamps_are_error(tmp_path):
    cam = GOOD_CAM[:5] + [GOOD_CAM[4]] + GOOD_CAM[5:]
    out = write(tmp_path / "ds", cam, GOOD_IMU)
    report = check_dataset(out)
    assert any("not strictly increasing" in e for e in report.errors)


@pytest.mark.parametrize("bad", [float("nan"), float("inf"), float("-inf")])
def test_non_finite_imu_is_error(tmp_path, bad):
    out = tmp_path / "ds"
    with DatasetWriter(out, {}) as w:
        for i, t in enumerate(GOOD_IMU):
            gyro = (bad, 0.0, 0.0) if i == 3 else (0.0, 0.0, 0.0)
            accel = (0.0, bad, 9.81) if i == 7 else GRAVITY
            w.add_imu(t, gyro, accel)
        for t in GOOD_CAM:
            w.add_image(t, IMG)
    report = check_dataset(out)
    assert any("2 sample(s) contain NaN or infinite" in e for e in report.errors), report.format()


def test_frame_metadata_must_match_images(tmp_path):
    out = tmp_path / "ds"
    with DatasetWriter(out, {}) as w:
        for t in GOOD_CAM:
            w.add_image(t, IMG)
            w.add_frame_metadata(t + 1)  # 1 ns off: no matching image
    report = check_dataset(out)
    assert any("no image with the same stamp" in e for e in report.errors)


def test_long_exposure_warns(tmp_path):
    out = tmp_path / "ds"
    with DatasetWriter(out, {}) as w:
        for t in GOOD_CAM:
            w.add_image(t, IMG)
            w.add_frame_metadata(t, exposure_time_s=0.03)
    report = check_dataset(out)
    assert report.ok and any("exposure up to 30 ms" in w for w in report.warnings)


def test_v1_dataset_is_rejected(tmp_path):
    out = write(tmp_path / "ds", GOOD_CAM)
    doc = load_yaml(out / METADATA_FILE)
    doc["format_version"] = 1
    YAML().dump(doc, out / METADATA_FILE)
    report = check_dataset(out)
    assert any("Convert the recording again" in e for e in report.errors)


def test_missing_metadata_and_cli_exit_code(tmp_path, capsys):
    out = write(tmp_path / "ds", GOOD_CAM, GOOD_IMU)
    (out / METADATA_FILE).unlink()
    assert main([str(out)]) == 1
    assert "missing recording.yaml" in capsys.readouterr().out


@pytest.mark.parametrize(
    "camera, imu",
    [
        ({"rolling_shutter_readout_s": float("nan")}, None),
        ({"device": {"intrinsics": [500.0, float("nan"), 360.0, 640.0]}}, None),
        ({"calibration": {"time_offset_s": float("inf")}}, None),
        ({"device": {"distortion": {"model": "radtan", "values": [0, 0, 0, float("-inf")]}}}, None),
        ({}, {"rate_hz": float("inf")}),
        ({}, {"calibration": {"gyro_noise_density": float("nan")}}),
    ],
)
def test_non_finite_recording_values_are_rejected(camera, imu):
    doc = {"format": "vamr-dataset", "format_version": 2, "camera": {"image_size": [1, 1], **camera}}
    if imu is not None:
        doc["imu"] = imu
    problems = validate_recording(doc)
    assert any("not a finite number" in p for p in problems), problems


def test_non_finite_values_are_rejected_from_yaml_text():
    doc = YAML(typ="safe").load(
        "format: vamr-dataset\nformat_version: 2\n"
        "camera: {image_size: [1, 1], rolling_shutter_readout_s: .nan}\n"
    )
    assert any("camera.rolling_shutter_readout_s" in p for p in validate_recording(doc))


def test_extra_may_contain_anything():
    doc = {"format": "vamr-dataset", "format_version": 2, "camera": {"image_size": [1, 1]},
           "extra": {"x": float("nan")}}
    assert validate_recording(doc) == []


def test_bag_time_differing_from_header_stamp_warns(tmp_path):
    from vamr_dataset.format import IMAGE_MSGTYPE, IMAGE_TOPIC
    from vamr_dataset.writer import _Image, _header

    out = tmp_path / "ds"
    with DatasetWriter(out, {}) as w:
        for t in GOOD_CAM:
            msg = _Image(header=_header(t, "camera"), height=4, width=6, encoding="mono8",
                         is_bigendian=0, step=6, data=IMG.reshape(-1))
            w._write(IMAGE_TOPIC, IMAGE_MSGTYPE, t + 7_000_000, msg)  # received 7 ms late
        w.image_size = (6, 4)
    report = check_dataset(out)
    assert any("receive time different from header.stamp (up to 7.0 ms)" in x
               for x in report.warnings), report.format()
