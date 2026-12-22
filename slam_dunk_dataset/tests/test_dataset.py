from __future__ import annotations

import math
import shutil
from pathlib import Path

import numpy as np
import pytest
from rosbags.rosbag2 import Reader
from rosbags.typesys import Stores, get_typestore
from ruamel.yaml import YAML

from slam_dunk_dataset import (
    BAG_DIR,
    COMPRESSED_IMAGE_TOPIC,
    FRAME_METADATA_TOPIC,
    GPS_TOPIC,
    IMAGE_TOPIC,
    MAG_BIAS_TOPIC,
    MAG_TOPIC,
    METADATA_FILE,
    PRESSURE_TOPIC,
    DatasetWriter,
    RecordingError,
    decode_jpeg,
    encode_jpeg,
    jpeg_info,
    jpeg_problem,
    load_recording,
    validate_recording,
)
from slam_dunk_dataset.check import check_dataset, main
from slam_dunk_dataset.convert import convert_images
from slam_dunk_dataset.convert import main as convert_main
from slam_dunk_dataset.jpeg import JpegInfo
from slam_dunk_dataset.format import FRAME_METADATA_MSG
from slam_dunk_dataset.writer import TYPESTORE, _magnetic_field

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
    msg_file = REPO / "slam_dunk_msgs/msg/FrameMetadata.msg"
    assert FRAME_METADATA_MSG == msg_file.read_text()


@pytest.mark.parametrize(
    "change, expected",
    [
        ({"format_version": 1}, "format_version is 1"),
        ({"camera": {"image_size": [1, 1]}}, "image_size"),
        ({"camera": {"facing": "up"}}, "facing"),
        ({"camera": {"facing": "external"}}, "facing"),
        ({"camera": {"device": {"intrinsics": [1, 2, 3]}}}, "intrinsics"),
        (
            {"camera": {"calibration": {"distortion": {"model": "equidistant", "values": [1, 2, 3, 4, 5]}}}},
            "distortion",
        ),
        (
            {"camera": {"device": {"T_imu_camera": [[2, 0, 0, 0], [0, 1, 0, 0], [0, 0, 1, 0], [0, 0, 0, 1]]}}},
            "not a rotation",
        ),
        ({"imu": {"rate": 100}}, "imu"),
        ({"magnetometer": {"calibration": {}}}, "magnetometer"),
        ({"barometer": {"bias_corrected": False}}, "barometer"),
        ({"barometer": {"rate_hz": 0}}, "barometer"),
        ({"colour": "red"}, "colour"),
    ],
)
def test_invalid_recordings(change, expected):
    doc = {"format": "slam-dunk-dataset", "format_version": 5}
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
                w.add_frame_metadata(
                    t, exposure_time_s=0.004, focus_distance_diopters=0.0, post_raw_gain=1.3
                )
        w.add_gps(GOOD_CAM[-1], 47.37, 8.54, 400.0)

    report = check_dataset(out)
    assert report.ok and not report.warnings, report.format()

    meta = load_yaml(out / METADATA_FILE)
    assert meta["format"] == "slam-dunk-dataset" and meta["format_version"] == 5
    assert "image_size" not in meta["camera"]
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
        assert msg.post_raw_gain == pytest.approx(1.3)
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


def test_minimal_recording_yaml(tmp_path):
    out = write(tmp_path / "ds", GOOD_CAM)
    assert load_yaml(out / METADATA_FILE) == {"format": "slam-dunk-dataset", "format_version": 5}
    assert check_dataset(out).ok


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


@pytest.mark.parametrize(
    "version, expected",
    [
        (1, "Convert the recording again"),
        (2, "change format_version to 5"),
        (3, "change format_version to 5"),
        (4, "change format_version to 5"),
    ],
)
def test_older_dataset_is_rejected(tmp_path, version, expected):
    out = write(tmp_path / "ds", GOOD_CAM)
    doc = load_yaml(out / METADATA_FILE)
    doc["format_version"] = version
    YAML().dump(doc, out / METADATA_FILE)
    report = check_dataset(out)
    assert any(expected in e for e in report.errors), report.errors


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
    doc = {"format": "slam-dunk-dataset", "format_version": 5, "camera": {**camera}}
    if imu is not None:
        doc["imu"] = imu
    problems = validate_recording(doc)
    assert any("not a finite number" in p for p in problems), problems


