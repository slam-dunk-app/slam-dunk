"""Check a dataset for problems that would break calibration or odometry.

Works on any dataset in the project format, whichever recorder or importer
produced it. Run it as ``check-dataset <dataset-dir>``. The exit code is 1 if
there are errors, 0 otherwise (warnings alone don't fail).
"""

from __future__ import annotations

import argparse
import sys
from collections import Counter
from dataclasses import dataclass, field
from pathlib import Path

import numpy as np
from rosbags.rosbag2 import Reader
from ruamel.yaml import YAML

from slam_dunk_dataset.format import (
    BAG_DIR,
    COMPRESSED_IMAGE_TOPIC,
    FRAME_METADATA_TOPIC,
    GPS_TOPIC,
    IMAGE_ENCODING,
    IMAGE_TOPIC,
    IMAGE_TOPICS,
    IMU_TOPIC,
    JPEG_FORMAT,
    MAG_BIAS_TOPIC,
    MAG_TOPIC,
    METADATA_FILE,
    PRESSURE_TOPIC,
    LEGACY_TOPIC_TYPES,
    TOPIC_TYPES,
)
from slam_dunk_dataset.jpeg import jpeg_problem
from slam_dunk_dataset.recording import validate_recording
from slam_dunk_dataset.writer import TYPESTORE, read_frame_metadata

