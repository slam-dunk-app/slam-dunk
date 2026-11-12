"""The project's dataset format: a rosbag2 plus recording.yaml."""

from vamr_dataset.format import (
    BAG_DIR,
    FORMAT_NAME,
    FORMAT_VERSION,
    FRAME_METADATA_TOPIC,
    GPS_TOPIC,
    IMAGE_TOPIC,
    IMU_TOPIC,
    METADATA_FILE,
)
from vamr_dataset.recording import RecordingError, load_recording, validate_recording
from vamr_dataset.writer import DatasetWriter

__all__ = [
    "BAG_DIR",
    "FORMAT_NAME",
    "FORMAT_VERSION",
    "FRAME_METADATA_TOPIC",
    "GPS_TOPIC",
    "IMAGE_TOPIC",
    "IMU_TOPIC",
    "METADATA_FILE",
    "DatasetWriter",
    "RecordingError",
    "load_recording",
    "validate_recording",
]
