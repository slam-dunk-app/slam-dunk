"""Generate OpenVINS YAML configuration files from VAMR recording.yaml."""

from __future__ import annotations

import io
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import numpy as np

try:
    import yaml

    def _yaml_dump(data: dict[str, Any]) -> str:
        return yaml.safe_dump(data, sort_keys=False, default_flow_style=None)
except ModuleNotFoundError:  # pragma: no cover - fallback for repo .venv using ruamel.yaml
    from ruamel.yaml import YAML

    def _yaml_dump(data: dict[str, Any]) -> str:
        y = YAML()
        y.default_flow_style = False
        buf = io.StringIO()
        y.dump(data, buf)
        return buf.getvalue()

# Default portrait phone orientation: camera (x right, y down, z forward)
# to phone IMU (x right, y up, z out of screen).
DEFAULT_T_IMU_CAMERA = [
    [1.0, 0.0, 0.0, 0.0],
    [0.0, -1.0, 0.0, 0.0],
    [0.0, 0.0, -1.0, 0.0],
    [0.0, 0.0, 0.0, 1.0],
]

DEFAULT_IMU_CALIBRATION = {
    "accel_noise_density": 0.02,
    "accel_random_walk": 0.003,
    "gyro_noise_density": 0.002,
    "gyro_random_walk": 0.0002,
}


@dataclass(frozen=True)
class OpenVinsConfigResult:
    """Paths to generated OpenVINS configs plus resolved T_imu_camera and warnings."""

    estimator_config_path: Path
    imu_chain_path: Path
    imucam_chain_path: Path
    t_imu_camera: np.ndarray
    warnings: tuple[str, ...]


def _resolve_camera_field(cam: dict[str, Any], key: str) -> tuple[Any, str | None]:
    """Return value preferring camera.calibration over camera.device."""
    calib = cam.get("calibration", {})
    if key in calib:
        return calib[key], "calibration"
    device = cam.get("device", {})
    if key in device:
        return device[key], "device"
    return None, None


def _yaml_with_opencv_header(data: dict[str, Any]) -> str:
    return "%YAML:1.0\n\n" + _yaml_dump(data)


