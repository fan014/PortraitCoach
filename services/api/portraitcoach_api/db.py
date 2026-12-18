import hashlib
import hmac
import json
import time
from contextlib import contextmanager
from dataclasses import dataclass
from datetime import UTC, datetime
from secrets import token_urlsafe
from uuid import uuid4

from sqlalchemy import JSON, ForeignKey, Index, String, and_, create_engine, delete, event, func, or_, select
from sqlalchemy.dialects.postgresql import insert as pg_insert
from sqlalchemy.dialects.sqlite import insert as sqlite_insert
from sqlalchemy.orm import DeclarativeBase, Mapped, Session, mapped_column

from .config import Settings
from .errors import ApiError
from .schemas import JobAccepted, JobStatus, PilotSession, Rights, SearchBatch, SearchRequest


def now_epoch() -> int:
    return int(time.time())


def timestamp(value: int) -> datetime:
    return datetime.fromtimestamp(value, UTC)


def digest(value: str) -> str:
    return hashlib.sha256(value.encode()).hexdigest()


def new_id() -> str:
    return uuid4().hex


class Base(DeclarativeBase):
    pass


class SessionRow(Base):
    __tablename__ = "pilot_sessions"
    id: Mapped[str] = mapped_column(String(32), primary_key=True)
    owner: Mapped[str] = mapped_column(String(64), index=True)
    token_hash: Mapped[str] = mapped_column(String(64), unique=True)
    pilot_key_hash: Mapped[str] = mapped_column(String(64))
    created_at: Mapped[int]
    expires_at: Mapped[int]


class JobRow(Base):
    __tablename__ = "jobs"
    __table_args__ = (Index("ix_jobs_queue", "status", "created_at"),)
    id: Mapped[str] = mapped_column(String(32), primary_key=True)
    owner: Mapped[str] = mapped_column(String(64), index=True)
    kind: Mapped[str] = mapped_column(String(32))
    status: Mapped[str] = mapped_column(String(16), default="queued")
    request_id: Mapped[str] = mapped_column(String(32))
    created_at: Mapped[int]
    updated_at: Mapped[int]
    expires_at: Mapped[int]
    input: Mapped[dict | None] = mapped_column(JSON)
    result: Mapped[dict | None] = mapped_column(JSON)
    error: Mapped[dict | None] = mapped_column(JSON)
    lease_id: Mapped[str | None] = mapped_column(String(32))
    lease_until: Mapped[int | None]
    attempts: Mapped[int] = mapped_column(default=0)


class IdempotencyRow(Base):
    __tablename__ = "idempotency_keys"
    owner: Mapped[str] = mapped_column(String(64), primary_key=True)
    scope: Mapped[str] = mapped_column(String(64), primary_key=True)
    key: Mapped[str] = mapped_column(String(128), primary_key=True)
    body_hash: Mapped[str] = mapped_column(String(64))
    resource_id: Mapped[str] = mapped_column(String(32))
    expires_at: Mapped[int]


class CandidateRow(Base):
    __tablename__ = "image_candidates"
    id: Mapped[str] = mapped_column(String(32), primary_key=True)
    job_id: Mapped[str] = mapped_column(ForeignKey("jobs.id", ondelete="CASCADE"), index=True)
    data: Mapped[dict] = mapped_column(JSON)
    media_key: Mapped[str | None] = mapped_column(String(104))
    revoked: Mapped[bool] = mapped_column(default=False)


class ReferenceRow(Base):
    __tablename__ = "reference_images"
    id: Mapped[str] = mapped_column(String(32), primary_key=True)
    owner: Mapped[str] = mapped_column(String(64), index=True)
    candidate_id: Mapped[str] = mapped_column(ForeignKey("image_candidates.id", ondelete="CASCADE"), index=True)
    deletion_job_id: Mapped[str | None] = mapped_column(String(32))


