"""Constants of the dataset format. See docs/dataset-format.md."""

from importlib.resources import files

FORMAT_NAME = "slam-dunk-dataset"
FORMAT_VERSION = 5
# The format's name before the project was called SLAM Dunk. Recordings made then
# are read as they are; the only other difference is LEGACY_FRAME_METADATA_MSGTYPE.
LEGACY_FORMAT_NAME = "vamr-dataset"

METADATA_FILE = "recording.yaml"
BAG_DIR = "bag"

IMAGE_TOPIC = "/camera/image_raw"
COMPRESSED_IMAGE_TOPIC = "/camera/image_raw/compressed"
IMU_TOPIC = "/imu/data_raw"
FRAME_METADATA_TOPIC = "/camera/frame_metadata"
GPS_TOPIC = "/gps/fix"
MAG_TOPIC = "/imu/mag"
MAG_BIAS_TOPIC = "/imu/mag_bias"
PRESSURE_TOPIC = "/baro/pressure"

IMAGE_MSGTYPE = "sensor_msgs/msg/Image"
COMPRESSED_IMAGE_MSGTYPE = "sensor_msgs/msg/CompressedImage"
IMU_MSGTYPE = "sensor_msgs/msg/Imu"
FRAME_METADATA_MSGTYPE = "slam_dunk_msgs/msg/FrameMetadata"
# The same message under its old package name, in recordings named LEGACY_FORMAT_NAME.
LEGACY_FRAME_METADATA_MSGTYPE = "vamr_msgs/msg/FrameMetadata"
GPS_MSGTYPE = "sensor_msgs/msg/NavSatFix"
MAG_MSGTYPE = "sensor_msgs/msg/MagneticField"
PRESSURE_MSGTYPE = "sensor_msgs/msg/FluidPressure"

TOPIC_TYPES = {
    IMAGE_TOPIC: IMAGE_MSGTYPE,
    COMPRESSED_IMAGE_TOPIC: COMPRESSED_IMAGE_MSGTYPE,
    IMU_TOPIC: IMU_MSGTYPE,
    FRAME_METADATA_TOPIC: FRAME_METADATA_MSGTYPE,
    GPS_TOPIC: GPS_MSGTYPE,
    MAG_TOPIC: MAG_MSGTYPE,
    MAG_BIAS_TOPIC: MAG_MSGTYPE,
    PRESSURE_TOPIC: PRESSURE_MSGTYPE,
}
# Types a topic may also have, in older recordings.
LEGACY_TOPIC_TYPES = {FRAME_METADATA_TOPIC: LEGACY_FRAME_METADATA_MSGTYPE}

CAMERA_FRAME_ID = "camera"
IMU_FRAME_ID = "imu"
GPS_FRAME_ID = "gps"
BAROMETER_FRAME_ID = "barometer"
IMAGE_ENCODING = "mono8"
# CompressedImage.format, as ROS's image_transport names a JPEG of a mono8 image.
JPEG_FORMAT = "mono8; jpeg compressed mono8"
# Every dataset has exactly one of the two image topics.
IMAGE_TOPICS = (IMAGE_TOPIC, COMPRESSED_IMAGE_TOPIC)

# Copy of slam_dunk_msgs/msg/FrameMetadata.msg (a test checks they match), so the
# Python tools don't need the ROS package built.
FRAME_METADATA_MSG = """\
# Per-frame camera metadata for /camera/image_raw.
# header.stamp equals the stamp of the image it describes.
# Unknown values are NaN.

std_msgs/Header header             # frame_id: camera
float64 exposure_time_s            # exposure time of this frame
float64 rolling_shutter_readout_s  # time from first to last image row
float32 iso                        # sensor sensitivity (ISO)
float32 focus_distance_diopters    # 1 / focus distance in m; 0 = infinity
float32 post_raw_gain              # gain the image processor adds after the sensor; 1 = none
"""


def recording_schema() -> str:
    """The JSON Schema of recording.yaml, as text."""
    return files("slam_dunk_dataset").joinpath("recording.schema.json").read_text()
