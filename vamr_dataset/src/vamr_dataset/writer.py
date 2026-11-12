"""Write a dataset: a rosbag2 with camera and IMU topics plus recording.yaml."""

from __future__ import annotations

import shutil
import tempfile
from pathlib import Path
from typing import Any

import numpy as np
from rosbags.rosbag2 import StoragePlugin, Writer
from rosbags.typesys import Stores, get_typestore
from ruamel.yaml import YAML

from vamr_dataset.format import (
    BAG_DIR,
    CAMERA_FRAME_ID,
    FORMAT_NAME,
    FORMAT_VERSION,
    IMAGE_ENCODING,
    IMAGE_MSGTYPE,
    IMAGE_TOPIC,
    IMU_FRAME_ID,
    IMU_MSGTYPE,
    IMU_TOPIC,
    METADATA_FILE,
)

# sensor_msgs/Image and sensor_msgs/Imu are identical across ROS 2 releases.
TYPESTORE = get_typestore(Stores.ROS2_HUMBLE)

_Time = TYPESTORE.types["builtin_interfaces/msg/Time"]
_Header = TYPESTORE.types["std_msgs/msg/Header"]
_Image = TYPESTORE.types[IMAGE_MSGTYPE]
_Imu = TYPESTORE.types[IMU_MSGTYPE]
_Vector3 = TYPESTORE.types["geometry_msgs/msg/Vector3"]
_Quaternion = TYPESTORE.types["geometry_msgs/msg/Quaternion"]

# Covariances are unknown (all zeros). orientation_covariance[0] = -1 marks
# the orientation as not provided, per the sensor_msgs/Imu convention.
_ZERO_COV = np.zeros(9, dtype=np.float64)
_NO_ORIENTATION_COV = np.array([-1.0] + [0.0] * 8, dtype=np.float64)


def _header(t_ns: int, frame_id: str) -> Any:
    sec, nanosec = divmod(int(t_ns), 1_000_000_000)
    return _Header(stamp=_Time(sec=sec, nanosec=nanosec), frame_id=frame_id)


class DatasetWriter:
    """Writes one dataset directory.

    Messages are stamped with the sensor timestamp, both in the message header
    and as the bag's receive time. Write them in increasing time order across
    both topics so that tools replaying the bag see the true interleaving.

    Usage::

        with DatasetWriter(out_dir, metadata) as w:
            w.add_imu(t_ns, gyro_xyz, accel_xyz)
            w.add_image(t_ns, gray_image)
    """

    def __init__(
        self,
        out_dir: Path | str,
        metadata: dict[str, Any],
        *,
        overwrite: bool = False,
    ) -> None:
        self.out_dir = Path(out_dir)
        self.metadata = metadata
        self.overwrite = overwrite
        if self.out_dir.exists() and not overwrite:
            raise FileExistsError(
                f"{self.out_dir} already exists (pass overwrite=True to replace it)"
            )
        # Write into a temporary sibling and only move it into place once
        # complete, so an existing dataset survives a failed conversion.
        self.out_dir.parent.mkdir(parents=True, exist_ok=True)
        self._tmp_dir = Path(
            tempfile.mkdtemp(prefix=f".{self.out_dir.name}.", dir=self.out_dir.parent)
        )
        self._writer = Writer(
            self._tmp_dir / BAG_DIR, version=8, storage_plugin=StoragePlugin.MCAP
        )
        self._image_conn = None
        self._imu_conn = None
        self.image_count = 0
        self.imu_count = 0
        self.image_size: tuple[int, int] | None = None  # (width, height)

    def __enter__(self) -> DatasetWriter:
        self._writer.open()
        self._image_conn = self._writer.add_connection(
            IMAGE_TOPIC, IMAGE_MSGTYPE, typestore=TYPESTORE
        )
        self._imu_conn = self._writer.add_connection(
            IMU_TOPIC, IMU_MSGTYPE, typestore=TYPESTORE
        )
        return self

    def __exit__(self, exc_type, exc, tb) -> None:
        try:
            self._writer.close()
            if exc_type is None:
                self._write_metadata()
                self._move_into_place()
        finally:
            # Leaves nothing behind on failure; a no-op after a successful move.
            shutil.rmtree(self._tmp_dir, ignore_errors=True)

    def _move_into_place(self) -> None:
        if not self.out_dir.exists():
            self._tmp_dir.rename(self.out_dir)
            return
        if not self.overwrite:
            raise FileExistsError(f"{self.out_dir} appeared while writing")
        backup = Path(
            tempfile.mkdtemp(prefix=f".{self.out_dir.name}.old.", dir=self.out_dir.parent)
        )
        backup.rmdir()
        self.out_dir.rename(backup)
        try:
            self._tmp_dir.rename(self.out_dir)
        except BaseException:
            backup.rename(self.out_dir)
            raise
        shutil.rmtree(backup, ignore_errors=True)

    def add_image(self, t_ns: int, gray: np.ndarray) -> None:
        """Add one 8-bit grayscale frame (height x width)."""
        if gray.dtype != np.uint8 or gray.ndim != 2:
            raise ValueError("expected a 2-D uint8 grayscale image")
        height, width = gray.shape
        if self.image_size is None:
            self.image_size = (width, height)
        elif self.image_size != (width, height):
            raise ValueError(
                f"image size changed from {self.image_size} to {(width, height)}"
            )
        msg = _Image(
            header=_header(t_ns, CAMERA_FRAME_ID),
            height=height,
            width=width,
            encoding=IMAGE_ENCODING,
            is_bigendian=0,
            step=width,
            data=np.ascontiguousarray(gray).reshape(-1),
        )
        self._writer.write(
            self._image_conn, int(t_ns), TYPESTORE.serialize_cdr(msg, IMAGE_MSGTYPE)
        )
        self.image_count += 1

    def add_imu(self, t_ns: int, gyro: Any, accel: Any) -> None:
        """Add one IMU sample: gyro in rad/s, accel in m/s^2, sensor axes."""
        msg = _Imu(
            header=_header(t_ns, IMU_FRAME_ID),
            orientation=_Quaternion(x=0.0, y=0.0, z=0.0, w=1.0),
            orientation_covariance=_NO_ORIENTATION_COV,
            angular_velocity=_Vector3(
                x=float(gyro[0]), y=float(gyro[1]), z=float(gyro[2])
            ),
            angular_velocity_covariance=_ZERO_COV,
            linear_acceleration=_Vector3(
                x=float(accel[0]), y=float(accel[1]), z=float(accel[2])
            ),
            linear_acceleration_covariance=_ZERO_COV,
        )
        self._writer.write(
            self._imu_conn, int(t_ns), TYPESTORE.serialize_cdr(msg, IMU_MSGTYPE)
        )
        self.imu_count += 1

    def _write_metadata(self) -> None:
        doc: dict[str, Any] = {
            "format": FORMAT_NAME,
            "format_version": FORMAT_VERSION,
        }
        if self.image_size is not None:
            doc["image_size"] = {
                "width": self.image_size[0],
                "height": self.image_size[1],
            }
        doc.update(self.metadata)
        yaml = YAML()
        yaml.default_flow_style = False
        with open(self._tmp_dir / METADATA_FILE, "w") as f:
            yaml.dump(doc, f)
