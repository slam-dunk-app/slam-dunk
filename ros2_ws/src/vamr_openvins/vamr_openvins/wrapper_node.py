"""ROS 2 wrapper for OpenVINS implementing docs/backend-interface.md."""

from __future__ import annotations

import ctypes
import json
import signal
import subprocess
import sys
import time
from pathlib import Path
from typing import Any

import numpy as np
import rclpy
from ament_index_python.packages import get_package_prefix
import yaml
from geometry_msgs.msg import PoseStamped, TransformStamped
from nav_msgs.msg import Odometry
from nav_msgs.msg import Path as NavPath
from rclpy.node import Node
from rclpy.qos import DurabilityPolicy, HistoryPolicy, QoSProfile, ReliabilityPolicy
from sensor_msgs.msg import Image, PointCloud, PointCloud2, PointField
from std_msgs.msg import String
from tf2_ros import TransformBroadcaster
from vamr_msgs.msg import Features

from vamr_openvins.config_gen import generate_openvins_configs
from vamr_openvins.outputs import (
    LANDMARK_FIELDS,
    LANDMARK_POINT_STEP,
    camera_pose,
    pack_landmarks,
    pose_matrix,
    split_loop_feats,
)
from vamr_openvins.transforms import rot_to_quat

# With exit_when_done: the input has ended and OpenVINS has published nothing for
# this long, so it has processed everything it was sent.
IDLE_S = 3.0
# With exit_when_done: give up this long after the input ended if OpenVINS is
# still publishing (it can't keep up and the output would be incomplete).
MAX_DRAIN_S = 120.0

# /slam/path (for Lichtblick) is republished at most this often; it grows with
# the run, so it isn't sent with every pose.
PATH_PERIOD_S = 0.5

_POINT_FIELD_TYPES = {"float32": PointField.FLOAT32, "uint32": PointField.UINT32}


def _stamp_key(stamp: Any) -> int:
    return int(stamp.sec) * 1_000_000_000 + int(stamp.nanosec)


# prctl option: a signal for the child when its parent dies (linux/prctl.h).
PR_SET_PDEATHSIG = 1


class Done(Exception):
    """Raised from a callback to stop spinning; carries the exit code and why."""

    def __init__(self, code: int, message: str) -> None:
        super().__init__(message)
        self.code = code
        self.message = message