def test_non_finite_values_are_rejected_from_yaml_text():
    doc = YAML(typ="safe").load(
        "format: slam-dunk-dataset\nformat_version: 5\n"
        "camera: {rolling_shutter_readout_s: .nan}\n"
    )
    assert any("camera.rolling_shutter_readout_s" in p for p in validate_recording(doc))


def test_extra_may_contain_anything():
    doc = {"format": "slam-dunk-dataset", "format_version": 5, "extra": {"x": float("nan")}}
    assert validate_recording(doc) == []


def test_bag_time_differing_from_header_stamp_warns(tmp_path):
    from slam_dunk_dataset.format import IMAGE_MSGTYPE, IMAGE_TOPIC
    from slam_dunk_dataset.writer import _Image, _header

    out = tmp_path / "ds"
    with DatasetWriter(out, {}) as w:
        for t in GOOD_CAM:
            msg = _Image(header=_header(t, "camera"), height=4, width=6, encoding="mono8",
                         is_bigendian=0, step=6, data=IMG.reshape(-1))
            w._write(IMAGE_TOPIC, IMAGE_MSGTYPE, t + 7_000_000, msg)  # received 7 ms late
    report = check_dataset(out)
    assert any("receive time different from header.stamp (up to 7.0 ms)" in x
               for x in report.warnings), report.format()


# Magnetometer and barometer

EARTH_FIELD_T = (20e-6, 0.0, -43e-6)
BIAS_T = (5e-6, -3e-6, 1e-6)


def write_with_sensors(out, recording, mag=EARTH_FIELD_T, bias=BIAS_T, pascal=96_500.0):
    """Images, plus magnetometer at 50 Hz and barometer at 25 Hz."""
    mag_ns = ms(np.arange(0, 1000, 20))
    imu_ns = GOOD_IMU
    baro_ns = ms(np.arange(0, 1000, 40))
    events = sorted(
        [(t, 0, "img") for t in GOOD_CAM]
        + [(t, 1, "mag") for t in mag_ns]
        + [(t, 2, "baro") for t in baro_ns]
        + [(t, 3, "imu") for t in imu_ns]
    )
    with DatasetWriter(out, recording) as w:
        for t, _, kind in events:
            if kind == "img":
                w.add_image(t, IMG)
            elif kind == "imu":
                w.add_imu(t, (0.0, 0.0, 0.0), GRAVITY)
            elif kind == "mag":
                w.add_magnetic_field(t, mag, bias)
            else:
                w.add_pressure(t, pascal)
    return out


def test_magnetometer_and_barometer_roundtrip(tmp_path):
    recording = {
        "magnetometer": {"rate_hz": 50, "bias_corrected": False},
        "barometer": {"rate_hz": 25},
    }
    out = write_with_sensors(tmp_path / "ds", recording)
    report = check_dataset(out)
    assert report.ok and not report.warnings, report.format()
    assert any("median |B| 47.4 uT" in i for i in report.info), report.format()
    assert any("median 965.0 hPa" in i for i in report.info), report.format()
    assert load_yaml(out / METADATA_FILE)["magnetometer"] == recording["magnetometer"]

    with Reader(out / BAG_DIR) as reader:
        conns = {c.topic: c for c in reader.connections}
        assert conns[MAG_TOPIC].msgtype == "sensor_msgs/msg/MagneticField"
        assert conns[MAG_BIAS_TOPIC].msgcount == conns[MAG_TOPIC].msgcount == 50
        assert conns[PRESSURE_TOPIC].msgtype == "sensor_msgs/msg/FluidPressure"
        _, _, raw = next(reader.messages(connections=[conns[MAG_BIAS_TOPIC]]))
        msg = TYPESTORE.deserialize_cdr(raw, conns[MAG_BIAS_TOPIC].msgtype)
        assert msg.magnetic_field.x == pytest.approx(5e-6)
        assert msg.header.frame_id == "imu"
        _, _, raw = next(reader.messages(connections=[conns[PRESSURE_TOPIC]]))
        msg = TYPESTORE.deserialize_cdr(raw, conns[PRESSURE_TOPIC].msgtype)
        assert msg.fluid_pressure == 96_500.0 and msg.header.frame_id == "barometer"


