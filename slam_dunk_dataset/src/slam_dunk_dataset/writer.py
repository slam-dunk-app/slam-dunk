"""Write a dataset: a rosbag2 plus recording.yaml. See docs/dataset-format.md."""

from __future__ import annotations

import copy
import shutil
import tempfile
from pathlib import Path
from typing import Any

import numpy as np
from rosbags.rosbag2 import CompressionFormat, CompressionMode, StoragePlugin, Writer
from rosbags.serde import SerdeError
from rosbags.typesys import Stores, get_types_from_msg, get_typestore
from ruamel.yaml import YAML
from ruamel.yaml.comments import CommentedSeq

from slam_dunk_dataset.format import (
    BAG_DIR,
    BAROMETER_FRAME_ID,
    CAMERA_FRAME_ID,
    COMPRESSED_IMAGE_MSGTYPE,
    COMPRESSED_IMAGE_TOPIC,
    FORMAT_NAME,
    FORMAT_VERSION,
    FRAME_METADATA_MSG,
    FRAME_METADATA_MSGTYPE,
    LEGACY_FRAME_METADATA_MSGTYPE,
    FRAME_METADATA_TOPIC,
    GPS_FRAME_ID,
    GPS_MSGTYPE,
    GPS_TOPIC,
    IMAGE_ENCODING,
    IMAGE_MSGTYPE,
    IMAGE_TOPIC,
    IMU_FRAME_ID,
    IMU_MSGTYPE,
    IMU_TOPIC,
    JPEG_FORMAT,
    MAG_BIAS_TOPIC,
    MAG_MSGTYPE,
    MAG_TOPIC,
    METADATA_FILE,
    PRESSURE_MSGTYPE,
    PRESSURE_TOPIC,
)
from slam_dunk_dataset.jpeg import encode_jpeg, jpeg_problem
from slam_dunk_dataset.recording import RecordingError, validate_recording

# Standard messages are identical across ROS 2 releases; add our own type.
TYPESTORE = get_typestore(Stores.ROS2_HUMBLE)
TYPESTORE.register(get_types_from_msg(FRAME_METADATA_MSG, FRAME_METADATA_MSGTYPE))
# Older recordings name the same message differently (see format.py).
TYPESTORE.register(get_types_from_msg(FRAME_METADATA_MSG, LEGACY_FRAME_METADATA_MSGTYPE))

_Time = TYPESTORE.types["builtin_interfaces/msg/Time"]
_Header = TYPESTORE.types["std_msgs/msg/Header"]
_Image = TYPESTORE.types[IMAGE_MSGTYPE]
_CompressedImage = TYPESTORE.types[COMPRESSED_IMAGE_MSGTYPE]
_Imu = TYPESTORE.types[IMU_MSGTYPE]
_Vector3 = TYPESTORE.types["geometry_msgs/msg/Vector3"]
_Quaternion = TYPESTORE.types["geometry_msgs/msg/Quaternion"]
_FrameMetadata = TYPESTORE.types[FRAME_METADATA_MSGTYPE]
# Frame metadata as format versions 2 and 3 wrote it: without post_raw_gain, the
# last field. Read by read_frame_metadata.
_V3_FRAME_METADATA_MSGTYPE = "slam_dunk_dataset/msg/FrameMetadataV3"
TYPESTORE.register(
    get_types_from_msg(
        "".join(line for line in FRAME_METADATA_MSG.splitlines(keepends=True) if "post_raw_gain" not in line),
        _V3_FRAME_METADATA_MSGTYPE,
    )
)
_NavSatFix = TYPESTORE.types[GPS_MSGTYPE]
_NavSatStatus = TYPESTORE.types["sensor_msgs/msg/NavSatStatus"]
_MagneticField = TYPESTORE.types[MAG_MSGTYPE]
_FluidPressure = TYPESTORE.types[PRESSURE_MSGTYPE]

# Covariances are unknown (zeros). orientation_covariance[0] = -1 marks the
# orientation as not provided, per the sensor_msgs/Imu convention.
_ZERO_COV = np.zeros(9, dtype=np.float64)
_NO_ORIENTATION_COV = np.array([-1.0] + [0.0] * 8, dtype=np.float64)
_NAN = float("nan")


