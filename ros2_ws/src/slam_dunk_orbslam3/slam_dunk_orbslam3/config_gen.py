"""Generate ORB-SLAM3 YAML configuration files from a recording.yaml.

ORB-SLAM3 reads a single OpenCV FileStorage YAML file (``%YAML:1.0`` with
``File.version: "1.0"``). Every value comes either from ``recording.yaml`` and
the image size or from a documented default matching ``slam_dunk_openvins``.

Can also be invoked as a CLI by the C++ node:

    python3 -m slam_dunk_orbslam3.config_gen <recording.yaml> \\
        --width W --height H --out-dir DIR [--mode auto|mono|mono_inertial] [--fps 30]
"""

from __future__ import annotations

import argparse
import math
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import numpy as np
import yaml

# Same default portrait T_imu_camera as slam_dunk_openvins/config_gen.py.
DEFAULT_T_IMU_CAMERA = [
    [1.0, 0.0, 0.0, 0.0],
    [0.0, -1.0, 0.0, 0.0],
    [0.0, 0.0, -1.0, 0.0],
    [0.0, 0.0, 0.0, 1.0],
]

# Same generic smartphone IMU noise defaults as slam_dunk_openvins/config_gen.py.
DEFAULT_IMU_CALIBRATION = {
    "accel_noise_density": 0.02,  # m/s^2/sqrt(Hz)
    "accel_random_walk": 0.003,  # m/s^3/sqrt(Hz)
    "gyro_noise_density": 0.002,  # rad/s/sqrt(Hz)
    "gyro_random_walk": 0.0002,  # rad/s^2/sqrt(Hz)
}

VALID_MODES = ("auto", "mono", "mono_inertial")


@dataclass(frozen=True)
class OrbSlam3ConfigResult:
    """Paths and resolved metadata for a generated ORB-SLAM3 configuration."""

    settings_path: Path
    meta_path: Path
    use_imu: bool
    time_offset_s: float
    camera_type: str
    t_imu_camera: np.ndarray | None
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


def _escape_yaml_str(text: str) -> str:
    return text.replace("\\", "\\\\").replace('"', '\\"').replace("\n", " ")


def _fmt_float(value: float) -> str:
    return repr(float(value))


def compute_orb_n_levels(width: int, height: int, scale_factor: float = 1.2) -> int:
    """Choose ORB pyramid levels safe for the image resolution.

    Prevents ORBextractor from shrinking low-resolution images (e.g. DAVIS
    240x180) below the minimum patch/edge margin while keeping ORB-SLAM3's
    standard 8 levels for VGA and larger frames.
    """
    min_dim = max(1, min(int(width), int(height)))
    levels = int(math.floor(math.log(max(min_dim / 64.0, 1.0)) / math.log(scale_factor))) + 1
    return min(8, max(3, levels))


