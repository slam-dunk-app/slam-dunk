from __future__ import annotations

import numpy as np
import pytest
from ruamel.yaml import YAML

from vamr_dataset import METADATA_FILE, DatasetWriter
from vamr_dataset.check import check_dataset, main

IMG = np.zeros((4, 6), dtype=np.uint8)
GRAVITY = (0.0, 0.0, 9.81)


def write(out, image_ns, imu_ns, accel=GRAVITY):
    """Write images and IMU samples merged in time order."""
    events = [(t, "imu") for t in imu_ns] + [(t, "img") for t in image_ns]
    with DatasetWriter(out, {"source": {"recorder": "test"}}) as w:
        for t, kind in sorted(events, key=lambda e: e[0]):
            if kind == "imu":
                w.add_imu(t, (0.0, 0.0, 0.0), accel)
            else:
                w.add_image(t, IMG)
    return out


BASE_NS = 1_000_000_000_000  # keep all stamps positive


def ms(values):
    return [BASE_NS + int(v * 1_000_000) for v in values]


GOOD_IMU = ms(np.arange(0, 1000, 5))  # 200 Hz over 1 s
GOOD_CAM = ms(np.arange(10, 990, 33.3))  # 30 Hz, inside the IMU range


def test_roundtrip_ok(tmp_path):
    out = write(tmp_path / "ds", GOOD_CAM, GOOD_IMU)
    report = check_dataset(out)
    assert report.ok and not report.warnings, report.format()
    meta = YAML(typ="safe").load((out / METADATA_FILE).read_text())
    assert meta["format"] == "vamr-dataset"
    # Topics and counts live in the bag's own index, not here.
    assert "counts" not in meta and "topics" not in meta
    assert meta["image_size"] == {"width": 6, "height": 4}
    assert meta["source"] == {"recorder": "test"}


def test_writer_refuses_existing_dir(tmp_path):
    (tmp_path / "ds").mkdir()
    with pytest.raises(FileExistsError):
        DatasetWriter(tmp_path / "ds", {})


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
    write(out.parent / "ds2", GOOD_CAM[:10], GOOD_IMU)  # unrelated sibling
    with DatasetWriter(out, {"source": {"recorder": "new"}}, overwrite=True) as w:
        w.add_image(GOOD_CAM[0], IMG)
    meta = YAML(typ="safe").load((out / METADATA_FILE).read_text())
    assert meta["source"] == {"recorder": "new"}
    assert sorted(p.name for p in tmp_path.iterdir()) == ["ds", "ds2"]


@pytest.mark.parametrize("bad", [float("nan"), float("inf"), float("-inf")])
def test_non_finite_imu_is_error(tmp_path, bad):
    out = tmp_path / "ds"
    with DatasetWriter(out, {}) as w:
        for i, t in enumerate(GOOD_IMU):
            gyro = (bad, 0.0, 0.0) if i == 3 else (0.0, 0.0, 0.0)
            accel = (0.0, bad, 9.81) if i == 7 else GRAVITY
            w.add_imu(t, gyro, accel)
    report = check_dataset(out)
    assert any("2 sample(s) contain NaN or infinite" in e for e in report.errors), report.format()


def test_writer_rejects_changing_image_size(tmp_path):
    with pytest.raises(ValueError, match="size changed"):
        with DatasetWriter(tmp_path / "ds", {}) as w:
            w.add_image(0, IMG)
            w.add_image(1, np.zeros((5, 6), dtype=np.uint8))
    assert not (tmp_path / "ds").exists()


def test_imu_not_covering_frames(tmp_path):
    out = write(tmp_path / "ds", ms([-50]) + GOOD_CAM, GOOD_IMU)
    report = check_dataset(out)
    assert not report.ok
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


def test_missing_metadata_and_cli_exit_code(tmp_path, capsys):
    out = write(tmp_path / "ds", GOOD_CAM, GOOD_IMU)
    (out / METADATA_FILE).unlink()
    assert main([str(out)]) == 1
    assert "missing recording.yaml" in capsys.readouterr().out
