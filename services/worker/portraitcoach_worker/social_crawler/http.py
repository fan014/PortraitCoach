"""Small public-only HTTPS client used by the social crawler.

There is deliberately no cookie jar, login flow, proxy rotation or browser
impersonation here.  Every URL (including redirects) is re-checked against the
allowlist for that request, and calls to the same host are spaced out.
"""
from __future__ import annotations

import socket
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass
from email.utils import parsedate_to_datetime
from typing import Callable, Iterable

from ..http_client import HttpFetchError


@dataclass(frozen=True)
class HttpResponse:
    data: bytes
    content_type: str
    final_url: str


def parse_retry_after(value: str | None) -> float | None:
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


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):  # noqa: ANN001
        return None


def host_matches(hostname: str, suffixes: Iterable[str]) -> bool:
    host = hostname.lower().rstrip(".")
    for suffix in suffixes:
        allowed = suffix.lower().lstrip(".").rstrip(".")
        if host == allowed or host.endswith("." + allowed):
            return True
    return False


class PublicHttpClient:
    def __init__(
        self,
        user_agent: str,
        *,
        request_interval: float = 1.2,
        request_timeout: float = 20.0,
        now: Callable[[], float] = time.monotonic,
        sleep: Callable[[float], None] = time.sleep,
    ) -> None:
        self.user_agent = user_agent
        self.request_interval = max(0.0, request_interval)
        self.request_timeout = max(0.1, request_timeout)
        self._now = now
        self._sleep = sleep
        self._last_request: dict[str, float] = {}
        self._opener = urllib.request.build_opener(_NoRedirect())

    def _validate(self, url: str, allowed_suffixes: Iterable[str]) -> urllib.parse.SplitResult:
        parts = urllib.parse.urlsplit(url)
        if parts.scheme != "https" or not parts.hostname:
            raise HttpFetchError("disallowed", "only HTTPS URLs are allowed")
        if parts.username or parts.password:
            raise HttpFetchError("disallowed", "credentials in URLs are not allowed")
        if parts.port not in (None, 443):
            raise HttpFetchError("disallowed", "only the standard HTTPS port is allowed")
        if not host_matches(parts.hostname, allowed_suffixes):
            raise HttpFetchError("disallowed", f"host is not allowlisted: {parts.hostname}")
        return parts

    def _throttle(self, host: str, deadline: float) -> None:
        current = self._now()
        remaining = deadline - current
        if remaining <= 0:
            raise HttpFetchError("timeout", "overall deadline exceeded")
        last = self._last_request.get(host)
        if last is not None:
            wait = self.request_interval - (current - last)
            if wait > 0:
                if wait >= remaining:
                    raise HttpFetchError("timeout", "overall deadline exceeded while throttling")
                self._sleep(wait)
                current = self._now()
                if current >= deadline:
                    raise HttpFetchError("timeout", "overall deadline exceeded")
        self._last_request[host] = current

    def get(
        self,
        url: str,
        *,
        allowed_suffixes: Iterable[str],
        deadline: float,
        max_bytes: int,
        accept: str = "*/*",
        extra_headers: dict[str, str] | None = None,
    ) -> HttpResponse:
        suffixes = tuple(allowed_suffixes)
        current = url
        headers = {
            "User-Agent": self.user_agent,
            "Accept": accept,
            "Accept-Language": "zh-CN,zh;q=0.9,en;q=0.5",
            "Accept-Encoding": "identity",
        }
        if extra_headers:
            headers.update(extra_headers)

        for _ in range(4):
            parts = self._validate(current, suffixes)
            self._throttle(parts.hostname.lower(), deadline)
            remaining = deadline - self._now()
            if remaining <= 0:
                raise HttpFetchError("timeout", "overall deadline exceeded")
            request = urllib.request.Request(current, headers=headers, method="GET")
            try:
                response = self._opener.open(
                    request,
                    timeout=max(0.001, min(self.request_timeout, remaining)),
                )
            except urllib.error.HTTPError as exc:
                status = exc.code
                response_headers = {key.lower(): value for key, value in exc.headers.items()}
                exc.close()
                if status in (301, 302, 303, 307, 308):
                    location = response_headers.get("location")
                    if not location:
                        raise HttpFetchError("http", "redirect without Location", status=status) from exc
                    current = urllib.parse.urljoin(current, location)
                    continue
                if status == 429:
                    raise HttpFetchError(
                        "rate_limited",
                        "source rate limit",
                        status=status,
                        retry_after=parse_retry_after(response_headers.get("retry-after")),
                    ) from exc
                if status in (401, 403):
                    raise HttpFetchError("blocked", "public source refused the request", status=status) from exc
                raise HttpFetchError("http", "source returned an HTTP error", status=status) from exc
            except (urllib.error.URLError, TimeoutError, socket.timeout) as exc:
                reason = getattr(exc, "reason", exc)
                if isinstance(reason, (TimeoutError, socket.timeout)) or "timed out" in str(reason).lower():
                    raise HttpFetchError("timeout", "source request timed out") from exc
                raise HttpFetchError("network", "source request failed") from exc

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
                return HttpResponse(b"".join(chunks), content_type, current)
            finally:
                response.close()
        raise HttpFetchError("http", "too many redirects")
