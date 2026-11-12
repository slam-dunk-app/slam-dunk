"""Build small synthetic MARS v3 recordings for the tests.

The files mimic what the MARS Android app (v3 layout) writes: same names,
headers and number formats. Frame i of the video is a flat gray image with
brightness FRAME_LEVELS[i], so tests can tell which frame ended up where.
"""

from __future__ import annotations

from dataclasses import dataclass
from fractions import Fraction
from pathlib import Path

import av
import numpy as np
import pytest

WIDTH, HEIGHT = 64, 48
T0_NS = 491207_714744427  # arbitrary boot-clock time with sub-us digits
MONO_TO_BOOT_NS = 275417457264465  # boot clock - monotonic clock


def frame_level(i: int) -> int:
    return 20 + 10 * (i % 20)


def fmt_s(t_ns: int) -> str:
    return f"{t_ns // 1_000_000_000}.{t_ns % 1_000_000_000:09d}"


@dataclass
class Spec:
    n_frames: int = 12
    frame_period_ns: int = 33_333_427
    imu_period_ns: int = 2_000_000
    imu_start_ns: int = T0_NS - 10_000_000  # IMU starts 10 ms before frame 0
    imu_end_ns: int | None = None  # default: 10 ms after the last frame
    clock_source: str = "SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME"
    extra_timestamp_rows: int = 0  # frame_timestamps.txt rows with no video frame
    v2_imu_header: bool = False
    # (uptime ms, lat, lon, altitude) per fix, written to all_gps.csv
    gps_fixes: tuple = ()

    def frame_ns(self) -> list[int]:
        return [T0_NS + i * self.frame_period_ns for i in range(self.n_frames)]


def write_recording(path: Path, spec: Spec) -> Path:
    path.mkdir(parents=True)
    frames = spec.frame_ns()

    # Video, with presentation times in microseconds like Android's MediaMuxer.
    with av.open(str(path / "movie.mp4"), "w") as out:
        stream = out.add_stream("libx264", rate=30)
        stream.width, stream.height = WIDTH, HEIGHT
        stream.pix_fmt = "yuv420p"
        stream.time_base = Fraction(1, 1_000_000)
        for i, t in enumerate(frames):
            img = np.full((HEIGHT, WIDTH, 3), frame_level(i), dtype=np.uint8)
            vf = av.VideoFrame.from_ndarray(img, format="rgb24")
            vf.pts = t // 1000
            vf.time_base = stream.time_base
            for packet in stream.encode(vf):
                out.mux(packet)
        for packet in stream.encode():
            out.mux(packet)

    # frame_timestamps.txt: microsecond precision, printed with 9 decimals.
    lines = ["Frame sensor time[sec],host unix time[sec]"]
    extra = [frames[-1] + (k + 1) * spec.frame_period_ns for k in range(spec.extra_timestamp_rows)]
    for t in frames + extra:
        lines.append(f"{fmt_s(t // 1000 * 1000)},1794475430.000000000")
    (path / "frame_timestamps.txt").write_text("\n".join(lines) + "\n")

    meta_header = (
        "sensor_timestamp_monotonic[sec],fx[px],fy[px],Frame No.,Exposure time[nanosec],"
        "Sensor frame duration[nanosec],Frame readout time[nanosec],ISO,Focal length,"
        "Focus distance,AF mode, host unix time[sec],Sensor orientation[deg],"
        "Lens facing,Logical camera ID,Physical camera ID"
    )
    rows = [meta_header]
    for i, t in enumerate(frames):
        rows.append(
            f"{fmt_s(t)},1642.39,1642.39,{100 + i},{10_000_000 + i},33334672,18010980,"
            f"{200 + i},1.835,0.0,0,1794475430.0,90,1,0,3"
        )
    (path / "movie_metadata.csv").write_text("\n".join(rows) + "\n")

    imu_end = spec.imu_end_ns if spec.imu_end_ns is not None else frames[-1] + 10_000_000
    imu_header = (
        "Timestamp[nanosec],gx[rad/s],gy[rad/s],gz[rad/s],ax[m/s^2],ay[m/s^2],az[m/s^2],"
        "mx[uT],my[uT],mz[uT],Unix time[nanosec]"
        if spec.v2_imu_header
        else "sensor_timestamp_monotonic[sec],gx[rad/s],gy[rad/s],gz[rad/s],"
        "ax[m/s^2],ay[m/s^2],az[m/s^2],mx[uT],my[uT],mz[uT],host unix time[sec]"
    )
    rows = [imu_header]
    t = spec.imu_start_ns
    while t <= imu_end:
        rows.append(f"{fmt_s(t)},0.01,0.02,0.03,0.1,9.8,0.2,21.0,0.1,-37.0,1794475430.0")
        t += spec.imu_period_ns
    (path / "gyro_accel.csv").write_text("\n".join(rows) + "\n")

    header = "uptime[sec],lat[deg],lon[deg],ellipsoid height[m],Unix time[sec]\n"
    fixes = "".join(  # MARS writes no line break between fixes
        f"{ms // 1000}.{ms % 1000:03d} {lat:.9f} {lon:.9f} {alt:.6f} 1794475432.{i:03d}"
        for i, (ms, lat, lon, alt) in enumerate(spec.gps_fixes)
    )
    (path / "all_gps.csv").write_text(header + fixes)

    (path / "edge_epochs.txt").write_text(
        "#Camera frame timestamp source according to CameraCharacteristics."
        f"SENSOR_INFO_TIMESTAMP_SOURCE is {spec.clock_source}.\n"
        "#elapsedRealtimeNanos()\tnanoTime()\tDifference\n"
        f"491207778943109\t215790321678644\t{MONO_TO_BOOT_NS}\n"
    )
    return path


@pytest.fixture
def make_recording(tmp_path):
    counter = iter(range(1000))

    def make(**kwargs) -> Path:
        return write_recording(tmp_path / f"2026_11_12_10_23_{next(counter):02d}", Spec(**kwargs))

    return make
