"""A small HTTPS-only HTTP client with a host allowlist and bounded reads.

Source adapters call external APIs and may ultimately download media URLs that
come from third-party metadata.  This client prevents those URLs from turning
into arbitrary network access: only approved hosts over HTTPS are accepted,
redirects are re-validated, and response bodies are size-limited.
"""
from __future__ import annotations

import json
import socket
import time
import urllib.error
import urllib.parse
import urllib.request
from email.utils import parsedate_to_datetime
from typing import Callable


class HttpFetchError(Exception):
    def __init__(
        self,
        kind: str,
        message: str = "",
        *,
        status: int | None = None,
        retry_after: float | None = None,
    ) -> None:
        super().__init__(message or kind)
        self.kind = kind
        self.status = status
        self.retry_after = retry_after


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):  # noqa: ANN001
        return None


def _parse_retry_after(value: str | None) -> float | None:
    if not value:
        return None
    try:
        return max(0.0, float(value))
    except ValueError:
        try:
            moment = parsedate_to_datetime(value)
            return max(0.0, moment.timestamp() - time.time())
        except (TypeError, ValueError, OverflowError):
            return None


class SafeHttpClient:
    def __init__(
        self,
        allowed_hosts: set[str] | frozenset[str],
        user_agent: str,
        *,
        per_request_timeout: float = 20.0,
        now: Callable[[], float] = time.time,
        sleep: Callable[[float], None] = time.sleep,
    ) -> None:
        self._allowed_hosts = frozenset(host.lower() for host in allowed_hosts)
        self._user_agent = user_agent
        self._per_request_timeout = per_request_timeout
        self._now = now
        self._sleep = sleep
        self._opener = urllib.request.build_opener(_NoRedirect())

    def _validate_url(self, url: str) -> None:
        parts = urllib.parse.urlsplit(url)
        if parts.scheme != "https" or not parts.hostname:
            raise HttpFetchError("disallowed", "only HTTPS URLs are allowed")
        if parts.username or parts.password:
            raise HttpFetchError("disallowed", "URLs with credentials are not allowed")
        if parts.hostname.lower() not in self._allowed_hosts:
            raise HttpFetchError("disallowed", f"host is not allowlisted: {parts.hostname}")
        if parts.port not in (None, 443):
            raise HttpFetchError("disallowed", "non-standard HTTPS ports are not allowed")

    def _open(self, url: str, *, deadline: float, headers: dict[str, str]) -> tuple[urllib.response.addinfourl, str]:
        current = url
        self._validate_url(current)
        for _ in range(4):
            remaining = deadline - self._now()
            if remaining <= 0:
                raise HttpFetchError("timeout", "overall deadline exceeded")
            request = urllib.request.Request(current, headers=headers, method="GET")
            try:
                response = self._opener.open(
                    request,
                    timeout=max(0.001, min(self._per_request_timeout, remaining)),
                )
                return response, current
            except urllib.error.HTTPError as exc:
                status = exc.code
                headers_lower = {key.lower(): value for key, value in exc.headers.items()}
                exc.close()
                if status in (301, 302, 303, 307, 308):
                    location = headers_lower.get("location")
                    if not location:
                        raise HttpFetchError("http", "redirect without Location", status=status) from exc
                    current = urllib.parse.urljoin(current, location)
                    self._validate_url(current)
                    continue
                if status == 429:
                    raise HttpFetchError(
                        "rate_limited",
                        "source rate limit",
                        status=status,
                        retry_after=_parse_retry_after(headers_lower.get("retry-after")),
                    ) from exc
                raise HttpFetchError("http", "source returned an HTTP error", status=status) from exc
            except (urllib.error.URLError, TimeoutError, socket.timeout) as exc:
                reason = getattr(exc, "reason", exc)
                if isinstance(reason, (TimeoutError, socket.timeout)) or "timed out" in str(reason).lower():
                    raise HttpFetchError("timeout", "source request timed out") from exc
                raise HttpFetchError("network", "source request failed") from exc
        raise HttpFetchError("http", "too many redirects")

    def get_bytes(
        self,
        url: str,
        *,
        deadline: float,
        max_bytes: int,
        accept: str = "*/*",
        headers: dict[str, str] | None = None,
    ) -> tuple[bytes, str, str]:
        request_headers = {
            "User-Agent": self._user_agent,
            "Accept": accept,
            "Accept-Encoding": "identity",
        }
        if headers:
            request_headers.update(headers)
        response, final_url = self._open(url, deadline=deadline, headers=request_headers)
        try:
            content_type = response.headers.get("Content-Type", "")
            content_length = response.headers.get("Content-Length")
            if content_length:
                try:
                    if int(content_length) > max_bytes:
                        raise HttpFetchError("too_large", "response exceeds the configured limit")
                except ValueError:
                    pass
            chunks: list[bytes] = []
            total = 0
            while True:
                if self._now() >= deadline:
                    raise HttpFetchError("timeout", "overall deadline exceeded while reading")
                chunk = response.read(65536)
                if not chunk:
                    break
                total += len(chunk)
                if total > max_bytes:
                    raise HttpFetchError("too_large", "response exceeds the configured limit")
                chunks.append(chunk)
            return b"".join(chunks), content_type, final_url
        finally:
            response.close()

    def get_json(
        self,
        url: str,
        *,
        deadline: float,
        params: dict[str, object] | None = None,
        max_bytes: int = 2_000_000,
        headers: dict[str, str] | None = None,
    ) -> dict:
        if params:
            query = urllib.parse.urlencode(params, doseq=True)
            separator = "&" if "?" in url else "?"
            url = url + separator + query
        data, _, _ = self.get_bytes(
            url,
            deadline=deadline,
            max_bytes=max_bytes,
            accept="application/json",
            headers=headers,
        )
        try:
            payload = json.loads(data)
        except (ValueError, UnicodeDecodeError) as exc:
            raise HttpFetchError("decode", "source returned invalid JSON") from exc
        if not isinstance(payload, dict):
            raise HttpFetchError("decode", "source returned unexpected JSON")
        return payload
