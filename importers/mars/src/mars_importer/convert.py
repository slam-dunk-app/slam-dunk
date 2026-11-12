"""Convert one MARS recording into a dataset."""

from __future__ import annotations

from dataclasses import dataclass, field
from importlib.metadata import version
from pathlib import Path
from typing import Callable

import av
import numpy as np
from vamr_dataset import GPS_TOPIC, IMAGE_TOPIC, IMU_TOPIC, DatasetWriter

from mars_importer.recording import MarsFormatError, MarsRecording

# movie.mp4 presentation times must match frame_timestamps.txt to within this,
# otherwise frames would be paired with the wrong timestamps.
PTS_TOLERANCE_NS = 1_000_000


@dataclass
class ConversionResult:
    frames_written: int
    imu_written: int
    gps_written: int
    frames_dropped_no_imu: int
    notes: list[str] = field(default_factory=list)


# Camera2 LENS_FACING values. EXTERNAL (2) has no counterpart in the format,
# so the field is left out for it.
_FACING = {0: "front", 1: "back"}


def _recording(rec: MarsRecording, dropped: int) -> dict:
    """recording.yaml content (see docs/dataset-format.md)."""
    info = rec.camera_info
    camera: dict = {
        # MARS stamps frames with Camera2 SENSOR_TIMESTAMP.
        "timestamp_refers_to": "start_of_exposure",
    }
    if "physical_camera_id" in info:
        camera["id"] = (
            f"logical {info.get('logical_camera_id', '?')}, "
            f"physical {info['physical_camera_id']}"
        )
    if info.get("lens_facing") in _FACING:
        camera["facing"] = _FACING[info["lens_facing"]]
    readout = rec.readout_ns[np.isfinite(rec.readout_ns)]
    if len(readout):
        camera["rolling_shutter_readout_s"] = round(float(np.median(readout)) * 1e-9, 12)
    # No device intrinsics: MARS's fx/fy is either the factory value at full
    # sensor resolution or an estimate for the video, and the files don't say
    # which. Principal point and distortion aren't recorded.

    mars = {
        "recording": rec.path.name,
        "camera_timestamp_source": rec.clock_source,
        "frames_dropped_without_imu": dropped,
        **{k: v for k, v in info.items() if k not in ("lens_facing",)},
    }
    if rec.texture_transform is not None:
        mars["texture_transform"] = rec.texture_transform
    return {
        "device": {
            "recorder": f"MARS logger (Android, v3 files) via mars-importer "
            f"{version('mars-importer')}"
        },
        "camera": camera,
        # MARS records TYPE_GYROSCOPE / TYPE_ACCELEROMETER, which Android has
        # already bias-corrected.
        "imu": {"bias_corrected": True},
        "extra": {"mars": mars},
    }


class _ImuGpsWriter:
    """Writes IMU samples and GPS fixes merged in timestamp order (IMU first
    on ties), without building a combined list. Both inputs are sorted."""

    def __init__(self, writer: DatasetWriter, rec: MarsRecording) -> None:
        self.w, self.rec = writer, rec
        self.imu_i = 0
        self.gps_i = 0

    def write_until(self, t: int | None) -> None:
        """Write everything with timestamp <= t (everything if t is None)."""
        rec = self.rec
        n_imu, n_gps = len(rec.imu_ns), len(rec.gps_ns)
        while True:
            t_imu = rec.imu_ns[self.imu_i] if self.imu_i < n_imu else None
            t_gps = rec.gps_ns[self.gps_i] if self.gps_i < n_gps else None
            if t_imu is not None and (t_gps is None or t_imu <= t_gps):
                if t is not None and t_imu > t:
                    return
                self.w.add_imu(t_imu, rec.gyro[self.imu_i], rec.accel[self.imu_i])
                self.imu_i += 1
            elif t_gps is not None:
                if t is not None and t_gps > t:
                    return
                # MARS doesn't say whether a fix came from satellites or the
                # network: service 0 (unknown).
                self.w.add_gps(t_gps, *rec.gps_lat_lon_alt[self.gps_i], service=0)
                self.gps_i += 1
            else:
                return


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

    frame_i = 0
    first_pts_ns = None
    with av.open(str(rec.video_path)) as container, DatasetWriter(
        out_dir, _recording(rec, dropped), overwrite=overwrite
    ) as writer:
        imu_gps = _ImuGpsWriter(writer, rec)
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
                imu_gps.write_until(t)
                writer.add_image(t, frame.to_ndarray(format="gray"))
                writer.add_frame_metadata(
                    t,
                    exposure_time_s=rec.exposure_ns[frame_i] * 1e-9,
                    rolling_shutter_readout_s=rec.readout_ns[frame_i] * 1e-9,
                    iso=rec.iso[frame_i],
                    focus_distance_diopters=rec.focus_diopters[frame_i],
                )
            frame_i += 1
            if frame_i % 300 == 0:
                log(f"  {frame_i}/{n_frames} frames")
        if frame_i != n_frames:
            raise MarsFormatError(
                f"movie.mp4 has {frame_i} frames but frame_timestamps.txt lists "
                f"{n_frames}"
            )
        imu_gps.write_until(None)

    return ConversionResult(
        frames_written=writer.counts.get(IMAGE_TOPIC, 0),
        imu_written=writer.counts.get(IMU_TOPIC, 0),
        gps_written=writer.counts.get(GPS_TOPIC, 0),
        frames_dropped_no_imu=dropped,
        notes=notes,
    )