# Thresholds. Rates are medians over the whole recording.
MIN_IMU_RATE_HZ = 50.0  # error below this
GOOD_IMU_RATE_HZ = 100.0  # warning below this
MIN_CAMERA_RATE_HZ = 10.0  # warning below this
IMU_GAP_FACTOR = 5.0  # a gap is an interval longer than this x the median
CAMERA_GAP_FACTOR = 2.5
GRAVITY = 9.81
GRAVITY_TOLERANCE = 0.8  # m/s^2, for the mean accelerometer magnitude
SENSOR_GAP_FACTOR = 5.0  # magnetometer and barometer
# Plausible ranges, to catch wrong units: the Earth's field is 25-65 uT, far
# more indoors near steel; air pressure is about 100 kPa at sea level, 30 kPa
# on Mount Everest.
MAG_RANGE_T = (5e-6, 1e-3)
PRESSURE_RANGE_PA = (30e3, 110e3)
PA_PER_M = 12.0  # pressure change per metre of height near sea level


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
        report.errors.append(f"{name}: timestamps not strictly increasing ({bad} times)")
    positive = dt[dt > 0]
    if not len(positive):
        return None
    median = float(np.median(positive))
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

    recording: dict = {}
    meta_file = path / METADATA_FILE
    if not meta_file.is_file():
        report.errors.append(f"missing {METADATA_FILE}")
    else:
        doc = YAML(typ="safe").load(meta_file.read_text())
        problems = validate_recording(doc)
        report.errors += [f"{METADATA_FILE}: {p}" for p in problems]
        if not problems:
            recording = doc

    bag = path / BAG_DIR
    if not bag.is_dir():
        report.errors.append(f"missing bag directory {BAG_DIR}/")
        return report

    image_t: list[int] = []
    sizes: set[tuple[int, int]] = set()
    encodings: set[str] = set()  # Image.encoding, or CompressedImage.format
    bad_jpegs: list[str] = []
    imu_t: list[int] = []
    accel: list[tuple[float, float, float]] = []
    gyro: list[tuple[float, float, float]] = []
    meta_t: list[int] = []
    exposures: list[float] = []
    gps: list[tuple[float, float]] = []
    mag_t: list[int] = []
    mag_field: list[tuple[float, float, float]] = []
    mag_bias_t: list[int] = []
    pressure_t: list[int] = []
    pressure: list[float] = []
    stamp_offsets: list[int] = []  # bag receive time - header.stamp

    with Reader(bag) as reader:
        topics = {c.topic: c.msgtype for c in reader.connections}
        image_topics = [t for t in IMAGE_TOPICS if t in topics]
        if not image_topics:
            report.errors.append(
                f"bag has no {IMAGE_TOPIC} or {COMPRESSED_IMAGE_TOPIC} topic"
            )
        elif len(image_topics) > 1:
            report.errors.append(
                f"bag has both {IMAGE_TOPIC} and {COMPRESSED_IMAGE_TOPIC}; a dataset "
                f"stores its images one way"
            )
        image_topic = image_topics[0] if image_topics else IMAGE_TOPIC
        for topic, msgtype in topics.items():
            expected = TOPIC_TYPES.get(topic)
            if expected is None:
                report.warnings.append(f"unknown topic {topic} ({msgtype}), ignored")
            elif msgtype not in (expected, LEGACY_TOPIC_TYPES.get(topic)):
                report.errors.append(f"{topic} has type {msgtype}, expected {expected}")
        conns = [
            c for c in reader.connections
            if c.msgtype in (TOPIC_TYPES.get(c.topic), LEGACY_TOPIC_TYPES.get(c.topic))
        ]
        for conn, bag_t, raw in reader.messages(connections=conns):
            if conn.topic == FRAME_METADATA_TOPIC:
                msg = read_frame_metadata(bytes(raw))
            else:
                msg = TYPESTORE.deserialize_cdr(raw, conn.msgtype)
            t = _stamp_ns(msg.header)
            stamp_offsets.append(bag_t - t)
            if conn.topic == IMAGE_TOPIC:
                image_t.append(t)
                sizes.add((msg.width, msg.height))
                encodings.add(msg.encoding)
            elif conn.topic == COMPRESSED_IMAGE_TOPIC:
                image_t.append(t)
                encodings.add(msg.format)
                info, problem = jpeg_problem(bytes(msg.data))
                if info is not None:
                    sizes.add((info.width, info.height))
                if problem is not None:
                    bad_jpegs.append(problem)
            elif conn.topic == IMU_TOPIC:
                imu_t.append(t)
                a, g = msg.linear_acceleration, msg.angular_velocity
                accel.append((a.x, a.y, a.z))
                gyro.append((g.x, g.y, g.z))
            elif conn.topic == FRAME_METADATA_TOPIC:
                meta_t.append(t)
                exposures.append(msg.exposure_time_s)
            elif conn.topic == GPS_TOPIC:
                gps.append((msg.latitude, msg.longitude))
            elif conn.topic == MAG_TOPIC:
                mag_t.append(t)
                f = msg.magnetic_field
                mag_field.append((f.x, f.y, f.z))
            elif conn.topic == MAG_BIAS_TOPIC:
                mag_bias_t.append(t)
            elif conn.topic == PRESSURE_TOPIC:
                pressure_t.append(t)
                pressure.append(msg.fluid_pressure)

    # Playback tools (ros2 bag play) schedule by receive time, odometry uses
    # header.stamp; the format asks for both to be equal. Live recordings
    # (ros2 bag record) differ by the transport delay, hence only a warning.
    offsets = np.array(stamp_offsets, dtype=np.int64)
    off = offsets != 0
    if off.any():
        worst = int(np.abs(offsets).max())
        report.warnings.append(
            f"{int(off.sum())} message(s) have a bag receive time different from "
            f"header.stamp (up to {worst / 1e6:.1f} ms); replaying by bag time "
            f"shifts them against each other"
        )

    # Images. Messages are read in receive-time order; check the header stamps.
    image_ns = np.array(image_t, dtype=np.int64)
    expected = JPEG_FORMAT if image_topic == COMPRESSED_IMAGE_TOPIC else IMAGE_ENCODING
    if encodings - {expected}:
        what = "format" if image_topic == COMPRESSED_IMAGE_TOPIC else "encoding"
        report.errors.append(
            f"{image_topic}: {what} {sorted(encodings)}, expected {expected!r}"
        )
    if bad_jpegs:
        report.errors.append(
            f"{image_topic}: {len(bad_jpegs)} image(s) aren't valid JPEGs for the "
            f"format (first: {bad_jpegs[0]})"
        )
    quality = recording.get("camera", {}).get("jpeg_quality")
    if quality is not None and image_topic != COMPRESSED_IMAGE_TOPIC:
        report.errors.append(
            f"{METADATA_FILE} has camera.jpeg_quality, but the images aren't JPEGs "
            f"(no {COMPRESSED_IMAGE_TOPIC})"
        )
    if len(sizes) > 1:
        report.errors.append(f"{image_topic}: image size changes: {sorted(sizes)}")
    elif sizes:
        (w, h) = next(iter(sizes))
        stored = (
            f"JPEG{f' quality {quality}' if quality is not None else ''}"
            if image_topic == COMPRESSED_IMAGE_TOPIC
            else IMAGE_ENCODING
        )
        report.info.append(f"{image_topic}: {w}x{h} {stored}")
    if image_topic in topics:
        cam_rate = _check_stream(report, image_topic, image_ns, CAMERA_GAP_FACTOR)
        if cam_rate is not None and cam_rate < MIN_CAMERA_RATE_HZ:
            report.warnings.append(
                f"{image_topic}: {cam_rate:.1f} Hz is low for odometry "
                f"(expected at least {MIN_CAMERA_RATE_HZ:g} Hz)"
            )

    # IMU (optional).
    imu_ns = np.array(imu_t, dtype=np.int64)
    if IMU_TOPIC not in topics:
        report.info.append("no IMU data: visual odometry only")
        if "imu" in recording:
            report.warnings.append(
                f"{METADATA_FILE} has an imu section but the bag has no {IMU_TOPIC}"
            )
    else:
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
                    f"IMU data doesn't cover all images: {before} image(s) before "
                    f"the first IMU sample, {after} after the last"
                )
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
                    f"{IMU_TOPIC}: mean accelerometer magnitude {mag:.2f} m/s^2 is "
                    f"far from gravity ({GRAVITY} m/s^2); check units or that "
                    f"gravity is included"
                )

    # Frame metadata (optional): one per image, matched by stamp.
    if FRAME_METADATA_TOPIC in topics:
        image_set = set(image_t)
        unmatched = sum(1 for t in meta_t if t not in image_set)
        if unmatched:
            report.errors.append(
                f"{FRAME_METADATA_TOPIC}: {unmatched} message(s) have no image "
                f"with the same stamp"
            )
        missing = len(image_set - set(meta_t))
        if missing:
            report.warnings.append(
                f"{FRAME_METADATA_TOPIC}: {missing} image(s) have no metadata"
            )
        exp = np.array(exposures, dtype=np.float64)
        exp = exp[np.isfinite(exp)]
        if len(exp):
            report.info.append(
                f"{FRAME_METADATA_TOPIC}: {len(meta_t)} messages, exposure "
                f"{exp.min() * 1e3:.1f}-{exp.max() * 1e3:.1f} ms"
            )
            if exp.max() > 0.015:
                report.warnings.append(
                    f"{FRAME_METADATA_TOPIC}: exposure up to {exp.max() * 1e3:.0f} "
                    f"ms; long exposures blur images when the phone moves"
                )

    # GPS (optional).
    if GPS_TOPIC in topics:
        bad = [p for p in gps if not (-90 <= p[0] <= 90 and -180 <= p[1] <= 180)]
        if bad:
            report.errors.append(f"{GPS_TOPIC}: {len(bad)} fix(es) out of range")
        report.info.append(f"{GPS_TOPIC}: {len(gps)} fixes")

    _check_magnetometer(report, recording, topics, mag_t, mag_field, mag_bias_t)
    _check_barometer(report, recording, topics, pressure_t, pressure)
    return report


