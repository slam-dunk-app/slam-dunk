"""Read the files of one MARS logger recording (Android app, v3 file layout).

A recording is a directory written by one press of the record button:

    movie.mp4                    H.264 video
    frame_timestamps.txt         sensor time of each frame in movie.mp4 (us precision)
    movie_metadata.csv           one row per captured frame: sensor time (ns
                                 precision), exposure, rolling-shutter readout, ...
    gyro_accel.csv               gyro + accelerometer, accel interpolated to gyro times
    edge_epochs.txt              which clock the camera timestamps use
    frame_texture_transforms.csv optional: transform used to render each frame
    all_gps.csv                  optional: location fixes (see _read_gps)

Only the v3 layout (timestamps written as seconds with 9 decimals) is
supported. Older layouts (v2, timestamps in integer nanoseconds) are rejected.
"""

from __future__ import annotations

import csv
import re
from dataclasses import dataclass, field
from pathlib import Path

import numpy as np

REQUIRED_FILES = (
    "movie.mp4",
    "frame_timestamps.txt",
    "movie_metadata.csv",
    "gyro_accel.csv",
    "edge_epochs.txt",
)

TIME_COL = "sensor_timestamp_monotonic[sec]"
IMU_COLS = (
    "gx[rad/s]",
    "gy[rad/s]",
    "gz[rad/s]",
    "ax[m/s^2]",
    "ay[m/s^2]",
    "az[m/s^2]",
)
FRAME_TIME_COL = "Frame sensor time[sec]"
EXPOSURE_COL = "Exposure time[nanosec]"
READOUT_COL = "Frame readout time[nanosec]"
ISO_COL = "ISO"
AF_MODE_COL = "AF mode"
FOCUS_COL = "Focus distance"  # Camera2 LENS_FOCUS_DISTANCE, diopters; optional
# Copied into the dataset metadata as-is when present.
CAMERA_INFO_COLS = {
    "Logical camera ID": "logical_camera_id",
    "Physical camera ID": "physical_camera_id",
    "Sensor orientation[deg]": "sensor_orientation_deg",
    "Lens facing": "lens_facing",
    "Pixel array width[pixel]": "pixel_array_width",
    "Pixel array height[pixel]": "pixel_array_height",
    "Camera output width[pixel]": "camera_output_width",
    "Camera output height[pixel]": "camera_output_height",
}

SAME_CLOCK_SOURCE = "SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME"


class MarsFormatError(Exception):
    """The directory isn't a MARS v3 recording we can convert."""


def parse_seconds_ns(text: str) -> int:
    """Parse '491207.777727551' into integer nanoseconds without float rounding."""
    text = text.strip()
    whole, _, frac = text.partition(".")
    if not whole.lstrip("-").isdigit() or (frac and not frac.isdigit()):
        raise ValueError(f"not a timestamp: {text!r}")
    return int(whole) * 1_000_000_000 + int((frac + "000000000")[:9])


def _read_csv(path: Path) -> tuple[list[str], list[list[str]]]:
    with open(path, newline="") as f:
        rows = [r for r in csv.reader(f) if r and not r[0].startswith("#")]
    if not rows:
        raise MarsFormatError(f"{path.name} is empty")
    header = [h.strip() for h in rows[0]]
    return header, rows[1:]


def _require_cols(path: Path, header: list[str], cols) -> dict[str, int]:
    missing = [c for c in cols if c not in header]
    if missing:
        hint = ""
        if header and "nanosec" in header[0].lower():
            hint = (
                " This looks like an older MARS recording (v2 layout); only the "
                "v3 layout is supported."
            )
        raise MarsFormatError(
            f"{path.name} is missing column(s) {missing}. Header: {header}.{hint}"
        )
    return {c: header.index(c) for c in cols}


