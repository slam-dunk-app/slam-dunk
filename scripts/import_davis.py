"""Convert a UZH RPG DAVIS text dataset (.zip or directory) into a SLAM Dunk dataset."""

from __future__ import annotations

import argparse
import io
import zipfile
from pathlib import Path
from typing import Iterator

import av
import numpy as np
from slam_dunk_dataset import DatasetWriter

TIMESTAMP_OFFSET_NS = 1_000_000_000  # Avoid t=0 timestamps if sequence starts at 0.0 s


def _iter_lines(raw_bytes: bytes) -> Iterator[list[str]]:
    for line in raw_bytes.decode("utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        yield line.split()


def _load_png_gray(png_bytes: bytes) -> np.ndarray:
    with av.open(io.BytesIO(png_bytes), format="image2") as container:
        frame = next(container.decode(video=0))
        return frame.to_ndarray(format="gray")


def convert_davis_zip(zip_path: Path, out_dir: Path, overwrite: bool = False) -> None:
    """Convert a DAVIS text-format .zip archive into a SLAM Dunk dataset directory."""
    with zipfile.ZipFile(zip_path, "r") as zf:
        names = set(zf.namelist())
        prefix = ""
        if "calib.txt" not in names:
            # Handle archives with a top-level folder
            for name in names:
                if name.endswith("/calib.txt"):
                    prefix = name[: -len("calib.txt")]
                    break

        calib_vals = [float(x) for x in next(_iter_lines(zf.read(prefix + "calib.txt")))]
        if len(calib_vals) < 8:
            raise ValueError(f"Expected >= 8 values in calib.txt, got {len(calib_vals)}")
        fx, fy, cx, cy = calib_vals[:4]
        dist_vals = calib_vals[4:9]

        imu_samples: list[tuple[int, list[float], list[float]]] = []
        for parts in _iter_lines(zf.read(prefix + "imu.txt")):
            t_ns = round(float(parts[0]) * 1e9) + TIMESTAMP_OFFSET_NS
            ax, ay, az = float(parts[1]), float(parts[2]), float(parts[3])
            gx, gy, gz = float(parts[4]), float(parts[5]), float(parts[6])
            imu_samples.append((t_ns, [gx, gy, gz], [ax, ay, az]))

        if not imu_samples:
            raise ValueError("No IMU samples found in imu.txt.")

        imu_t0 = imu_samples[0][0]
        imu_t1 = imu_samples[-1][0]
        duration_s = (imu_t1 - imu_t0) / 1e9
        rate_hz = (len(imu_samples) - 1) / duration_s if duration_s > 0 else 1000.0

        image_entries: list[tuple[int, str]] = []
        for parts in _iter_lines(zf.read(prefix + "images.txt")):
            t_ns = round(float(parts[0]) * 1e9) + TIMESTAMP_OFFSET_NS
            if imu_t0 <= t_ns <= imu_t1:
                image_entries.append((t_ns, prefix + parts[1]))

        if not image_entries:
            raise ValueError("No images overlapped with the IMU time range.")

        recording = {
            "device": {
                "model": "UZH RPG DAVIS 240C",
                "platform": "davis-dataset",
                "recorder": "import_davis.py",
            },
            "camera": {
                "id": "cam0",
                "facing": "back",
                "timestamp_refers_to": "middle_of_exposure",
                "calibration": {
                    "intrinsics": [fx, fy, cx, cy],
                    "distortion": {"model": "radtan", "values": dist_vals},
                    "T_imu_camera": [
                        [1.0, 0.0, 0.0, 0.0],
                        [0.0, 1.0, 0.0, 0.0],
                        [0.0, 0.0, 1.0, 0.0],
                        [0.0, 0.0, 0.0, 1.0],
                    ],
                    "time_offset_s": 0.0,
                },
            },
            "imu": {
                "rate_hz": round(rate_hz, 2),
                "bias_corrected": False,
            },
        }

        with DatasetWriter(out_dir, recording, overwrite=overwrite) as writer:
            i_imu = 0
            i_img = 0
            while i_imu < len(imu_samples) or i_img < len(image_entries):
                take_imu = i_img >= len(image_entries) or (
                    i_imu < len(imu_samples)
                    and imu_samples[i_imu][0] <= image_entries[i_img][0]
                )
                if take_imu:
                    t_ns, gyro, accel = imu_samples[i_imu]
                    writer.add_imu(t_ns, gyro, accel)
                    i_imu += 1
                else:
                    t_ns, rel_path = image_entries[i_img]
                    img = _load_png_gray(zf.read(rel_path))
                    writer.add_image(t_ns, img)
                    i_img += 1

        print(
            f"Converted {len(image_entries)} images and {len(imu_samples)} IMU samples "
            f"({rate_hz:.1f} Hz) to {out_dir}"
        )


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("zip_path", type=Path, help="Path to DAVIS .zip archive")
    parser.add_argument("out_dir", type=Path, help="Destination SLAM Dunk dataset directory")
    parser.add_argument("--overwrite", action="store_true", help="Overwrite existing dataset")
    args = parser.parse_args()
    convert_davis_zip(args.zip_path, args.out_dir, overwrite=args.overwrite)


if __name__ == "__main__":
    main()