def test_mag_bias_with_bias_corrected_values_is_error(tmp_path):
    out = write_with_sensors(tmp_path / "ds", {"magnetometer": {"bias_corrected": True}})
    assert any("bias is only for raw values" in e for e in check_dataset(out).errors)


@pytest.mark.parametrize(
    "kwargs, expected",
    [
        ({"mag": (20.0, 0.0, -43.0)}, "check the units (tesla)"),  # microtesla
        ({"pascal": 965.0}, "check the units (pascal)"),  # hectopascal
    ],
)
def test_implausible_units_warn(tmp_path, kwargs, expected):
    out = write_with_sensors(tmp_path / "ds", {}, **kwargs)
    report = check_dataset(out)
    assert report.ok and any(expected in w for w in report.warnings), report.format()


def test_sensor_sections_without_data_warn(tmp_path):
    out = write(tmp_path / "ds", GOOD_CAM, recording={"magnetometer": {}, "barometer": {}})
    warnings = check_dataset(out).warnings
    assert any("magnetometer section" in w for w in warnings)
    assert any("barometer section" in w for w in warnings)


@pytest.mark.parametrize(
    "bias_at, expected",
    [
        (lambda i: i == 0, "/imu/mag: 49 message(s) have no /imu/mag_bias"),  # partial
        (lambda i: True if i else 2, "/imu/mag_bias: 1 message(s) have no /imu/mag"),  # duplicated
    ],
)
def test_mag_bias_must_pair_one_to_one(tmp_path, bias_at, expected):
    out = tmp_path / "ds"
    with DatasetWriter(out, {"magnetometer": {"bias_corrected": False}}) as w:
        for t in GOOD_CAM:
            w.add_image(t, IMG)
        for i, t in enumerate(ms(np.arange(0, 1000, 20))):
            w.add_magnetic_field(t, EARTH_FIELD_T)
            for _ in range(int(bias_at(i))):
                w._write(MAG_BIAS_TOPIC, "sensor_msgs/msg/MagneticField", t,
                         _magnetic_field(t, BIAS_T))
    errors = check_dataset(out).errors
    assert any(expected in e for e in errors), errors


# JPEG images

def textured(h=48, w=64, seed=0):
    """A grayscale image with edges and noise, so JPEG has something to do."""
    rng = np.random.default_rng(seed)
    y, x = np.mgrid[0:h, 0:w]
    img = 128 + 60 * np.sign(np.sin(x / 5.0) * np.cos(y / 7.0)) + rng.normal(0, 4, (h, w))
    return np.clip(img, 0, 255).astype(np.uint8)


def write_jpeg(out, image_ns=GOOD_CAM, imu_ns=GOOD_IMU, quality=90, recording=None):
    events = sorted([(t, 0) for t in imu_ns] + [(t, 1) for t in image_ns])
    with DatasetWriter(out, recording or {}, jpeg_quality=quality) as w:
        for t, kind in events:
            if kind == 0:
                w.add_imu(t, (0.0, 0.0, 0.0), GRAVITY)
            else:
                w.add_image(t, textured())
                w.add_frame_metadata(t, exposure_time_s=0.005)
    return out