@dataclass
class MarsRecording:
    path: Path
    clock_source: str
    imu_ns: np.ndarray  # (N,) int64
    gyro: np.ndarray  # (N, 3) rad/s
    accel: np.ndarray  # (N, 3) m/s^2
    frame_ns: np.ndarray  # (F,) int64, one per frame in movie.mp4, in order
    exposure_ns: np.ndarray  # (F,) per encoded frame
    iso: np.ndarray  # (F,)
    readout_ns: np.ndarray  # (F,) rolling-shutter skew per encoded frame
    af_mode: np.ndarray  # (F,)
    focus_diopters: np.ndarray  # (F,), NaN where unknown
    camera_info: dict = field(default_factory=dict)
    texture_transform: list[float] | None = None
    # GPS fixes, empty if none: boot-clock time, degrees, ellipsoid height in
    # metres (NaN if unknown).
    gps_ns: np.ndarray = field(default_factory=lambda: np.zeros(0, dtype=np.int64))
    gps_lat_lon_alt: np.ndarray = field(default_factory=lambda: np.zeros((0, 3)))
    notes: list[str] = field(default_factory=list)

    @property
    def video_path(self) -> Path:
        return self.path / "movie.mp4"

    @classmethod
    def load(cls, path: Path | str) -> MarsRecording:
        path = Path(path)
        if not path.is_dir():
            raise MarsFormatError(f"{path} is not a directory")
        missing = [f for f in REQUIRED_FILES if not (path / f).is_file()]
        if missing:
            raise MarsFormatError(
                f"{path} is missing {', '.join(missing)}. Point to a single MARS "
                f"recording directory (named like 2026_11_12_10_23_50)."
            )
        notes: list[str] = []

        clock_source = _read_clock_source(path / "edge_epochs.txt")
        gps_ns, gps_lla = _read_gps(path / "all_gps.csv", path / "edge_epochs.txt", notes)
        if clock_source != SAME_CLOCK_SOURCE:
            raise MarsFormatError(
                f"camera timestamp source is {clock_source}, not {SAME_CLOCK_SOURCE}. "
                f"Camera and IMU timestamps are then on different clocks, which this "
                f"importer doesn't correct yet."
            )

        imu_ns, gyro, accel = _read_imu(path / "gyro_accel.csv")

        # Exact (ns) sensor timestamps and per-frame settings of all captured
        # frames, keyed by microsecond for matching against frame_timestamps.txt.
        meta_path = path / "movie_metadata.csv"
        header, rows = _read_csv(meta_path)
        idx = _require_cols(
            meta_path, header, (TIME_COL, EXPOSURE_COL, READOUT_COL, ISO_COL, AF_MODE_COL)
        )
        by_us: dict[int, list[str]] = {}
        for r in rows:
            by_us[parse_seconds_ns(r[idx[TIME_COL]]) // 1000] = r
        camera_info = {}
        if rows:
            for col, key in CAMERA_INFO_COLS.items():
                if col in header:
                    camera_info[key] = _number(rows[0][header.index(col)])

        # The frames actually in movie.mp4, in order. These timestamps are
        # truncated to microseconds; recover the nanoseconds from the metadata.
        ft_path = path / "frame_timestamps.txt"
        ft_header, ft_rows = _read_csv(ft_path)
        ft_idx = _require_cols(ft_path, ft_header, (FRAME_TIME_COL,))[FRAME_TIME_COL]
        focus_idx = header.index(FOCUS_COL) if FOCUS_COL in header else None
        frame_ns, exposure, iso, readout, af, focus = [], [], [], [], [], []
        unmatched = 0
        for r in ft_rows:
            t = parse_seconds_ns(r[ft_idx])
            m = by_us.get(t // 1000)
            if m is None:
                unmatched += 1
                frame_ns.append(t)
                exposure.append(np.nan)
                iso.append(np.nan)
                readout.append(np.nan)
                af.append(np.nan)
                focus.append(np.nan)
            else:
                frame_ns.append(parse_seconds_ns(m[idx[TIME_COL]]))
                exposure.append(_float(m[idx[EXPOSURE_COL]]))
                iso.append(_float(m[idx[ISO_COL]]))
                readout.append(_float(m[idx[READOUT_COL]]))
                af.append(_float(m[idx[AF_MODE_COL]]))
                focus.append(np.nan if focus_idx is None else _float(m[focus_idx]))
        if not frame_ns:
            raise MarsFormatError(f"{ft_path.name} lists no frames")
        if unmatched:
            notes.append(
                f"{unmatched} frame(s) have no row in movie_metadata.csv; their "
                f"timestamps are only microsecond-precise"
            )

        return cls(
            path=path,
            clock_source=clock_source,
            imu_ns=imu_ns,
            gyro=gyro,
            accel=accel,
            frame_ns=np.array(frame_ns, dtype=np.int64),
            exposure_ns=np.array(exposure, dtype=np.float64),
            iso=np.array(iso, dtype=np.float64),
            readout_ns=np.array(readout, dtype=np.float64),
            af_mode=np.array(af, dtype=np.float64),
            focus_diopters=np.array(focus, dtype=np.float64),
            camera_info=camera_info,
            gps_ns=gps_ns,
            gps_lat_lon_alt=gps_lla,
            texture_transform=_read_texture_transform(
                path / "frame_texture_transforms.csv", notes
            ),
            notes=notes,
        )


def _float(text: str) -> float:
    """Parse a number; NaN for missing values (MARS writes "null")."""
    try:
        return float(text)
    except ValueError:
        return float("nan")


def _number(text: str):
    text = text.strip()
    try:
        return int(text)
    except ValueError:
        try:
            return float(text)
        except ValueError:
            return text


def _read_clock_source(path: Path) -> str:
    marker = "SENSOR_INFO_TIMESTAMP_SOURCE is "
    for line in path.read_text().splitlines():
        if marker in line:
            return line.split(marker, 1)[1].strip().rstrip(".").strip()
    raise MarsFormatError(f"{path.name} doesn't say which clock the camera uses")


# Offsets between the clocks may only drift this much during a recording.
# Uptime stops in deep sleep while the boot clock keeps running; a larger
# change means that happened, and GPS stamps can't be converted reliably.
MAX_CLOCK_OFFSET_CHANGE_NS = 1_000_000


def _clock_pairs(edge_epochs: Path) -> np.ndarray:
    """(monotonic_ns, boot_minus_monotonic_ns) rows from edge_epochs.txt.

    Its rows are (elapsedRealtimeNanos, nanoTime, difference), sampled at the
    start and end of the recording (and in between).
    """
    rows = []
    for line in edge_epochs.read_text().splitlines():
        parts = line.split()
        if len(parts) == 3 and all(p.lstrip("-").isdigit() for p in parts):
            boot, mono = int(parts[0]), int(parts[1])
            rows.append((mono, boot - mono))
    return np.array(sorted(rows), dtype=np.int64).reshape(-1, 2)


# One fix as MARS writes it: "%d.%03d %.9f %.9f %.6f %d.%03d" (uptime in s,
# latitude, longitude, altitude, Unix time in s), without a line break between
# fixes. The fixed number of decimals keeps glued fixes separable.
_GPS_FIX = re.compile(
    r"(\d+\.\d{3}) (-?\d+\.\d{9}) (-?\d+\.\d{9}) (-?\d+\.\d{6}) (\d+\.\d{3})"
)


def _read_gps(
    path: Path, edge_epochs: Path, notes: list[str]
) -> tuple[np.ndarray, np.ndarray]:
    """Read all_gps.csv: GPS fixes on the boot clock.

    MARS stamps a fix with SystemClock.uptimeMillis() when it arrives, i.e. on
    the monotonic clock in milliseconds; edge_epochs.txt gives the offset to
    the boot clock that camera and IMU use. Android reports altitude 0 when a
    fix has none, so 0 becomes NaN.
    """
    empty = np.zeros(0, dtype=np.int64), np.zeros((0, 3))
    if not path.is_file():
        return empty
    text = path.read_text()
    body = text.split("\n", 1)[1] if "\n" in text else ""
    fixes = _GPS_FIX.findall(body)
    if not fixes:
        return empty
    leftover = _GPS_FIX.sub("", body).strip()
    if leftover:
        notes.append(f"all_gps.csv: ignored text that isn't a fix: {leftover[:60]!r}")
    pairs = _clock_pairs(edge_epochs)
    if not len(pairs):
        notes.append("all_gps.csv: no clock pairs in edge_epochs.txt, GPS not imported")
        return empty
    change = int(pairs[:, 1].max() - pairs[:, 1].min())
    if change > MAX_CLOCK_OFFSET_CHANGE_NS:
        notes.append(
            f"all_gps.csv: the offset between the phone's clocks changed by "
            f"{change / 1e6:.1f} ms during the recording (deep sleep?), GPS not "
            f"imported"
        )
        return empty
    mono = np.array([parse_seconds_ns(f[0]) for f in fixes], dtype=np.int64)
    # Offset interpolated between the clock pairs (constant outside them).
    offset = np.interp(mono, pairs[:, 0], pairs[:, 1]).round().astype(np.int64)
    t = mono + offset
    lla = np.array([[float(f[1]), float(f[2]), float(f[3])] for f in fixes])
    lla[lla[:, 2] == 0.0, 2] = np.nan
    order = np.argsort(t, kind="stable")
    t, lla = t[order], lla[order]
    keep = np.concatenate([[True], np.diff(t) > 0])  # drop repeated stamps
    if not keep.all():
        notes.append(f"all_gps.csv: dropped {int((~keep).sum())} fix(es) with a repeated timestamp")
    return t[keep], lla[keep]


def _read_imu(path: Path) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    header, rows = _read_csv(path)
    if header and header[0].startswith("The device may not have"):
        raise MarsFormatError(
            "gyro_accel.csv says the phone has no gyroscope or accelerometer"
        )
    idx = _require_cols(path, header, (TIME_COL,) + IMU_COLS)
    t = np.array([parse_seconds_ns(r[idx[TIME_COL]]) for r in rows], dtype=np.int64)
    vals = np.array(
        [[float(r[idx[c]]) for c in IMU_COLS] for r in rows], dtype=np.float64
    ).reshape(-1, 6)
    if len(t) == 0:
        raise MarsFormatError("gyro_accel.csv has no samples")
    if np.any(np.diff(t) < 0):
        raise MarsFormatError("gyro_accel.csv: timestamps go backwards")
    return t, vals[:, 0:3], vals[:, 3:6]


def _read_texture_transform(path: Path, notes: list[str]) -> list[float] | None:
    if not path.is_file():
        return None
    header, rows = _read_csv(path)
    cols = [f"texture_transform_{i}" for i in range(16)]
    if not rows or any(c not in header for c in cols):
        return None
    transforms = {tuple(r[header.index(c)] for c in cols) for r in rows}
    if len(transforms) > 1:
        notes.append(
            f"the texture transform changes during the recording "
            f"({len(transforms)} different values); recorded the first one"
        )
    return [float(rows[0][header.index(c)]) for c in cols]
