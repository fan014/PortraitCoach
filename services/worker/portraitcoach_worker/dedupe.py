"""Dedupe and first-week ranking for search candidates.

Identity is based on stable provider identity, content SHA-1 and normalized
source URL.  A candidate appearing in more than one day/scene group is kept
once, in the group where it has the strongest location evidence.  This module
does not use the media URL as an identity.
"""
from __future__ import annotations

import urllib.parse
from collections import defaultdict

from .models import FoundCandidate

_MATCH_ORDER = {"matched": 2, "similar_scene": 1, "unknown": 0}


def normalize_source_url(value: str) -> str:
    parts = urllib.parse.urlsplit(value)
    scheme = parts.scheme.lower()
    host = parts.hostname.lower() if parts.hostname else ""
    port = f":{parts.port}" if parts.port else ""
    path = parts.path.rstrip("/")
    return f"{scheme}://{host}{port}{path}"


def _identity_keys(candidate: FoundCandidate) -> set[str]:
    keys = {f"provider:{candidate.provider_id}:{candidate.external_id}"}
    keys.add(f"url:{normalize_source_url(candidate.source_url)}")
    if candidate.content_sha1:
        keys.add(f"sha1:{candidate.content_sha1}")
    return keys


def candidate_rank(candidate: FoundCandidate) -> tuple[int, int, int, int, int, int, int, int]:
    min_side = min(candidate.original_width or 0, candidate.original_height or 0)
    pixels = (candidate.original_width or 0) * (candidate.original_height or 0)
    return (
        int(candidate.portrait_cue),
        _MATCH_ORDER.get(candidate.location_match, 0),
        int(candidate.portrait_query),
        int(candidate.rights.derivation_allowed),
        int(candidate.media_key is not None),
        min_side,
        pixels,
        int(candidate.rights.preview_allowed),
    )


class _UnionFind:
    def __init__(self, size: int) -> None:
        self.parent = list(range(size))

    def find(self, item: int) -> int:
        while self.parent[item] != item:
            self.parent[item] = self.parent[self.parent[item]]
            item = self.parent[item]
        return item

    def union(self, left: int, right: int) -> None:
        left_root = self.find(left)
        right_root = self.find(right)
        if left_root != right_root:
            self.parent[right_root] = left_root


def dedupe_groups(
    groups: list[tuple[str, list[FoundCandidate]]],
) -> list[tuple[str, list[FoundCandidate]]]:
    flat: list[tuple[int, int, FoundCandidate]] = [
        (group_index, candidate_index, candidate)
        for group_index, (_, candidates) in enumerate(groups)
        for candidate_index, candidate in enumerate(candidates)
    ]
    if not flat:
        return [(group_id, []) for group_id, _ in groups]

    union = _UnionFind(len(flat))
    first_by_key: dict[str, int] = {}
    for index, (_, _, candidate) in enumerate(flat):
        for key in _identity_keys(candidate):
            if key in first_by_key:
                union.union(first_by_key[key], index)
            else:
                first_by_key[key] = index

    components: dict[int, list[int]] = defaultdict(list)
    for index in range(len(flat)):
        components[union.find(index)].append(index)

    kept_indices: set[int] = set()
    for members in components.values():
        # Prefer the strongest evidence/largest image; on a tie, keep the
        # earliest occurrence so day/group order remains deterministic.
        best = max(members, key=lambda index: (candidate_rank(flat[index][2]), -index))
        kept_indices.add(best)

    result: list[list[FoundCandidate]] = [[] for _ in groups]
    for index, (group_index, _, candidate) in enumerate(flat):
        if index in kept_indices:
            result[group_index].append(candidate)

    for candidates in result:
        candidates.sort(
            key=lambda candidate: candidate_rank(candidate),
            reverse=True,
        )

    return [(groups[index][0], candidates) for index, candidates in enumerate(result)]
