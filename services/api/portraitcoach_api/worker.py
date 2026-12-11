import logging
import sys
import time

from .config import Settings
from .db import Store, now_epoch
from .errors import ApiError
from .media import MediaStore
from .schemas import SearchBatch, SearchRequest
from .search import SearchBackend, SearchUnavailable, load_backend

logger = logging.getLogger(__name__)


class Worker:
    def __init__(self, store: Store, backend: SearchBackend, media: MediaStore):
        self.store = store
        self.backend = backend
        self.media = media
        self.last_purge = 0

    def run_once(self) -> bool:
        now = now_epoch()
        if now >= self.last_purge + 60:
            self.store.purge(now)
            self.last_purge = now
        lease = self.store.claim(now)
        if lease is None:
            return False
        if lease.kind == "reference_deletion":
            self.store.complete(lease, now_epoch())
            return True
        try:
            batch = SearchBatch.model_validate(self.backend.search(
                SearchRequest.model_validate(lease.payload), deadline=lease.deadline,
            ))
        except SearchUnavailable:
            self.store.complete(lease, now_epoch(), failure=("SOURCE_UNAVAILABLE", "当前没有可用的图片来源。", True))
        except Exception as exc:
            logger.warning("search adapter failed job=%s request=%s error_type=%s",
                           lease.job_id, lease.request_id, type(exc).__name__)
            self.store.complete(lease, now_epoch(), failure=("PROVIDER_FAILED", "图片搜索失败，请稍后重试。", True))
        else:
            for group in batch.groups:
                for item in group.items:
                    if item.media_key:
                        try:
                            self.media.resolve(item.media_key)
                        except ApiError:
                            item.media_key = None
            self.store.complete(lease, now_epoch(), batch=batch)
        return True


def main():
    logging.basicConfig(level=logging.INFO)
    settings = Settings.from_env()
    store = Store(settings)
    store.initialize()
    media = MediaStore(settings.media_dir)
    media.initialize(settings.demo)
    worker = Worker(store, load_backend(settings), media)
    if sys.argv[1:] == ["--once"]:
        worker.run_once()
        return
    if sys.argv[1:]:
        raise SystemExit("Usage: python -m portraitcoach_api.worker [--once]")
    try:
        while True:
            if not worker.run_once():
                time.sleep(0.25)
    except KeyboardInterrupt:
        return
    finally:
        store.engine.dispose()


if __name__ == "__main__":
    main()
