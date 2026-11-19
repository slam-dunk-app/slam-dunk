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

# Disparity (as an angle) below which OpenVINS considers the camera still during
# initialization. OpenVINS's EuRoC config uses 10 px at fx = 458 px, which is
# this angle; we convert it to pixels with the recording's focal length, so that
# the threshold means the same for every camera.
INIT_STILL_DISPARITY_RAD = 10.0 / 458.0

# Angular rate of a hand-held phone while walking and looking around, for the
# rolling-shutter error below (about 60 deg/s; turning the phone is faster).
HANDHELD_ANGULAR_RATE_RAD_S = 1.0


def feature_sigma_px(fx: float, readout_s: float | None) -> float:
    """Standard deviation of a feature measurement in pixels.

    OpenVINS's 1 px default is for a global shutter. With a rolling shutter, which
    OpenVINS doesn't model, the image rows are taken over readout_s: while the
    camera turns at w rad/s, a feature in row fraction s in [0, 1] is displaced by
    fx * w * readout_s * (s - 1/2) pixels relative to the image's mid-row time. Over
    the image that error is uniform, with standard deviation
    fx * w * readout_s / sqrt(12). Add it to the 1 px of tracking noise.
    """
    if not readout_s:
        return 1.0
    rs = fx * HANDHELD_ANGULAR_RATE_RAD_S * float(readout_s) / math.sqrt(12.0)
    return round(math.hypot(1.0, rs), 1)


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


# --- Distortion ---------------------------------------------------------------


def _radtan_distort(xy: np.ndarray, coeffs: np.ndarray) -> np.ndarray:
    """OpenCV radtan model [k1, k2, p1, p2(, k3)] on normalized coordinates."""
    k1, k2, p1, p2 = coeffs[:4]
    k3 = coeffs[4] if len(coeffs) > 4 else 0.0
    x, y = xy[:, 0], xy[:, 1]
    r2 = x * x + y * y
    radial = 1.0 + k1 * r2 + k2 * r2 * r2 + k3 * r2 * r2 * r2
    xd = x * radial + 2.0 * p1 * x * y + p2 * (r2 + 2.0 * x * x)
    yd = y * radial + p1 * (r2 + 2.0 * y * y) + 2.0 * p2 * x * y
    return np.stack([xd, yd], axis=1)


def _radtan_undistort(xy_d: np.ndarray, coeffs: np.ndarray) -> np.ndarray:
    """Invert the radtan model by fixed-point iteration, as cv::undistortPoints does.

    Points where the model can't be inverted (it isn't monotonic out there) come
    back as NaN.
    """
    k1, k2, p1, p2 = coeffs[:4]
    k3 = coeffs[4] if len(coeffs) > 4 else 0.0
    xy = xy_d.copy()
    with np.errstate(all="ignore"):
        for _ in range(200):
            x, y = xy[:, 0], xy[:, 1]
            r2 = x * x + y * y
            radial = 1.0 + k1 * r2 + k2 * r2 * r2 + k3 * r2 * r2 * r2
            dx = 2.0 * p1 * x * y + p2 * (r2 + 2.0 * x * x)
            dy = p1 * (r2 + 2.0 * y * y) + 2.0 * p2 * x * y
            xy = np.stack([(xy_d[:, 0] - dx) / radial, (xy_d[:, 1] - dy) / radial], axis=1)
        err = np.max(np.abs(_radtan_distort(xy, coeffs) - xy_d), axis=1)
    xy[~(err < 1e-9)] = np.nan
    return xy


# fit_radtan4 refuses a model that can be inverted over less of the image than
# this. A calibrated model can fold over in the extreme corners, where the
# calibration had no points, but not over a large part of the image.
MIN_INVERTIBLE_FRACTION = 0.9


