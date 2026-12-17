"""Text helpers shared by the parser and source adapters."""
from __future__ import annotations

import html
import re
from dataclasses import dataclass
from typing import Generic, Iterable, TypeVar

T = TypeVar("T")

_HTML_TAG_RE = re.compile(r"<[^>]+>")
_WHITESPACE_RE = re.compile(r"\s+")
_ASCII_ALNUM_RE = re.compile(r"[A-Za-z0-9]")


@dataclass(frozen=True)
class AliasMatch(Generic[T]):
    start: int
    end: int
    alias: str
    item: T


def clean_text(value: object) -> str:
    """Turn a Commons extmetadata value (often HTML) into plain display text."""
    if value is None:
        return ""
    if isinstance(value, dict):
        value = value.get("value", "")
    text = str(value)
    text = _HTML_TAG_RE.sub(" ", text)
    text = html.unescape(text)
    text = _WHITESPACE_RE.sub(" ", text)
    return text.strip()


def is_ascii_boundary_alias(alias: str) -> bool:
    return bool(alias) and bool(_ASCII_ALNUM_RE.match(alias[0]) or _ASCII_ALNUM_RE.match(alias[-1]))


def find_alias_matches(
    text: str,
    entries: Iterable[tuple[str, T]],
    *,
    occupied: Iterable[tuple[int, int]] = (),
) -> list[AliasMatch[T]]:
    """Find non-overlapping aliases, preferring longer aliases.

    Latin-alias matches require alphanumeric boundaries so that ``West Lake``
    does not match inside ``West Lakeview``.  Chinese aliases are matched as
    plain substrings, which is the expected behavior for the small gazetteer.
    """
    taken: list[tuple[int, int]] = list(occupied)
    found: list[AliasMatch[T]] = []
    ordered = sorted(entries, key=lambda pair: len(pair[0]), reverse=True)
    for alias, item in ordered:
        if not alias:
            continue
        start_guard = r"(?<![A-Za-z0-9])" if _ASCII_ALNUM_RE.match(alias[0]) else ""
        end_guard = r"(?![A-Za-z0-9])" if _ASCII_ALNUM_RE.match(alias[-1]) else ""
        if end_guard:
            # Do not treat a model designation such as "WuZhen-5" or
            # "Wuzhen_5" as the travel destination.
            end_guard += r"(?![-_]\d)"
        pattern = re.compile(start_guard + re.escape(alias) + end_guard, re.IGNORECASE)
        for match in pattern.finditer(text):
            span = (match.start(), match.end())
            if any(span[0] < end and start < span[1] for start, end in taken):
                continue
            taken.append(span)
            found.append(AliasMatch(span[0], span[1], match.group(0), item))
    found.sort(key=lambda m: (m.start, -(m.end - m.start)))
    return found


def mask_spans(text: str, spans: Iterable[tuple[int, int]]) -> str:
    """Replace already-consumed place spans with spaces, preserving offsets."""
    chars = list(text)
    for start, end in spans:
        for index in range(max(0, start), min(len(chars), end)):
            chars[index] = " "
    return "".join(chars)
