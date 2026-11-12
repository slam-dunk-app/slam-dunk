"""The project's camera + IMU dataset format: a rosbag2 plus a metadata file."""

from vamr_dataset.format import (
    BAG_DIR,
    FORMAT_NAME,
    FORMAT_VERSION,
    IMAGE_TOPIC,
    IMU_TOPIC,
    METADATA_FILE,
)
from vamr_dataset.writer import DatasetWriter

__all__ = [
    "BAG_DIR",
    "FORMAT_NAME",
    "FORMAT_VERSION",
    "IMAGE_TOPIC",
    "IMU_TOPIC",
    "METADATA_FILE",
    "DatasetWriter",
]
