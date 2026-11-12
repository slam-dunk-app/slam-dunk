from __future__ import annotations

import pytest
from conftest import T0_NS, Spec, frame_level
from rosbags.rosbag2 import Reader
from ruamel.yaml import YAML
from vamr_dataset import BAG_DIR, FRAME_METADATA_TOPIC, IMAGE_TOPIC, IMU_TOPIC, METADATA_FILE
from vamr_dataset.check import check_dataset
from vamr_dataset.writer import TYPESTORE

from mars_importer import MarsFormatError, convert
from mars_importer.cli import main
from mars_importer.recording import parse_seconds_ns


def read_bag(dataset):
    images, imu, bag_times, metadata = [], [], [], []
    with Reader(dataset / BAG_DIR) as reader:
        for conn, t, raw in reader.messages():
            msg = TYPESTORE.deserialize_cdr(raw, conn.msgtype)
            stamp = msg.header.stamp.sec * 1_000_000_000 + msg.header.stamp.nanosec
            assert stamp == t, "bag time must equal the header stamp"
            bag_times.append(t)
            if conn.topic == IMAGE_TOPIC:
                images.append((stamp, msg.data.reshape(msg.height, msg.width)))
            elif conn.topic == FRAME_METADATA_TOPIC:
                metadata.append((stamp, msg))
            else:
                assert conn.topic == IMU_TOPIC
                imu.append((stamp, msg))
    return images, imu, bag_times, metadata


def test_parse_seconds_ns():
    assert parse_seconds_ns("491207.777727551") == 491207_777727551
    assert parse_seconds_ns("12.5") == 12_500_000_000
    assert parse_seconds_ns("7") == 7_000_000_000
    with pytest.raises(ValueError):
        parse_seconds_ns("1.2e3")


def test_converts_frames_imu_and_metadata(make_recording, tmp_path):
    rec = make_recording()
    out = tmp_path / "dataset"
    result = convert(rec, out, log=lambda s: None)

    spec = Spec()
    assert result.frames_written == spec.n_frames
    assert result.frames_dropped_no_imu == 0
    images, imu, bag_times, metadata = read_bag(out)

    # Exact ns timestamps from movie_metadata.csv, not the us-truncated ones.
    assert [t for t, _ in images] == spec.frame_ns()
    assert images[0][0] == T0_NS
    # Frames paired with the right timestamps, in order (brightness encodes index).
    for i, (_, img) in enumerate(images):
        assert abs(float(img.mean()) - frame_level(i)) < 4, f"frame {i}"
    assert images[0][1].shape == (48, 64)

    # IMU values and interleaving.
    assert len(imu) == result.imu_written
    assert imu[0][1].angular_velocity.z == pytest.approx(0.03)
    assert imu[0][1].linear_acceleration.y == pytest.approx(9.8)
    assert imu[0][1].orientation_covariance[0] == -1
    assert bag_times == sorted(bag_times)

    meta = YAML(typ="safe").load((out / METADATA_FILE).read_text())
    assert meta["format_version"] == 2
    cam = meta["camera"]
    assert cam["image_size"] == [64, 48]
    assert cam["facing"] == "back"
    assert cam["id"] == "logical 0, physical 3"
    assert cam["timestamp_refers_to"] == "start_of_exposure"
    assert cam["rolling_shutter_readout_s"] == pytest.approx(0.01801098)
    assert "device" not in cam and "calibration" not in cam
    assert meta["imu"] == {"bias_corrected": True}
    assert meta["extra"]["mars"]["sensor_orientation_deg"] == 90
    assert meta["extra"]["mars"]["frames_dropped_without_imu"] == 0

    # One frame metadata message per image, same stamp, values from the CSV.
    assert [t for t, _ in metadata] == [t for t, _ in images]
    first = metadata[0][1]
    assert first.exposure_time_s == pytest.approx(0.010)
    assert first.rolling_shutter_readout_s == pytest.approx(0.01801098)
    assert first.iso == 200
    assert first.focus_distance_diopters == 0.0

    report = check_dataset(out)
    assert report.ok, report.format()


def test_drops_frames_outside_imu_range(make_recording, tmp_path):
    spec = Spec()
    frames = spec.frame_ns()
    # The last IMU sample falls between frames[-2] and frames[-1].
    rec = make_recording(imu_start_ns=frames[2] - 1, imu_end_ns=frames[-2] + 2_000_000)
    out = tmp_path / "dataset"
    result = convert(rec, out, log=lambda s: None)
    assert result.frames_dropped_no_imu == 3
    images, _, _, _ = read_bag(out)
    assert [t for t, _ in images] == frames[2:-1]
    assert abs(float(images[0][1].mean()) - frame_level(2)) < 4
    assert check_dataset(out).ok


def test_rejects_separate_camera_clock(make_recording, tmp_path):
    rec = make_recording(clock_source="SENSOR_INFO_TIMESTAMP_SOURCE_UNKNOWN")
    with pytest.raises(MarsFormatError, match="different clocks"):
        convert(rec, tmp_path / "dataset", log=lambda s: None)


def test_rejects_v2_layout(make_recording, tmp_path):
    rec = make_recording(v2_imu_header=True)
    with pytest.raises(MarsFormatError, match="older MARS recording"):
        convert(rec, tmp_path / "dataset", log=lambda s: None)


def test_rejects_frame_count_mismatch_and_cleans_up(make_recording, tmp_path):
    rec = make_recording(extra_timestamp_rows=2)
    out = tmp_path / "dataset"
    with pytest.raises(MarsFormatError, match="frames"):
        convert(rec, out, log=lambda s: None)
    assert not out.exists(), "a failed conversion must not leave a dataset behind"


def test_rejects_missing_files(tmp_path):
    (tmp_path / "rec").mkdir()
    with pytest.raises(MarsFormatError, match="movie.mp4"):
        convert(tmp_path / "rec", tmp_path / "dataset", log=lambda s: None)


def test_cli(make_recording, tmp_path, capsys):
    rec = make_recording()
    out = tmp_path / "dataset"
    assert main([str(rec), str(out)]) == 0
    assert "OK" in capsys.readouterr().out
    # Refuses to overwrite unless asked.
    assert main([str(rec), str(out)]) == 2
    assert main([str(rec), str(out), "--overwrite"]) == 0
