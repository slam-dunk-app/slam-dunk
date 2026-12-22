"""ROS 2 node replaying a SLAM Dunk dataset according to docs/backend-interface.md."""

from __future__ import annotations

import array
import queue
import sys
import threading
import time
from collections.abc import Iterator
from typing import Any

import rclpy
from rclpy.node import Node
from rclpy.qos import DurabilityPolicy, HistoryPolicy, QoSProfile, ReliabilityPolicy
from rosbag2_py import ConverterOptions, SequentialReader, StorageFilter, StorageOptions
from rclpy.serialization import deserialize_message, serialize_message
from rosidl_runtime_py.utilities import get_message
from sensor_msgs.msg import CompressedImage, Image
from std_msgs.msg import String

from slam_dunk_player.images import jpeg_to_mono8
from slam_dunk_player.validation import DatasetInfo, load_and_validate_dataset

IMAGE_TOPIC = "/camera/image_raw"
# A dataset's images are on one of these (docs/dataset-format.md, "Images"). JPEG images are
# decoded and published on IMAGE_TOPIC, so backends get sensor_msgs/Image either way.
COMPRESSED_IMAGE_TOPIC = "/camera/image_raw/compressed"
# Our messages under the package name they had before the project was called
# SLAM Dunk. Older recordings use it; they are published under the new name.
LEGACY_TYPES = {"vamr_msgs/msg/FrameMetadata": "slam_dunk_msgs/msg/FrameMetadata"}
# Messages read (and images decoded) ahead of playback: about half a second at 400 Hz IMU.
READ_AHEAD = 256


def decode_image(serialized: bytes) -> Image:
    """A dataset's JPEG image (a serialized CompressedImage) as a mono8 Image: its luma."""
    compressed = deserialize_message(serialized, CompressedImage)
    try:
        gray = jpeg_to_mono8(bytes(compressed.data))
    except ValueError as e:
        raise RuntimeError(str(e)) from e
    msg = Image()
    msg.header = compressed.header
    msg.height, msg.width = gray.shape
    msg.encoding = "mono8"
    msg.is_bigendian = 0
    msg.step = msg.width
    # An array, not bytes: the setter would check bytes value by value.
    msg.data = array.array("B", gray.tobytes())
    return msg