def _die_with_parent() -> None:
    """In the child, before it starts: have the kernel stop it if the wrapper dies,
    however the wrapper ends (Linux only; elsewhere shutdown() has to do)."""
    try:
        libc = ctypes.CDLL("libc.so.6", use_errno=True)
        libc.prctl(PR_SET_PDEATHSIG, signal.SIGTERM)
    except OSError:
        pass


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
        # OpenVINS's IMU poses (loop_pose) and IMU-camera estimates
        # (loop_extrinsic) per image stamp, until both have arrived: they come on
        # separate topics, in no guaranteed order.
        self._imu_poses: dict[int, Odometry] = {}
        self._extrinsics: dict[int, np.ndarray] = {}
        self._latest_extrinsic: np.ndarray | None = None
        self._last_pose_key = -1
        self._pose_count = 0
        self._path = NavPath()
        self._path.header.frame_id = "world"
        self._path_published = 0.0

        # Exit once the input has ended and OpenVINS has processed it, so that a
        # recorded run is complete when the launch shuts down.
        self.declare_parameter("exit_when_done", False)
        # If set, where to write whether the run is complete (see write_result).
        self.declare_parameter("result_file", "")
        self._input_seen = False
        self._input_end: float | None = None
        self._last_output = time.monotonic()
        if self.get_parameter("exit_when_done").get_parameter_value().bool_value:
            self.create_timer(0.5, self._check_done)

        # Output publishers per docs/backend-interface.md
        self.pose_pub = self.create_publisher(PoseStamped, "/slam/pose", 50)
        self.features_pub = self.create_publisher(Features, "/slam/features", 50)
        self.landmarks_pub = self.create_publisher(PointCloud2, "/slam/landmarks", 50)
        # Not part of the interface: the trajectory so far, for Lichtblick.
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

        # OpenVINS's per-image outputs (see outputs.py); OpenVINS only publishes
        # them while someone subscribes.
        self.create_subscription(Odometry, "/ov_msckf/loop_pose", self._on_loop_pose, 50)
        self.create_subscription(
            Odometry, "/ov_msckf/loop_extrinsic", self._on_loop_extrinsic, 50
        )
        self.create_subscription(PointCloud, "/ov_msckf/loop_feats", self._on_loop_feats, 50)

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

        # The executable itself rather than `ros2 run`, which would start it as
        # a child of its own: stopping `ros2 run` leaves OpenVINS running, still
        # subscribed to the input topics.
        executable = Path(get_package_prefix("ov_msckf")) / "lib" / "ov_msckf" / "run_subscribe_msckf"
        cmd = [
            str(executable),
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
        self._ov_proc = subprocess.Popen(cmd, preexec_fn=_die_with_parent)
        self.create_timer(1.0, self._check_openvins)

    def _check_openvins(self) -> None:
        if self._ov_proc is None or self._ov_exit_reported:
            return
        code = self._ov_proc.poll()
        if code is not None:
            self._ov_exit_reported = True
            self.get_logger().error(f"OpenVINS exited with code {code}.")
            if self.get_parameter("exit_when_done").get_parameter_value().bool_value:
                raise Done(1, f"OpenVINS crashed (exit code {code}).")

    def _check_done(self) -> None:
        now = time.monotonic()
        if self.count_publishers("/camera/image_raw") > 0:
            self._input_seen = True
            return
        if not self._input_seen:
            return
        if self._input_end is None:
            self._input_end = now
            self.get_logger().info("Input ended; waiting for OpenVINS to finish...")
        if now - self._input_end >= IDLE_S and now - self._last_output >= IDLE_S:
            if self._pose_count == 0:
                raise Done(1, "OpenVINS never initialized, so there are no poses.")
            raise Done(0, f"OpenVINS processed the whole recording ({self._pose_count} poses).")
        if now - self._input_end >= MAX_DRAIN_S:
            raise Done(
                1,
                f"OpenVINS was still busy {MAX_DRAIN_S:.0f} s after the recording ended, so "
                "its output is incomplete. Try a lower playback rate.",
            )

    def _on_loop_pose(self, msg: Odometry) -> None:
        self._last_output = time.monotonic()
        self._imu_poses[_stamp_key(msg.header.stamp)] = msg
        self._publish_poses()

    def _on_loop_extrinsic(self, msg: Odometry) -> None:
        self._last_output = time.monotonic()
        p, q = msg.pose.pose.position, msg.pose.pose.orientation
        t_imu_camera = pose_matrix((p.x, p.y, p.z), (q.x, q.y, q.z, q.w))
        key = _stamp_key(msg.header.stamp)
        self._extrinsics[key] = t_imu_camera
        self._latest_extrinsic = t_imu_camera
        self._publish_poses()

    def _publish_poses(self) -> None:
        """Publish each IMU pose as a camera pose once its extrinsic has arrived.

        A pose whose extrinsic doesn't come (once a later pose or extrinsic has
        arrived) uses the latest extrinsic, or the recording's T_imu_camera.
        """
        newest = max([*self._imu_poses, *self._extrinsics], default=-1)
        for key in sorted(self._imu_poses):
            t_imu_camera = self._extrinsics.get(key)
            if t_imu_camera is None:
                if key == newest:
                    break  # its extrinsic may still come
                t_imu_camera = (
                    self._latest_extrinsic
                    if self._latest_extrinsic is not None
                    else self._t_imu_camera
                )
            msg = self._imu_poses.pop(key)
            if t_imu_camera is not None:
                self._publish_pose(key, msg, t_imu_camera)
        # Extrinsics whose pose has been published (or never comes) aren't needed.
        for key in [k for k in self._extrinsics if k <= self._last_pose_key]:
            del self._extrinsics[key]

    def _publish_pose(self, key: int, msg: Odometry, t_imu_camera: np.ndarray) -> None:
        if key <= self._last_pose_key:
            return  # the interface promises increasing stamps
        self._last_pose_key = key
        self._pose_count += 1

        p, q = msg.pose.pose.position, msg.pose.pose.orientation
        t_world_camera = camera_pose(pose_matrix((p.x, p.y, p.z), (q.x, q.y, q.z, q.w)), t_imu_camera)
        out = PoseStamped()
        out.header.stamp = msg.header.stamp
        out.header.frame_id = "world"
        out.pose.position.x, out.pose.position.y, out.pose.position.z = (
            float(v) for v in t_world_camera[:3, 3]
        )
        (
            out.pose.orientation.x,
            out.pose.orientation.y,
            out.pose.orientation.z,
            out.pose.orientation.w,
        ) = rot_to_quat(t_world_camera[:3, :3])
        self.pose_pub.publish(out)

        tf = TransformStamped()
        tf.header = out.header
        tf.child_frame_id = "camera"
        tf.transform.translation.x = out.pose.position.x
        tf.transform.translation.y = out.pose.position.y
        tf.transform.translation.z = out.pose.position.z
        tf.transform.rotation = out.pose.orientation
        self.tf_broadcaster.sendTransform(tf)

        self._path.poses.append(out)
        now = time.monotonic()
        if now - self._path_published >= PATH_PERIOD_S:
            self._path_published = now
            self._path.header.stamp = out.header.stamp
            self.path_pub.publish(self._path)

    def _on_loop_feats(self, msg: PointCloud) -> None:
        self._last_output = time.monotonic()
        ids, us, vs, landmarks = split_loop_feats(
            ((p.x, p.y, p.z) for p in msg.points), (ch.values for ch in msg.channels)
        )

        features = Features()
        features.header.stamp = msg.header.stamp
        features.header.frame_id = "camera"
        features.ids, features.u, features.v = ids, us, vs
        self.features_pub.publish(features)

        cloud = PointCloud2()
        cloud.header.stamp = msg.header.stamp
        cloud.header.frame_id = "world"
        cloud.height, cloud.width = 1, len(landmarks)
        cloud.fields = [
            PointField(name=name, offset=offset, datatype=_POINT_FIELD_TYPES[kind], count=1)
            for name, offset, kind in LANDMARK_FIELDS
        ]
        cloud.is_bigendian = False
        cloud.point_step = LANDMARK_POINT_STEP
        cloud.row_step = LANDMARK_POINT_STEP * len(landmarks)
        cloud.is_dense = True
        cloud.data = pack_landmarks(landmarks)
        self.landmarks_pub.publish(cloud)

    def write_result(self, ok: bool, message: str) -> None:
        """Write whether the run is complete, for whoever started it.

        ros2 launch exits with 0 even when a node fails, so its exit code can't
        tell; a missing file means the run didn't finish.
        """
        path = self.get_parameter("result_file").get_parameter_value().string_value
        if not path:
            return
        Path(path).parent.mkdir(parents=True, exist_ok=True)
        Path(path).write_text(
            json.dumps({"ok": ok, "message": message, "poses": self._pose_count}, indent=2) + "\n",
            encoding="utf-8",
        )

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
    code = 0
    try:
        rclpy.spin(node)
    except KeyboardInterrupt:
        pass
    except Done as done:
        code = done.code
        if code == 0:
            node.get_logger().info(done.message)
        else:
            node.get_logger().error(done.message)
        node.write_result(code == 0, done.message)
    finally:
        node.shutdown()
        node.destroy_node()
        if rclpy.ok():
            rclpy.shutdown()
    sys.exit(code)


if __name__ == "__main__":
    main()