@dataclass(frozen=True)
class Lease:
    job_id: str
    lease_id: str
    kind: str
    payload: dict
    request_id: str
    deadline: int


def error_body(job: JobRow, code: str, message: str, retryable: bool) -> dict:
    return {"code": code, "message": message, "retryable": retryable, "request_id": job.request_id}


def finish_job(job: JobRow, status: str, now: int, *, error=None, result=None) -> None:
    job.status = status
    job.updated_at = now
    job.result = result
    job.error = error
    job.input = None
    job.lease_id = None
    job.lease_until = None


class Store:
    def __init__(self, settings: Settings):
        self.settings = settings
        self.engine = create_engine(settings.database_url, pool_pre_ping=True, hide_parameters=True)
        self.sqlite = self.engine.dialect.name == "sqlite"
        if not self.sqlite and self.engine.dialect.name != "postgresql":
            raise ValueError("Business API supports SQLite and PostgreSQL")
        if self.sqlite:
            if self.engine.url.database in {None, "", ":memory:"}:
                raise ValueError("Use a file-backed SQLite database")
            event.listen(self.engine, "connect", self._configure_sqlite)

    @staticmethod
    def _configure_sqlite(connection, _record):
        connection.execute("PRAGMA foreign_keys=ON")
        connection.execute("PRAGMA busy_timeout=5000")

    def initialize(self) -> None:
        if self.sqlite:
            with self.engine.connect() as conn:
                conn.exec_driver_sql("PRAGMA journal_mode=WAL")
        Base.metadata.create_all(self.engine)

    @contextmanager
    def transaction(self, write=False):
        with Session(self.engine, expire_on_commit=False) as session, session.begin():
            if write and self.sqlite:
                session.connection().exec_driver_sql("BEGIN IMMEDIATE")
            yield session

    def guest_key(self, owner: str) -> str:
        return hmac.digest(self.settings.signing_key, owner.encode(), "sha256").hex()

    def issue_session(self, owner: str, pilot_key: str, now: int) -> PilotSession:
        token = token_urlsafe(32)
        row = SessionRow(
            id=new_id(), owner=owner, token_hash=digest(token), pilot_key_hash=digest(pilot_key),
            created_at=now, expires_at=now + self.settings.session_ttl,
        )
        with self.transaction(write=True) as session:
            recent = session.scalar(select(func.count()).select_from(SessionRow).where(
                SessionRow.owner == owner, SessionRow.created_at > now - 3600,
            ))
            if recent >= 30:
                raise ApiError(429, "RATE_LIMITED", "会话创建过于频繁。", retry_after=3600)
            session.add(row)
        return PilotSession(session_id=row.id, access_token=token, expires_at=timestamp(row.expires_at))

    def authenticate(self, token: str, now: int) -> str:
        with self.transaction() as session:
            row = session.scalar(select(SessionRow).where(SessionRow.token_hash == digest(token)))
        if row is None:
            raise ApiError(401, "INVALID_TOKEN", "业务会话无效。")
        current_key = self.settings.pilot_keys.get(row.owner)
        if row.owner.startswith("g:") and self.settings.guest_sessions:
            current_key = self.guest_key(row.owner)
        if row.expires_at <= now or current_key is None or digest(current_key) != row.pilot_key_hash:
            raise ApiError(401, "SESSION_EXPIRED", "会话已失效，请重试。")
        return row.owner

    def _reserve(self, session, owner, scope, key, body, now):
        """The unique reservation and its resource commit in one transaction."""
        body_hash = digest(json.dumps(body, sort_keys=True, ensure_ascii=False, separators=(",", ":")))
        row_id = new_id()
        insert = sqlite_insert if self.sqlite else pg_insert
        statement = insert(IdempotencyRow).values(
            owner=owner, scope=scope, key=key, body_hash=body_hash,
            resource_id=row_id, expires_at=now + self.settings.result_ttl * 2,
        ).on_conflict_do_nothing(index_elements=["owner", "scope", "key"])
        if session.execute(statement).rowcount == 1:
            return row_id, False
        prior = session.get(IdempotencyRow, (owner, scope, key))
        if prior.body_hash != body_hash:
            raise ApiError(409, "IDEMPOTENCY_CONFLICT", "同一幂等键已用于不同请求。")
        return prior.resource_id, True

    def _new_job(self, job_id, owner, kind, payload, req_id, now):
        return JobRow(
            id=job_id, owner=owner, kind=kind, status="queued", input=payload,
            request_id=req_id, created_at=now, updated_at=now, expires_at=now + self.settings.result_ttl,
        )

    @staticmethod
    def _owned_job(session, owner, job_id, *, lock=False):
        statement = select(JobRow).where(JobRow.id == job_id, JobRow.owner == owner)
        job = session.scalar(statement.with_for_update() if lock else statement)
        if job is None:
            raise ApiError(404, "NOT_FOUND", "找不到该任务。")
        return job

    @staticmethod
    def _accepted(job):
        return JobAccepted(job_id=job.id, status=job.status, status_url=f"/v1/jobs/{job.id}")

    def submit_search(self, owner: str, key: str, query: SearchRequest, req_id: str, now: int) -> JobAccepted:
        body = query.model_dump(mode="json")
        with self.transaction(write=True) as session:
            job_id, replay = self._reserve(session, owner, "create-search", key, body, now)
            if replay:
                return self._accepted(self._owned_job(session, owner, job_id))
            recent = session.scalar(select(func.count()).select_from(JobRow).where(
                JobRow.owner == owner, JobRow.kind == "search", JobRow.created_at > now - 3600,
            ))
            if recent >= self.settings.job_limit_per_hour:
                raise ApiError(429, "RATE_LIMITED", "行程搜索提交过于频繁。", retry_after=3600)
            if owner.startswith("g:"):
                # Reinstalling can create a new guest. Bound total work on the single worker.
                pending = session.scalar(select(func.count()).select_from(JobRow).where(
                    JobRow.kind == "search", JobRow.status.in_(["queued", "running"]),
                ))
                if pending >= 8:
                    raise ApiError(429, "RATE_LIMITED", "搜索队列已满，请稍后重试。", retry_after=30)
            job = self._new_job(job_id, owner, "search", body, req_id, now)
            session.add(job)
            return self._accepted(job)

    @staticmethod
    def _job_status(job: JobRow) -> JobStatus:
        result_url = None
        if job.kind == "search" and job.status == "succeeded":
            result_url = f"/v1/search-jobs/{job.id}/results"
        return JobStatus(
            job_id=job.id, type=job.kind, status=job.status, stage=job.status,
            created_at=timestamp(job.created_at), updated_at=timestamp(job.updated_at),
            result_url=result_url, error=job.error,
        )

    def get_job(self, owner: str, job_id: str) -> JobStatus:
        with self.transaction() as session:
            return self._job_status(self._owned_job(session, owner, job_id))

    def cancel_job(self, owner: str, job_id: str, now: int) -> JobStatus:
        with self.transaction(write=True) as session:
            job = self._owned_job(session, owner, job_id, lock=True)
            if job.status == "cancelled":
                return self._job_status(job)
            if job.status not in {"queued", "running"} or job.kind == "reference_deletion":
                raise ApiError(409, "JOB_TERMINAL", "此任务无法取消。")
            finish_job(job, "cancelled", now)
            return self._job_status(job)

    def claim(self, now: int) -> Lease | None:
        with self.transaction(write=True) as session:
            queue = select(JobRow).where(or_(
                JobRow.status == "queued",
                and_(JobRow.status == "running", JobRow.lease_until <= now),
            )).order_by(JobRow.created_at, JobRow.id).limit(1).with_for_update(skip_locked=True)
            job = session.scalar(queue)
            if job is None:
                return None
            if job.attempts >= 3 or job.expires_at <= now:
                finish_job(job, "failed", now, error=error_body(job, "JOB_EXPIRED", "处理时间过长，请重新提交。", True))
                return None
            job.status = "running"
            job.attempts += 1
            job.updated_at = now
            job.lease_id = new_id()
            job.lease_until = min(now + self.settings.lease_seconds, job.expires_at)
            return Lease(job.id, job.lease_id, job.kind, job.input or {}, job.request_id, job.lease_until)

    def complete(self, lease: Lease, now: int, *, batch: SearchBatch | None = None,
                 failure: tuple[str, str, bool] | None = None) -> bool:
        with self.transaction(write=True) as session:
            job = session.scalar(select(JobRow).where(JobRow.id == lease.job_id).with_for_update())
            if job is None or job.status != "running" or job.lease_id != lease.lease_id or job.lease_until <= now:
                return False
            if failure:
                finish_job(job, "failed", now, error=error_body(job, *failure))
            elif job.kind == "reference_deletion":
                session.execute(delete(ReferenceRow).where(ReferenceRow.deletion_job_id == job.id))
                finish_job(job, "succeeded", now)
            elif batch is not None:
                groups = []
                for group in batch.groups:
                    image_ids = []
                    for item in group.items:
                        rights = item.rights
                        if not rights.link_allowed or rights.status == "revoked" or (
                            rights.expires_at and rights.expires_at.timestamp() <= now
                        ):
                            continue
                        data = item.model_dump(mode="json", exclude={"media_key"})
                        if rights.status == "link_only":
                            data["rights"]["preview_allowed"] = False
                        if not data["rights"]["preview_allowed"]:
                            data["thumbnail_url"] = None
                        if rights.status != "verified" or not (rights.download_allowed and rights.derivation_allowed and item.media_key):
                            for field in ("download_allowed", "derivation_allowed", "cloud_processing_allowed"):
                                data["rights"][field] = False
                        media_key = item.media_key if data["rights"]["derivation_allowed"] else None
                        row = CandidateRow(id=new_id(), job_id=job.id, data=data, media_key=media_key)
                        session.add(row)
                        image_ids.append(row.id)
                    groups.append({**group.model_dump(exclude={"items"}), "image_ids": image_ids})
                kept = [candidate for group in groups for candidate in group["image_ids"]]
                finish_job(job, "succeeded", now, result={
                    "outcome": batch.outcome if kept else "empty", "groups": groups,
                    "sources": [entry.model_dump(mode="json") for entry in batch.sources],
                })
            else:
                raise ValueError("A completed search requires a result")
            return True

    def read_results(self, owner, job_id, offset, limit, now):
        with self.transaction() as session:
            job = self._owned_job(session, owner, job_id)
            if job.kind != "search":
                raise ApiError(404, "NOT_FOUND", "找不到该搜索任务。")
            if job.expires_at <= now:
                raise ApiError(410, "RESULT_EXPIRED", "搜索结果已过期，请重新搜索。")
            if job.status != "succeeded":
                code = "JOB_NOT_READY" if job.status in {"queued", "running"} else "JOB_TERMINAL"
                raise ApiError(409, code, "该任务没有可读取的搜索结果。")
            batch = job.result
            ordered = [(group, id_) for group in batch["groups"] for id_ in group["image_ids"]]
            page = ordered[offset:offset + limit]
            rows = session.scalars(select(CandidateRow).where(CandidateRow.id.in_([id_ for _, id_ in page])))
            candidates = {row.id: row for row in rows}
            groups = {}
            for group, id_ in page:
                candidate = candidates.get(id_)
                if candidate is None or candidate.revoked or self._rights_expired(candidate, now):
                    continue
                if group["group_id"] not in groups:
                    groups[group["group_id"]] = {k: v for k, v in group.items() if k != "image_ids"}
                    groups[group["group_id"]]["items"] = []
                groups[group["group_id"]]["items"].append({"image_id": candidate.id, **candidate.data})
            next_offset = offset + len(page) if offset + len(page) < len(ordered) else None
            return batch["outcome"], list(groups.values()), batch["sources"], next_offset

    @staticmethod
    def _rights_expired(candidate, now):
        deadline = Rights.model_validate(candidate.data["rights"]).expires_at
        return deadline is not None and deadline.timestamp() <= now

    def _usable_candidate(self, session, owner, candidate_id, now):
        row = session.execute(select(CandidateRow, JobRow).join(JobRow).where(
            CandidateRow.id == candidate_id, JobRow.owner == owner,
        )).one_or_none()
        if row is None or row[1].status != "succeeded":
            raise ApiError(404, "NOT_FOUND", "找不到该图片。")
        candidate, job = row
        if candidate.revoked or candidate.data["rights"]["status"] == "revoked":
            raise ApiError(410, "ASSET_REVOKED", "候选图片已撤销。")
        if job.expires_at <= now or self._rights_expired(candidate, now):
            raise ApiError(410, "ASSET_EXPIRED", "候选图片已过期。")
        rights = candidate.data["rights"]
        if not (rights["status"] == "verified" and rights["download_allowed"]
                and rights["derivation_allowed"] and candidate.media_key):
            raise ApiError(403, "SOURCE_PERMISSION_REQUIRED", "该图片无法用于生成拍摄轮廓。")
        return candidate

    @staticmethod
    def _read_reference(session, ref_id, owner=None, *, lock=False):
        statement = select(ReferenceRow).where(ReferenceRow.id == ref_id)
        if owner is not None:
            statement = statement.where(ReferenceRow.owner == owner)
        ref = session.scalar(statement.with_for_update() if lock else statement)
        if ref is None:
            raise ApiError(404, "NOT_FOUND", "找不到该参考图。")
        return ref

    def create_reference(self, owner, image_id, key, now, media_exists):
        with self.transaction(write=True) as session:
            ref_id, replay = self._reserve(session, owner, "create-ref", key, {"image_id": image_id}, now)
            candidate = self._usable_candidate(session, owner, image_id, now)
            media_exists(candidate.media_key)
            if replay:
                ref = self._read_reference(session, ref_id, owner)
                if ref.deletion_job_id:
                    raise ApiError(410, "ASSET_REVOKED", "参考图已撤销。")
            else:
                session.add(ReferenceRow(id=ref_id, owner=owner, candidate_id=image_id))
            return ref_id, candidate

    def get_reference(self, ref_id, now, owner=None):
        with self.transaction() as session:
            ref = self._read_reference(session, ref_id, owner)
            if ref.deletion_job_id:
                raise ApiError(410, "ASSET_REVOKED", "参考图已撤销。")
            return self._usable_candidate(session, ref.owner, ref.candidate_id, now)

    def delete_reference(self, owner, ref_id, key, req_id, now):
        with self.transaction(write=True) as session:
            job_id, replay = self._reserve(session, owner, f"delete-ref:{ref_id}", key, {}, now)
            if replay:
                return self._accepted(self._owned_job(session, owner, job_id))
            ref = self._read_reference(session, ref_id, owner, lock=True)
            if ref.deletion_job_id:
                old = self._owned_job(session, owner, ref.deletion_job_id)
                session.get(IdempotencyRow, (owner, f"delete-ref:{ref_id}", key)).resource_id = old.id
                return self._accepted(old)
            job = self._new_job(job_id, owner, "reference_deletion", {}, req_id, now)
            session.add(job)
            ref.deletion_job_id = job_id
            return self._accepted(job)

    def purge(self, now: int):
        with self.transaction(write=True) as session:
            session.execute(delete(SessionRow).where(SessionRow.expires_at <= now - 3600))
            session.execute(delete(IdempotencyRow).where(IdempotencyRow.expires_at <= now))
            session.execute(delete(JobRow).where(JobRow.expires_at <= now - self.settings.result_ttl))
