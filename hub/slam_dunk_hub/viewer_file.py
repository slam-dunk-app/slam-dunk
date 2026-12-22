"""Make the file the viewer opens for a recording, and summarize a run.

The viewer reads a recording's camera images from this file, and each run's
output from the run's own bag (output/bag/), as the backend's recorder wrote
it. Raw images would make the file as large as the recording, so lossless
ones are encoded as JPEG; a recording's JPEG images are copied as they are.

    /recording/info               std_msgs/String (recording.yaml)
    /camera/image_raw/compressed  sensor_msgs/CompressedImage (JPEG)
    /imu/data_raw                 sensor_msgs/Imu, only the first samples:
                                  which way is up, before any backend ran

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
import yaml
from rclpy.serialization import deserialize_message, serialize_message
from rosidl_runtime_py.utilities import get_message
from sensor_msgs.msg import CompressedImage

JPEG_QUALITY = 80
# The card's picture: the image about a second in (25-30 fps).
THUMBNAIL_FRAME = 30
# IMU samples averaged for which way is up (about 0.2 s at 400 Hz and more).
UPRIGHT_SAMPLES = 100

OUTPUT_TOPICS = ["/slam/pose", "/slam/features", "/slam/landmarks"]
# A recording's images are on one of these (docs/dataset-format.md, "Images").
IMAGE_TOPIC = "/camera/image_raw"
COMPRESSED_IMAGE_TOPIC = "/camera/image_raw/compressed"
IMU_TOPIC = "/imu/data_raw"
# Our messages under the package name they had before the project was called
# SLAM Dunk. Runs from back then use it; they are read under the new name.
LEGACY_TYPES = {"vamr_msgs/msg/Features": "slam_dunk_msgs/msg/Features"}


def _open_reader(bag_dir: Path, topics: list[str]) -> tuple[rosbag2_py.SequentialReader, dict[str, str]]:
    reader = rosbag2_py.SequentialReader()
    reader.open(
        rosbag2_py.StorageOptions(uri=str(bag_dir), storage_id="mcap"),
        rosbag2_py.ConverterOptions("cdr", "cdr"),
    )
    types = {t.name: LEGACY_TYPES.get(t.type, t.type) for t in reader.get_all_topics_and_types()}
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


def _image_topic(bag_dir: Path) -> str:
    """The topic a recording's images are on: lossless or JPEG."""
    return COMPRESSED_IMAGE_TOPIC if _count(bag_dir, COMPRESSED_IMAGE_TOPIC) else IMAGE_TOPIC


def _decode(topic: str, data: bytes) -> np.ndarray:
    """A recording's image, as OpenCV wants it."""
    if topic == COMPRESSED_IMAGE_TOPIC:
        msg = deserialize_message(data, CompressedImage)
        # The image is the JPEG's luma, also of a YCbCr JPEG (docs/dataset-format.md).
        img = cv2.imdecode(np.frombuffer(bytes(msg.data), np.uint8), cv2.IMREAD_GRAYSCALE)
        if img is None:
            raise ValueError("A camera image in the recording isn't a valid JPEG.")
        return img
    return _to_bgr(deserialize_message(data, get_message("sensor_msgs/msg/Image")))


def make_thumbnail(recording_dir: Path, out: Path, width: int = 640) -> None:
    """A JPEG of one camera image, about a second in (the exposure has settled by then), for the
    library's cards."""
    topic = _image_topic(recording_dir / "bag")
    chosen = None
    for i, (_, data, _, _) in enumerate(_messages(recording_dir / "bag", [topic])):
        chosen = data
        if i >= THUMBNAIL_FRAME:
            break
    if chosen is None:
        raise ValueError("The recording has no camera images.")
    img = _upright(_decode(topic, chosen), recording_dir)
    h, w = img.shape[:2]
    if w > width:
        img = cv2.resize(img, (width, round(h * width / w)), interpolation=cv2.INTER_AREA)
    ok, jpg = cv2.imencode(".jpg", img, [cv2.IMWRITE_JPEG_QUALITY, JPEG_QUALITY])
    if not ok:
        raise ValueError("JPEG encoding failed.")
    tmp = out.with_suffix(".tmp")
    tmp.write_bytes(jpg.tobytes())
    tmp.replace(out)


