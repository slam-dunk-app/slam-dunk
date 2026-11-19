"""ROS 2 wrapper for OpenVINS implementing docs/backend-interface.md."""

from __future__ import annotations

import subprocess
from pathlib import Path
from typing import Any

import numpy as np
import rclpy
import yaml
from geometry_msgs.msg import PoseStamped, PoseWithCovarianceStamped, TransformStamped
from nav_msgs.msg import Path as NavPath
from rclpy.node import Node
from rclpy.qos import DurabilityPolicy, HistoryPolicy, QoSProfile, ReliabilityPolicy
from sensor_msgs.msg import Image, PointCloud2
from std_msgs.msg import String
from tf2_ros import TransformBroadcaster

from vamr_openvins.config_gen import generate_openvins_configs
from vamr_openvins.transforms import transform_imu_pose_to_camera


class OpenVinsWrapperNode(Node):
    """Configures OpenVINS from /recording/info and adapts outputs to /slam/*."""

    def __init__(self) -> None:
        super().__init__("vamr_openvins_wrapper")

        self.declare_parameter("config_dir", "/tmp/vamr_openvins_cfg")
        self.config_dir = Path(
            self.get_parameter("config_dir").get_parameter_value().string_value
        )

        self._recording: dict[str, Any] | None = None
        self._image_size: tuple[int, int] | None = None
        self._t_imu_camera: np.ndarray | None = None
        self._ov_proc: subprocess.Popen[bytes] | None = None
        self._ov_exit_reported = False
        # Stamp of the latest pose, on the recording's clock. OpenVINS stamps its
        # point clouds and path with the wall clock; we restamp them with this.
        self._last_pose_stamp: Any = None

        # Output publishers per docs/backend-interface.md
        self.pose_pub = self.create_publisher(PoseStamped, "/slam/pose", 50)
        self.landmarks_pub = self.create_publisher(PointCloud2, "/slam/landmarks", 10)
        self.path_pub = self.create_publisher(NavPath, "/slam/path", 10)
        self.tf_broadcaster = TransformBroadcaster(self)

        # Subscribe to /recording/info with transient_local + reliable QoS
        info_qos = QoSProfile(
            durability=DurabilityPolicy.TRANSIENT_LOCAL,
            reliability=ReliabilityPolicy.RELIABLE,
            history=HistoryPolicy.KEEP_LAST,
            depth=1,
        )
        self.create_subscription(String, "/recording/info", self._on_info, info_qos)

        # Peek at first camera frame to obtain exact image width/height
        self.image_sub = self.create_subscription(
            Image, "/camera/image_raw", self._on_image, 20
        )

        # Adapt OpenVINS outputs to docs/backend-interface.md
        self.create_subscription(
            PoseWithCovarianceStamped, "/ov_msckf/poseimu", self._on_ov_pose, 50
        )
        self.create_subscription(
            PointCloud2, "/ov_msckf/points_msckf", self._on_ov_points, 10
        )
        self.create_subscription(NavPath, "/ov_msckf/pathimu", self._on_ov_path, 10)

        self.get_logger().info(
            "OpenVINS wrapper ready; waiting for /recording/info and /camera/image_raw..."
        )

    def _on_info(self, msg: String) -> None:
        if self._recording is not None:
            return
        parsed = yaml.safe_load(msg.data)
        if not isinstance(parsed, dict):
            self.get_logger().error("Invalid /recording/info YAML payload.")
            return
        self._recording = parsed
        self.get_logger().info("Received /recording/info.")
        self._maybe_start_openvins()

    def _on_image(self, msg: Image) -> None:
        if self._image_size is not None:
            return
        self._image_size = (int(msg.width), int(msg.height))
        self.get_logger().info(
            f"Detected image resolution: {msg.width}x{msg.height} ({msg.encoding})."
        )
        self.destroy_subscription(self.image_sub)
        self._maybe_start_openvins()

    def _maybe_start_openvins(self) -> None:
        if self._ov_proc is not None:
            return
        if self._recording is None or self._image_size is None:
            return

        if "imu" not in self._recording:
            self.get_logger().error(
                "Dataset has no 'imu' section in recording.yaml; "
                "OpenVINS requires IMU data and cannot start."
            )
            return

        width, height = self._image_size
        result = generate_openvins_configs(
            self._recording, width, height, self.config_dir
        )
        self._t_imu_camera = result.t_imu_camera
        for warning in result.warnings:
            self.get_logger().warn(warning)

        cmd = [
            "ros2",
            "run",
            "ov_msckf",
            "run_subscribe_msckf",
            "--ros-args",
            "-p",
            f"config_path:={result.estimator_config_path}",
            # OpenVINS stamps these transforms with the wall clock, not the
            # recording's; the wrapper publishes world -> camera itself.
            "-p",
            "publish_global_to_imu_tf:=false",
            "-p",
            "publish_calibration_tf:=false",
            "-r",
            "__ns:=/ov_msckf",
        ]
        self.get_logger().info(f"Starting OpenVINS: {' '.join(cmd)}")
        self._ov_proc = subprocess.Popen(cmd)
        self.create_timer(1.0, self._check_openvins)

    def _check_openvins(self) -> None:
        if self._ov_proc is None or self._ov_exit_reported:
            return
        code = self._ov_proc.poll()
        if code is not None:
            self._ov_exit_reported = True
            self.get_logger().error(f"OpenVINS exited with code {code}.")

    def _on_ov_pose(self, msg: PoseWithCovarianceStamped) -> None:
        if self._t_imu_camera is None:
            return

        p_imu = msg.pose.pose.position
        q_imu = msg.pose.pose.orientation
        pos_cam, quat_cam = transform_imu_pose_to_camera(
            (p_imu.x, p_imu.y, p_imu.z),
            (q_imu.x, q_imu.y, q_imu.z, q_imu.w),
            self._t_imu_camera,
        )

        stamp = msg.header.stamp
        if self._last_pose_stamp is not None and (stamp.sec, stamp.nanosec) <= (
            self._last_pose_stamp.sec,
            self._last_pose_stamp.nanosec,
        ):
            return  # the interface promises increasing stamps
        self._last_pose_stamp = stamp

        out = PoseStamped()
        out.header.stamp = stamp
        out.header.frame_id = "world"
        out.pose.position.x, out.pose.position.y, out.pose.position.z = pos_cam
        (
            out.pose.orientation.x,
            out.pose.orientation.y,
            out.pose.orientation.z,
            out.pose.orientation.w,
        ) = quat_cam
        self.pose_pub.publish(out)

        tf = TransformStamped()
        tf.header = out.header
        tf.child_frame_id = "camera"
        tf.transform.translation.x, tf.transform.translation.y, tf.transform.translation.z = pos_cam
        tf.transform.rotation = out.pose.orientation
        self.tf_broadcaster.sendTransform(tf)

    def _on_ov_points(self, msg: PointCloud2) -> None:
        if self._last_pose_stamp is None:
            return
        msg.header.stamp = self._last_pose_stamp
        msg.header.frame_id = "world"
        self.landmarks_pub.publish(msg)

    def _on_ov_path(self, msg: NavPath) -> None:
        if self._last_pose_stamp is None:
            return
        msg.header.stamp = self._last_pose_stamp
        msg.header.frame_id = "world"
        for pose in msg.poses:
            pose.header.frame_id = "world"
        self.path_pub.publish(msg)

    def shutdown(self) -> None:
        if self._ov_proc is not None and self._ov_proc.poll() is None:
            self.get_logger().info("Terminating OpenVINS process...")
            self._ov_proc.terminate()
            try:
                self._ov_proc.wait(timeout=5.0)
            except subprocess.TimeoutExpired:
                self._ov_proc.kill()


def main(args: list[str] | None = None) -> None:
    rclpy.init(args=args)
    node = OpenVinsWrapperNode()
    try:
        rclpy.spin(node)
    except KeyboardInterrupt:
        pass
    finally:
        node.shutdown()
        node.destroy_node()
        if rclpy.ok():
            rclpy.shutdown()


if __name__ == "__main__":
    main()