def _section_without_topic(
    report: Report, recording: dict, section: str, topics: dict, topic: str
) -> bool:
    """Warn about a recording.yaml section whose topic is missing. Returns
    whether the topic is there."""
    if topic in topics:
        return True
    if section in recording:
        report.warnings.append(
            f"{METADATA_FILE} has a {section} section but the bag has no {topic}"
        )
    return False


def _check_magnetometer(
    report: Report,
    recording: dict,
    topics: dict,
    mag_t: list[int],
    mag: list[tuple[float, float, float]],
    bias_t: list[int],
) -> None:
    if MAG_BIAS_TOPIC in topics:
        if MAG_TOPIC not in topics:
            report.errors.append(f"{MAG_BIAS_TOPIC} without {MAG_TOPIC}")
        elif recording.get("magnetometer", {}).get("bias_corrected") is True:
            report.errors.append(
                f"{MAG_BIAS_TOPIC} with magnetometer.bias_corrected true: the "
                f"bias is only for raw values"
            )
        # Exactly one bias per field sample, matched by stamp.
        extra = Counter(bias_t) - Counter(mag_t)
        missing = Counter(mag_t) - Counter(bias_t)
        if extra:
            report.errors.append(
                f"{MAG_BIAS_TOPIC}: {extra.total()} message(s) have no {MAG_TOPIC} "
                f"message with the same stamp"
            )
        if missing:
            report.errors.append(
                f"{MAG_TOPIC}: {missing.total()} message(s) have no {MAG_BIAS_TOPIC} "
                f"message with the same stamp"
            )
    if not _section_without_topic(report, recording, "magnetometer", topics, MAG_TOPIC):
        return
    _check_stream(report, MAG_TOPIC, np.array(mag_t, dtype=np.int64), SENSOR_GAP_FACTOR)
    values = np.array(mag, dtype=np.float64).reshape(-1, 3)
    finite = np.isfinite(values).all(axis=1)
    if not finite.all():
        report.errors.append(
            f"{MAG_TOPIC}: {int((~finite).sum())} sample(s) contain NaN or infinite values"
        )
    if finite.any():
        strength = float(np.median(np.linalg.norm(values[finite], axis=1)))
        report.info.append(f"{MAG_TOPIC}: median |B| {strength * 1e6:.1f} uT")
        lo, hi = MAG_RANGE_T
        if not lo <= strength <= hi:
            report.warnings.append(
                f"{MAG_TOPIC}: median field strength {strength:.3g} T is "
                f"implausible; check the units (tesla)"
            )


