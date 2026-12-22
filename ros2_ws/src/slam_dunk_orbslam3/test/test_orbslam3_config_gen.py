"""Unit tests for ORB-SLAM3 config generation."""

from __future__ import annotations

import subprocess
import sys
from pathlib import Path

import numpy as np
import pytest

try:
    import yaml

    def _yaml_load(text: str) -> dict:
        return yaml.safe_load(text)
except ModuleNotFoundError:
    from ruamel.yaml import YAML

    def _yaml_load(text: str) -> dict:
        return YAML(typ="safe").load(text)

from slam_dunk_orbslam3.config_gen import compute_orb_n_levels, generate_orbslam3_config

REPO_ROOT = Path(__file__).resolve().parents[4]


def _load_cv_yaml(path: Path) -> dict:
    """Parse an OpenCV %YAML:1.0 file with cv2.FileStorage when available."""
    import cv2

    fs = cv2.FileStorage(str(path), cv2.FILE_STORAGE_READ)
    assert fs.isOpened(), f"OpenCV FileStorage failed to open {path}"
    try:
        out: dict = {}
        for key in (
            "File.version",
            "Camera.type",
            "Camera1.fx",
            "Camera1.fy",
            "Camera1.cx",
            "Camera1.cy",
            "Camera1.k1",
            "Camera1.k2",
            "Camera1.p1",
            "Camera1.p2",
            "Camera1.k3",
            "Camera1.k4",
            "Camera.width",
            "Camera.height",
            "Camera.fps",
            "Camera.RGB",
            "ORBextractor.nFeatures",
            "ORBextractor.nLevels",
            "Viewer.KeyFrameSize",
            "IMU.NoiseGyro",
            "IMU.NoiseAcc",
            "IMU.GyroWalk",
            "IMU.AccWalk",
            "IMU.Frequency",
            "use_imu",
            "time_offset_s",
            "is_pinhole",
            "fx",
            "fy",
            "cx",
            "cy",
            "k1",
            "k2",
            "p1",
            "p2",
            "k3",
        ):
            node = fs.getNode(key)
            if not node.empty():
                if node.isString():
                    out[key] = node.string()
                elif node.isInt():
                    out[key] = int(node.real())
                else:
                    out[key] = float(node.real())
        mat_node = fs.getNode("IMU.T_b_c1")
        if not mat_node.empty():
            out["IMU.T_b_c1"] = mat_node.mat()
        w_node = fs.getNode("warnings")
        if not w_node.empty() and w_node.isSeq():
            out["warnings"] = [w_node.at(i).string() for i in range(w_node.size())]
        return out
    finally:
        fs.release()


def test_generate_from_android_example(tmp_path: Path) -> None:
    rec = _yaml_load(
        (REPO_ROOT / "docs" / "examples" / "recording-android.yaml").read_text(encoding="utf-8")
    )
    res = generate_orbslam3_config(rec, image_width=1024, image_height=768, out_dir=tmp_path)

    assert res.use_imu is True
    assert res.camera_type == "PinHole"
    assert res.time_offset_s == pytest.approx(0.016)
    assert res.warnings == ()
    assert res.settings_path.read_text(encoding="utf-8").startswith("%YAML:1.0\n")

    cfg = _load_cv_yaml(res.settings_path)
    meta = _load_cv_yaml(res.meta_path)

    assert cfg["File.version"] == "1.0"
    assert cfg["Camera.type"] == "PinHole"
    # Should prefer calibration over device
    assert cfg["Camera1.fx"] == pytest.approx(501.7)
    assert cfg["Camera1.fy"] == pytest.approx(500.2)
    assert cfg["Camera1.cx"] == pytest.approx(359.5)
    assert cfg["Camera1.cy"] == pytest.approx(638.2)
    assert cfg["Camera.width"] == 1024
    assert cfg["Camera.height"] == 768
    assert cfg["ORBextractor.nLevels"] == 8
    assert cfg["Viewer.KeyFrameSize"] == pytest.approx(0.05)
    assert cfg["IMU.Frequency"] == pytest.approx(460.0)
    assert cfg["IMU.T_b_c1"].shape == (4, 4)

    assert meta["use_imu"] == 1
    assert meta["is_pinhole"] == 1
    assert meta["time_offset_s"] == pytest.approx(0.016)
    assert meta["warnings"] == []