class SlamDunkPlayerNode(Node):
    """Publishes /recording/info (transient_local) and replays MCAP topics in timestamp order."""

    def __init__(self) -> None:
        super().__init__("slam_dunk_player")

        self.declare_parameter("dataset_dir", "")
        self.declare_parameter("rate", 1.0)
        self.declare_parameter("loop", False)
        self.declare_parameter("wait_for_subscriber", True)
        # Playback starts once something subscribes to each of these topics (those
        # the bag has), i.e. once the backend is ready to receive them.
        self.declare_parameter("wait_for_topics", [IMAGE_TOPIC, "/imu/data_raw"])
        self.declare_parameter("wait_timeout_s", 60.0)
        # If the backend hasn't subscribed by then, it most likely failed to start.
        # Playing anyway would only produce an empty run, so give up instead,
        # unless this is set.
        self.declare_parameter("play_without_backend", False)
        self.declare_parameter("post_handshake_delay_s", 1.0)

        dataset_dir = self.get_parameter("dataset_dir").get_parameter_value().string_value
        if not dataset_dir:
            raise ValueError("Parameter 'dataset_dir' must be provided and non-empty.")

        self.rate = self.get_parameter("rate").get_parameter_value().double_value
        self.loop = self.get_parameter("loop").get_parameter_value().bool_value
        self.wait_for_sub = (
            self.get_parameter("wait_for_subscriber").get_parameter_value().bool_value
        )
        self.wait_for_topics = list(
            self.get_parameter("wait_for_topics").get_parameter_value().string_array_value
        )
        self.wait_timeout_s = (
            self.get_parameter("wait_timeout_s").get_parameter_value().double_value
        )
        self.play_without_backend = (
            self.get_parameter("play_without_backend").get_parameter_value().bool_value
        )
        self.post_delay_s = (
            self.get_parameter("post_handshake_delay_s").get_parameter_value().double_value
        )

        self.info: DatasetInfo = load_and_validate_dataset(dataset_dir)
        self._log_dataset_summary()

        info_qos = QoSProfile(
            durability=DurabilityPolicy.TRANSIENT_LOCAL,
            reliability=ReliabilityPolicy.RELIABLE,
            history=HistoryPolicy.KEEP_LAST,
            depth=1,
        )
        self.info_pub = self.create_publisher(String, "/recording/info", info_qos)
        info_msg = String()
        info_msg.data = self.info.recording_yaml_text
        self.info_pub.publish(info_msg)
        self.get_logger().info("Published /recording/info (transient_local, reliable).")

    def _log_dataset_summary(self) -> None:
        device = self.info.recording.get("device", {})
        cam = self.info.recording.get("camera", {})
        imu = self.info.recording.get("imu", {})
        self.get_logger().info(
            f"Loaded dataset: {self.info.dataset_dir} | "
            f"device={device.get('model', 'unknown')} | "
            f"camera={cam.get('id', 'unknown')} | "
            f"imu_hz={imu.get('rate_hz', 'none')}"
        )
        for warning in self.info.warnings:
            self.get_logger().warn(warning)

    def _wait_for_backend(self, publishers: dict[str, Any]) -> None:
        """Wait until the backend subscribes to /recording/info and the sensor topics.

        A backend may only subscribe to the sensor topics once it has configured
        itself, and data published before that is lost. The OpenVINS wrapper, for
        example, needs one image to learn the image size before it can start
        OpenVINS, so the first image is published once ahead of playback; playback
        then starts from the beginning.
        """
        if not self.wait_for_sub:
            return

        topics = [t for t in self.wait_for_topics if t in publishers]
        self.get_logger().info(
            "Waiting for the backend to subscribe to /recording/info"
            + "".join(f", {t}" for t in topics)
            + "..."
        )
        deadline = time.monotonic() + self.wait_timeout_s
        primed = False
        while rclpy.ok() and time.monotonic() < deadline:
            if self.info_pub.get_subscription_count() > 0:
                image_pub = publishers.get(IMAGE_TOPIC)
                if not primed and image_pub is not None and image_pub.get_subscription_count() > 0:
                    self._publish_first_image(image_pub)
                    primed = True
                if all(publishers[t].get_subscription_count() > 0 for t in topics):
                    self.get_logger().info(
                        f"Backend subscribed. Waiting {self.post_delay_s:.1f}s before playback..."
                    )
                    time.sleep(max(0.0, self.post_delay_s))
                    return
            rclpy.spin_once(self, timeout_sec=0.05)
            time.sleep(0.05)

        if not rclpy.ok():
            raise KeyboardInterrupt
        message = f"The backend didn't subscribe within {self.wait_timeout_s:.1f} s."
        if not self.play_without_backend:
            raise RuntimeError(message + " Not playing (set play_without_backend to play anyway).")
        self.get_logger().warn(message + " Starting playback anyway.")

    def _publish_first_image(self, image_pub: Any) -> None:
        reader = self._open_reader()
        reader.set_filter(StorageFilter(topics=[IMAGE_TOPIC, COMPRESSED_IMAGE_TOPIC]))
        if reader.has_next():
            topic, data, _ = reader.read_next()
            image_pub.publish(decode_image(data) if topic == COMPRESSED_IMAGE_TOPIC else bytes(data))
            self.get_logger().info("Published the first image ahead of playback.")

    def _open_reader(self) -> SequentialReader:
        reader = SequentialReader()
        reader.open(
            StorageOptions(uri=str(self.info.bag_dir), storage_id="mcap"),
            ConverterOptions(input_serialization_format="cdr", output_serialization_format="cdr"),
        )
        return reader

    def _create_publishers(self, reader: SequentialReader) -> dict[str, Any]:
        topic_types = {
            meta.name: LEGACY_TYPES.get(meta.type, meta.type)
            for meta in reader.get_all_topics_and_types()
        }
        if IMAGE_TOPIC in topic_types and COMPRESSED_IMAGE_TOPIC in topic_types:
            # Both would go out on IMAGE_TOPIC, interleaved.
            raise RuntimeError(
                f"The bag has both {IMAGE_TOPIC} and {COMPRESSED_IMAGE_TOPIC}; "
                "a recording stores its images one way."
            )
        publishers: dict[str, Any] = {}
        sensor_qos = QoSProfile(
            reliability=ReliabilityPolicy.RELIABLE,
            history=HistoryPolicy.KEEP_LAST,
            depth=200,
        )
        for topic_name, type_name in topic_types.items():
            if topic_name == COMPRESSED_IMAGE_TOPIC:
                # Published decoded, on IMAGE_TOPIC (see play).
                topic_name, type_name = IMAGE_TOPIC, "sensor_msgs/msg/Image"
            try:
                msg_cls = get_message(type_name)
                publishers[topic_name] = self.create_publisher(msg_cls, topic_name, sensor_qos)
            except Exception as exc:
                self.get_logger().warn(
                    f"Skipping topic '{topic_name}' (type '{type_name}' unavailable): {exc}"
                )
        return publishers

    def _read_ahead(self, reader: SequentialReader) -> Iterator[tuple[str, bytes, int]]:
        """The bag's messages in order, serialized, with JPEG images decoded to Images on
        IMAGE_TOPIC. Read and decoded in a thread ahead of playback, so that decoding never
        delays a message (OpenCV decodes without holding the GIL): a late image, and the IMU
        samples after it, would change what the backend computes from run to run."""
        ahead: queue.Queue = queue.Queue(maxsize=READ_AHEAD)
        stop = threading.Event()

        def put(item: Any) -> None:
            while not stop.is_set():
                try:
                    ahead.put(item, timeout=0.1)
                    return
                except queue.Full:
                    continue

        def read() -> None:
            try:
                while not stop.is_set() and reader.has_next():
                    topic, data, t_ns = reader.read_next()
                    if topic == COMPRESSED_IMAGE_TOPIC:
                        put((IMAGE_TOPIC, serialize_message(decode_image(data)), t_ns))
                    else:
                        put((topic, bytes(data), t_ns))
                put(None)
            except Exception as e:  # handed to playback, which stops with it
                put(e)

        thread = threading.Thread(target=read, name="read-ahead", daemon=True)
        thread.start()
        try:
            while True:
                item = ahead.get()
                if item is None:
                    return
                if isinstance(item, Exception):
                    raise RuntimeError(f"Can't read the recording: {item}") from item
                yield item
        finally:
            stop.set()
            thread.join(timeout=1.0)

    def play(self) -> None:
        """Replay all bag messages in timestamp order."""
        reader = self._open_reader()
        publishers = self._create_publishers(reader)
        # A recording without camera images, or one whose recording.yaml describes
        # an IMU that the bag doesn't have, can't be processed as described.
        missing = [t for t in [IMAGE_TOPIC] if t not in publishers]
        if "imu" in self.info.recording and "/imu/data_raw" not in publishers:
            missing.append("/imu/data_raw")
        if missing:
            raise RuntimeError(
                f"The bag has no {' and no '.join(missing)} (or of an unknown type); "
                "the recording is incomplete."
            )
        self._wait_for_backend(publishers)

        while rclpy.ok():
            # Schedule every message against the start of playback rather than the
            # previous message, so that sleep overshoot doesn't add up.
            first_bag_t_ns: int | None = None
            start_wall = time.monotonic()
            count = 0

            self.get_logger().info(
                f"Starting MCAP playback (rate={self.rate}x) from {self.info.bag_dir}"
            )
            for topic, msg, t_ns in self._read_ahead(reader):
                if not rclpy.ok():
                    break
                pub = publishers.get(topic)
                if pub is None:
                    continue

                if self.rate > 0.0:
                    if first_bag_t_ns is None:
                        first_bag_t_ns = t_ns
                        start_wall = time.monotonic()
                    due = start_wall + (t_ns - first_bag_t_ns) / 1e9 / self.rate
                    sleep_s = due - time.monotonic()
                    if sleep_s > 0.0005:
                        time.sleep(sleep_s)

                pub.publish(msg)
                count += 1
                rclpy.spin_once(self, timeout_sec=0.0)

            elapsed = time.monotonic() - start_wall
            self.get_logger().info(
                f"Finished playback ({count} messages published in {elapsed:.1f} s)."
            )
            if not self.loop:
                break
            self.get_logger().info("Looping playback...")
            reader = self._open_reader()


def main(args: list[str] | None = None) -> None:
    rclpy.init(args=args)
    node = SlamDunkPlayerNode()
    code = 0
    try:
        node.play()
        # Keep node alive briefly so transient_local /recording/info stays latched if needed
        rclpy.spin_once(node, timeout_sec=0.5)
    except KeyboardInterrupt:
        pass
    except RuntimeError as exc:
        node.get_logger().error(str(exc))
        code = 1
    finally:
        node.destroy_node()
        if rclpy.ok():
            rclpy.shutdown()
    sys.exit(code)


if __name__ == "__main__":
    main()
