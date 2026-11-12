"""Constants that define the dataset format. See docs/dataset-format.md."""

FORMAT_NAME = "vamr-dataset"
FORMAT_VERSION = 1

METADATA_FILE = "recording.yaml"
BAG_DIR = "bag"

IMAGE_TOPIC = "/camera/image_raw"
IMU_TOPIC = "/imu/data_raw"
IMAGE_MSGTYPE = "sensor_msgs/msg/Image"
IMU_MSGTYPE = "sensor_msgs/msg/Imu"

CAMERA_FRAME_ID = "camera"
IMU_FRAME_ID = "imu"
IMAGE_ENCODING = "mono8"
