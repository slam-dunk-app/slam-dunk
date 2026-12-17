"""Decoding a dataset's JPEG images (docs/dataset-format.md, "Images"). Without ROS, for tests."""

from __future__ import annotations

import cv2
import numpy as np


def jpeg_to_mono8(jpeg: bytes) -> np.ndarray:
    """The 8-bit grayscale image (height x width) of a dataset's JPEG: its luma. A grayscale
    JPEG decodes as it is; a YCbCr one (Android's encoder writes those) to its Y channel."""
    gray = cv2.imdecode(np.frombuffer(jpeg, np.uint8), cv2.IMREAD_GRAYSCALE)
    if gray is None:
        raise ValueError("An image in the recording isn't a valid JPEG.")
    return gray