def generate_orbslam3_config(
    recording: dict[str, Any],
    image_width: int,
    image_height: int,
    out_dir: str | Path,
    *,
    mode: str = "auto",
    fps: float = 30.0,
) -> OrbSlam3ConfigResult:
    """Translate a parsed recording.yaml and frame size into ORB-SLAM3 settings."""
    if mode not in VALID_MODES:
        raise ValueError(f"Unknown mode {mode!r}; expected one of {VALID_MODES}.")
    if image_width <= 0 or image_height <= 0:
        raise ValueError(f"Invalid image size: {image_width}x{image_height}")
    if fps <= 0.0 or not math.isfinite(fps):
        raise ValueError(f"Invalid fps: {fps}")

    has_imu = "imu" in recording and recording["imu"] is not None
    if mode == "auto":
        use_imu = has_imu
    elif mode == "mono":
        use_imu = False
    else:  # mono_inertial
        if not has_imu:
            raise ValueError(
                "Mode 'mono_inertial' requires IMU data, but recording.yaml has no 'imu' section."
            )
        use_imu = True

    out_path = Path(out_dir)
    out_path.mkdir(parents=True, exist_ok=True)
    warnings: list[str] = []

    cam = recording.get("camera") or {}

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
    fx, fy, cx, cy = (float(v) for v in intrinsics)

    # 2. Distortion / camera model
    dist, dist_src = _resolve_camera_field(cam, "distortion")
    k1 = k2 = p1 = p2 = k3 = k4 = 0.0
    if dist is None:
        camera_type = "PinHole"
        has_k3 = False
        warnings.append("No camera distortion in recording.yaml; assuming zero distortion.")
    else:
        dist_model = dist["model"]
        vals = [float(v) for v in dist["values"]]
        if dist_model == "radtan":
            camera_type = "PinHole"
            if len(vals) not in (4, 5):
                raise ValueError(
                    f"radtan distortion requires 4 or 5 coefficients, got {len(vals)}."
                )
            k1, k2, p1, p2 = vals[:4]
            has_k3 = len(vals) == 5
            if has_k3:
                k3 = vals[4]
        elif dist_model == "equidistant":
            camera_type = "KannalaBrandt8"
            if len(vals) != 4:
                raise ValueError(
                    f"equidistant distortion requires 4 coefficients, got {len(vals)}."
                )
            k1, k2, k3, k4 = vals
            has_k3 = False
        else:
            raise ValueError(
                f"Unsupported distortion model {dist_model!r} for ORB-SLAM3 "
                "(expected 'radtan' or 'equidistant')."
            )
        if dist_src == "device":
            warnings.append("Using uncalibrated camera.device.distortion.")

    # 3. Time offset (t_imu = t_camera + time_offset_s)
    time_offset_s, offset_src = _resolve_camera_field(cam, "time_offset_s")
    if time_offset_s is None:
        readout_s = cam.get("rolling_shutter_readout_s")
        if cam.get("timestamp_refers_to") == "start_of_exposure" and readout_s:
            time_offset_s = 0.5 * float(readout_s)
        else:
            time_offset_s = 0.0
    else:
        time_offset_s = float(time_offset_s)
        if offset_src == "device":
            warnings.append("Using uncalibrated camera.device.time_offset_s.")

    # 4. IMU configuration (only when use_imu is True)
    t_imu_camera: np.ndarray | None = None
    imu_rate_hz = 0.0
    imu_calib: dict[str, float] | None = None
    if use_imu:
        imu = recording["imu"]
        t_ic_raw, t_src = _resolve_camera_field(cam, "T_imu_camera")
        if t_ic_raw is None:
            t_ic_raw = DEFAULT_T_IMU_CAMERA
            warnings.append(
                "No T_imu_camera in recording.yaml; using default portrait orientation."
            )
        elif t_src == "device":
            warnings.append("Using uncalibrated camera.device.T_imu_camera.")
        t_imu_camera = np.asarray(t_ic_raw, dtype=np.float64)
        if t_imu_camera.shape != (4, 4) or not np.all(np.isfinite(t_imu_camera)):
            raise ValueError("T_imu_camera must be a finite 4x4 matrix.")

        imu_rate_hz = float(imu.get("rate_hz", 200.0))
        if "rate_hz" not in imu:
            warnings.append("No imu.rate_hz in recording.yaml; defaulting to 200 Hz.")
        raw_calib = imu.get("calibration")
        if raw_calib is None:
            imu_calib = dict(DEFAULT_IMU_CALIBRATION)
            warnings.append("No imu.calibration noise values; using generic smartphone defaults.")
        else:
            imu_calib = {k: float(raw_calib[k]) for k in DEFAULT_IMU_CALIBRATION}

    # Validate finite scalars
    scalars_to_check = [fx, fy, cx, cy, k1, k2, p1, p2, k3, k4, float(time_offset_s)]
    if use_imu and imu_calib is not None:
        scalars_to_check.append(imu_rate_hz)
        scalars_to_check.extend(imu_calib.values())
    for val in scalars_to_check:
        if not math.isfinite(val):
            raise ValueError(f"Non-finite parameter in generated ORB-SLAM3 config: {val}")

    scale_factor = 1.2
    n_levels = compute_orb_n_levels(image_width, image_height, scale_factor)
    n_features = 1000 if max(image_width, image_height) <= 400 else 1200

    # 5. Emit orbslam3_settings.yaml (OpenCV FileStorage format)
    lines = [
        "%YAML:1.0",
        "",
        'File.version: "1.0"',
        "",
        f'Camera.type: "{camera_type}"',
        "",
        f"Camera1.fx: {_fmt_float(fx)}",
        f"Camera1.fy: {_fmt_float(fy)}",
        f"Camera1.cx: {_fmt_float(cx)}",
        f"Camera1.cy: {_fmt_float(cy)}",
        "",
    ]

    if camera_type == "PinHole":
        lines.extend(
            [
                f"Camera1.k1: {_fmt_float(k1)}",
                f"Camera1.k2: {_fmt_float(k2)}",
                f"Camera1.p1: {_fmt_float(p1)}",
                f"Camera1.p2: {_fmt_float(p2)}",
            ]
        )
        if has_k3:
            lines.append(f"Camera1.k3: {_fmt_float(k3)}")
    else:  # KannalaBrandt8
        lines.extend(
            [
                f"Camera1.k1: {_fmt_float(k1)}",
                f"Camera1.k2: {_fmt_float(k2)}",
                f"Camera1.k3: {_fmt_float(k3)}",
                f"Camera1.k4: {_fmt_float(k4)}",
            ]
        )

    lines.extend(
        [
            "",
            f"Camera.width: {int(image_width)}",
            f"Camera.height: {int(image_height)}",
            f"Camera.fps: {max(1, int(round(fps)))}",
            "Camera.RGB: 1",
            "",
            f"ORBextractor.nFeatures: {n_features}",
            f"ORBextractor.scaleFactor: {_fmt_float(scale_factor)}",
            f"ORBextractor.nLevels: {n_levels}",
            "ORBextractor.iniThFAST: 20",
            "ORBextractor.minThFAST: 7",
            "",
            # Safe defaults so ORB_SLAM3::Settings::readViewer() stays quiet.
            "Viewer.KeyFrameSize: 0.05",
            "Viewer.KeyFrameLineWidth: 1.0",
            "Viewer.GraphLineWidth: 0.9",
            "Viewer.PointSize: 2.0",
            "Viewer.CameraSize: 0.08",
            "Viewer.CameraLineWidth: 3.0",
            "Viewer.ViewpointX: 0.0",
            "Viewer.ViewpointY: -0.7",
            "Viewer.ViewpointZ: -1.8",
            "Viewer.ViewpointF: 500.0",
        ]
    )

    if use_imu and t_imu_camera is not None and imu_calib is not None:
        flat = ", ".join(_fmt_float(float(v)) for v in t_imu_camera.reshape(-1))
        lines.extend(
            [
                "",
                "IMU.T_b_c1: !!opencv-matrix",
                "  rows: 4",
                "  cols: 4",
                "  dt: f",
                f"  data: [{flat}]",
                f"IMU.NoiseGyro: {_fmt_float(imu_calib['gyro_noise_density'])}",
                f"IMU.NoiseAcc: {_fmt_float(imu_calib['accel_noise_density'])}",
                f"IMU.GyroWalk: {_fmt_float(imu_calib['gyro_random_walk'])}",
                f"IMU.AccWalk: {_fmt_float(imu_calib['accel_random_walk'])}",
                f"IMU.Frequency: {_fmt_float(imu_rate_hz)}",
            ]
        )

    settings_path = out_path / "orbslam3_settings.yaml"
    settings_path.write_text("\n".join(lines) + "\n", encoding="utf-8")

    # 6. Emit config_meta.yaml (OpenCV FileStorage readable by the C++ node)
    is_pinhole = 1 if camera_type == "PinHole" else 0
    meta_lines = [
        "%YAML:1.0",
        "",
        f"use_imu: {1 if use_imu else 0}",
        f"time_offset_s: {_fmt_float(float(time_offset_s))}",
        f"is_pinhole: {is_pinhole}",
        f"fx: {_fmt_float(fx)}",
        f"fy: {_fmt_float(fy)}",
        f"cx: {_fmt_float(cx)}",
        f"cy: {_fmt_float(cy)}",
        f"k1: {_fmt_float(k1 if is_pinhole else 0.0)}",
        f"k2: {_fmt_float(k2 if is_pinhole else 0.0)}",
        f"p1: {_fmt_float(p1 if is_pinhole else 0.0)}",
        f"p2: {_fmt_float(p2 if is_pinhole else 0.0)}",
        f"k3: {_fmt_float(k3 if (is_pinhole and has_k3) else 0.0)}",
    ]
    if warnings:
        meta_lines.append("warnings:")
        for w in warnings:
            meta_lines.append(f'  - "{_escape_yaml_str(w)}"')
    else:
        meta_lines.append("warnings: []")

    meta_path = out_path / "config_meta.yaml"
    meta_path.write_text("\n".join(meta_lines) + "\n", encoding="utf-8")

    return OrbSlam3ConfigResult(
        settings_path=settings_path,
        meta_path=meta_path,
        use_imu=use_imu,
        time_offset_s=float(time_offset_s),
        camera_type=camera_type,
        t_imu_camera=t_imu_camera,
        warnings=tuple(warnings),
    )


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Generate ORB-SLAM3 settings YAML from a SLAM Dunk recording.yaml."
    )
    parser.add_argument("recording_yaml", type=Path, help="Path to recording.yaml")
    parser.add_argument("--width", type=int, required=True, help="Image width in pixels")
    parser.add_argument("--height", type=int, required=True, help="Image height in pixels")
    parser.add_argument("--out-dir", type=Path, required=True, help="Output directory")
    parser.add_argument(
        "--mode",
        choices=VALID_MODES,
        default="auto",
        help="Sensor mode: auto (use IMU if present), mono, or mono_inertial",
    )
    parser.add_argument("--fps", type=float, default=30.0, help="Nominal camera frame rate (Hz)")
    args = parser.parse_args(argv)

    recording = yaml.safe_load(args.recording_yaml.read_text(encoding="utf-8"))
    if not isinstance(recording, dict):
        print("Error: recording.yaml is not a YAML mapping.", file=sys.stderr)
        return 1

    try:
        result = generate_orbslam3_config(
            recording,
            args.width,
            args.height,
            args.out_dir,
            mode=args.mode,
            fps=args.fps,
        )
    except Exception as exc:
        print(f"Error: {exc}", file=sys.stderr)
        return 1

    print(
        f"Generated {result.settings_path} "
        f"(mode={'IMU_MONOCULAR' if result.use_imu else 'MONOCULAR'}, "
        f"camera={result.camera_type}, time_offset_s={result.time_offset_s})"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
