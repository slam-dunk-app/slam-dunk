"""Turn OpenVINS's per-image outputs into the backend interface's output topics.

OpenVINS publishes, for every image it processes and stamped with that image's
stamp (its "loop closure" topics, published when someone subscribes):

- ``loop_pose``: the IMU pose in the world at the image;
- ``loop_extrinsic``: its current estimate of the IMU-camera transform (refined
  online, see calib_cam_extrinsics);
- ``loop_feats``: every feature tracked in the image that has a 3D position:
  the position in the world, the raw (distorted) pixel coordinates and the id.

From these come /slam/pose (the camera, per image), /slam/features and
/slam/landmarks, with features and landmarks sharing ids as the interface asks.
OpenVINS's other outputs don't do: its poseimu is stamped on the IMU clock,
which OpenVINS shifts by the estimated camera-IMU time offset, so it never
carries an image's stamp.

OpenVINS writes its JPL quaternions straight into the ROS messages. Read as
ROS (Hamilton) quaternions, they give the rotation from the child frame to the
parent frame: world <- IMU for loop_pose, IMU <- camera for loop_extrinsic.

The functions here are plain Python, so they can be tested without ROS.
"""

from __future__ import annotations

import struct
from collections.abc import Iterable, Sequence

import numpy as np

from slam_dunk_openvins.transforms import quat_to_rot

# Layout of a /slam/landmarks point: x, y, z as float32, then the id as uint32.
LANDMARK_FIELDS = (("x", 0, "float32"), ("y", 4, "float32"), ("z", 8, "float32"), ("id", 12, "uint32"))
LANDMARK_POINT_STEP = 16


def pose_matrix(
    position: Sequence[float], orientation: Sequence[float]
) -> np.ndarray:
    """4x4 transform from a position (x, y, z) and a ROS quaternion (x, y, z, w)."""
    m = np.eye(4)
    m[:3, :3] = quat_to_rot(*orientation)
    m[:3, 3] = position
    return m


def camera_pose(t_world_imu: np.ndarray, t_imu_camera: np.ndarray) -> np.ndarray:
    """The camera's pose in the world, T_world_camera = T_world_imu @ T_imu_camera."""
    return t_world_imu @ t_imu_camera


def split_loop_feats(
    points: Iterable[Sequence[float]], channels: Iterable[Sequence[float]]
) -> tuple[list[int], list[float], list[float], list[tuple[float, float, float, int]]]:
    """Split loop_feats into features (ids, u, v) and landmarks (x, y, z, id).

    Each channel is [0, 0, u, v, id]. A feature with a 3D position but no
    measurement in this image has u = v = 0; it is a landmark but not a feature
    of this image.
    """
    ids: list[int] = []
    us: list[float] = []
    vs: list[float] = []
    landmarks: list[tuple[float, float, float, int]] = []
    for p, ch in zip(points, channels):
        u, v, fid = float(ch[2]), float(ch[3]), int(round(ch[4]))
        landmarks.append((float(p[0]), float(p[1]), float(p[2]), fid))
        if u == 0.0 and v == 0.0:
            continue
        ids.append(fid)
        us.append(u)
        vs.append(v)
    return ids, us, vs, landmarks


def pack_landmarks(landmarks: Sequence[tuple[float, float, float, int]]) -> bytes:
    """Little-endian point data for a /slam/landmarks PointCloud2."""
    return b"".join(struct.pack("<fffI", *p) for p in landmarks)


class PosePairer:
    """Pairs each loop_pose with the loop_extrinsic of the same image.

    OpenVINS publishes both for every image, but on separate topics, which ROS
    delivers in no guaranteed order. A pose is released, in stamp order, once
    its own extrinsic has arrived. If it hasn't after ``max_waiting`` newer
    poses, it never will (the message was lost): the pose is released with the
    latest extrinsic, and counted in ``substituted``.
    """

    def __init__(self, max_waiting: int = 10) -> None:
        self.max_waiting = max_waiting
        self._poses: dict[int, object] = {}
        self._extrinsics: dict[int, np.ndarray] = {}
        self._latest_extrinsic: np.ndarray | None = None
        self._latest_extrinsic_stamp = -1
        self._released = -1
        self.substituted = 0

    def add_pose(self, stamp: int, pose: object) -> list[tuple[int, object, np.ndarray | None]]:
        if stamp > self._released:
            self._poses[stamp] = pose
        return self._release()

    def add_extrinsic(self, stamp: int, t_imu_camera: np.ndarray) -> list[tuple[int, object, np.ndarray | None]]:
        if stamp > self._released:
            self._extrinsics[stamp] = t_imu_camera
        if stamp >= self._latest_extrinsic_stamp:
            self._latest_extrinsic, self._latest_extrinsic_stamp = t_imu_camera, stamp
        return self._release()

    def _release(self) -> list[tuple[int, object, np.ndarray | None]]:
        """(stamp, pose, T_imu_camera) for the poses that can go, in stamp order.

        T_imu_camera is None if no extrinsic has arrived at all yet.
        """
        out: list[tuple[int, object, np.ndarray | None]] = []
        while self._poses:
            stamp = min(self._poses)
            t_imu_camera = self._extrinsics.pop(stamp, None)
            if t_imu_camera is None:
                if len(self._poses) <= self.max_waiting:
                    break  # its extrinsic may still come
                t_imu_camera = self._latest_extrinsic
                self.substituted += 1
            out.append((stamp, self._poses.pop(stamp), t_imu_camera))
            self._released = stamp
        # Extrinsics of poses that have been released (or never come).
        for stamp in [s for s in self._extrinsics if s <= self._released]:
            del self._extrinsics[stamp]
        return out
