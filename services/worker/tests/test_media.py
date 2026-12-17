import struct

import pytest

from portraitcoach_worker.media import (
    MAX_MEDIA_BYTES,
    MediaError,
    detect_format,
    image_dimensions,
    save_media,
    validate_image,
)


def png_bytes(width=800, height=600):
    header = b"\x89PNG\r\n\x1a\n" + b"\x00\x00\x00\x0d" + b"IHDR"
    header += struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    return header


def jpeg_bytes(width=800, height=1200):
    sof = b"\xff\xc0" + b"\x00\x11" + b"\x08" + struct.pack(">HH", height, width)
    sof += b"\x01" + b"\x01\x11\x00" + b"\x00" * 6
    return b"\xff\xd8" + sof


def test_detect_and_dimensions():
    assert detect_format(png_bytes()) == "png"
    assert detect_format(jpeg_bytes()) == "jpeg"
    assert detect_format(b"not an image") is None
    assert image_dimensions(png_bytes(801, 602)) == (801, 602)
    assert image_dimensions(jpeg_bytes(801, 1202)) == (801, 1202)


def test_validate_rejects_small_or_unknown_media():
    with pytest.raises(MediaError):
        validate_image(png_bytes(100, 100))
    with pytest.raises(MediaError):
        validate_image(b"\xff\xd8\xff")
    with pytest.raises(MediaError):
        validate_image(png_bytes() + b"x" * MAX_MEDIA_BYTES)


def test_save_media_is_content_addressed_and_atomic(scratch_dir):
    data = png_bytes(800, 600)
    key = save_media(scratch_dir, data)
    assert key.endswith(".png")
    assert (scratch_dir / key).read_bytes() == data
    # Same bytes -> same key; no duplicate file.
    assert save_media(scratch_dir, data) == key
    assert len(list(scratch_dir.iterdir())) == 1


def test_jpeg_gets_jpg_extension(scratch_dir):
    key = save_media(scratch_dir, jpeg_bytes())
    assert key.endswith(".jpg")
    assert key[:-4].isalnum() or all(ch in "0123456789abcdef" for ch in key[:-4])
