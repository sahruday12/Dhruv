"""Wire formats for /parse and /sync, plus the structured output Gemini must return."""

from __future__ import annotations

import datetime as dt
from typing import Any, Literal
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from pydantic import BaseModel, ConfigDict, Field, field_validator


def check_zone(value: str) -> str:
    try:
        ZoneInfo(value.strip())
    except (ZoneInfoNotFoundError, ValueError) as e:
        raise ValueError(f"unknown IANA time zone {value!r}") from e
    return value.strip()


# --- /parse ---------------------------------------------------------------------------------------


class ParseRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    #: What the user said or typed, e.g. "Hey Dhruv, remind me to call Mom every Sunday at 9 PM".
    text: str = Field(min_length=1, max_length=500)
    #: Zone the phone is in right now.
    device_tz: str
    #: Phone's local wall-clock time right now, ISO 8601 (an offset, if present, is ignored).
    local_iso: str
    #: The user's home zone (where people like Mom are), used to anchor fixed-time tasks.
    origin_tz: str

    _zones = field_validator("device_tz", "origin_tz")(lambda cls, v: check_zone(v))

    @field_validator("local_iso")
    @classmethod
    def _local(cls, v: str) -> str:
        try:
            dt.datetime.fromisoformat(v.strip())
        except ValueError as e:
            raise ValueError("local_iso must be ISO 8601, e.g. 2026-12-19T07:40:00") from e
        return v.strip()

    @property
    def local_now(self) -> dt.datetime:
        return dt.datetime.fromisoformat(self.local_iso).replace(tzinfo=None, microsecond=0)


class LlmResult(BaseModel):
    """Structured output requested from Gemini. Every field is validated again server-side."""

    kind: Literal["action", "clarify"]
    question: str | None = Field(None, description="Clarifying question when kind=clarify.")
    op: Literal["create", "update", "delete", "list"] | None = None
    title: str | None = Field(None, description="Short task title in sentence case, e.g. 'Call Mom'.")
    date: str | None = Field(None, description="YYYY-MM-DD of the (first) occurrence, in the task's zone.")
    time: str | None = Field(None, description="HH:MM 24-hour wall-clock time in the task's zone.")
    tz_policy: Literal["follow_user", "fixed_instant"] | None = None
    anchor_tz: str | None = Field(None, description="IANA zone the time belongs to (fixed_instant).")
    rrule: str | None = Field(None, description="RRULE subset, e.g. FREQ=WEEKLY;BYDAY=SU. null for one-off.")
    escalation_minutes: int | None = Field(None, description="Only if the user asked for re-ring spacing.")
    target_uid: str | None = Field(None, description="uid of the existing task for update/delete.")
    list_from: str | None = Field(None, description="YYYY-MM-DD start for list.")
    list_to: str | None = Field(None, description="YYYY-MM-DD end for list (inclusive).")


class TaskOut(BaseModel):
    title: str
    #: Wall-clock date-time of the first occurrence in the task's zone, "YYYY-MM-DDTHH:MM".
    local_time: str
    tz_policy: Literal["FOLLOW_USER", "FIXED_INSTANT"]
    anchor_tz: str
    rrule: str | None = None
    escalation_minutes: int | None = None


class ActionOut(BaseModel):
    op: Literal["create", "update", "delete", "list"]
    task: TaskOut | None = None
    target_uid: str | None = None
    target_title: str | None = None
    list_from: str | None = None
    list_to: str | None = None
    #: Human-readable line for the confirmation card.
    summary: str


class ParseResponse(BaseModel):
    kind: Literal["action", "clarify"]
    action: ActionOut | None = None
    question: str | None = None
    #: The text after removing the wake phrase, so the app can show what was understood.
    heard: str


# --- /sync ----------------------------------------------------------------------------------------


class TaskRecord(BaseModel):
    uid: str = Field(min_length=1, max_length=64)
    #: Device clock, epoch millis, of the last change. Last write wins on this value.
    updated_utc: int
    deleted: bool = False
    #: The task's fields as the app stores them (title, local_time, tz_policy, ...). Empty for deletions.
    data: dict[str, Any] = Field(default_factory=dict)


class SyncRequest(BaseModel):
    device_id: str = Field(min_length=1, max_length=64)
    #: Server sequence number returned by the previous sync (0 the first time).
    cursor: int = 0
    changes: list[TaskRecord] = Field(default_factory=list, max_length=5000)


class SyncResponse(BaseModel):
    cursor: int
    #: Records the device must apply (other devices' changes, and the winner where its own edit lost).
    changes: list[TaskRecord]
    #: Conflicts logged during this sync.
    conflicts: int


class Conflict(BaseModel):
    id: int
    uid: str
    reason: str
    winner_device: str
    loser_device: str
    winner: dict[str, Any]
    loser: dict[str, Any]
    at_utc: int


# --- Phase 4: devices and transcription -------------------------------------------------------------


class RegisterRequest(BaseModel):
    device_id: str = Field(min_length=8, max_length=64)
    #: Base64 DER (X.509 SubjectPublicKeyInfo) EC P-256 public key from the Android Keystore.
    public_key: str = Field(min_length=40, max_length=400)
    label: str = Field(default="phone", max_length=80)


class DeviceOut(BaseModel):
    device_id: str
    label: str
    registered_at: int
    last_seen: int | None
    revoked: bool


class TranscribeRequest(BaseModel):
    #: Base64 16 kHz mono 16-bit WAV, at most ~20 s.
    audio_wav_b64: str = Field(min_length=100, max_length=900_000)


class TranscribeResponse(BaseModel):
    text: str