def test_jpeg_roundtrip(tmp_path):
    out = write_jpeg(tmp_path / "ds", recording={"camera": {"facing": "back"}})
    report = check_dataset(out)
    assert report.ok and not report.warnings, report.format()
    assert any("/camera/image_raw/compressed: 64x48 JPEG quality 90" in i for i in report.info), report.format()
    assert load_yaml(out / METADATA_FILE)["camera"] == {"facing": "back", "jpeg_quality": 90}

    with Reader(out / BAG_DIR) as reader:
        conns = {c.topic: c for c in reader.connections}
        assert IMAGE_TOPIC not in conns
        conn = conns[COMPRESSED_IMAGE_TOPIC]
        assert conn.msgtype == "sensor_msgs/msg/CompressedImage"
        assert conn.msgcount == len(GOOD_CAM)
        _, t, raw = next(reader.messages(connections=[conn]))
        msg = TYPESTORE.deserialize_cdr(raw, conn.msgtype)
    assert msg.format == "mono8; jpeg compressed mono8"
    assert msg.header.frame_id == "camera" and t == GOOD_CAM[0]
    decoded = decode_jpeg(bytes(msg.data))
    assert decoded.shape == (48, 64)
    assert np.abs(decoded.astype(int) - textured()).mean() < 3


def test_jpeg_info_and_luma_of_colour_jpeg():
    """Android's encoder writes YCbCr JPEGs with neutral colour; the image is their luma."""
    import io

    from PIL import Image

    gray = textured()
    buf = io.BytesIO()
    Image.fromarray(np.stack([gray] * 3, axis=-1), "RGB").save(buf, "JPEG", quality=90)
    colour = buf.getvalue()
    assert jpeg_info(colour) == JpegInfo(64, 48, 3, 8)
    assert jpeg_info(encode_jpeg(gray, 90)) == JpegInfo(64, 48, 1, 8)
    assert np.array_equal(decode_jpeg(colour), decode_jpeg(encode_jpeg(gray, 90)))
    with pytest.raises(ValueError, match="not a JPEG"):
        jpeg_info(b"\x89PNG\r\n")


def test_colour_jpeg_is_a_valid_image(tmp_path):
    import io

    from PIL import Image

    buf = io.BytesIO()
    Image.fromarray(np.stack([textured()] * 3, axis=-1), "RGB").save(buf, "JPEG", quality=90)
    out = tmp_path / "ds"
    with DatasetWriter(out, {}, jpeg_quality=90) as w:
        for t in GOOD_CAM:
            w.add_jpeg(t, buf.getvalue())
    report = check_dataset(out)
    assert report.ok and not report.warnings, report.format()


def test_broken_jpeg_is_error(tmp_path):
    from slam_dunk_dataset.format import COMPRESSED_IMAGE_MSGTYPE
    from slam_dunk_dataset.writer import _CompressedImage, _header

    out = tmp_path / "ds"
    with DatasetWriter(out, {}, jpeg_quality=90) as w:
        for t in GOOD_CAM:
            msg = _CompressedImage(header=_header(t, "camera"), format="mono8; jpeg compressed mono8",
                                   data=np.frombuffer(b"not a jpeg", dtype=np.uint8))
            w._write(COMPRESSED_IMAGE_TOPIC, COMPRESSED_IMAGE_MSGTYPE, t, msg)
    errors = check_dataset(out).errors
    assert any("aren't valid JPEGs for the format (first: not a JPEG" in e for e in errors), errors


def _pillow_jpeg(**options) -> bytes:
    import io

    from PIL import Image

    buf = io.BytesIO()
    Image.fromarray(textured(), "L").save(buf, "JPEG", quality=90, **options)
    return buf.getvalue()