def test_minimal_recording_auto_vs_mono_inertial(tmp_path: Path) -> None:
    rec = _yaml_load(
        (REPO_ROOT / "docs" / "examples" / "recording-minimal.yaml").read_text(encoding="utf-8")
    )
    res = generate_orbslam3_config(rec, image_width=640, image_height=480, out_dir=tmp_path)
    assert res.use_imu is False
    cfg = _load_cv_yaml(res.settings_path)
    assert "IMU.T_b_c1" not in cfg
    assert "IMU.Frequency" not in cfg

    with pytest.raises(ValueError, match="no 'imu' section"):
        generate_orbslam3_config(
            rec, image_width=640, image_height=480, out_dir=tmp_path, mode="mono_inertial"
        )


def test_forced_mono_disables_imu(tmp_path: Path) -> None:
    rec = _yaml_load(
        (REPO_ROOT / "docs" / "examples" / "recording-android.yaml").read_text(encoding="utf-8")
    )
    res = generate_orbslam3_config(
        rec, image_width=1024, image_height=768, out_dir=tmp_path, mode="mono"
    )
    assert res.use_imu is False
    cfg = _load_cv_yaml(res.settings_path)
    assert "IMU.T_b_c1" not in cfg
    meta = _load_cv_yaml(res.meta_path)
    assert meta["use_imu"] == 0


def test_radtan_5_coeffs_writes_k3_natively(tmp_path: Path) -> None:
    rec = {
        "format": "slam-dunk-dataset",
        "format_version": 2,
        "camera": {
            "device": {
                "intrinsics": [404.0, 404.0, 512.0, 383.0],
                "distortion": {
                    "model": "radtan",
                    "values": [0.0137, -0.0239, 0.00003, 0.00067, 0.0107],
                },
            }
        },
        "imu": {"rate_hz": 200},
    }
    res = generate_orbslam3_config(rec, 1024, 768, tmp_path)
    cfg = _load_cv_yaml(res.settings_path)
    meta = _load_cv_yaml(res.meta_path)
    assert cfg["Camera.type"] == "PinHole"
    assert cfg["Camera1.k3"] == pytest.approx(0.0107)
    assert meta["k3"] == pytest.approx(0.0107)
    assert not any("approximated" in w for w in res.warnings)


def test_equidistant_uses_kannala_brandt8(tmp_path: Path) -> None:
    rec = {
        "format": "slam-dunk-dataset",
        "format_version": 2,
        "camera": {
            "calibration": {
                "intrinsics": [300.0, 301.0, 320.0, 240.0],
                "distortion": {
                    "model": "equidistant",
                    "values": [-0.01, 0.02, -0.003, 0.0004],
                },
            }
        },
    }
    res = generate_orbslam3_config(rec, 640, 480, tmp_path)
    cfg = _load_cv_yaml(res.settings_path)
    meta = _load_cv_yaml(res.meta_path)
    assert res.camera_type == "KannalaBrandt8"
    assert cfg["Camera.type"] == "KannalaBrandt8"
    assert cfg["Camera1.k1"] == pytest.approx(-0.01)
    assert cfg["Camera1.k2"] == pytest.approx(0.02)
    assert cfg["Camera1.k3"] == pytest.approx(-0.003)
    assert cfg["Camera1.k4"] == pytest.approx(0.0004)
    assert meta["is_pinhole"] == 0


def test_small_image_clamps_orb_pyramid_levels(tmp_path: Path) -> None:
    assert compute_orb_n_levels(240, 180) <= 6
    assert compute_orb_n_levels(1024, 768) == 8

    rec = {
        "format": "slam-dunk-dataset",
        "format_version": 2,
        "camera": {
            "timestamp_refers_to": "start_of_exposure",
            "rolling_shutter_readout_s": 0.02,
            "device": {"intrinsics": [170.0, 170.0, 120.0, 90.0]},
        },
    }
    res = generate_orbslam3_config(rec, 240, 180, tmp_path)
    cfg = _load_cv_yaml(res.settings_path)
    assert cfg["ORBextractor.nLevels"] == 6
    assert res.time_offset_s == pytest.approx(0.01)


def test_cli_entrypoint(tmp_path: Path) -> None:
    rec_path = REPO_ROOT / "docs" / "examples" / "recording-android.yaml"
    out_dir = tmp_path / "cli_out"
    proc = subprocess.run(
        [
            sys.executable,
            "-m",
            "slam_dunk_orbslam3.config_gen",
            str(rec_path),
            "--width",
            "640",
            "--height",
            "480",
            "--out-dir",
            str(out_dir),
            "--mode",
            "auto",
            "--fps",
            "25",
        ],
        check=True,
        capture_output=True,
        text=True,
    )
    assert "IMU_MONOCULAR" in proc.stdout
    cfg = _load_cv_yaml(out_dir / "orbslam3_settings.yaml")
    assert cfg["Camera.fps"] == 25
    assert isinstance(cfg["IMU.T_b_c1"], np.ndarray)
