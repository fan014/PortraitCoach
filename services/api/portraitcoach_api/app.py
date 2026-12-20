import asyncio
import hmac
import re
import logging
from contextlib import asynccontextmanager
from typing import Annotated
from urllib.parse import quote

from fastapi import Depends, FastAPI, Header, Query, Request, Response
from fastapi.exceptions import RequestValidationError
from fastapi.responses import FileResponse, JSONResponse
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from starlette.exceptions import HTTPException
from portraitcoach_worker.http_client import HttpFetchError

from .config import Settings
from .db import CandidateRow, Store, digest, new_id, now_epoch, timestamp
from .errors import ApiError
from .inspiration import InspirationService, PLATFORM_LABELS
from .media import MediaStore, SignedTokens
from .schemas import (
    CreateReference, ErrorBody, JobAccepted, JobStatus, MediaLink, PilotSession,
    InspirationItem, InspirationSearchRequest, InspirationSearchResponse, InspirationSourceReport,
    ProviderList, Reference, Rights, SearchRequest, SearchResults,
)
from .search import SearchBackend, load_backend
from .worker import Worker

logger = logging.getLogger(__name__)
pilot_bearer = HTTPBearer(auto_error=False, scheme_name="PilotBearer")
session_bearer = HTTPBearer(auto_error=False, scheme_name="SessionBearer")
IdempotencyKey = Annotated[str, Header(alias="Idempotency-Key", min_length=1, max_length=128, pattern=r"^[!-~]+$")]


async def run_worker(worker: Worker, stop: asyncio.Event):
    while not stop.is_set():
        try:
            if await asyncio.to_thread(worker.run_once):
                continue
        except Exception as exc:
            logger.error("worker iteration failed error_type=%s", type(exc).__name__)
        try:
            await asyncio.wait_for(stop.wait(), timeout=0.25)
        except TimeoutError:
            pass