@pytest.mark.parametrize(
    "data, expected",
    [
        (_pillow_jpeg(progressive=True), "not a baseline JPEG"),
        (_pillow_jpeg()[:-200], "cut short"),
        (_pillow_jpeg()[:200], "cut short"),
    ],
    ids=["progressive", "truncated", "header only"],
)
def test_jpegs_the_format_doesnt_allow(tmp_path, data, expected):
    from slam_dunk_dataset.format import COMPRESSED_IMAGE_MSGTYPE
    from slam_dunk_dataset.writer import _CompressedImage, _header

    assert jpeg_problem(data)[1].startswith(expected)
    assert jpeg_problem(_pillow_jpeg())[1] is None
    assert jpeg_problem(_pillow_jpeg() + b"\x00\x00")[1] is None  # padding after the end
    with pytest.raises(ValueError, match=expected):
        with DatasetWriter(tmp_path / "w", {}, jpeg_quality=90) as w:
            w.add_jpeg(GOOD_CAM[0], data)
    out = tmp_path / "ds"
    with DatasetWriter(out, {}, jpeg_quality=90) as w:
        for t in GOOD_CAM:
            msg = _CompressedImage(header=_header(t, "camera"), format="mono8; jpeg compressed mono8",
                                   data=np.frombuffer(data, dtype=np.uint8))
            w._write(COMPRESSED_IMAGE_TOPIC, COMPRESSED_IMAGE_MSGTYPE, t, msg)
    errors = check_dataset(out).errors
    assert any(expected in e for e in errors), errors


def test_both_image_topics_is_error(tmp_path):
    out = tmp_path / "ds"
    with DatasetWriter(out, {}, jpeg_quality=90) as w:
        for t in GOOD_CAM:
            w.add_image(t, textured())
            w._write_serialized(  # and a lossless copy
                IMAGE_TOPIC, "sensor_msgs/msg/Image", t,
                TYPESTORE.serialize_cdr(_lossless_msg(t), "sensor_msgs/msg/Image"),
            )
    assert any("both /camera/image_raw and" in e for e in check_dataset(out).errors)


def _lossless_msg(t):
    from slam_dunk_dataset.writer import _Image, _header

    return _Image(header=_header(t, "camera"), height=4, width=6, encoding="mono8",
                  is_bigendian=0, step=6, data=IMG.reshape(-1))


def test_jpeg_quality_without_jpeg_images_is_error(tmp_path):
    out = write(tmp_path / "ds", GOOD_CAM)
    doc = load_yaml(out / METADATA_FILE)
    doc["camera"] = {"jpeg_quality": 90}
    YAML().dump(doc, out / METADATA_FILE)
    assert any("camera.jpeg_quality, but the images aren't JPEGs" in e for e in check_dataset(out).errors)


def test_writer_checks_jpeg_quality(tmp_path):
    with pytest.raises(RecordingError, match="only for JPEG images"):
        DatasetWriter(tmp_path / "a", {"camera": {"jpeg_quality": 90}})
    with pytest.raises(RecordingError, match="quality 80"):
        DatasetWriter(tmp_path / "b", {"camera": {"jpeg_quality": 90}}, jpeg_quality=80)
    with pytest.raises(RecordingError, match="jpeg_quality"):
        DatasetWriter(tmp_path / "c", {}, jpeg_quality=101)
    with pytest.raises(ValueError, match="need a DatasetWriter with jpeg_quality"):
        with DatasetWriter(tmp_path / "d", {}) as w:
            w.add_jpeg(0, encode_jpeg(IMG, 90))
    assert not any(tmp_path.iterdir())


# convert-images


