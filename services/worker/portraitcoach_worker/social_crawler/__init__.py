"""Public-page social reference crawler for C's content pipeline.

The crawler discovers public posts through a public image-search index, applies
place/scene/pose/quality filters, and writes a local review queue.  Public
search visibility is not treated as a licence: every social candidate stays
``link_only`` and is excluded from training until a separate authorisation is
recorded.
"""

from .config import CrawlConfig, TargetSpec, load_config
from .pipeline import run_crawl

__all__ = ["CrawlConfig", "TargetSpec", "load_config", "run_crawl"]
