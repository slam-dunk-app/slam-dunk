"""Check a dataset for problems that would break calibration or VIO.

Works on any dataset in the project format, whichever recorder or importer
produced it. Run it as ``check-dataset <dataset-dir>``. The exit code is 1 if
there are errors, 0 otherwise (warnings alone don't fail).
"""

from __future__ import annotations

import argparse
import sys
from dataclasses import dataclass, field
from pathlib import Path

import numpy as np
from rosbags.rosbag2 import Reader
from ruamel.yaml import YAML

from vamr_dataset.format import (
    BAG_DIR,
    FORMAT_NAME,
    FORMAT_VERSION,
    IMAGE_ENCODING,
    IMAGE_MSGTYPE,
    IMAGE_TOPIC,
    IMU_MSGTYPE,
    IMU_TOPIC,
    METADATA_FILE,
)
from vamr_dataset.writer import TYPESTORE

# Thresholds. Rates are medians over the whole recording.
MIN_IMU_RATE_HZ = 50.0  # error below this
GOOD_IMU_RATE_HZ = 100.0  # warning below this
MIN_CAMERA_RATE_HZ = 10.0  # warning below this
IMU_GAP_FACTOR = 5.0  # a gap is an interval longer than this x the median
CAMERA_GAP_FACTOR = 2.5
GRAVITY = 9.81
GRAVITY_TOLERANCE = 0.8  # m/s^2, for the mean accelerometer magnitude


@dataclass
class Report:
    errors: list[str] = field(default_factory=list)
    warnings: list[str] = field(default_factory=list)
    info: list[str] = field(default_factory=list)

    @property
    def ok(self) -> bool:
        return not self.errors

    def format(self) -> str:
        lines = [f"  {s}" for s in self.info]
        lines += [f"  WARNING: {s}" for s in self.warnings]
        lines += [f"  ERROR: {s}" for s in self.errors]
        if self.errors:
            verdict = f"FAILED with {len(self.errors)} error(s)"
        elif self.warnings:
            verdict = f"OK with {len(self.warnings)} warning(s)"
        else:
            verdict = "OK"
        return "\n".join(lines + [verdict])


def _stamp_ns(header) -> int:
    return header.stamp.sec * 1_000_000_000 + header.stamp.nanosec


def _check_stream(
    report: Report, name: str, t_ns: np.ndarray, gap_factor: float
) -> float | None:
    """Check timestamps of one stream. Returns the median rate in Hz."""
    if len(t_ns) < 2:
        report.errors.append(f"{name}: only {len(t_ns)} message(s)")
        return None
    dt = np.diff(t_ns)
    bad = int(np.sum(dt <= 0))
    if bad:
        report.errors.append(
            f"{name}: timestamps not strictly increasing ({bad} times)"
        )
    median = float(np.median(dt[dt > 0])) if np.any(dt > 0) else 0.0
    if median <= 0:
        return None
    rate = 1e9 / median
    gaps = dt > gap_factor * median
    report.info.append(
        f"{name}: {len(t_ns)} messages over {(t_ns[-1] - t_ns[0]) / 1e9:.2f} s, "
        f"{rate:.1f} Hz (median), longest interval {dt.max() / 1e6:.1f} ms"
    )
    if np.any(gaps):
        worst = sorted(dt[gaps], reverse=True)[:3]
        report.warnings.append(
            f"{name}: {int(gaps.sum())} gap(s) longer than {gap_factor:g}x the "
            f"median interval (longest: {', '.join(f'{g / 1e6:.1f} ms' for g in worst)})"
        )
    return rate