def fit_radtan4(
    coeffs5: list[float],
    intrinsics: list[float],
    width: int,
    height: int,
) -> tuple[list[float], float, float]:
    """Approximate a 5-coefficient radtan model by OpenVINS's 4-coefficient one.

    OpenVINS's radtan model has no k3. Dropping a non-zero k3 can move the image
    corners of a wide-angle lens by tens of pixels, so instead we look for the
    [k1, k2, p1, p2] that best reproduces the 5-coefficient model over the image:
    sample a grid of pixels, undistort them with the full model, and fit the four
    coefficients by linear least squares (the model is linear in them). Pixels
    where the full model can't be inverted are left out; if that is more than
    the extreme corners, the model is refused.

    Returns the coefficients and the mean and maximum pixel error of the fit.
    """
    fx, fy, cx, cy = (float(v) for v in intrinsics)
    c5 = np.asarray(coeffs5, dtype=np.float64)
    u, v = np.meshgrid(np.linspace(0, width - 1, 41), np.linspace(0, height - 1, 31))
    pix = np.stack([u.ravel(), v.ravel()], axis=1)
    xy_d = np.stack([(pix[:, 0] - cx) / fx, (pix[:, 1] - cy) / fy], axis=1)
    xy = _radtan_undistort(xy_d, c5)
    ok = np.all(np.isfinite(xy), axis=1)
    if ok.mean() < MIN_INVERTIBLE_FRACTION:
        raise ValueError(
            "The 5-coefficient distortion model can't be inverted over "
            f"{100 * (1 - ok.mean()):.0f}% of the image, so it can't be approximated "
            "by OpenVINS's 4-coefficient one. Check the distortion in recording.yaml."
        )
    xy, xy_d = xy[ok], xy_d[ok]
    x, y = xy[:, 0], xy[:, 1]
    r2 = x * x + y * y
    # Residual in pixels: distorted - undistorted, as a function of [k1, k2, p1, p2].
    a = np.vstack(
        [
            np.stack([fx * x * r2, fx * x * r2 * r2, fx * 2 * x * y, fx * (r2 + 2 * x * x)], 1),
            np.stack([fy * y * r2, fy * y * r2 * r2, fy * (r2 + 2 * y * y), fy * 2 * x * y], 1),
        ]
    )
    b = np.concatenate([fx * (xy_d[:, 0] - x), fy * (xy_d[:, 1] - y)])
    c4 = np.linalg.lstsq(a, b, rcond=None)[0]
    d = _radtan_distort(xy, c4) - xy_d
    err = np.hypot(fx * d[:, 0], fy * d[:, 1])
    return [float(c) for c in c4], float(err.mean()), float(err.max())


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
    fx: float, extrinsics_calibrated: bool, sigma_px: float
) -> tuple[dict[str, Any], dict[str, str]]:
    """OpenVINS's estimator config: every key it requires, with OpenVINS's defaults
    except where a comment says otherwise."""
    init_max_disparity = round(fx * INIT_STILL_DISPARITY_RAD, 1)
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
        "init_window_time": 2.0,
        "init_imu_thresh": 1.0,
        "init_max_disparity": init_max_disparity,
        "init_max_features": 50,
        "init_dyn_use": True,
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
        "up_msckf_sigma_px": sigma_px,
        "up_msckf_chi2_multipler": 5.0,
        "up_slam_sigma_px": sigma_px,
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
        "init_window_time": (
            "Not default (1 s): the dynamic initializer only uses features seen at least\n"
            "int(init_window_time) times; with 1 s that is once, which leaves features\n"
            "unconstrained and makes it fail on NaNs. 2 s as in OpenVINS's EuRoC config.\n"
            "Also gives the initializer more motion to work with."
        ),
        "init_max_disparity": (
            "Not default (1 px): a hand-held phone is never perfectly still. The same\n"
            "angle as OpenVINS's EuRoC config (10 px at fx = 458 px), in this camera's pixels."
        ),
        "init_dyn_use": (
            "Not default (false): the static initializer needs the phone to rest and\n"
            "then move off with a jolt. Hand-held recordings often start in motion,\n"
            "so also allow the dynamic initializer."
        ),
        "use_aruco": "Not default (true): there are no ArUco tags in our recordings.",
        "up_msckf_sigma_px": (
            "Not default (1 px) if the camera has a rolling shutter, which OpenVINS doesn't\n"
            "model: 1 px plus the spread of rolling-shutter displacements at a hand-held\n"
            "angular rate (see feature_sigma_px)."
        ),
        "up_slam_sigma_px": "Not default (1 px) with a rolling shutter: as up_msckf_sigma_px.",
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
            if dist_coeffs[4] == 0.0:
                dist_coeffs = dist_coeffs[:4]
            else:
                dist_coeffs, mean_px, max_px = fit_radtan4(
                    dist_coeffs, intrinsics, image_width, image_height
                )
                warnings.append(
                    "OpenVINS's radtan model has no k3; approximated the 5-coefficient "
                    f"distortion by {[round(c, 6) for c in dist_coeffs]} "
                    f"(error over the image: mean {mean_px:.2f} px, max {max_px:.2f} px)."
                )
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
        # OpenVINS treats an image as taken at one instant. With a rolling shutter
        # the rows are read over rolling_shutter_readout_s, so if the timestamp marks
        # the start of the exposure of the first row, the middle row (the best single
        # time for the whole image) is half a readout later. The rest of the offset
        # (half the exposure time, clock offsets) is left to online calibration.
        readout_s = cam.get("rolling_shutter_readout_s")
        if cam.get("timestamp_refers_to") == "start_of_exposure" and readout_s:
            time_offset_s = 0.5 * float(readout_s)
        else:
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
        fx=intrinsics[0],
        extrinsics_calibrated=(t_src == "calibration"),
        sigma_px=feature_sigma_px(intrinsics[0], cam.get("rolling_shutter_readout_s")),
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
