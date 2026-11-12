"""Constants of the dataset format. See docs/dataset-format.md."""

from importlib.resources import files

FORMAT_NAME = "vamr-dataset"
FORMAT_VERSION = 2

METADATA_FILE = "recording.yaml"
BAG_DIR = "bag"

IMAGE_TOPIC = "/camera/image_raw"
IMU_TOPIC = "/imu/data_raw"
FRAME_METADATA_TOPIC = "/camera/frame_metadata"
GPS_TOPIC = "/gps/fix"

IMAGE_MSGTYPE = "sensor_msgs/msg/Image"
IMU_MSGTYPE = "sensor_msgs/msg/Imu"
FRAME_METADATA_MSGTYPE = "vamr_msgs/msg/FrameMetadata"
GPS_MSGTYPE = "sensor_msgs/msg/NavSatFix"

TOPIC_TYPES = {
    IMAGE_TOPIC: IMAGE_MSGTYPE,
    IMU_TOPIC: IMU_MSGTYPE,
    FRAME_METADATA_TOPIC: FRAME_METADATA_MSGTYPE,
    GPS_TOPIC: GPS_MSGTYPE,
}

CAMERA_FRAME_ID = "camera"
IMU_FRAME_ID = "imu"
GPS_FRAME_ID = "gps"
IMAGE_ENCODING = "mono8"

# Copy of vamr_msgs/msg/FrameMetadata.msg (a test checks they match), so the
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
"""


def recording_schema() -> str:
    """The JSON Schema of recording.yaml, as text."""
    return files("vamr_dataset").joinpath("recording.schema.json").read_text()