def check_dataset(path: Path | str) -> Report:
    path = Path(path)
    report = Report()

    meta_file = path / METADATA_FILE
    if not meta_file.is_file():
        report.errors.append(f"missing {METADATA_FILE}")
    else:
        meta = YAML(typ="safe").load(meta_file.read_text()) or {}
        if meta.get("format") != FORMAT_NAME:
            report.errors.append(
                f"{METADATA_FILE}: format is {meta.get('format')!r}, "
                f"expected {FORMAT_NAME!r}"
            )
        elif meta.get("format_version") != FORMAT_VERSION:
            report.errors.append(
                f"{METADATA_FILE}: format_version is {meta.get('format_version')!r}, "
                f"this checker understands {FORMAT_VERSION}"
            )

    bag = path / BAG_DIR
    if not bag.is_dir():
        report.errors.append(f"missing bag directory {BAG_DIR}/")
        return report

    expected = {IMAGE_TOPIC: IMAGE_MSGTYPE, IMU_TOPIC: IMU_MSGTYPE}
    image_t: list[int] = []
    imu_t: list[int] = []
    accel: list[tuple[float, float, float]] = []
    gyro: list[tuple[float, float, float]] = []
    sizes: set[tuple[int, int]] = set()
    encodings: set[str] = set()

    with Reader(bag) as reader:
        topics = {c.topic: c.msgtype for c in reader.connections}
        for topic, msgtype in expected.items():
            if topic not in topics:
                report.errors.append(f"bag has no {topic} topic")
            elif topics[topic] != msgtype:
                report.errors.append(
                    f"{topic} has type {topics[topic]}, expected {msgtype}"
                )
        conns = [
            c
            for c in reader.connections
            if c.topic in expected and c.msgtype == expected[c.topic]
        ]
        for conn, _, raw in reader.messages(connections=conns):
            msg = TYPESTORE.deserialize_cdr(raw, conn.msgtype)
            if conn.topic == IMAGE_TOPIC:
                image_t.append(_stamp_ns(msg.header))
                sizes.add((msg.width, msg.height))
                encodings.add(msg.encoding)
            else:
                imu_t.append(_stamp_ns(msg.header))
                a = msg.linear_acceleration
                g = msg.angular_velocity
                accel.append((a.x, a.y, a.z))
                gyro.append((g.x, g.y, g.z))

    if encodings - {IMAGE_ENCODING}:
        report.errors.append(
            f"{IMAGE_TOPIC}: encoding {sorted(encodings)}, expected {IMAGE_ENCODING}"
        )
    if len(sizes) > 1:
        report.errors.append(f"{IMAGE_TOPIC}: image size changes: {sorted(sizes)}")
    elif sizes:
        (w, h) = next(iter(sizes))
        report.info.append(f"{IMAGE_TOPIC}: {w}x{h} {IMAGE_ENCODING}")

    # Messages are read in receive-time order; check the header stamps.
    image_ns = np.array(image_t, dtype=np.int64)
    imu_ns = np.array(imu_t, dtype=np.int64)
    if IMAGE_TOPIC in topics:
        cam_rate = _check_stream(report, IMAGE_TOPIC, image_ns, CAMERA_GAP_FACTOR)
        if cam_rate is not None and cam_rate < MIN_CAMERA_RATE_HZ:
            report.warnings.append(
                f"{IMAGE_TOPIC}: {cam_rate:.1f} Hz is low for VIO "
                f"(expected at least {MIN_CAMERA_RATE_HZ:g} Hz)"
            )
    if IMU_TOPIC in topics:
        imu_rate = _check_stream(report, IMU_TOPIC, imu_ns, IMU_GAP_FACTOR)
        if imu_rate is not None:
            if imu_rate < MIN_IMU_RATE_HZ:
                report.errors.append(
                    f"{IMU_TOPIC}: {imu_rate:.1f} Hz is too low for VIO "
                    f"(need at least {MIN_IMU_RATE_HZ:g} Hz)"
                )
            elif imu_rate < GOOD_IMU_RATE_HZ:
                report.warnings.append(
                    f"{IMU_TOPIC}: {imu_rate:.1f} Hz is low; "
                    f"{GOOD_IMU_RATE_HZ:g} Hz or more is recommended"
                )

    if len(image_ns) and len(imu_ns):
        before = int(np.sum(image_ns < imu_ns.min()))
        after = int(np.sum(image_ns > imu_ns.max()))
        if before or after:
            report.errors.append(
                f"IMU data doesn't cover all frames: {before} frame(s) before the "
                f"first IMU sample, {after} after the last"
            )
        overlap = min(image_ns.max(), imu_ns.max()) - max(image_ns.min(), imu_ns.min())
        if overlap <= 0:
            report.errors.append("camera and IMU time ranges don't overlap")

    accel_arr = np.array(accel, dtype=np.float64).reshape(-1, 3)
    gyro_arr = np.array(gyro, dtype=np.float64).reshape(-1, 3)
    finite = np.isfinite(accel_arr).all(axis=1) & np.isfinite(gyro_arr).all(axis=1)
    if not finite.all():
        report.errors.append(
            f"{IMU_TOPIC}: {int((~finite).sum())} sample(s) contain NaN or "
            f"infinite values"
        )
    if finite.any():
        mag = float(np.mean(np.linalg.norm(accel_arr[finite], axis=1)))
        report.info.append(f"{IMU_TOPIC}: mean |accel| {mag:.2f} m/s^2")
        if abs(mag - GRAVITY) > GRAVITY_TOLERANCE:
            report.warnings.append(
                f"{IMU_TOPIC}: mean accelerometer magnitude {mag:.2f} m/s^2 is far "
                f"from gravity ({GRAVITY} m/s^2); check units or that gravity is "
                f"included"
            )

    return report


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Check a camera + IMU dataset for problems."
    )
    parser.add_argument("dataset", type=Path, help="dataset directory")
    args = parser.parse_args(argv)
    print(f"Checking {args.dataset}")
    report = check_dataset(args.dataset)
    print(report.format())
    return 0 if report.ok else 1


if __name__ == "__main__":
    sys.exit(main())