def test_convert_lossless_to_jpeg_and_back(tmp_path):
    src = tmp_path / "src"
    events = sorted([(t, 0) for t in GOOD_IMU] + [(t, 1) for t in GOOD_CAM])
    with DatasetWriter(src, {"camera": {"facing": "back"}, "imu": {"rate_hz": 200}}) as w:
        for t, kind in events:
            if kind == 0:
                w.add_imu(t, (0.0, 0.1, 0.0), GRAVITY)
            else:
                w.add_image(t, textured(seed=t % 7))
                w.add_frame_metadata(t, exposure_time_s=0.005, post_raw_gain=1.5)
        w.add_gps(GOOD_CAM[-1], 47.37, 8.54, 400.0)

    assert convert_main([str(src), str(tmp_path / "jpeg"), "--jpeg-quality", "90"]) == 0
    jpeg = tmp_path / "jpeg"
    report = check_dataset(jpeg)
    assert report.ok and not report.warnings, report.format()
    assert load_yaml(jpeg / METADATA_FILE)["camera"] == {"facing": "back", "jpeg_quality": 90}
    with Reader(src / BAG_DIR) as a, Reader(jpeg / BAG_DIR) as b:
        counts_a = {c.topic: c.msgcount for c in a.connections}
        counts_b = {c.topic: c.msgcount for c in b.connections}
        assert counts_b.pop(COMPRESSED_IMAGE_TOPIC) == counts_a.pop(IMAGE_TOPIC)
        assert counts_a == counts_b
        # Everything but the images is copied byte for byte.
        same = lambda r: [(c.topic, t, bytes(raw)) for c, t, raw in r.messages() if "image" not in c.topic]  # noqa: E731
        assert same(a) == same(b)

    assert convert_images(jpeg, tmp_path / "back", None)[IMAGE_TOPIC] == len(GOOD_CAM)
    back = tmp_path / "back"
    assert check_dataset(back).ok
    assert load_yaml(back / METADATA_FILE)["camera"] == {"facing": "back"}


def test_convert_copies_topics_of_unknown_types(tmp_path):
    """A recorder may add its own topics; check-dataset only warns about them."""
    from rosbags.rosbag2 import StoragePlugin, Writer
    from rosbags.typesys import get_types_from_msg

    src = write(tmp_path / "src", GOOD_CAM)
    msgdef = "uint32 count\nstring note\n"
    store = get_typestore(Stores.ROS2_HUMBLE)
    store.register(get_types_from_msg(msgdef, "my_recorder/msg/Note"))
    note = store.types["my_recorder/msg/Note"](count=7, note="hello")
    # Rewrite the bag with an extra topic of a type slam_dunk_dataset doesn't know.
    with Reader(src / BAG_DIR) as r:
        messages = [(c, t, bytes(raw)) for c, t, raw in r.messages()]
    shutil.rmtree(src / BAG_DIR)
    with Writer(src / BAG_DIR, version=8, storage_plugin=StoragePlugin.MCAP) as w:
        image = w.add_connection(IMAGE_TOPIC, "sensor_msgs/msg/Image", typestore=TYPESTORE)
        extra = w.add_connection("/my/note", "my_recorder/msg/Note", typestore=store)
        for _, t, raw in messages:
            w.write(image, t, raw)
        w.write(extra, GOOD_CAM[0], store.serialize_cdr(note, "my_recorder/msg/Note"))

    convert_images(src, tmp_path / "out", 90)
    with Reader(tmp_path / "out" / BAG_DIR) as r:
        conn = next(c for c in r.connections if c.topic == "/my/note")
        assert conn.msgtype == "my_recorder/msg/Note" and conn.msgdef.data.startswith("uint32 count")
        _, _, raw = next(r.messages(connections=[conn]))
    assert store.deserialize_cdr(bytes(raw), "my_recorder/msg/Note").note == "hello"


def test_convert_upgrades_older_versions(tmp_path):
    src = write(tmp_path / "src", GOOD_CAM)
    doc = load_yaml(src / METADATA_FILE)
    doc["format_version"] = 4
    YAML().dump(doc, src / METADATA_FILE)
    convert_images(src, tmp_path / "out", 90)
    assert load_yaml(tmp_path / "out" / METADATA_FILE)["format_version"] == 5
    assert check_dataset(tmp_path / "out").ok