def generate_openvins_configs(
    recording: dict[str, Any],
    image_width: int,
    image_height: int,
    out_dir: str | Path,
) -> OpenVinsConfigResult:
    """Translate a parsed recording.yaml and frame size into OpenVINS config files."""
    if "imu" not in recording:
        raise ValueError("OpenVINS requires IMU data, but recording.yaml has no 'imu' section.")

    out_path = Path(out_dir)
    out_path.mkdir(parents=True, exist_ok=True)
    warnings: list[str] = []

    cam = recording.get("camera", {})
    imu = recording["imu"]

    # 1. Camera intrinsics
    intrinsics, intr_src = _resolve_camera_field(cam, "intrinsics")
    if intrinsics is None:
        f_approx = float(max(image_width, image_height)) * 0.8
        intrinsics = [
            f_approx,
            f_approx,
            (image_width - 1) / 2.0,
            (image_height - 1) / 2.0,
        ]
        warnings.append(
            f"No camera intrinsics in recording.yaml; using rough pinhole estimate {intrinsics}."
        )
    elif intr_src == "device":
        warnings.append("Using uncalibrated camera.device.intrinsics.")

    # 2. Distortion
    dist, dist_src = _resolve_camera_field(cam, "distortion")
    if dist is None:
        dist_model = "radtan"
        dist_coeffs = [0.0, 0.0, 0.0, 0.0]
        warnings.append("No camera distortion in recording.yaml; assuming zero distortion.")
    else:
        dist_model = dist["model"]
        dist_coeffs = [float(v) for v in dist["values"]]
        if dist_model == "radtan" and len(dist_coeffs) == 5:
            if abs(dist_coeffs[4]) > 1e-6:
                warnings.append(
                    "OpenVINS radtan uses 4 coeffs [k1, k2, p1, p2]; dropping non-zero k3."
                )
            dist_coeffs = dist_coeffs[:4]
        if dist_src == "device":
            warnings.append("Using uncalibrated camera.device.distortion.")

    # 3. Extrinsics T_imu_camera
    t_ic_raw, t_src = _resolve_camera_field(cam, "T_imu_camera")
    if t_ic_raw is None:
        t_ic_raw = DEFAULT_T_IMU_CAMERA
        warnings.append("No T_imu_camera in recording.yaml; using default portrait orientation.")
    elif t_src == "device":
        warnings.append("Using uncalibrated camera.device.T_imu_camera.")
    t_imu_camera = np.asarray(t_ic_raw, dtype=np.float64)

    # 4. Time offset
    time_offset_s, _ = _resolve_camera_field(cam, "time_offset_s")
    if time_offset_s is None:
        time_offset_s = 0.0

    # 5. IMU rate and noise parameters
    imu_rate_hz = float(imu.get("rate_hz", 200.0))
    if "rate_hz" not in imu:
        warnings.append("No imu.rate_hz in recording.yaml; defaulting to 200 Hz.")

    imu_calib = imu.get("calibration")
    if imu_calib is None:
        imu_calib = DEFAULT_IMU_CALIBRATION
        warnings.append("No imu.calibration noise values; using generic smartphone defaults.")

    imu_chain = {
        "imu0": {
            "T_i_b": [
                [1.0, 0.0, 0.0, 0.0],
                [0.0, 1.0, 0.0, 0.0],
                [0.0, 0.0, 1.0, 0.0],
                [0.0, 0.0, 0.0, 1.0],
            ],
            "accelerometer_noise_density": float(imu_calib["accel_noise_density"]),
            "accelerometer_random_walk": float(imu_calib["accel_random_walk"]),
            "gyroscope_noise_density": float(imu_calib["gyro_noise_density"]),
            "gyroscope_random_walk": float(imu_calib["gyro_random_walk"]),
            "rostopic": "/imu/data_raw",
            "time_offset": 0.0,
            "update_rate": imu_rate_hz,
            "model": "kalibr",
            # Keep gyro g-sensitivity matrix strictly zero to prevent ROS 2 Humble divergence.
            "Tg": [
                [0.0, 0.0, 0.0],
                [0.0, 0.0, 0.0],
                [0.0, 0.0, 0.0],
            ],
            "Tw": [
                [1.0, 0.0, 0.0],
                [0.0, 1.0, 0.0],
                [0.0, 0.0, 1.0],
            ],
            "Ta": [
                [1.0, 0.0, 0.0],
                [0.0, 1.0, 0.0],
                [0.0, 0.0, 1.0],
            ],
        }
    }

    imucam_chain = {
        "cam0": {
            "T_imu_cam": [[float(x) for x in row] for row in t_ic_raw],
            "cam_overlaps": [],
            "camera_model": "pinhole",
            "distortion_coeffs": [float(v) for v in dist_coeffs],
            "distortion_model": dist_model,
            "intrinsics": [float(v) for v in intrinsics],
            "resolution": [int(image_width), int(image_height)],
            "rostopic": "/camera/image_raw",
            "timeshift_cam_imu": float(time_offset_s),
        }
    }

    estimator_config = {
        "verbosity": "INFO",
        "use_fej": True,
        "integration": "rk4",
        "use_stereo": False,
        "max_cameras": 1,
        "calib_cam_extrinsics": True,
        "calib_cam_intrinsics": False,
        "calib_cam_timeoffset": True,
        "calib_imu_intrinsics": False,
        "calib_imu_g_sensitivity": False,
        "max_clones": 11,
        "max_slam": 50,
        "max_slam_in_update": 25,
        "max_msckf_in_update": 40,
        "dt_slam_delay": 2.0,
        "gravity_mag": 9.81,
        "feat_rep_msckf": "GLOBAL_3D",
        "feat_rep_slam": "ANCHORED_MSCKF_INVERSE_DEPTH",
        "init_window_time": 1.0,
        "init_imu_thresh": 1.0,
        "init_max_disparity": 10.0,
        "init_max_features": 50,
        "try_zupt": False,
        "use_klt": True,
        "num_pts": 200,
        "fast_threshold": 15,
        "grid_x": 5,
        "grid_y": 5,
        "min_px_dist": 10,
        "knn_ratio": 0.70,
        "downsample_cameras": False,
        "num_opencv_threads": 2,
        "histogram_method": "CLAHE",
        "use_aruco": False,
        "relative_config_imu": "kalibr_imu_chain.yaml",
        "relative_config_imucam": "kalibr_imucam_chain.yaml",
    }

    imu_path = out_path / "kalibr_imu_chain.yaml"
    imucam_path = out_path / "kalibr_imucam_chain.yaml"
    est_path = out_path / "estimator_config.yaml"

    imu_path.write_text(_yaml_with_opencv_header(imu_chain), encoding="utf-8")
    imucam_path.write_text(_yaml_with_opencv_header(imucam_chain), encoding="utf-8")
    est_path.write_text(_yaml_with_opencv_header(estimator_config), encoding="utf-8")

    return OpenVinsConfigResult(
        estimator_config_path=est_path,
        imu_chain_path=imu_path,
        imucam_chain_path=imucam_path,
        t_imu_camera=t_imu_camera,
        warnings=tuple(warnings),
    )
