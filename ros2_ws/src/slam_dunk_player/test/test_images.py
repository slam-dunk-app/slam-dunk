"""Decoding a dataset's JPEG images for backends (docs/dataset-format.md, "Images")."""

from __future__ import annotations

import cv2
import numpy as np
import pytest

from slam_dunk_player.images import jpeg_to_mono8


def _image() -> np.ndarray:
    y, x = np.mgrid[0:48, 0:64]
    return (128 + 60 * np.sign(np.sin(x / 5.0) * np.cos(y / 7.0))).astype(np.uint8)


def _jpeg(img: np.ndarray) -> bytes:
    ok, jpeg = cv2.imencode(".jpg", img, [cv2.IMWRITE_JPEG_QUALITY, 90])
    assert ok
    return jpeg.tobytes()


def test_grayscale_jpeg_decodes_to_mono8() -> None:
    out = jpeg_to_mono8(_jpeg(_image()))
    assert out.dtype == np.uint8 and out.shape == (48, 64)
    assert np.abs(out.astype(int) - _image()).mean() < 3


def test_colour_jpeg_decodes_to_its_luma() -> None:
    # As Android's encoder writes it: YCbCr with neutral colour.
    colour = jpeg_to_mono8(_jpeg(cv2.cvtColor(_image(), cv2.COLOR_GRAY2BGR)))
    mono = jpeg_to_mono8(_jpeg(_image()))
    assert colour.shape == (48, 64)
    assert np.abs(colour.astype(int) - mono).max() <= 1


def test_broken_jpeg_is_an_error() -> None:
    with pytest.raises(ValueError, match="isn't a valid JPEG"):
        jpeg_to_mono8(b"not a jpeg")
