"""Unit tests for OpenVINS config generation and SE(3) transforms."""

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

from vamr_openvins.config_gen import generate_openvins_configs
from vamr_openvins.transforms import (
    quat_to_rot,
    rot_to_quat,
    transform_imu_pose_to_camera,
)

REPO_ROOT = Path(__file__).resolve().parents[4]


def _load_yaml_with_opencv_header(path: Path) -> dict:
    lines = path.read_text(encoding="utf-8").splitlines()
    assert lines[0] == "%YAML:1.0"
    return _yaml_load("\n".join(lines[1:]))


def test_generate_from_android_example(tmp_path: Path) -> None:
    rec = _yaml_load(
        (REPO_ROOT / "docs" / "examples" / "recording-android.yaml").read_text(
            encoding="utf-8"
        )
    )
    res = generate_openvins_configs(rec, image_width=1024, image_height=768, out_dir=tmp_path)

    assert res.warnings == ()
    est = _load_yaml_with_opencv_header(res.estimator_config_path)
    imu = _load_yaml_with_opencv_header(res.imu_chain_path)
    cam = _load_yaml_with_opencv_header(res.imucam_chain_path)

    assert est["max_cameras"] == 1
    assert est["use_stereo"] is False
    assert imu["imu0"]["rostopic"] == "/imu/data_raw"
    assert imu["imu0"]["update_rate"] == 460.0
    assert imu["imu0"]["Tg"] == [[0.0, 0.0, 0.0], [0.0, 0.0, 0.0], [0.0, 0.0, 0.0]]

    # Should prefer calibration over device
    assert cam["cam0"]["intrinsics"] == [501.7, 500.2, 359.5, 638.2]
    assert cam["cam0"]["resolution"] == [1024, 768]
    assert cam["cam0"]["timeshift_cam_imu"] == 0.016
    assert cam["cam0"]["rostopic"] == "/camera/image_raw"


def test_generate_without_imu_raises(tmp_path: Path) -> None:
    rec = _yaml_load(
        (REPO_ROOT / "docs" / "examples" / "recording-minimal.yaml").read_text(
            encoding="utf-8"
        )
    )
    with pytest.raises(ValueError, match="no 'imu' section"):
        generate_openvins_configs(rec, image_width=640, image_height=480, out_dir=tmp_path)


def test_radtan_5_coeffs_truncated_with_warning(tmp_path: Path) -> None:
    rec = {
        "format": "vamr-dataset",
        "format_version": 2,
        "camera": {
            "device": {
                "intrinsics": [500.0, 500.0, 320.0, 240.0],
                "distortion": {"model": "radtan", "values": [0.01, -0.02, 0.0, 0.0, 0.05]},
            }
        },
        "imu": {"rate_hz": 200},
    }
    res = generate_openvins_configs(rec, 640, 480, tmp_path)
    cam = _load_yaml_with_opencv_header(res.imucam_chain_path)
    assert len(cam["cam0"]["distortion_coeffs"]) == 4
    assert any("dropping non-zero k3" in w for w in res.warnings)


def test_transform_imu_pose_to_camera() -> None:
    # 90-degree rotation around Z for IMU in world
    q_wi = (0.0, 0.0, np.sqrt(0.5), np.sqrt(0.5))
    t_wi = (1.0, 2.0, 3.0)

    t_ic = np.array(
        [
            [1.0, 0.0, 0.0, 0.1],
            [0.0, -1.0, 0.0, 0.0],
            [0.0, 0.0, -1.0, 0.0],
            [0.0, 0.0, 0.0, 1.0],
        ]
    )
    pos_wc, quat_wc = transform_imu_pose_to_camera(t_wi, q_wi, t_ic)
    # R_wi rotates x=[0.1,0,0] to y=[0,0.1,0]
    assert np.allclose(pos_wc, (1.0, 2.1, 3.0), atol=1e-6)
    r_wc = quat_to_rot(*quat_wc)
    expected_r = quat_to_rot(*q_wi) @ t_ic[:3, :3]
    assert np.allclose(r_wc, expected_r, atol=1e-6)
    # Round-trip quaternion check
    q_back = rot_to_quat(r_wc)
    assert np.allclose(quat_to_rot(*q_back), expected_r, atol=1e-6)


def test_opencv_yaml_format_and_landscape_defaults(tmp_path: Path) -> None:
    rec = {
        "format": "vamr-dataset",
        "format_version": 2,
        "camera": {"id": "back ultra-wide (2)", "facing": "back"},
        "imu": {"rate_hz": 500.0, "bias_corrected": False},
    }
    res = generate_openvins_configs(rec, image_width=960, image_height=720, out_dir=tmp_path)

    est_lines = res.estimator_config_path.read_text(encoding="utf-8").splitlines()
    assert est_lines[0] == "%YAML:1.0"
    # OpenCV FileStorage rejects top-level flow mappings like `{verbosity: ...}`.
    assert not any(line.lstrip().startswith("{") for line in est_lines)

    imu_text = res.imu_chain_path.read_text(encoding="utf-8")
    assert "R_IMUtoGYRO:" in imu_text
    assert "R_IMUtoACC:" in imu_text
    # Sequence rows under `T_i_b:` must be indented deeper than `T_i_b:`.
    assert "  T_i_b:\n    - [" in imu_text

    est = _load_yaml_with_opencv_header(res.estimator_config_path)
    cam = _load_yaml_with_opencv_header(res.imucam_chain_path)
    assert est["init_dyn_use"] is True
    assert cam["cam0"]["intrinsics"] == [480.0, 480.0, 479.5, 359.5]
    assert cam["cam0"]["T_imu_cam"] == [
        [0.0, -1.0, 0.0, 0.0],
        [-1.0, 0.0, 0.0, 0.0],
        [0.0, 0.0, -1.0, 0.0],
        [0.0, 0.0, 0.0, 1.0],
    ]