def _inline_number_lists(node: Any) -> Any:
    """Write lists of plain values on one line ([1, 2, 3]), everything else
    as indented blocks, for a readable recording.yaml."""
    if isinstance(node, dict):
        return {k: _inline_number_lists(v) for k, v in node.items()}
    if isinstance(node, list):
        items = [_inline_number_lists(v) for v in node]
        seq = CommentedSeq(items)
        if all(not isinstance(v, (dict, list)) for v in node):
            seq.fa.set_flow_style()
        return seq
    return node


def _header(t_ns: int, frame_id: str) -> Any:
    sec, nanosec = divmod(int(t_ns), 1_000_000_000)
    return _Header(stamp=_Time(sec=sec, nanosec=nanosec), frame_id=frame_id)


def _magnetic_field(t_ns: int, v: Any) -> Any:
    return _MagneticField(
        header=_header(t_ns, IMU_FRAME_ID),
        magnetic_field=_Vector3(x=float(v[0]), y=float(v[1]), z=float(v[2])),
        magnetic_field_covariance=_ZERO_COV,
    )


class DatasetWriter:
    """Writes one dataset directory.

    `recording` is the content of recording.yaml without `format` and
    `format_version`. Topics appear in the bag only if something was written
    to them. Write messages in timestamp order across all topics.

    Everything is written to a temporary directory next to `out_dir` and moved
    into place when the block ends without error, so an existing dataset (with
    overwrite=True) survives a failed conversion.

    With `jpeg_quality` (1-100), images are stored as JPEG on
    /camera/image_raw/compressed, and recording.yaml says the quality
    (camera.jpeg_quality). Without, they are stored as they are on
    /camera/image_raw.

    Usage::

        with DatasetWriter(out_dir, {"camera": {"facing": "back"}}) as w:
            w.add_imu(t_ns, gyro_xyz, accel_xyz)
            w.add_image(t_ns, gray_image)
            w.add_frame_metadata(t_ns, exposure_time_s=0.01)
            w.add_magnetic_field(t_ns, field_xyz, bias_xyz)
            w.add_pressure(t_ns, pascal)
    """

    def __init__(
        self,
        out_dir: Path | str,
        recording: dict[str, Any],
        *,
        overwrite: bool = False,
        jpeg_quality: int | None = None,
    ) -> None:
        self.out_dir = Path(out_dir)
        self.overwrite = overwrite
        self.recording = copy.deepcopy(recording)
        self.jpeg_quality = jpeg_quality
        given = self.recording.get("camera", {}).get("jpeg_quality")
        if jpeg_quality is None and given is not None:
            raise RecordingError(
                "camera.jpeg_quality is only for JPEG images (pass jpeg_quality)"
            )
        if jpeg_quality is not None:
            if given is not None and given != jpeg_quality:
                raise RecordingError(
                    f"camera.jpeg_quality is {given}, but the images are written "
                    f"with quality {jpeg_quality}"
                )
            self.recording.setdefault("camera", {})["jpeg_quality"] = jpeg_quality
        # Validate now, before any data is written.
        problems = validate_recording(self._document())
        if problems:
            raise RecordingError("; ".join(problems))
        if self.out_dir.exists() and not overwrite:
            raise FileExistsError(
                f"{self.out_dir} already exists (pass overwrite=True to replace it)"
            )
        self.out_dir.parent.mkdir(parents=True, exist_ok=True)
        self._tmp_dir = Path(
            tempfile.mkdtemp(prefix=f".{self.out_dir.name}.", dir=self.out_dir.parent)
        )
        self._writer = Writer(
            self._tmp_dir / BAG_DIR, version=8, storage_plugin=StoragePlugin.MCAP
        )
        self._writer.set_compression(CompressionMode.STORAGE, CompressionFormat.ZSTD)
        self._conns: dict[str, Any] = {}
        self.counts: dict[str, int] = {}
        self.image_size: tuple[int, int] | None = None  # (width, height)

    def __enter__(self) -> DatasetWriter:
        self._writer.open()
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

    def _write(self, topic: str, msgtype: str, t_ns: int, msg: Any) -> None:
        self._write_serialized(topic, msgtype, t_ns, TYPESTORE.serialize_cdr(msg, msgtype))

    def _write_serialized(self, topic: str, msgtype: str, t_ns: int, raw: bytes) -> None:
        """Write a message that is serialized already (CDR)."""
        conn = self._conns.get(topic)
        if conn is None:
            conn = self._writer.add_connection(topic, msgtype, typestore=TYPESTORE)
            self._conns[topic] = conn
        self._writer.write(conn, int(t_ns), raw)
        self.counts[topic] = self.counts.get(topic, 0) + 1

    def _copy(self, source: Any, t_ns: int, raw: bytes) -> None:
        """Write a message read from another bag, on a connection like its
        own: same type, message definition, hash and QoS, also for types this
        package doesn't know (e.g. a recorder's own topic)."""
        conn = self._conns.get(source.topic)
        if conn is None:
            msgdef = getattr(source.msgdef, "data", None) or None
            ext = source.ext
            if msgdef is None:
                conn = self._writer.add_connection(source.topic, source.msgtype, typestore=TYPESTORE)
            else:
                conn = self._writer.add_connection(
                    source.topic,
                    source.msgtype,
                    msgdef=msgdef,
                    rihs01=source.digest or None,
                    serialization_format=getattr(ext, "serialization_format", "cdr"),
                    offered_qos_profiles=getattr(ext, "offered_qos_profiles", ()),
                )
            self._conns[source.topic] = conn
        self._writer.write(conn, int(t_ns), raw)
        self.counts[source.topic] = self.counts.get(source.topic, 0) + 1

    @property
    def image_topic(self) -> str:
        """The topic images go to: /camera/image_raw, or its compressed
        variant with `jpeg_quality`."""
        return IMAGE_TOPIC if self.jpeg_quality is None else COMPRESSED_IMAGE_TOPIC

    def _image_size(self, width: int, height: int) -> None:
        if self.image_size is None:
            self.image_size = (width, height)
        elif self.image_size != (width, height):
            raise ValueError(
                f"image size changed from {self.image_size} to {(width, height)}"
            )

    def add_image(self, t_ns: int, gray: np.ndarray) -> None:
        """Add one 8-bit grayscale image (height x width), as JPEG with
        `jpeg_quality`."""
        if gray.dtype != np.uint8 or gray.ndim != 2:
            raise ValueError("expected a 2-D uint8 grayscale image")
        if self.jpeg_quality is not None:
            self.add_jpeg(t_ns, encode_jpeg(gray, self.jpeg_quality))
            return
        height, width = gray.shape
        self._image_size(width, height)
        msg = _Image(
            header=_header(t_ns, CAMERA_FRAME_ID),
            height=height,
            width=width,
            encoding=IMAGE_ENCODING,
            is_bigendian=0,
            step=width,
            data=np.ascontiguousarray(gray).reshape(-1),
        )
        self._write(IMAGE_TOPIC, IMAGE_MSGTYPE, t_ns, msg)

    def add_jpeg(self, t_ns: int, data: bytes) -> None:
        """Add one image that is a JPEG already, e.g. from a recorder that
        stores JPEGs. Only with `jpeg_quality`, which should be the quality it
        was encoded with."""
        if self.jpeg_quality is None:
            raise ValueError("JPEG images need a DatasetWriter with jpeg_quality")
        info, problem = jpeg_problem(data)
        if problem is not None:
            raise ValueError(f"not a valid dataset image: {problem}")
        assert info is not None
        self._image_size(info.width, info.height)
        msg = _CompressedImage(
            header=_header(t_ns, CAMERA_FRAME_ID),
            format=JPEG_FORMAT,
            data=np.frombuffer(data, dtype=np.uint8),
        )
        self._write(COMPRESSED_IMAGE_TOPIC, COMPRESSED_IMAGE_MSGTYPE, t_ns, msg)

    def add_imu(self, t_ns: int, gyro: Any, accel: Any) -> None:
        """Add one IMU sample: gyro in rad/s, accel in m/s^2, IMU axes."""
        msg = _Imu(
            header=_header(t_ns, IMU_FRAME_ID),
            orientation=_Quaternion(x=0.0, y=0.0, z=0.0, w=1.0),
            orientation_covariance=_NO_ORIENTATION_COV,
            angular_velocity=_Vector3(x=float(gyro[0]), y=float(gyro[1]), z=float(gyro[2])),
            angular_velocity_covariance=_ZERO_COV,
            linear_acceleration=_Vector3(
                x=float(accel[0]), y=float(accel[1]), z=float(accel[2])
            ),
            linear_acceleration_covariance=_ZERO_COV,
        )
        self._write(IMU_TOPIC, IMU_MSGTYPE, t_ns, msg)

    def add_frame_metadata(
        self,
        t_ns: int,
        *,
        exposure_time_s: float = _NAN,
        rolling_shutter_readout_s: float = _NAN,
        iso: float = _NAN,
        focus_distance_diopters: float = _NAN,
        post_raw_gain: float = _NAN,
    ) -> None:
        """Add the metadata of the image with timestamp t_ns. Unknown: NaN."""
        msg = _FrameMetadata(
            header=_header(t_ns, CAMERA_FRAME_ID),
            exposure_time_s=float(exposure_time_s),
            rolling_shutter_readout_s=float(rolling_shutter_readout_s),
            iso=float(iso),
            focus_distance_diopters=float(focus_distance_diopters),
            post_raw_gain=float(post_raw_gain),
        )
        self._write(FRAME_METADATA_TOPIC, FRAME_METADATA_MSGTYPE, t_ns, msg)

    def add_frame_metadata_message(self, t_ns: int, msg: Any) -> None:
        """Add frame metadata as read_frame_metadata returns it."""
        self._write(FRAME_METADATA_TOPIC, FRAME_METADATA_MSGTYPE, t_ns, msg)

    def add_gps(
        self,
        t_ns: int,
        latitude: float,
        longitude: float,
        altitude: float = _NAN,
        *,
        status: int = 0,
        service: int = 0,
        position_covariance: Any = None,
    ) -> None:
        """Add one GPS fix (degrees, metres above the WGS84 ellipsoid).

        status: NavSatStatus (-1 no fix, 0 fix, 1 SBAS, 2 GBAS).
        service: NavSatStatus bitmask of the satellite systems used (1 GPS,
            2 GLONASS, 4 COMPASS, 8 GALILEO); 0 if unknown, e.g. for a
            network-based location.
        position_covariance: 3x3 in m^2 (east, north, up), or None if unknown.
        """
        cov = (
            np.zeros(9)
            if position_covariance is None
            else np.asarray(position_covariance, dtype=np.float64).reshape(9)
        )
        msg = _NavSatFix(
            header=_header(t_ns, GPS_FRAME_ID),
            status=_NavSatStatus(status=int(status), service=int(service)),
            latitude=float(latitude),
            longitude=float(longitude),
            altitude=float(altitude),
            position_covariance=cov,
            position_covariance_type=0 if position_covariance is None else 3,
        )
        self._write(GPS_TOPIC, GPS_MSGTYPE, t_ns, msg)

    def add_magnetic_field(self, t_ns: int, field: Any, bias: Any = None) -> None:
        """Add one magnetometer sample: field in tesla, IMU axes.

        bias: the platform's estimate of the phone's own field (hard-iron
            bias) at this time, in tesla, or None. Only for raw values
            (magnetometer.bias_corrected false); written to /imu/mag_bias
            with the same stamp.
        """
        self._write(MAG_TOPIC, MAG_MSGTYPE, t_ns, _magnetic_field(t_ns, field))
        if bias is not None:
            self._write(MAG_BIAS_TOPIC, MAG_MSGTYPE, t_ns, _magnetic_field(t_ns, bias))

    def add_pressure(self, t_ns: int, pascal: float) -> None:
        """Add one barometer sample: air pressure in pascal."""
        msg = _FluidPressure(
            header=_header(t_ns, BAROMETER_FRAME_ID),
            fluid_pressure=float(pascal),
            variance=0.0,
        )
        self._write(PRESSURE_TOPIC, PRESSURE_MSGTYPE, t_ns, msg)

    def _document(self) -> dict[str, Any]:
        return {
            "format": FORMAT_NAME,
            "format_version": FORMAT_VERSION,
            **copy.deepcopy(self.recording),
        }

    def _write_metadata(self) -> None:
        yaml = YAML()
        yaml.default_flow_style = False
        with open(self._tmp_dir / METADATA_FILE, "w") as f:
            yaml.dump(_inline_number_lists(self._document()), f)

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


def read_frame_metadata(raw: bytes) -> Any:
    """Deserialize a /camera/frame_metadata message, also one from before format
    version 4, which has no post_raw_gain: it reads as unknown (NaN)."""
    try:
        return TYPESTORE.deserialize_cdr(raw, FRAME_METADATA_MSGTYPE)
    except SerdeError:
        old = TYPESTORE.deserialize_cdr(raw, _V3_FRAME_METADATA_MSGTYPE)
        return _FrameMetadata(
            header=old.header,
            exposure_time_s=old.exposure_time_s,
            rolling_shutter_readout_s=old.rolling_shutter_readout_s,
            iso=old.iso,
            focus_distance_diopters=old.focus_distance_diopters,
            post_raw_gain=_NAN,
        )
