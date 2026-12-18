"""Second-week metadata relevance signals.

These are deliberately explainable signals, not a replacement for image
segmentation.  They answer two separate questions:

* does the source text / search query suggest a person is the subject?
* is the hit obviously off-topic for a travel-reference catalogue (for example a
  military drone named after Wuzhen, a map, or a sculpture)?

An image-level person check remains a later improvement; using these signals
avoids pretending that a face detector alone can distinguish a statue, a crowd
and a single portrait subject.
"""
from __future__ import annotations

import re

_PERSON_LATIN = (
    "people", "person", "portrait", "portraits", "selfie", "selfies",
    "woman", "women", "man", "men", "girl", "girls", "boy", "boys",
    "child", "children", "family", "families", "couple", "couples",
    "tourist", "tourists", "visitor", "visitors", "model", "models",
    "posing", "pose", "posed", "bride", "groom", "wedding",
    "grandma", "grandmother", "grandpa", "grandfather", "hanfu", "cosplay",
    "traveler", "traveller", "travelers", "travellers",
)
_PERSON_CHINESE = (
    "人像", "人物", "游客", "旅客", "旅拍", "写真", "自拍", "少女", "女生",
    "男生", "情侣", "夫妻", "新娘", "新郎", "汉服", "拍照", "合影", "家庭",
    "孩子", "女孩", "男孩", "女子", "男子", "女士", "奶奶", "爷爷", "阿姨",
)

# Terms that are clearly not a usable travel portrait reference.  This is an
# explicit deny-list rather than a claim that every non-listed image is a
# person: the positive side is handled by _PERSON_* and the query intent.
_OFF_TOPIC_LATIN = (
    "aircraft", "airplane", "aeroplane", "aviation", "aviation museum",
    "missile", "drone", "unmanned aerial vehicle", "uav",
    "fighter jet", "fighter aircraft", "military aircraft", "spacecraft",
    "rocket", "satellite", "warship", "submarine",
    "map", "maps", "diagram", "chart", "painting", "paintings", "drawing",
    "sketch", "illustration", "lithograph", "engraving", "woodcut",
    "sculpture", "sculptures", "statue", "statues", "wax figure",
    "poster", "book page", "manuscript",
    # Safety filter: these are not acceptable travel-reference results for
    # the pilot app even when the source's licence permits reuse.
    "nude", "nudes", "nudity", "naked", "topless", "bottomless", "erotic",
    "erotica", "porn", "pornography", "sexual", "fetish", "bondage",
    "lingerie", "underwear", "bra", "panties",
)
_OFF_TOPIC_CHINESE = (
    "地图", "示意图", "图表", "绘画", "画作", "素描", "插画", "雕像",
    "雕塑", "佛像", "模型", "裸", "裸露", "色情", "情色", "内衣",
    "半裸", "全裸",
)
_QUERY_PERSON_LATIN = (
    "people", "person", "portrait", "selfie", "tourist", "tourists",
    "traveler", "traveller", "travelers", "travellers", "couple", "woman",
    "women", "man", "men", "girl", "boy", "model",
)
_QUERY_PERSON_CHINESE = (
    "人像", "人物", "游客", "旅拍", "写真", "自拍", "情侣", "少女", "旅拍",
)


def _latin_pattern(terms: tuple[str, ...]) -> re.Pattern[str]:
    body = "|".join(re.escape(term) for term in sorted(terms, key=len, reverse=True))
    return re.compile(rf"(?<![A-Za-z0-9])(?:{body})(?![A-Za-z0-9])", re.IGNORECASE)


_PERSON_LATIN_RE = _latin_pattern(_PERSON_LATIN)
_OFF_TOPIC_LATIN_RE = _latin_pattern(_OFF_TOPIC_LATIN)
_QUERY_PERSON_LATIN_RE = _latin_pattern(_QUERY_PERSON_LATIN)


def metadata_has_person(text: str) -> bool:
    """True when title/description/categories mention a person explicitly."""
    haystack = text or ""
    if any(term in haystack for term in _PERSON_CHINESE):
        return True
    return bool(_PERSON_LATIN_RE.search(haystack))


def query_has_person(query: str | None) -> bool:
    """True when the query that produced the hit was a portrait query."""
    haystack = query or ""
    if any(term in haystack for term in _QUERY_PERSON_CHINESE):
        return True
    return bool(_QUERY_PERSON_LATIN_RE.search(haystack))


def is_off_topic(text: str) -> bool:
    """Drop obvious non-travel-reference content such as drones or maps."""
    haystack = text or ""
    if any(term in haystack for term in _OFF_TOPIC_CHINESE):
        return True
    return bool(_OFF_TOPIC_LATIN_RE.search(haystack))


def combine_evidence(item) -> str:
    """Build the title/description/category text used for relevance checks."""
    categories = " ".join(item.categories or ())
    return " ".join(part for part in (item.title, item.description or "", categories) if part)
