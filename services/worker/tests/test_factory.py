import os

from portraitcoach_api.config import Settings
from portraitcoach_api.search import load_backend


def test_backend_factory_is_importable_by_the_business_api(scratch_dir, monkeypatch):
    monkeypatch.setenv("PORTRAITCOACH_DEMO", "0")
    monkeypatch.setenv("PORTRAITCOACH_PILOT_KEYS", '{"tester":"' + "a" * 40 + '"}')
    monkeypatch.setenv("PORTRAITCOACH_SIGNING_KEY", "b" * 40)
    monkeypatch.setenv("PORTRAITCOACH_PUBLIC_BASE_URL", "http://127.0.0.1:8000")
    monkeypatch.setenv("PORTRAITCOACH_SEARCH_BACKEND", "portraitcoach_worker.backend:create_backend")
    monkeypatch.setenv("PORTRAITCOACH_MEDIA_DIR", str(scratch_dir))
    settings = Settings.from_env()
    backend = load_backend(settings)
    capabilities = backend.capabilities()
    assert capabilities[0].provider_id == "wikimedia_commons"
    assert capabilities[0].keyword_search is True
    assert capabilities[0].media_fetch is True
    monkeypatch.setenv("PORTRAITCOACH_PORTRAIT_FILTER", "strIct")
    assert load_backend(settings).portrait_filter == "strict"