def create_app(
    settings: Settings | None = None,
    backend: SearchBackend | None = None,
    inspiration: InspirationService | None = None,
) -> FastAPI:
    settings = settings or Settings.from_env()
    backend = backend if backend is not None else load_backend(settings)
    inspiration = inspiration or InspirationService()
    store = Store(settings)
    media = MediaStore(settings.media_dir)
    worker = Worker(store, backend, media)
    signed = SignedTokens(settings.signing_key)

    @asynccontextmanager
    async def lifespan(_app):
        await asyncio.to_thread(store.initialize)
        await asyncio.to_thread(media.initialize, settings.demo)
        stop = asyncio.Event()
        worker_task = asyncio.create_task(run_worker(worker, stop)) if settings.inline_worker else None
        try:
            yield
        finally:
            stop.set()
            if worker_task:
                await worker_task
            await asyncio.to_thread(store.engine.dispose)

    app = FastAPI(title="PortraitCoach 业务 API", version="0.1.0", lifespan=lifespan)
    app.state.store = store
    app.state.worker = worker

    @app.middleware("http")
    async def response_headers(request: Request, call_next):
        request.state.request_id = new_id()
        response = await call_next(request)
        response.headers["X-Request-ID"] = request.state.request_id
        if request.url.path.startswith("/v1/"):
            response.headers["Cache-Control"] = "no-store"
        return response

    @app.exception_handler(ApiError)
    async def api_error(request: Request, exc: ApiError):
        headers = {"Retry-After": str(exc.retry_after)} if exc.retry_after else {}
        if exc.status == 401:
            headers["WWW-Authenticate"] = "Bearer"
        return JSONResponse(
            status_code=exc.status, headers=headers,
            content=ErrorBody(code=exc.code, message=exc.message, retryable=exc.status in {429, 503},
                              request_id=request.state.request_id).model_dump(),
        )

    @app.exception_handler(RequestValidationError)
    async def invalid_request(request: Request, exc: RequestValidationError):
        invalid_itinerary = any("itinerary_text" in error["loc"] for error in exc.errors())
        return await api_error(request, ApiError(
            422, "INVALID_ITINERARY" if invalid_itinerary else "INVALID_REQUEST",
            "请填写有效的旅行计划。" if invalid_itinerary else "请求字段缺失或格式不正确。",
        ))

    @app.exception_handler(HTTPException)
    async def http_error(request: Request, exc: HTTPException):
        return await api_error(request, ApiError(
            exc.status_code, "NOT_FOUND" if exc.status_code == 404 else "INVALID_REQUEST",
            "找不到该接口。" if exc.status_code == 404 else "请求方法不受支持。",
        ))

    def owner(credentials: Annotated[HTTPAuthorizationCredentials | None, Depends(session_bearer)]) -> str:
        if not credentials or len(credentials.credentials) > 256:
            raise ApiError(401, "INVALID_TOKEN", "需要有效的会话。")
        return store.authenticate(credentials.credentials, now_epoch())

    def job_headers(response: Response, accepted: JobAccepted):
        response.headers["Location"] = accepted.status_url
        if accepted.status in {"queued", "running"}:
            response.headers["Retry-After"] = "1"

    def reference_response(ref_id: str, candidate: CandidateRow, now: int) -> Reference:
        media.resolve(candidate.media_key)
        rights = Rights.model_validate(candidate.data["rights"])
        expires_at = now + 300
        if rights.expires_at is not None:
            expires_at = min(expires_at, int(rights.expires_at.timestamp()))
        ticket = signed.encode("reference-media", {"ref": ref_id, "exp": expires_at})
        return Reference(
            reference_id=ref_id, source_url=candidate.data["source_url"], rights=rights,
            media=MediaLink(
                url=f"{settings.public_base_url}/v1/reference-media/{ref_id}?ticket={ticket}",
                expires_at=timestamp(expires_at),
            ),
        )

    @app.post("/v1/sessions", status_code=201, response_model=PilotSession, operation_id="issueSession")
    def issue_session(credentials: Annotated[HTTPAuthorizationCredentials | None, Depends(pilot_bearer)]):
        if credentials and len(credentials.credentials) <= 256:
            supplied = digest(credentials.credentials)
            for subject, key in settings.pilot_keys.items():
                if hmac.compare_digest(supplied, digest(key)):
                    return store.issue_session(subject, key, now_epoch())
            if settings.guest_sessions and re.fullmatch(r"guest_[0-9a-f]{64}", credentials.credentials):
                # The colon keeps guest subjects outside the configured pilot namespace.
                subject = "g:" + supplied[:60]
                return store.issue_session(subject, store.guest_key(subject), now_epoch())
        raise ApiError(401, "INVALID_TOKEN", "无法创建会话。")

    @app.get("/v1/providers/capabilities", response_model=ProviderList, operation_id="getProviderCapabilities")
    def provider_capabilities(_subject: Annotated[str, Depends(owner)]):
        return ProviderList(items=backend.capabilities())

    @app.post("/v1/inspiration/search", response_model=InspirationSearchResponse, operation_id="searchExternalInspiration")
    def search_external_inspiration(
        body: InspirationSearchRequest,
        _subject: Annotated[str, Depends(owner)],
    ):
        result = inspiration.search(body.keyword, body.platforms)
        now = now_epoch()
        items: list[InspirationItem] = []
        for raw in result.items:
            preview_url = None
            if raw.preview_url:
                ticket = signed.encode("inspiration-preview", {"u": raw.preview_url, "exp": now + 1800})
                preview_url = (
                    f"{settings.public_base_url}/v1/inspiration/preview?ticket={quote(ticket, safe='')}"
                )
            items.append(InspirationItem(
                id=raw.discovery_id,
                platform=raw.platform,
                platform_label=PLATFORM_LABELS.get(raw.platform, raw.platform),
                title=raw.title,
                source_url=raw.source_url,
                preview_url=preview_url,
                author=raw.author,
                author_display=raw.author or "见原帖",
                width=raw.width,
                height=raw.height,
            ))
        sources = [
            InspirationSourceReport(
                platform=source.platform,
                platform_label=PLATFORM_LABELS.get(source.platform, source.platform),
                status=source.status,
                result_count=len(source.items),
                reason_code=source.reason_code,
                cached=source.cached,
            )
            for source in result.sources
        ]
        return InspirationSearchResponse(
            outcome=result.outcome, items=items, sources=sources, notice=result.notice,
        )

    @app.get("/v1/inspiration/preview", include_in_schema=False)
    def inspiration_preview(ticket: Annotated[str, Query(max_length=4096)]):
        data = signed.decode("inspiration-preview", ticket)
        now = now_epoch()
        if not data or not isinstance(data.get("u"), str) or not isinstance(data.get("exp"), int):
            raise ApiError(404, "NOT_FOUND", "找不到该预览图。")
        if data["exp"] <= now:
            raise ApiError(410, "ASSET_EXPIRED", "预览图链接已过期，请重新搜索。")
        try:
            payload, mime = inspiration.fetch_preview(data["u"])
        except HttpFetchError as exc:
            logger.warning("inspiration preview failed kind=%s status=%s", exc.kind, exc.status)
            raise ApiError(502, "INSPIRATION_PREVIEW_UNAVAILABLE", "预览图暂时不可用，请点按重试或打开原帖。") from exc
        return Response(
            content=payload, media_type=mime,
            headers={"X-Content-Type-Options": "nosniff", "Cache-Control": "private, max-age=300"},
        )

    @app.post("/v1/search-jobs", status_code=202, response_model=JobAccepted, operation_id="createSearchJob")
    def submit_search(query: SearchRequest, key: IdempotencyKey, subject: Annotated[str, Depends(owner)],
                      request: Request, response: Response):
        accepted = store.submit_search(subject, key, query, request.state.request_id, now_epoch())
        job_headers(response, accepted)
        return accepted

    @app.get("/v1/jobs/{id}", response_model=JobStatus, operation_id="getJob")
    def get_job(id: str, subject: Annotated[str, Depends(owner)], response: Response):
        job = store.get_job(subject, id)
        if job.status in {"queued", "running"}:
            response.headers["Retry-After"] = "1"
        return job

    @app.delete("/v1/jobs/{id}", response_model=JobStatus, operation_id="cancelJob")
    def cancel_job(id: str, subject: Annotated[str, Depends(owner)]):
        return store.cancel_job(subject, id, now_epoch())

    @app.get("/v1/search-jobs/{id}/results", response_model=SearchResults, operation_id="listSearchResults")
    def get_results(id: str, subject: Annotated[str, Depends(owner)], cursor: str | None = None,
                    limit: Annotated[int, Query(ge=1, le=50)] = 20):
        offset = 0
        if cursor is not None:
            data = signed.decode("search-cursor", cursor)
            if not data or data.get("job") != id or not isinstance(data.get("offset"), int):
                raise ApiError(400, "INVALID_CURSOR", "结果游标无效，请重新打开列表。")
            offset = data["offset"]
        outcome, groups, sources, next_offset = store.read_results(subject, id, offset, limit, now_epoch())
        return SearchResults(
            job_id=id, outcome=outcome, groups=groups, sources=sources,
            next_cursor=None if next_offset is None else signed.encode("search-cursor", {"job": id, "offset": next_offset}),
        )

    @app.post("/v1/references", status_code=201, response_model=Reference, operation_id="createReference")
    def create_reference(body: CreateReference, key: IdempotencyKey, subject: Annotated[str, Depends(owner)]):
        if body.source_type == "upload":
            raise ApiError(403, "FEATURE_DISABLED", "内测版暂未启用云端上传。")
        now = now_epoch()
        ref_id, candidate = store.create_reference(subject, body.image_id, key, now, media.resolve)
        return reference_response(ref_id, candidate, now)

    @app.get("/v1/references/{id}", response_model=Reference, operation_id="getReference")
    def get_reference(id: str, subject: Annotated[str, Depends(owner)]):
        now = now_epoch()
        return reference_response(id, store.get_reference(id, now, subject), now)

    @app.delete("/v1/references/{id}", status_code=202, response_model=JobAccepted, operation_id="deleteReference")
    def delete_reference(id: str, key: IdempotencyKey, subject: Annotated[str, Depends(owner)],
                         request: Request, response: Response):
        accepted = store.delete_reference(subject, id, key, request.state.request_id, now_epoch())
        job_headers(response, accepted)
        return accepted

    @app.get("/v1/reference-media/{id}", include_in_schema=False)
    def reference_media(id: str, ticket: Annotated[str, Query(max_length=1024)]):
        data = signed.decode("reference-media", ticket)
        now = now_epoch()
        if not data or data.get("ref") != id or not isinstance(data.get("exp"), int):
            raise ApiError(404, "NOT_FOUND", "找不到该媒体。")
        if data["exp"] <= now:
            raise ApiError(410, "ASSET_EXPIRED", "媒体链接已过期。")
        candidate = store.get_reference(id, now)
        path, mime = media.resolve(candidate.media_key)
        return FileResponse(path, media_type=mime, headers={"X-Content-Type-Options": "nosniff"})

    return app
