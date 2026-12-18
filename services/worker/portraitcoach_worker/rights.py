"""Conservative mapping from Commons license metadata to project rights flags.

The contract has no separate "non-commercial" flag.  For that reason NC
material is kept browsable (with attribution) but is never marked as derivable;
ND material is also never derivable.  Unknown licenses become link-only and are
not downloaded.  This module records source metadata; it is not legal advice.
"""
from __future__ import annotations

import re
from dataclasses import dataclass

from .textutil import clean_text


@dataclass(frozen=True)
class LicenseDecision:
    recognized: bool
    code: str | None
    url: str | None
    link_allowed: bool
    preview_allowed: bool
    download_allowed: bool
    derivation_allowed: bool
    attribution_required: bool


_CC_BODY_RE = re.compile(
    r"\bcc[\s_-]*(?P<body>by(?:[\s_-]*(?:nc|nd|sa))*)(?:[\s_-]+(?P<version>\d+(?:\.\d+)?))?",
    re.IGNORECASE,
)
_CC0_RE = re.compile(r"\bcc[\s_-]*0(?:\.\d+)?\b", re.IGNORECASE)
_PD_RE = re.compile(r"\bpublic[\s-]*domain\b|\bpublicdomain\b|\bpd(?:[\s_-]|$)", re.IGNORECASE)


def normalize_https_url(value: str | None) -> str | None:
    if not value:
        return None
    text = clean_text(value).strip()
    if not text:
        return None
    if text.startswith("//"):
        text = "https:" + text
    elif text.startswith("http://"):
        text = "https://" + text[len("http://"):]
    if not text.startswith("https://"):
        return None
    return text


def _standard_cc_url(code: str | None) -> str | None:
    if code == "CC0-1.0":
        return "https://creativecommons.org/publicdomain/zero/1.0/"
    if not code or not code.startswith("CC-"):
        return None
    parts = code.split("-")
    # CC-BY-SA-4.0 -> by-sa/4.0; CC-BY-4.0 -> by/4.0
    if len(parts) < 3:
        return None
    version = parts[-1] if re.fullmatch(r"\d+(?:\.\d+)?", parts[-1]) else None
    license_parts = parts[1:-1] if version else parts[1:]
    slug = "-".join(part.lower() for part in license_parts)
    if not slug or version is None:
        return None
    return f"https://creativecommons.org/licenses/{slug}/{version}/"


def classify_license(short_name: str | None, license_url: str | None = None) -> LicenseDecision:
    name = clean_text(short_name)
    url = normalize_https_url(license_url)

    if name:
        if _CC0_RE.search(name):
            return LicenseDecision(
                recognized=True,
                code="CC0-1.0",
                url=url or _standard_cc_url("CC0-1.0"),
                link_allowed=True,
                preview_allowed=True,
                download_allowed=True,
                derivation_allowed=True,
                attribution_required=False,
            )
        if _PD_RE.search(name) and not _CC_BODY_RE.search(name):
            return LicenseDecision(
                recognized=True,
                code="PD",
                url=url,
                link_allowed=True,
                preview_allowed=True,
                download_allowed=True,
                derivation_allowed=True,
                attribution_required=False,
            )
        match = _CC_BODY_RE.search(name)
        if match:
            body = match.group("body").lower()
            tokens = set(re.findall(r"by|nc|nd|sa", body))
            version = match.group("version")
            if "nd" in tokens and "sa" in tokens:
                # Not a valid Creative Commons combination; do not guess.
                return _unknown(url)
            nc = "nc" in tokens
            nd = "nd" in tokens
            sa = "sa" in tokens
            code_parts = ["BY"]
            if nc:
                code_parts.append("NC")
            if sa:
                code_parts.append("SA")
            if nd:
                code_parts.append("ND")
            code = "CC-" + "-".join(code_parts) + (f"-{version}" if version else "")
            # Displaying an attributed thumbnail is allowed for these licenses.
            # Because the contract cannot express "non-commercial", NC material
            # is never marked derivable and is not downloaded for outline use.
            return LicenseDecision(
                recognized=True,
                code=code,
                url=url or _standard_cc_url(code),
                link_allowed=True,
                preview_allowed=True,
                download_allowed=not nc,
                derivation_allowed=not (nc or nd),
                attribution_required=True,
            )

    return _unknown(url)


def _unknown(url: str | None) -> LicenseDecision:
    return LicenseDecision(
        recognized=False,
        code=None,
        url=url,
        link_allowed=True,
        preview_allowed=False,
        download_allowed=False,
        derivation_allowed=False,
        attribution_required=False,
    )
