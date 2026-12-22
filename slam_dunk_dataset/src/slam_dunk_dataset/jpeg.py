"""JPEG images of the dataset format: encode, decode, and read the size cheaply.

A JPEG image in a dataset decodes to 8-bit grayscale. It is either a grayscale
JPEG or a colour (YCbCr) one with neutral colour, as Android's built-in encoder
writes; either way the image is the JPEG's luma. See docs/dataset-format.md.
"""

from __future__ import annotations

import io
import struct
from dataclasses import dataclass

import numpy as np
from PIL import Image

# Start-of-frame markers: baseline, extended, progressive and lossless, Huffman
# or arithmetic coded. 0xC4 (DHT), 0xC8 (JPG) and 0xCC (DAC) are not frames.
_SOF = {0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF}
# Markers without a length: TEM and RST0-7. SOI and EOI are handled apart.
_STANDALONE = {0x01, *range(0xD0, 0xD8)}
_BASELINE = 0xC0  # the only frame type the format allows
_EOI = b"\xff\xd9"


@dataclass(frozen=True)
class JpegInfo:
    width: int
    height: int
    components: int  # 1 grayscale, 3 YCbCr
    precision: int  # bits per sample
    baseline: bool = True  # frame type: baseline, not progressive, lossless or arithmetic


def jpeg_info(data: bytes) -> JpegInfo:
    """Size and layout from a JPEG's frame header, without decoding it.

    Raises ValueError if data isn't a JPEG.
    """
    if data[:2] != b"\xff\xd8":
        raise ValueError("not a JPEG (no start-of-image marker)")
    i = 2
    while i + 4 <= len(data):
        if data[i] != 0xFF:
            raise ValueError(f"not a JPEG (no marker at byte {i})")
        marker = data[i + 1]
        if marker == 0xFF:  # fill byte
            i += 1
            continue
        if marker in _STANDALONE:
            i += 2
            continue
        if marker in (0xD9, 0xDA):  # end of image, start of scan: no frame header before
            break
        (length,) = struct.unpack(">H", data[i + 2 : i + 4])
        if marker in _SOF:
            if i + 10 > len(data):
                break
            precision, height, width, components = struct.unpack(">BHHB", data[i + 4 : i + 10])
            return JpegInfo(width, height, components, precision, marker == _BASELINE)
        i += 2 + length
    raise ValueError("not a JPEG (no frame header)")


def jpeg_problem(data: bytes) -> tuple[JpegInfo | None, str | None]:
    """The JPEG's frame header, and what keeps it from being a dataset image
    (docs/dataset-format.md): None if nothing. Checks the headers and that the
    data ends, not that every bit of it decodes."""
    try:
        info = jpeg_info(data)
    except ValueError as e:
        return None, str(e)
    if not info.baseline:
        return info, "not a baseline JPEG (progressive, lossless or arithmetic-coded)"
    if info.precision != 8 or info.components not in (1, 3):
        return info, f"{info.components} component(s) of {info.precision} bits, expected 1 or 3 of 8"
    # Encoders may pad after the end marker; a JPEG cut short has none.
    if not data.rstrip(b"\x00").endswith(_EOI):
        return info, "cut short (no end-of-image marker)"
    return info, None


def encode_jpeg(gray: np.ndarray, quality: int) -> bytes:
    """A grayscale JPEG of an 8-bit grayscale image (height x width)."""
    if gray.dtype != np.uint8 or gray.ndim != 2:
        raise ValueError("expected a 2-D uint8 grayscale image")
    out = io.BytesIO()
    Image.fromarray(np.ascontiguousarray(gray), "L").save(out, "JPEG", quality=int(quality))
    return out.getvalue()


def decode_jpeg(data: bytes) -> np.ndarray:
    """The 8-bit grayscale image (height x width) of a dataset's JPEG: its luma."""
    img = Image.open(io.BytesIO(data))
    if img.format != "JPEG":
        raise ValueError(f"not a JPEG but {img.format}")
    # Asks the decoder for grayscale output, which for a YCbCr JPEG is the luma as stored,
    # rather than converting to RGB and back.
    img.draft("L", img.size)
    if img.mode != "L":
        img = img.convert("L")
    return np.asarray(img, dtype=np.uint8)
