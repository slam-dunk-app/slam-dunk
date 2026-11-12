"""Convert one MARS recording into a dataset."""

from __future__ import annotations

from dataclasses import dataclass, field
from importlib.metadata import version
from pathlib import Path
from typing import Callable

import av
import numpy as np
from vamr_dataset import DatasetWriter

from mars_importer.recording import MarsFormatError, MarsRecording

# movie.mp4 presentation times must match frame_timestamps.txt to within this,
# otherwise frames would be paired with the wrong timestamps.
PTS_TOLERANCE_NS = 1_000_000


@dataclass
class ConversionResult:
    frames_written: int
    imu_written: int
    frames_dropped_no_imu: int
    notes: list[str] = field(default_factory=list)


def _stats(values: np.ndarray, scale: float = 1.0) -> dict | None:
    v = values[np.isfinite(values)]
    if not len(v):
        return None
    # Round away float noise (inputs are integer ns or small integers).
    return {
        "min": round(float(v.min()) * scale, 12),
        "median": round(float(np.median(v)) * scale, 12),
        "max": round(float(v.max()) * scale, 12),
    }


def _metadata(rec: MarsRecording, dropped: int) -> dict:
    camera: dict = {"rolling_shutter_readout_s": None}
    readout = _stats(rec.readout_ns, 1e-9)
    if readout is not None:
        camera["rolling_shutter_readout_s"] = readout["median"]
    camera["exposure_s"] = _stats(rec.exposure_ns, 1e-9)
    camera["iso"] = _stats(rec.iso)
    af = rec.af_mode[np.isfinite(rec.af_mode)]
    # Camera2 CONTROL_AF_MODE 0 is OFF: focus fixed for the whole recording.
    camera["focus_locked"] = bool(len(af) and np.all(af == 0))
    recorder_details = dict(rec.camera_info)
    if rec.texture_transform is not None:
        recorder_details["texture_transform"] = rec.texture_transform
    return {
        "source": {
            "recorder": "MARS logger (Android)",
            "recorder_layout": "v3",
            "recording": rec.path.name,
            "converter": f"mars-importer {version('mars-importer')}",
        },
        "clock": (
            "Android CLOCK_BOOTTIME, shared by camera and IMU "
            f"(camera timestamp source {rec.clock_source})"
        ),
        "camera": camera,
        "imu": {"axes": "Android sensor coordinate system of the phone"},
        "recorder_details": recorder_details,
        "conversion": {"frames_dropped_without_imu": dropped},
    }


def convert(
    recording_dir: Path | str,
    out_dir: Path | str,
    *,
    overwrite: bool = False,
    log: Callable[[str], None] = print,
) -> ConversionResult:
    rec = MarsRecording.load(recording_dir)
    notes = list(rec.notes)

    # Only keep frames the IMU data covers on both sides.
    keep = (rec.frame_ns >= rec.imu_ns[0]) & (rec.frame_ns <= rec.imu_ns[-1])
    dropped = int((~keep).sum())
    if dropped:
        notes.append(
            f"dropped {dropped} frame(s) outside the IMU time range "
            f"(usually a few at the start or end)"
        )
    if not keep.any():
        raise MarsFormatError("no frame lies within the IMU time range")

    n_frames = len(rec.frame_ns)
    log(
        f"Converting {rec.path.name}: {n_frames} frames, {len(rec.imu_ns)} IMU samples"
    )

    imu_i = 0
    frame_i = 0
    first_pts_ns = None
    with av.open(str(rec.video_path)) as container, DatasetWriter(
        out_dir, _metadata(rec, dropped), overwrite=overwrite
    ) as writer:
        stream = container.streams.video[0]
        stream.thread_type = "AUTO"
        if stream.frames and stream.frames != n_frames:
            raise MarsFormatError(
                f"movie.mp4 has {stream.frames} frames but frame_timestamps.txt "
                f"lists {n_frames}"
            )
        for frame in container.decode(stream):
            if frame_i >= n_frames:
                raise MarsFormatError(
                    f"movie.mp4 has more frames than the {n_frames} in "
                    f"frame_timestamps.txt"
                )
            t = int(rec.frame_ns[frame_i])
            pts_ns = round(frame.pts * stream.time_base * 1_000_000_000)
            if first_pts_ns is None:
                first_pts_ns = pts_ns
            drift = (pts_ns - first_pts_ns) - (t - int(rec.frame_ns[0]))
            if abs(drift) > PTS_TOLERANCE_NS:
                raise MarsFormatError(
                    f"frame {frame_i} of movie.mp4 is {drift / 1e6:.2f} ms off from "
                    f"frame_timestamps.txt; frames and timestamps don't line up"
                )
            if keep[frame_i]:
                while imu_i < len(rec.imu_ns) and rec.imu_ns[imu_i] <= t:
                    writer.add_imu(rec.imu_ns[imu_i], rec.gyro[imu_i], rec.accel[imu_i])
                    imu_i += 1
                writer.add_image(t, frame.to_ndarray(format="gray"))
            frame_i += 1
            if frame_i % 300 == 0:
                log(f"  {frame_i}/{n_frames} frames")
        if frame_i != n_frames:
            raise MarsFormatError(
                f"movie.mp4 has {frame_i} frames but frame_timestamps.txt lists "
                f"{n_frames}"
            )
        while imu_i < len(rec.imu_ns):
            writer.add_imu(rec.imu_ns[imu_i], rec.gyro[imu_i], rec.accel[imu_i])
            imu_i += 1

    return ConversionResult(
        frames_written=writer.image_count,
        imu_written=writer.imu_count,
        frames_dropped_no_imu=dropped,
        notes=notes,
    )
