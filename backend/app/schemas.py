from datetime import date, datetime
import re
from typing import Annotated, Literal
from uuid import UUID
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError, available_timezones

from pydantic import AfterValidator, BaseModel, BeforeValidator, ConfigDict, Field, StringConstraints, model_validator


Locale = Literal["en-IN", "ml-IN"]
ActionType = Literal["create_reminder"]
Recurrence = Literal["daily", "once", "weekly"]
InputText = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=2000)]
ReplyText = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=3000)]

_TIME_24H_PATTERN = re.compile(r"^([01]\d|2[0-3]):[0-5]\d$")
_IANA_ZONE_PATTERN = re.compile(r"^(?:UTC|[A-Z][A-Za-z_]{1,30}(?:/[A-Za-z0-9_+.-]{1,40}){1,2})$")
_ISO_DATE_PATTERN = re.compile(r"^\d{4}-\d{2}-\d{2}$")
_PLACEHOLDER_MEDICINES = frozenset({
    "medicine",
    "my medicine",
    "the medicine",
    "medication",
    "my medication",
    "tablet",
    "tablets",
    "pill",
    "pills",
    "drug",
    "capsule",
    "unknown",
    "none",
    "n/a",
    "na",
    "unspecified",
    "medicine name",
    "മരുന്ന്",
    "എന്റെ മരുന്ന്",
    "ഗുളിക",
})


def _validate_medicine_name(value: str) -> str:
    cleaned = re.sub(r"\s+", " ", value).strip()
    if not cleaned or len(cleaned) > 120:
        raise ValueError("medicine_name must be 1 to 120 characters")
    if not any(ch.isalnum() for ch in cleaned):
        raise ValueError("medicine_name must contain letters or digits")
    if cleaned.casefold() in _PLACEHOLDER_MEDICINES:
        raise ValueError("medicine_name must name a specific medicine")
    return cleaned


def _validate_local_time(value: str) -> str:
    cleaned = value.strip()
    if not _TIME_24H_PATTERN.fullmatch(cleaned):
        raise ValueError("local_time must be 24-hour HH:MM")
    return cleaned


def _normalize_timezone(value: object) -> object:
    if value is None:
        return "Asia/Kolkata"
    if isinstance(value, str):
        return value.strip()
    return value


def _validate_timezone(value: str) -> str:
    if not value or len(value) > 64 or ".." in value or not _IANA_ZONE_PATTERN.fullmatch(value):
        raise ValueError("timezone must be a valid IANA time zone")
    zones = available_timezones()
    if zones and value != "UTC" and value not in zones:
        try:
            ZoneInfo(value)
        except ZoneInfoNotFoundError as exc:
            raise ValueError("unknown IANA time zone") from exc
    return value


def _normalize_optional_text(value: object) -> object:
    if value is None:
        return None
    if isinstance(value, str):
        stripped = value.strip()
        return stripped or None
    return value


def _validate_instruction_text(value: str | None) -> str | None:
    if value is None:
        return None
    if len(value) > 200:
        raise ValueError("instruction must be at most 200 characters")
    return value


def _validate_scheduled_date(value: str | None) -> str | None:
    if value is None:
        return None
    if not _ISO_DATE_PATTERN.fullmatch(value):
        raise ValueError("scheduled_date must be YYYY-MM-DD")
    date.fromisoformat(value)
    return value


MedicineName = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=120),
                         AfterValidator(_validate_medicine_name)]
LocalTime24 = Annotated[str, AfterValidator(_validate_local_time)]
IanaTimezone = Annotated[str, BeforeValidator(_normalize_timezone), AfterValidator(_validate_timezone)]
InstructionText = Annotated[str | None, BeforeValidator(_normalize_optional_text),
                            AfterValidator(_validate_instruction_text)]
ScheduledDate = Annotated[str | None, BeforeValidator(_normalize_optional_text),
                          AfterValidator(_validate_scheduled_date)]


class MessageInput(BaseModel):
    model_config = ConfigDict(extra="forbid")
    text: InputText
    locale: Locale
    source: Literal["typed", "voice", "handwriting"]


class ReminderDraftPayload(BaseModel):
    model_config = ConfigDict(extra="forbid")
    medicine_name: MedicineName
    local_time: LocalTime24
    timezone: IanaTimezone = "Asia/Kolkata"
    recurrence: Recurrence
    scheduled_date: ScheduledDate = None
    instruction: InstructionText = None

    @model_validator(mode="after")
    def validate_recurrence_fields(self) -> "ReminderDraftPayload":
        if self.recurrence == "daily" and self.scheduled_date is not None:
            self.scheduled_date = None
        return self


class ProposedReminderAction(ReminderDraftPayload):
    type: ActionType


class ConversationResult(BaseModel):
    model_config = ConfigDict(extra="forbid")
    reply_text: ReplyText
    proposed_action: ProposedReminderAction | None = None


class ReminderProposalAction(BaseModel):
    model_config = ConfigDict(extra="forbid")
    type: ActionType = "create_reminder"
    draft_id: UUID
    version: Annotated[int, Field(ge=1)]
    requires_confirmation: Literal[True] = True
    expires_at: datetime
    reminder: ReminderDraftPayload


class MessageResponse(BaseModel):
    request_id: UUID
    conversation_id: UUID
    reply_text: ReplyText
    locale: Locale
    action: ReminderProposalAction | None = None


class SpeechSynthesisInput(BaseModel):
    model_config = ConfigDict(extra="forbid")
    text: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=1000)]
    locale: Locale


class SpeechTiming(BaseModel):
    offset_ms: int
    duration_ms: int


class Viseme(BaseModel):
    offset_ms: int
    viseme_id: int


class TranscriptionResult(BaseModel):
    text: str
    timing: SpeechTiming | None


class TranscriptionResponse(TranscriptionResult):
    request_id: UUID
    locale: Locale


class SynthesisResult(BaseModel):
    voice: str
    content_type: Literal["audio/wav"] = "audio/wav"
    audio_base64: str
    duration_ms: int
    word_timings: list[SpeechTiming]
    visemes: list[Viseme]


class SynthesisResponse(SynthesisResult):
    request_id: UUID
    locale: Locale
