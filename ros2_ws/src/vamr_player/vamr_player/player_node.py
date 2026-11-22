"""ROS 2 node replaying a VAMR dataset according to docs/backend-interface.md."""

from __future__ import annotations

import time
from typing import Any

import rclpy
from rclpy.node import Node
from rclpy.qos import DurabilityPolicy, HistoryPolicy, QoSProfile, ReliabilityPolicy
from rosbag2_py import ConverterOptions, SequentialReader, StorageOptions
from rosidl_runtime_py.utilities import get_message
from std_msgs.msg import String

from vamr_player.validation import DatasetInfo, load_and_validate_dataset


class VamrPlayerNode(Node):
    """Publishes /recording/info (transient_local) and replays MCAP topics in timestamp order."""

    def __init__(self) -> None:
        super().__init__("vamr_player")

        self.declare_parameter("dataset_dir", "")
        self.declare_parameter("rate", 1.0)
        self.declare_parameter("loop", False)
        self.declare_parameter("wait_for_subscriber", True)
        self.declare_parameter("wait_timeout_s", 15.0)
        self.declare_parameter("post_handshake_delay_s", 1.0)

        dataset_dir = self.get_parameter("dataset_dir").get_parameter_value().string_value
        if not dataset_dir:
            raise ValueError("Parameter 'dataset_dir' must be provided and non-empty.")

        self.rate = self.get_parameter("rate").get_parameter_value().double_value
        self.loop = self.get_parameter("loop").get_parameter_value().bool_value
        self.wait_for_sub = (
            self.get_parameter("wait_for_subscriber").get_parameter_value().bool_value
        )
        self.wait_timeout_s = (
            self.get_parameter("wait_timeout_s").get_parameter_value().double_value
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

    def _wait_for_backend(self, image_pub: Any | None = None) -> None:
        if not self.wait_for_sub:
            return

        self.get_logger().info("Waiting for a backend subscriber on /recording/info...")
        deadline = time.monotonic() + self.wait_timeout_s
        while rclpy.ok() and time.monotonic() < deadline:
            info_ready = self.info_pub.get_subscription_count() > 0
            image_ready = image_pub is None or image_pub.get_subscription_count() > 0
            if info_ready and image_ready:
                self.get_logger().info(
                    f"Backend subscribed. Waiting {self.post_delay_s:.1f}s before playback..."
                )
                time.sleep(max(0.0, self.post_delay_s))
                return
            rclpy.spin_once(self, timeout_sec=0.05)
            time.sleep(0.05)

        self.get_logger().warn(
            f"Backend did not subscribe to all topics within {self.wait_timeout_s:.1f}s; starting playback anyway."
        )

    def _open_reader(self) -> tuple[SequentialReader, dict[str, Any]]:
        storage_options = StorageOptions(uri=str(self.info.bag_dir), storage_id="mcap")
        converter_options = ConverterOptions(
            input_serialization_format="cdr",
            output_serialization_format="cdr",
        )
        reader = SequentialReader()
        reader.open(storage_options, converter_options)

        topic_types = {meta.name: meta.type for meta in reader.get_all_topics_and_types()}
        publishers: dict[str, Any] = {}
        sensor_qos = QoSProfile(
            reliability=ReliabilityPolicy.RELIABLE,
            history=HistoryPolicy.KEEP_LAST,
            depth=200,
        )
        for topic_name, type_name in topic_types.items():
            try:
                msg_cls = get_message(type_name)
                publishers[topic_name] = self.create_publisher(msg_cls, topic_name, sensor_qos)
            except Exception as exc:
                self.get_logger().warn(
                    f"Skipping topic '{topic_name}' (type '{type_name}' unavailable): {exc}"
                )
        return reader, publishers

    def play(self) -> None:
        """Replay all bag messages in timestamp order."""
        reader, publishers = self._open_reader()
        self._wait_for_backend(publishers.get("/camera/image_raw"))

        first_loop = True
        while rclpy.ok():
            if not first_loop:
                reader, publishers = self._open_reader()
            first_loop = False
            prev_bag_t_ns: int | None = None
            prev_wall_t: float | None = None
            count = 0

            self.get_logger().info(
                f"Starting MCAP playback (rate={self.rate}x) from {self.info.bag_dir}"
            )
            while rclpy.ok() and reader.has_next():
                topic, serialized_data, t_ns = reader.read_next()
                pub = publishers.get(topic)
                if pub is None:
                    continue

                if self.rate > 0.0:
                    now_wall = time.monotonic()
                    if prev_bag_t_ns is not None and prev_wall_t is not None:
                        dt_bag_s = (t_ns - prev_bag_t_ns) / 1e9 / self.rate
                        dt_wall_s = now_wall - prev_wall_t
                        sleep_s = dt_bag_s - dt_wall_s
                        if sleep_s > 0.0005:
                            time.sleep(sleep_s)
                    prev_bag_t_ns = t_ns
                    prev_wall_t = time.monotonic()

                pub.publish(bytes(serialized_data))
                count += 1
                rclpy.spin_once(self, timeout_sec=0.0)

            self.get_logger().info(f"Finished playback ({count} messages published).")
            if not self.loop:
                break
            self.get_logger().info("Looping playback...")


def main(args: list[str] | None = None) -> None:
    rclpy.init(args=args)
    node = VamrPlayerNode()
    try:
        node.play()
        # Keep node alive briefly so transient_local /recording/info stays latched if needed
        rclpy.spin_once(node, timeout_sec=0.5)
    except KeyboardInterrupt:
        pass
    finally:
        node.destroy_node()
        if rclpy.ok():
            rclpy.shutdown()


if __name__ == "__main__":
    main()
