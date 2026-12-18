"""Local media validation and atomic, content-addressed storage.

No image library is required: JPEG/PNG signatures and dimensions are read from
their headers.  The resulting file names satisfy the business API's media_key
contract and its 5.5 MB limit.
"""
from __future__ import annotations

import hashlib
import os
import tempfile
from pathlib import Path

MAX_MEDIA_BYTES = 5_500_000
MIN_SHORT_SIDE = 480
MIN_PIXELS = 300_000

_PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"
_JPEG_SIGNATURE = b"\xff\xd8\xff"
_JPEG_SOF_MARKERS = {
    0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF,
}


class MediaError(ValueError):
    pass


def detect_format(data: bytes) -> str | None:
    if data.startswith(_PNG_SIGNATURE):
        return "png"
    if data.startswith(_JPEG_SIGNATURE):
        return "jpeg"
    return None


def _png_dimensions(data: bytes) -> tuple[int, int] | None:
    if len(data) < 24 or data[12:16] != b"IHDR":
        return None
    width = int.from_bytes(data[16:20], "big")
    height = int.from_bytes(data[20:24], "big")
    return width, height


def _jpeg_dimensions(data: bytes) -> tuple[int, int] | None:
    index = 2
    length = len(data)
    while index + 4 <= length:
        if data[index] != 0xFF:
            index += 1
            continue
        while index < length and data[index] == 0xFF:
            index += 1
        if index >= length:
            return None
        marker = data[index]
        index += 1
        if marker in (0xD8, 0xD9) or 0xD0 <= marker <= 0xD7:
            continue
        if marker == 0xDA:
            return None
        if index + 2 > length:
            return None
        segment_length = int.from_bytes(data[index:index + 2], "big")
        if segment_length < 2 or index + segment_length > length:
            return None
        if marker in _JPEG_SOF_MARKERS:
            if segment_length < 7:
                return None
            height = int.from_bytes(data[index + 3:index + 5], "big")
            width = int.from_bytes(data[index + 5:index + 7], "big")
            return width, height
        index += segment_length
    return None


def image_dimensions(data: bytes, image_format: str | None = None) -> tuple[int, int] | None:
    fmt = image_format or detect_format(data)
    if fmt == "png":
        return _png_dimensions(data)
    if fmt == "jpeg":
        return _jpeg_dimensions(data)
    return None


def validate_image(data: bytes) -> tuple[str, int, int]:
    if not data:
        raise MediaError("empty image")
    if len(data) > MAX_MEDIA_BYTES:
        raise MediaError("image exceeds the 5.5 MB media limit")
    fmt = detect_format(data)
    if fmt is None:
        raise MediaError("only JPEG and PNG media are supported")
    dimensions = image_dimensions(data, fmt)
    if dimensions is None:
        raise MediaError("could not read image dimensions")
    width, height = dimensions
    if width <= 0 or height <= 0:
        raise MediaError("invalid image dimensions")
    if min(width, height) < MIN_SHORT_SIDE or width * height < MIN_PIXELS:
        raise MediaError("image is too small for a reference outline")
    return fmt, width, height


def save_media(media_dir: Path, data: bytes) -> str:
    """Validate, atomically store and return a media_key (without path)."""
    fmt, _, _ = validate_image(data)
    directory = Path(media_dir)
    directory.mkdir(parents=True, exist_ok=True)
    extension = ".jpg" if fmt == "jpeg" else ".png"
    key = hashlib.sha256(data).hexdigest() + extension
    target = directory / key
    if target.is_file() and target.stat().st_size == len(data):
        return key

    fd, temporary_name = tempfile.mkstemp(prefix=".media-", suffix=".tmp", dir=directory)
    try:
        with os.fdopen(fd, "wb") as handle:
            handle.write(data)
            handle.flush()
            os.fsync(handle.fileno())
        os.replace(temporary_name, target)
    finally:
        try:
            os.unlink(temporary_name)
        except FileNotFoundError:
            pass
    return key