def write_legacy(out):
    """A dataset as recorded before the project was called SLAM Dunk: the old format
    name, and frame metadata under the old message type."""
    from rosbags.rosbag2 import StoragePlugin, Writer

    write(out, GOOD_CAM, GOOD_IMU, metadata=True)
    doc = load_yaml(out / METADATA_FILE)
    doc["format"] = "vamr-dataset"
    YAML().dump(doc, out / METADATA_FILE)
    with Reader(out / BAG_DIR) as r:
        messages = [(c.topic, c.msgtype, t, bytes(raw)) for c, t, raw in r.messages()]
    shutil.rmtree(out / BAG_DIR)
    with Writer(out / BAG_DIR, version=8, storage_plugin=StoragePlugin.MCAP) as w:
        conns = {}
        for topic, msgtype, t, raw in messages:
            if msgtype == "slam_dunk_msgs/msg/FrameMetadata":
                msgtype = "vamr_msgs/msg/FrameMetadata"
            if topic not in conns:
                conns[topic] = w.add_connection(topic, msgtype, typestore=TYPESTORE)
            w.write(conns[topic], t, raw)
    return out


def test_legacy_names_are_read(tmp_path):
    src = write_legacy(tmp_path / "src")
    report = check_dataset(src)
    assert report.ok, report.errors
    assert not any("frame_metadata" in w for w in report.warnings)
    assert load_recording(src / METADATA_FILE)["format"] == "vamr-dataset"


def test_convert_writes_legacy_datasets_with_current_names(tmp_path):
    src = write_legacy(tmp_path / "src")
    convert_images(src, tmp_path / "out", 90)
    assert load_yaml(tmp_path / "out" / METADATA_FILE)["format"] == "slam-dunk-dataset"
    with Reader(tmp_path / "out" / BAG_DIR) as r:
        types = {c.topic: c.msgtype for c in r.connections}
    assert types["/camera/frame_metadata"] == "slam_dunk_msgs/msg/FrameMetadata"
    assert check_dataset(tmp_path / "out").ok


def test_convert_reads_frame_metadata_without_post_raw_gain(tmp_path):
    """Versions 2 and 3 wrote frame metadata without post_raw_gain."""
    from rosbags.rosbag2 import StoragePlugin, Writer

    from slam_dunk_dataset.writer import _V3_FRAME_METADATA_MSGTYPE, read_frame_metadata

    src = write_legacy(tmp_path / "src")
    doc = load_yaml(src / METADATA_FILE)
    doc["format_version"] = 3
    YAML().dump(doc, src / METADATA_FILE)
    with Reader(src / BAG_DIR) as r:
        messages = [(c.topic, c.msgtype, t, bytes(raw)) for c, t, raw in r.messages()]
    shutil.rmtree(src / BAG_DIR)
    with Writer(src / BAG_DIR, version=8, storage_plugin=StoragePlugin.MCAP) as w:
        conns = {}
        for topic, msgtype, t, raw in messages:
            if topic == FRAME_METADATA_TOPIC:
                m = TYPESTORE.deserialize_cdr(raw, msgtype)
                old = TYPESTORE.types[_V3_FRAME_METADATA_MSGTYPE](
                    header=m.header, exposure_time_s=m.exposure_time_s,
                    rolling_shutter_readout_s=m.rolling_shutter_readout_s, iso=m.iso,
                    focus_distance_diopters=m.focus_distance_diopters,
                )
                raw = TYPESTORE.serialize_cdr(old, _V3_FRAME_METADATA_MSGTYPE)
            if topic not in conns:
                conns[topic] = w.add_connection(topic, msgtype, typestore=TYPESTORE)
            w.write(conns[topic], t, raw)

    convert_images(src, tmp_path / "out", 90)
    report = check_dataset(tmp_path / "out")
    assert report.ok, report.errors
    with Reader(tmp_path / "out" / BAG_DIR) as r:
        conn = next(c for c in r.connections if c.topic == FRAME_METADATA_TOPIC)
        _, _, raw = next(r.messages(connections=[conn]))
    msg = TYPESTORE.deserialize_cdr(bytes(raw), "slam_dunk_msgs/msg/FrameMetadata")
    assert msg.exposure_time_s == 0.005 and math.isnan(msg.post_raw_gain)
    assert read_frame_metadata(bytes(raw)).iso == 100
