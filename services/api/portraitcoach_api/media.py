import base64
import binascii
import hashlib
import hmac
import json
import re
from pathlib import Path

from .errors import ApiError
from .search import DEMO_MEDIA_KEY


def b64(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).decode("ascii").rstrip("=")


def unb64(data: str) -> bytes:
    return base64.b64decode(data + "=" * (-len(data) % 4), altchars=b"-_", validate=True)


class SignedTokens:
    def __init__(self, key: bytes):
        self.key = key

    def encode(self, purpose: str, payload: dict) -> str:
        data = b64(json.dumps(payload, separators=(",", ":"), sort_keys=True).encode())
        signature = hmac.new(self.key, f"{purpose}.{data}".encode(), hashlib.sha256).digest()
        return f"{data}.{b64(signature)}"

    def decode(self, purpose: str, value: str) -> dict | None:
        try:
            if len(value) > 1024 or not re.fullmatch(r"[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+", value):
                return None
            data, _ = value.split(".", 1)
            payload = json.loads(unb64(data))
            if isinstance(payload, dict) and hmac.compare_digest(self.encode(purpose, payload), value):
                return payload
        except (ValueError, UnicodeError, binascii.Error, RecursionError):
            return None
        return None


class MediaStore:
    def __init__(self, root: Path):
        self.root = root.resolve()

    def initialize(self, demo: bool) -> None:
        self.root.mkdir(parents=True, exist_ok=True)
        if demo:
            # Solid image for HTTP wiring only. It is not a portrait fixture.
            pixel = base64.b64decode(
                "iVBORw0KGgoAAAANSUhEUgAAABgAAAAYCAIAAABvFaqvAAAALElEQVR4nGPccmA9AzUAE1VMYRg1"
                "iBgwGtiEwWgYEQajYUQYjIYRYTD4wggAR0ACU9zzsukAAAAASUVORK5CYII="
            )
            try:
                with (self.root / DEMO_MEDIA_KEY).open("xb") as file:
                    file.write(pixel)
            except FileExistsError:
                pass

    def resolve(self, media_key: str) -> tuple[Path, str]:
        if not re.fullmatch(r"[A-Za-z0-9_-]{1,100}\.(?:jpg|png)", media_key):
            raise ApiError(503, "MEDIA_UNAVAILABLE", "参考图尚不可读取，请重选。")
        path = (self.root / media_key).resolve()
        if path.parent != self.root:
            raise ApiError(503, "MEDIA_UNAVAILABLE", "参考图尚不可读取，请重选。")
        mime = "image/png" if path.suffix == ".png" else "image/jpeg"
        signature = b"\x89PNG\r\n\x1a\n" if mime == "image/png" else b"\xff\xd8\xff"
        try:
            if not path.is_file() or path.stat().st_size > 5_500_000:
                raise ApiError(503, "MEDIA_UNAVAILABLE", "参考图尚不可读取，请重选。")
            with path.open("rb") as file:
                if file.read(len(signature)) == signature:
                    return path, mime
        except OSError:
            pass
        raise ApiError(503, "MEDIA_UNAVAILABLE", "参考图尚不可读取，请重选。")