def _upright(img: np.ndarray, recording_dir: Path) -> np.ndarray:
    """Turned by quarter turns so that up is up, as the phone was held: the accelerometer at
    rest points up, and the recording says how the camera sits relative to the IMU."""
    try:
        meta = yaml.safe_load((recording_dir / "recording.yaml").read_text(encoding="utf-8"))
        cam = meta["camera"]
        t = (cam.get("calibration") or {}).get("T_imu_camera") or cam["device"]["T_imu_camera"]
        r_imu_cam = np.array(t, dtype=float)[:3, :3]
    except (OSError, KeyError, TypeError, ValueError):
        return img
    imu_type = get_message("sensor_msgs/msg/Imu")
    samples = []
    for _, data, _, _ in _messages(recording_dir / "bag", [IMU_TOPIC]):
        a = deserialize_message(data, imu_type).linear_acceleration
        samples.append((a.x, a.y, a.z))
        if len(samples) >= UPRIGHT_SAMPLES:
            break
    if not samples:
        return img
    ux, uy, _ = r_imu_cam.T @ np.mean(samples, axis=0)  # up, in the camera's frame (y down)
    # How far each way of turning leaves "up" from pointing to the top of the image.
    turns = {None: uy, cv2.ROTATE_90_CLOCKWISE: ux, cv2.ROTATE_180: -uy, cv2.ROTATE_90_COUNTERCLOCKWISE: -ux}
    best = min(turns, key=lambda k: turns[k])
    return img if best is None else cv2.rotate(img, best)


def _stamp_ns(header: Any) -> int:
    return int(header.stamp.sec) * 1_000_000_000 + int(header.stamp.nanosec)


def make_viewer_file(
    recording_dir: Path,
    out_dir: Path,
    progress: Callable[[float], None] | None = None,
) -> None:
    """Write <out_dir>/ as a rosbag2 MCAP bag with the recording's images for the viewer."""
    recording_yaml = (recording_dir / "recording.yaml").read_text(encoding="utf-8")
    bag = recording_dir / "bag"
    image_topic = _image_topic(bag)
    total_images = _count(bag, image_topic)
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
    topic(COMPRESSED_IMAGE_TOPIC, "sensor_msgs/msg/CompressedImage")

    imu_type = get_message("sensor_msgs/msg/Imu")
    imu: list[tuple[int, bytes]] = []
    for _, data, _, _ in _messages(bag, [IMU_TOPIC]):
        imu.append((_stamp_ns(deserialize_message(data, imu_type).header), data))
        if len(imu) >= UPRIGHT_SAMPLES:
            break
    if imu:
        topic(IMU_TOPIC, "sensor_msgs/msg/Imu")
        for t, data in imu:
            writer.write(IMU_TOPIC, data, t)

    image_type = get_message("sensor_msgs/msg/Image")
    compressed = image_topic == COMPRESSED_IMAGE_TOPIC
    image_count = 0
    for _, data, _, _ in _messages(bag, [image_topic]):
        msg = deserialize_message(data, CompressedImage if compressed else image_type)
        t = _stamp_ns(msg.header)
        if image_count == 0:
            info = get_message("std_msgs/msg/String")()
            info.data = recording_yaml
            writer.write("/recording/info", serialize_message(info), t - 1)
        if compressed:
            # A JPEG already: copied, not encoded again.
            writer.write(COMPRESSED_IMAGE_TOPIC, data, t)
        else:
            ok, jpg = cv2.imencode(".jpg", _to_bgr(msg), [cv2.IMWRITE_JPEG_QUALITY, JPEG_QUALITY])
            if not ok:
                raise ValueError("JPEG encoding failed.")
            c = CompressedImage()
            c.header = msg.header
            c.format = "jpeg"
            c.data = jpg.tobytes()
            writer.write(COMPRESSED_IMAGE_TOPIC, serialize_message(c), t)
        image_count += 1
        if progress and image_count % 50 == 0:
            progress(image_count / max(1, total_images))
    del writer
    if progress:
        progress(1.0)


def run_stats(recording_dir: Path, run_bag_dir: Path) -> dict[str, Any]:
    """What the library says about a run: how much the backend published, and how far it went."""
    bag = recording_dir / "bag"
    image_topic = _image_topic(bag)
    first_ns: int | None = None
    image_type = CompressedImage if image_topic == COMPRESSED_IMAGE_TOPIC else get_message("sensor_msgs/msg/Image")
    for _, data, _, _ in _messages(bag, [image_topic]):
        first_ns = _stamp_ns(deserialize_message(data, image_type).header)
        break

    counts = {name: 0 for name in OUTPUT_TOPICS}
    positions: list[tuple[int, np.ndarray]] = []
    for name, data, _, type_ in _messages(run_bag_dir, OUTPUT_TOPICS):
        counts[name] += 1
        if name == "/slam/pose" and type_ == "geometry_msgs/msg/PoseStamped":
            msg = deserialize_message(data, get_message(type_))
            p = msg.pose.position
            positions.append((_stamp_ns(msg.header), np.array([p.x, p.y, p.z])))
    positions.sort(key=lambda p: p[0])
    path_m = sum(
        float(np.linalg.norm(b[1] - a[1])) for a, b in zip(positions, positions[1:])
    )
    return {
        "images": _count(bag, image_topic),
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
