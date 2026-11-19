"""Generate OpenVINS YAML configuration files from VAMR recording.yaml.

OpenVINS reads three files: an estimator config and two Kalibr-style files for the
IMU and the camera. Every value comes either from the recording (recording.yaml and
the image size) or from a default that is explained where it is set. Estimator
settings that differ from OpenVINS's own defaults carry a comment saying why.

OpenVINS parses the files with OpenCV's YAML reader, which only understands a
subset of YAML (no flow-style mappings, for example), so they are written by
``_emit`` below rather than by a YAML library.
"""

from __future__ import annotations

import math
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import numpy as np

# Used only if recording.yaml has no T_imu_camera: an Android phone's back camera
# in its natural (portrait) orientation, camera (x right, y down, z forward) to the
# phone's sensor axes (x right, y up, z out of the screen).
DEFAULT_T_IMU_CAMERA = [
    [1.0, 0.0, 0.0, 0.0],
    [0.0, -1.0, 0.0, 0.0],
    [0.0, 0.0, -1.0, 0.0],
    [0.0, 0.0, 0.0, 1.0],
]

# Used only if recording.yaml has no imu.calibration. Phones don't report their IMU
# noise. These are roughly 10 to 40 times the white noise in the datasheets of
# current phone IMUs (e.g. 2.8 mdps/sqrt(Hz) gyro, 70 ug/sqrt(Hz) accelerometer),
# because a filter needs to cover more than sensor noise: vibration, scale and
# axis errors that aren't calibrated, and timestamp jitter.
DEFAULT_IMU_CALIBRATION = {
    "accel_noise_density": 0.02,  # m/s^2/sqrt(Hz)
    "accel_random_walk": 0.003,  # m/s^3/sqrt(Hz)
    "gyro_noise_density": 0.002,  # rad/s/sqrt(Hz)
    "gyro_random_walk": 0.0002,  # rad/s^2/sqrt(Hz)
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


# --- OpenCV-compatible YAML ---------------------------------------------------


def _scalar(value: Any) -> str:
    if isinstance(value, bool):
        return "true" if value else "false"
    if isinstance(value, (int, np.integer)):
        return str(int(value))
    if isinstance(value, (float, np.floating)):
        return repr(float(value))
    if isinstance(value, str):
        return '"' + value + '"'
    raise TypeError(f"Unsupported YAML scalar: {value!r}")


def _emit(data: dict[str, Any], comments: dict[str, str] | None = None, indent: int = 0) -> str:
    """Write a mapping as block-style YAML that OpenCV's FileStorage can read.

    Lists of scalars are written inline (``[1.0, 2.0]``), lists of lists as one
    inline row per item, mappings as nested blocks. ``comments`` adds a comment
    line above a top-level key.
    """
    pad = " " * indent
    lines: list[str] = []
    for key, value in data.items():
        if comments and key in comments:
            for line in comments[key].splitlines():
                lines.append(f"{pad}# {line}")
        if isinstance(value, dict):
            lines.append(f"{pad}{key}:")
            lines.append(_emit(value, indent=indent + 2).rstrip("\n"))
        elif isinstance(value, (list, tuple)) and value and isinstance(value[0], (list, tuple)):
            lines.append(f"{pad}{key}:")
            for row in value:
                lines.append(f"{pad}  - [" + ", ".join(_scalar(v) for v in row) + "]")
        elif isinstance(value, (list, tuple)):
            lines.append(f"{pad}{key}: [" + ", ".join(_scalar(v) for v in value) + "]")
        else:
            lines.append(f"{pad}{key}: {_scalar(value)}")
    return "\n".join(lines) + "\n"


def _write_opencv_yaml(path: Path, data: dict[str, Any], comments: dict[str, str] | None = None) -> None:
    path.write_text("%YAML:1.0\n\n" + _emit(data, comments), encoding="utf-8")


# --- Config generation ----------------------------------------------------------


def _estimator_config(
    fx: float, extrinsics_calibrated: bool
) -> tuple[dict[str, Any], dict[str, str]]:
    """OpenVINS's estimator config: every key it requires, with OpenVINS's defaults
    except where a comment says otherwise."""
    config: dict[str, Any] = {
        "verbosity": "INFO",
        # State and estimator
        "use_fej": True,
        "integration": "rk4",
        "use_stereo": False,
        "max_cameras": 1,
        "calib_cam_extrinsics": not extrinsics_calibrated,
        "calib_cam_intrinsics": False,
        "calib_cam_timeoffset": True,
        "calib_imu_intrinsics": False,
        "calib_imu_g_sensitivity": False,
        "max_clones": 11,
        "max_slam": 25,
        "max_slam_in_update": 1000,
        "max_msckf_in_update": 1000,
        "dt_slam_delay": 2.0,
        "gravity_mag": 9.81,
        "feat_rep_msckf": "GLOBAL_3D",
        "feat_rep_slam": "GLOBAL_3D",
        "feat_rep_aruco": "GLOBAL_3D",
        # Zero-velocity updates
        "try_zupt": False,
        "zupt_chi2_multipler": 5.0,
        "zupt_max_velocity": 1.0,
        "zupt_noise_multiplier": 1.0,
        "zupt_max_disparity": 1.0,
        "zupt_only_at_beginning": False,
        # Initialization
        "init_window_time": 1.0,
        "init_imu_thresh": 1.0,
        "init_max_disparity": 1.0,
        "init_max_features": 50,
        "init_dyn_use": False,
        "init_dyn_mle_opt_calib": False,
        "init_dyn_mle_max_iter": 20,
        "init_dyn_mle_max_time": 5.0,
        "init_dyn_mle_max_threads": 20,
        "init_dyn_num_pose": 5,
        "init_dyn_min_deg": 45.0,
        "init_dyn_inflation_ori": 10.0,
        "init_dyn_inflation_vel": 10.0,
        "init_dyn_inflation_bg": 100.0,
        "init_dyn_inflation_ba": 100.0,
        "init_dyn_min_rec_cond": 1e-15,
        "init_dyn_bias_g": [0.0, 0.0, 0.0],
        "init_dyn_bias_a": [0.0, 0.0, 0.0],
        "record_timing_information": False,
        "record_timing_filepath": "/tmp/ov_timing.txt",
        # Feature tracking
        "use_klt": True,
        "num_pts": 150,
        "fast_threshold": 20,
        "grid_x": 5,
        "grid_y": 5,
        "min_px_dist": 10,
        "knn_ratio": 0.85,
        "track_frequency": 20.0,
        "downsample_cameras": False,
        "num_opencv_threads": 4,
        "histogram_method": "HISTOGRAM",
        "use_aruco": False,
        "num_aruco": 1024,
        "downsize_aruco": True,
        # Measurement noise
        "up_msckf_sigma_px": 1.0,
        "up_msckf_chi2_multipler": 5.0,
        "up_slam_sigma_px": 1.0,
        "up_slam_chi2_multipler": 5.0,
        "up_aruco_sigma_px": 1.0,
        "up_aruco_chi2_multipler": 5.0,
        "use_mask": False,
        "relative_config_imu": "kalibr_imu_chain.yaml",
        "relative_config_imucam": "kalibr_imucam_chain.yaml",
    }
    comments = {
        "use_stereo": "Not default (true): our recordings have one camera.",
        "calib_cam_extrinsics": (
            "Not default (false) unless T_imu_camera comes from a calibration: the\n"
            "phone's own value has no lever arm and a rounded rotation, so refine it online."
        ),
        "calib_cam_timeoffset": (
            "Not default (false): phone camera and IMU timestamps aren't calibrated\n"
            "against each other, and a rolling shutter shifts the effective image time."
        ),
        "use_aruco": "Not default (true): there are no ArUco tags in our recordings.",
    }
    return config, comments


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
    intrinsics = [float(v) for v in intrinsics]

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

    # 4. Time offset (t_imu = t_camera + offset, as Kalibr's timeshift_cam_imu)
    time_offset_s, offset_src = _resolve_camera_field(cam, "time_offset_s")
    if time_offset_s is None:
        time_offset_s = 0.0
    elif offset_src == "device":
        warnings.append("Using uncalibrated camera.device.time_offset_s.")

    # 5. IMU rate and noise parameters
    imu_rate_hz = float(imu.get("rate_hz", 200.0))
    if "rate_hz" not in imu:
        warnings.append("No imu.rate_hz in recording.yaml; defaulting to 200 Hz.")

    imu_calib = imu.get("calibration")
    if imu_calib is None:
        imu_calib = DEFAULT_IMU_CALIBRATION
        warnings.append("No imu.calibration noise values; using generic smartphone defaults.")

    identity3 = [[1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 1.0]]
    imu_chain = {
        "imu0": {
            "T_i_b": [[1.0, 0.0, 0.0, 0.0], [0.0, 1.0, 0.0, 0.0], [0.0, 0.0, 1.0, 0.0], [0.0, 0.0, 0.0, 1.0]],
            "accelerometer_noise_density": float(imu_calib["accel_noise_density"]),
            "accelerometer_random_walk": float(imu_calib["accel_random_walk"]),
            "gyroscope_noise_density": float(imu_calib["gyro_noise_density"]),
            "gyroscope_random_walk": float(imu_calib["gyro_random_walk"]),
            "rostopic": "/imu/data_raw",
            "time_offset": 0.0,
            "update_rate": imu_rate_hz,
            # IMU intrinsics (not estimated, calib_imu_intrinsics is false): an ideal
            # IMU, and no gravity sensitivity of the gyroscope.
            "model": "kalibr",
            "Tw": identity3,
            "R_IMUtoGYRO": identity3,
            "Ta": identity3,
            "R_IMUtoACC": identity3,
            "Tg": [[0.0, 0.0, 0.0], [0.0, 0.0, 0.0], [0.0, 0.0, 0.0]],
        }
    }

    imucam_chain = {
        "cam0": {
            "T_imu_cam": [[float(x) for x in row] for row in t_ic_raw],
            "cam_overlaps": [],
            "camera_model": "pinhole",
            "distortion_coeffs": [float(v) for v in dist_coeffs],
            "distortion_model": dist_model,
            "intrinsics": intrinsics,
            "resolution": [int(image_width), int(image_height)],
            "rostopic": "/camera/image_raw",
            "timeshift_cam_imu": float(time_offset_s),
        }
    }

    estimator_config, comments = _estimator_config(
        fx=intrinsics[0], extrinsics_calibrated=(t_src == "calibration")
    )

    imu_path = out_path / "kalibr_imu_chain.yaml"
    imucam_path = out_path / "kalibr_imucam_chain.yaml"
    est_path = out_path / "estimator_config.yaml"

    _write_opencv_yaml(imu_path, imu_chain)
    _write_opencv_yaml(imucam_path, imucam_chain)
    _write_opencv_yaml(est_path, estimator_config, comments)

    for v in intrinsics + dist_coeffs + [float(time_offset_s)]:
        if not math.isfinite(v):
            raise ValueError(f"Non-finite camera parameter in generated config: {v}")

    return OpenVinsConfigResult(
        estimator_config_path=est_path,
        imu_chain_path=imu_path,
        imucam_chain_path=imucam_path,
        t_imu_camera=t_imu_camera,
        warnings=tuple(warnings),
    )