def _check_barometer(
    report: Report,
    recording: dict,
    topics: dict,
    pressure_t: list[int],
    pressure: list[float],
) -> None:
    if not _section_without_topic(report, recording, "barometer", topics, PRESSURE_TOPIC):
        return
    _check_stream(
        report, PRESSURE_TOPIC, np.array(pressure_t, dtype=np.int64), SENSOR_GAP_FACTOR
    )
    values = np.array(pressure, dtype=np.float64)
    finite = np.isfinite(values)
    if not finite.all():
        report.errors.append(
            f"{PRESSURE_TOPIC}: {int((~finite).sum())} sample(s) are NaN or infinite"
        )
    values = values[finite]
    if len(values):
        median = float(np.median(values))
        spread = float(values.max() - values.min())
        report.info.append(
            f"{PRESSURE_TOPIC}: median {median / 100:.1f} hPa, range {spread:.0f} Pa "
            f"(about {spread / PA_PER_M:.1f} m of height)"
        )
        lo, hi = PRESSURE_RANGE_PA
        if not lo <= median <= hi:
            report.warnings.append(
                f"{PRESSURE_TOPIC}: median pressure {median:.4g} Pa is "
                f"implausible; check the units (pascal)"
            )


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Check a dataset for problems.")
    parser.add_argument("dataset", type=Path, help="dataset directory")
    args = parser.parse_args(argv)
    print(f"Checking {args.dataset}")
    report = check_dataset(args.dataset)
    print(report.format())
    return 0 if report.ok else 1


if __name__ == "__main__":
    sys.exit(main())
