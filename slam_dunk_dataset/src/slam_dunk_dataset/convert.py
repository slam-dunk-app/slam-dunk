"""Store a dataset's images another way: as JPEG, or lossless.

Run it as ``convert-images <dataset> <out> --jpeg-quality 90`` (or
``--lossless``). Everything but the images is copied as it is. A dataset of an
older format version that only lacks what later versions added (2 to 4) is
written as the current version.
"""

from __future__ import annotations

import argparse
import sys
from pathlib import Path
from typing import Any

from rosbags.rosbag2 import Reader
from ruamel.yaml import YAML

from slam_dunk_dataset.format import (
    BAG_DIR,
    COMPRESSED_IMAGE_TOPIC,
    FORMAT_NAME,
    FORMAT_VERSION,
    FRAME_METADATA_TOPIC,
    IMAGE_TOPIC,
    METADATA_FILE,
)
from slam_dunk_dataset.jpeg import decode_jpeg
from slam_dunk_dataset.recording import RecordingError, validate_recording
from slam_dunk_dataset.writer import TYPESTORE, DatasetWriter, read_frame_metadata

# Versions that a dataset is upgraded from by changing format_version alone.
UPGRADABLE_VERSIONS = (2, 3, 4)


def _load_recording(dataset: Path) -> dict[str, Any]:
    doc = YAML(typ="safe").load((dataset / METADATA_FILE).read_text())
    if isinstance(doc, dict) and doc.get("format_version") in UPGRADABLE_VERSIONS:
        doc["format_version"] = FORMAT_VERSION
    problems = validate_recording(doc)
    if problems:
        raise RecordingError("; ".join(problems))
    return doc


def convert_images(
    dataset: Path | str,
    out_dir: Path | str,
    jpeg_quality: int | None,
    *,
    overwrite: bool = False,
) -> dict[str, int]:
    """Write `dataset` to `out_dir` with its images as JPEG of `jpeg_quality`,
    or lossless if None. Returns the message counts written per topic."""
    dataset = Path(dataset)
    doc = _load_recording(dataset)
    recording = {k: v for k, v in doc.items() if k not in ("format", "format_version")}
    camera = recording.get("camera", {})
    source_quality = camera.pop("jpeg_quality", None)
    if not camera and "camera" in recording:
        del recording["camera"]

    with Reader(dataset / BAG_DIR) as reader:
        image_conns = [c for c in reader.connections if c.topic in (IMAGE_TOPIC, COMPRESSED_IMAGE_TOPIC)]
        if len({c.topic for c in image_conns}) != 1:
            raise ValueError(f"{dataset}: expected one image topic, found {[c.topic for c in image_conns]}")
        source_is_jpeg = image_conns[0].topic == COMPRESSED_IMAGE_TOPIC
        with DatasetWriter(out_dir, recording, overwrite=overwrite, jpeg_quality=jpeg_quality) as w:
            for conn, t, raw in reader.messages():
                if conn.topic == IMAGE_TOPIC:
                    msg = TYPESTORE.deserialize_cdr(raw, conn.msgtype)
                    gray = msg.data.reshape(msg.height, msg.step)[:, : msg.width]
                    w.add_image(_stamp_ns(msg.header), gray)
                elif conn.topic == COMPRESSED_IMAGE_TOPIC:
                    msg = TYPESTORE.deserialize_cdr(raw, conn.msgtype)
                    data = bytes(msg.data)
                    if source_is_jpeg and jpeg_quality == source_quality and jpeg_quality is not None:
                        w.add_jpeg(_stamp_ns(msg.header), data)  # nothing to change
                    else:
                        w.add_image(_stamp_ns(msg.header), decode_jpeg(data))
                elif conn.topic == FRAME_METADATA_TOPIC:
                    # Written anew: older recordings name its type differently
                    # and may lack post_raw_gain.
                    w.add_frame_metadata_message(t, read_frame_metadata(bytes(raw)))
                else:
                    w._copy(conn, t, raw)
            return dict(w.counts)


def _stamp_ns(header: Any) -> int:
    return header.stamp.sec * 1_000_000_000 + header.stamp.nanosec


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Store a dataset's images as JPEG or lossless; copy the rest."
    )
    parser.add_argument("dataset", type=Path, help="dataset directory")
    parser.add_argument("out", type=Path, help="directory to write the new dataset to")
    how = parser.add_mutually_exclusive_group(required=True)
    how.add_argument("--jpeg-quality", type=int, metavar="Q", help="JPEG of quality Q (1-100)")
    how.add_argument("--lossless", action="store_true", help="lossless (sensor_msgs/Image)")
    parser.add_argument("--overwrite", action="store_true", help="replace OUT if it exists")
    args = parser.parse_args(argv)
    if args.jpeg_quality is not None and not 1 <= args.jpeg_quality <= 100:
        parser.error("--jpeg-quality must be between 1 and 100")
    try:
        counts = convert_images(args.dataset, args.out, args.jpeg_quality, overwrite=args.overwrite)
    except (OSError, ValueError) as e:
        print(f"error: {e}", file=sys.stderr)
        return 1
    images = counts.get(COMPRESSED_IMAGE_TOPIC, counts.get(IMAGE_TOPIC, 0))
    size = sum(p.stat().st_size for p in args.out.rglob("*") if p.is_file())
    print(f"Wrote {args.out}: {images} images, {size / 1e6:.1f} MB ({FORMAT_NAME} {FORMAT_VERSION})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
