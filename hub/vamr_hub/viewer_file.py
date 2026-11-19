"""Make the file the viewer opens: one MCAP with a recording and a run on it.

The viewer reads the backend's output topics plus the camera images. Raw images
would make the file as large as the recording, so they are re-encoded as JPEG.

    /recording/info               std_msgs/String (recording.yaml)
    /camera/image_raw/compressed  sensor_msgs/CompressedImage (JPEG)
    /slam/pose                    geometry_msgs/PoseStamped
    /slam/features                vamr_msgs/Features (if the backend has them)
    /slam/landmarks               sensor_msgs/PointCloud2 (if the backend has them)

Needs ROS 2 (rosbag2_py, the message packages) and OpenCV; it runs in the
backend's Docker image.
"""

from __future__ import annotations

import math
from collections.abc import Callable, Iterator
from pathlib import Path
from typing import Any

import cv2
import numpy as np
import rosbag2_py
from rclpy.serialization import deserialize_message, serialize_message
from rosidl_runtime_py.utilities import get_message
from sensor_msgs.msg import CompressedImage

JPEG_QUALITY = 80

OUTPUT_TOPICS = ["/slam/pose", "/slam/features", "/slam/landmarks"]


def _open_reader(bag_dir: Path, topics: list[str]) -> tuple[rosbag2_py.SequentialReader, dict[str, str]]:
    reader = rosbag2_py.SequentialReader()
    reader.open(
        rosbag2_py.StorageOptions(uri=str(bag_dir), storage_id="mcap"),
        rosbag2_py.ConverterOptions("cdr", "cdr"),
    )
    types = {t.name: t.type for t in reader.get_all_topics_and_types()}
    reader.set_filter(rosbag2_py.StorageFilter(topics=[t for t in topics if t in types]))
    return reader, types


def _messages(bag_dir: Path, topics: list[str]) -> Iterator[tuple[str, bytes, int, str]]:
    """(topic, serialized message, bag time, type) for the given topics."""
    reader, types = _open_reader(bag_dir, topics)
    while reader.has_next():
        topic, data, t = reader.read_next()
        yield topic, data, t, types[topic]


def _to_bgr(msg: Any) -> np.ndarray:
    """An image as OpenCV wants it, for the encodings phone recordings use."""
    channels = {"mono8": 1, "rgb8": 3, "bgr8": 3, "rgba8": 4, "bgra8": 4}.get(msg.encoding)
    if channels is None:
        raise ValueError(f"Can't convert camera images with encoding {msg.encoding!r}.")
    rows = np.frombuffer(msg.data, np.uint8).reshape(msg.height, msg.step)
    img = rows[:, : msg.width * channels].reshape(msg.height, msg.width, channels)
    if msg.encoding == "rgb8":
        return cv2.cvtColor(img, cv2.COLOR_RGB2BGR)
    if msg.encoding == "rgba8":
        return cv2.cvtColor(img, cv2.COLOR_RGBA2BGR)
    if msg.encoding == "bgra8":
        return cv2.cvtColor(img, cv2.COLOR_BGRA2BGR)
    return img


def _stamp_ns(header: Any) -> int:
    return int(header.stamp.sec) * 1_000_000_000 + int(header.stamp.nanosec)


def make_viewer_file(
    recording_dir: Path,
    run_bag_dir: Path,
    out_dir: Path,
    progress: Callable[[float], None] | None = None,
) -> dict[str, Any]:
    """Write <out_dir>/ as a rosbag2 MCAP bag for the viewer and return run statistics."""
    recording_yaml = (recording_dir / "recording.yaml").read_text(encoding="utf-8")
    image_count = 0
    total_images = _count(recording_dir / "bag", "/camera/image_raw")
    if not total_images:
        raise ValueError("The recording has no camera images.")

    writer = rosbag2_py.SequentialWriter()
    writer.open(
        rosbag2_py.StorageOptions(uri=str(out_dir), storage_id="mcap"),
        rosbag2_py.ConverterOptions("cdr", "cdr"),
    )

    def topic(name: str, type_: str) -> None:
        writer.create_topic(
            rosbag2_py.TopicMetadata(name=name, type=type_, serialization_format="cdr")
        )

    topic("/recording/info", "std_msgs/msg/String")
    topic("/camera/image_raw/compressed", "sensor_msgs/msg/CompressedImage")

    # The run's output is small (poses, features, landmarks); it is read first
    # and sorted by stamp. The images are then streamed through, with the
    # output merged in by stamp (on the recording's clock, so they line up),
    # so that memory doesn't grow with the length of the recording.
    run: list[tuple[int, str, bytes]] = []
    positions: list[tuple[int, np.ndarray]] = []
    _, run_types = _open_reader(run_bag_dir, OUTPUT_TOPICS)
    for name in OUTPUT_TOPICS:
        if name in run_types:
            topic(name, run_types[name])
    counts = {name: 0 for name in OUTPUT_TOPICS}
    for name, data, _, type_ in _messages(run_bag_dir, OUTPUT_TOPICS):
        msg = deserialize_message(data, get_message(type_))
        t = _stamp_ns(msg.header)
        run.append((t, name, data))
        counts[name] += 1
        if name == "/slam/pose" and type_ == "geometry_msgs/msg/PoseStamped":
            p = msg.pose.position
            positions.append((t, np.array([p.x, p.y, p.z])))
    run.sort(key=lambda m: m[0])
    next_run = 0

    image_type = get_message("sensor_msgs/msg/Image")
    first_ns: int | None = None
    for _, data, _, _ in _messages(recording_dir / "bag", ["/camera/image_raw"]):
        msg = deserialize_message(data, image_type)
        t = _stamp_ns(msg.header)
        if first_ns is None:
            first_ns = t
            info = get_message("std_msgs/msg/String")()
            info.data = recording_yaml
            writer.write("/recording/info", serialize_message(info), t - 1)
        while next_run < len(run) and run[next_run][0] <= t:
            writer.write(run[next_run][1], run[next_run][2], run[next_run][0])
            next_run += 1
        ok, jpg = cv2.imencode(".jpg", _to_bgr(msg), [cv2.IMWRITE_JPEG_QUALITY, JPEG_QUALITY])
        if not ok:
            raise ValueError("JPEG encoding failed.")
        c = CompressedImage()
        c.header = msg.header
        c.format = "jpeg"
        c.data = jpg.tobytes()
        writer.write("/camera/image_raw/compressed", serialize_message(c), t)
        image_count += 1
        if progress and image_count % 50 == 0:
            progress(image_count / max(1, total_images))
    for t, name, data in run[next_run:]:
        writer.write(name, data, t)
    del writer
    if progress:
        progress(1.0)

    positions.sort(key=lambda p: p[0])
    path_m = sum(
        float(np.linalg.norm(b[1] - a[1])) for a, b in zip(positions, positions[1:])
    )
    return {
        "images": image_count,
        "poses": counts["/slam/pose"],
        "feature_frames": counts["/slam/features"],
        "first_pose_s": (positions[0][0] - first_ns) / 1e9 if positions and first_ns else None,
        "path_m": round(path_m, 2) if math.isfinite(path_m) else None,
        "start_end_m": (
            round(float(np.linalg.norm(positions[-1][1] - positions[0][1])), 2)
            if positions
            else None
        ),
    }


def _count(bag_dir: Path, name: str) -> int:
    metadata = rosbag2_py.Info().read_metadata(str(bag_dir), "mcap")
    for t in metadata.topics_with_message_count:
        if t.topic_metadata.name == name:
            return int(t.message_count)
    return 0
