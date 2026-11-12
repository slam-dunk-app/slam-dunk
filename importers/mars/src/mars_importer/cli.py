"""mars2dataset: convert a MARS logger recording, then check the result."""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

from vamr_dataset.check import check_dataset

from mars_importer.convert import convert
from mars_importer.recording import MarsFormatError


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        prog="mars2dataset",
        description=(
            "Convert one MARS logger (Android, v3) recording into the project's "
            "dataset format (rosbag2 + recording.yaml), then check it."
        ),
    )
    parser.add_argument(
        "recording", type=Path, help="MARS recording directory (contains movie.mp4)"
    )
    parser.add_argument("output", type=Path, help="dataset directory to create")
    parser.add_argument(
        "--overwrite", action="store_true", help="replace OUTPUT if it exists"
    )
    args = parser.parse_args(argv)

    try:
        result = convert(args.recording, args.output, overwrite=args.overwrite)
    except (MarsFormatError, FileExistsError) as e:
        print(f"error: {e}", file=sys.stderr)
        return 2

    print(
        f"Wrote {args.output}: {result.frames_written} frames, "
        f"{result.imu_written} IMU samples, {result.gps_written} GPS fixes"
    )
    for note in result.notes:
        print(f"  note: {note}")

    print(f"Checking {args.output}")
    report = check_dataset(args.output)
    print(report.format())
    return 0 if report.ok else 1


if __name__ == "__main__":
    sys.exit(main())
