from datetime import datetime
from typing import Annotated, Literal
from urllib.parse import urlsplit

from pydantic import (
    AfterValidator,
    AwareDatetime,
    BaseModel,
    Field,
    StringConstraints,
    field_validator,
    model_validator,
)

Identifier = Annotated[str, StringConstraints(min_length=1, max_length=128)]
MediaKey = Annotated[str, StringConstraints(pattern=r"^[a-zA-Z0-9_-]{1,100}\.(?:jpg|png)$")]
JobState = Literal["queued", "running", "succeeded", "failed", "cancelled"]
ResultOutcome = Literal["full", "partial", "empty", "fallback"]


def https_url(value: str) -> str:
    parts = urlsplit(value)
    if parts.scheme != "https" or not parts.hostname or parts.username or parts.password:
        raise ValueError("Expected an HTTPS link without credentials")
    return value


ExternalURL = Annotated[str, StringConstraints(max_length=2048), AfterValidator(https_url)]


class SearchPreferences(BaseModel):
    styles: list[Annotated[str, StringConstraints(max_length=32)]] = Field(default_factory=list, max_length=5)
    shot: Literal["any", "half_body", "full_body"] = "any"


class SearchRequest(BaseModel):
    itinerary_text: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=4000)]
    locale: Annotated[str, StringConstraints(min_length=2, max_length=35)] = "zh-CN"
    preferences: SearchPreferences = Field(default_factory=SearchPreferences)
    providers: list[Identifier] | None = Field(default=None, min_length=1, max_length=8)

    @field_validator("providers")
    @classmethod
    def distinct_providers(cls, value):
        if value and len(value) != len(set(value)):
            raise ValueError("Provider IDs must be distinct")
        return value


class PilotSession(BaseModel):
    session_id: str
    access_token: str
    token_type: Literal["Bearer"] = "Bearer"
    expires_at: datetime


class ErrorBody(BaseModel):
    code: str
    message: str
    retryable: bool = False
    request_id: str


class JobAccepted(BaseModel):
    job_id: str
    status: JobState
    status_url: str


class JobStatus(BaseModel):
    job_id: str
    type: Literal["search", "reference_deletion"]
    status: JobState
    stage: str | None
    created_at: datetime
    updated_at: datetime
    result_url: str | None
    error: ErrorBody | None


class ProviderCapability(BaseModel):
    provider_id: Identifier
    name: str
    status: Literal["enabled", "disabled", "degraded"]
    keyword_search: bool
    link_resolve: bool = False
    media_fetch: bool = False
    display_allowed: bool = False
    derivation_allowed: bool = False
    cloud_processing_allowed: bool = False
    engagement_read: bool = False
    reason: str | None = None


class ProviderList(BaseModel):
    items: list[ProviderCapability]


class InspirationSearchRequest(BaseModel):
    keyword: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=60)]
    platforms: list[Literal["xiaohongshu", "douyin"]] = Field(
        default_factory=lambda: ["xiaohongshu", "douyin"], min_length=1, max_length=2,
    )

    @field_validator("platforms")
    @classmethod
    def distinct_inspiration_platforms(cls, value):
        if len(value) != len(set(value)):
            raise ValueError("Inspiration platforms must be distinct")
        return value


class InspirationItem(BaseModel):
    id: str = Field(min_length=1, max_length=128)
    platform: Literal["xiaohongshu", "douyin"]
    platform_label: str
    title: str = Field(max_length=200)
    source_url: ExternalURL
    preview_url: str | None = Field(default=None, max_length=4096)
    author: str | None = Field(default=None, max_length=200)
    author_display: str = Field(max_length=200)
    width: int | None = Field(default=None, ge=1)
    height: int | None = Field(default=None, ge=1)
    review_only: Literal[True] = True
    training_allowed: Literal[False] = False


class InspirationSourceReport(BaseModel):
    platform: Literal["xiaohongshu", "douyin"]
    platform_label: str
    status: Literal["ok", "partial", "empty", "disabled", "timeout", "rate_limited", "error"]
    result_count: int = Field(ge=0)
    reason_code: str | None = None
    cached: bool = False


class InspirationSearchResponse(BaseModel):
    outcome: Literal["full", "partial", "empty", "failed"]
    items: list[InspirationItem] = Field(max_length=60)
    sources: list[InspirationSourceReport] = Field(max_length=4)
    notice: str | None = None


class SourceReport(BaseModel):
    provider_id: Identifier
    status: Literal["ok", "partial", "empty", "disabled", "timeout", "rate_limited", "error"]
    result_count: int = Field(ge=0)
    reason_code: str | None = None


class Rights(BaseModel):
    status: Literal["verified", "link_only", "revoked", "unknown"]
    link_allowed: bool
    preview_allowed: bool
    download_allowed: bool
    derivation_allowed: bool
    cloud_processing_allowed: bool
    license_code: str | None = None
    license_url: ExternalURL | None = None
    attribution: str | None = None
    expires_at: AwareDatetime | None = None


class CandidateData(BaseModel):
    provider_id: Identifier
    title: str = Field(max_length=300)
    source_url: ExternalURL
    thumbnail_url: ExternalURL | None = None
    author: str | None = None
    location_match: Literal["matched", "similar_scene", "unknown"]
    location_evidence: str | None = None
    rights: Rights


class CandidateInput(CandidateData):
    media_key: MediaKey | None = None


class ImageCandidate(CandidateData):
    image_id: Identifier


class GroupMetadata(BaseModel):
    group_id: Identifier
    day: int | None = Field(ge=1)
    place: str | None
    scene: str | None


class CandidateGroup(GroupMetadata):
    items: list[CandidateInput]


class ResultGroup(GroupMetadata):
    items: list[ImageCandidate]


class SearchBatch(BaseModel):
    outcome: ResultOutcome
    groups: list[CandidateGroup] = Field(max_length=50)
    sources: list[SourceReport] = Field(max_length=32)

    @model_validator(mode="after")
    def validate_batch(self):
        count = sum(len(group.items) for group in self.groups)
        if count > 200 or (self.outcome == "empty") != (count == 0):
            raise ValueError("Search outcome does not match candidate count")
        if len({group.group_id for group in self.groups}) != len(self.groups):
            raise ValueError("Search group IDs must be unique")
        return self


class SearchResults(BaseModel):
    job_id: Identifier
    outcome: ResultOutcome
    groups: list[ResultGroup]
    sources: list[SourceReport]
    next_cursor: str | None


class CreateReference(BaseModel):
    source_type: Literal["candidate", "upload"]
    image_id: Identifier | None = None
    upload_id: Identifier | None = None

    @model_validator(mode="after")
    def validate_source(self):
        if self.source_type == "candidate" and self.image_id and self.upload_id is None:
            return self
        if self.source_type == "upload" and self.upload_id and self.image_id is None:
            return self
        raise ValueError("Provide exactly one ID matching source_type")


class MediaLink(BaseModel):
    url: str
    expires_at: datetime


class Reference(BaseModel):
    reference_id: Identifier
    source_type: Literal["candidate"] = "candidate"
    rights: Rights
    media: MediaLink
    source_url: ExternalURL
