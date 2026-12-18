import json
import os
import re
from dataclasses import dataclass, field
from pathlib import Path
from urllib.parse import urlsplit


@dataclass(frozen=True)
class Settings:
    database_url: str
    pilot_keys: dict[str, str] = field(repr=False)
    signing_key: bytes = field(repr=False)
    media_dir: Path
    public_base_url: str = "http://127.0.0.1:8000"
    backend_spec: str = ""
    demo: bool = False
    inline_worker: bool = True
    session_ttl: int = 8 * 3600
    result_ttl: int = 24 * 3600
    lease_seconds: int = 120
    job_limit_per_hour: int = 30
    guest_sessions: bool = False

    @classmethod
    def from_env(cls) -> "Settings":
        keys = json.loads(os.environ.get("PORTRAITCOACH_PILOT_KEYS", "{}"))
        if not isinstance(keys, dict) or not keys or any(
            not re.fullmatch(r"[A-Za-z0-9_-]{1,64}", owner)
            or not isinstance(key, str)
            or not re.fullmatch(r"[A-Za-z0-9_-]{32,256}", key)
            for owner, key in keys.items()
        ):
            raise ValueError("Configure PORTRAITCOACH_PILOT_KEYS with a unique random key per pilot")
        signing_key = os.environ.get("PORTRAITCOACH_SIGNING_KEY", "").encode()
        if len(signing_key) < 32 or len(set(keys.values())) != len(keys) or signing_key in {v.encode() for v in keys.values()}:
            raise ValueError("Configure an independent signing key and distinct pilot keys")
        base_url = os.environ.get("PORTRAITCOACH_PUBLIC_BASE_URL", "http://127.0.0.1:8000").rstrip("/")
        origin = urlsplit(base_url)
        if (
            not origin.hostname or origin.username or origin.password or origin.query
            or origin.fragment or origin.path
            or (origin.scheme != "https" and not (
                origin.scheme == "http" and origin.hostname in {"localhost", "127.0.0.1", "::1"}
            ))
        ):
            raise ValueError("Configure an HTTPS public origin or an HTTP loopback origin")
        backend_spec = os.environ.get("PORTRAITCOACH_SEARCH_BACKEND", "")
        demo = os.environ.get("PORTRAITCOACH_DEMO") == "1"
        if demo and (backend_spec or origin.hostname not in {"localhost", "127.0.0.1", "::1"}):
            raise ValueError("Demo mode uses its own backend and a loopback origin")
        return cls(
            database_url=os.environ.get("PORTRAITCOACH_DATABASE_URL", "sqlite:///portraitcoach.sqlite3"),
            pilot_keys=keys,
            signing_key=signing_key,
            media_dir=Path(os.environ.get("PORTRAITCOACH_MEDIA_DIR", ".data/media")).resolve(),
            public_base_url=base_url,
            backend_spec=backend_spec,
            demo=demo,
            inline_worker=os.environ.get("PORTRAITCOACH_INLINE_WORKER", "1") == "1",
            guest_sessions=os.environ.get("PORTRAITCOACH_GUEST_SESSIONS") == "1",
        )
