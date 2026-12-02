from datetime import date as DateValue, datetime as DateTimeValue
import re
from typing import Annotated, Literal
from uuid import UUID
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError, available_timezones

from pydantic import BaseModel, BeforeValidator, ConfigDict, Field, StringConstraints, field_validator


MedicineName = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=120)]
InstructionsText = Annotated[str, StringConstraints(strip_whitespace=True, max_length=300)]
DraftId = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=128)]
ContactName = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=120)]
RelationshipText = Annotated[str, StringConstraints(strip_whitespace=True, max_length=80)]

PHONE_PATTERN = re.compile(r"^\+?[0-9][0-9\-\s]{5,24}$")
TIME_24H_PATTERN = re.compile(r"^([01]\d|2[0-3]):([0-5]\d)$")

Recurrence = Literal["once", "daily", "weekly"]
ReminderEventAction = Literal["taken", "snoozed", "skipped"]


def require_explicit_true(value: object) -> bool:
    if value is not True:
        raise ValueError("Explicit confirmation must be true")
    return True


ExplicitTrue = Annotated[Literal[True], BeforeValidator(require_explicit_true)]


IANA_FALLBACK_PATTERN = re.compile(
    r"^(?:UTC|Etc/GMT(?:[+-]\d{1,2})?|(?:Africa|America|Antarctica|Arctic|Asia|Atlantic|Australia|Europe|Indian|Pacific)/[A-Za-z0-9_+-]+(?:/[A-Za-z0-9_+-]+)?)$"
)


def validate_iana_timezone(value: str) -> str:
    cleaned = value.strip()
    try:
        ZoneInfo(cleaned)
        return cleaned
    except (ZoneInfoNotFoundError, ValueError) as exc:
        if not available_timezones() and IANA_FALLBACK_PATTERN.fullmatch(cleaned):
            return cleaned
        raise ValueError("Invalid IANA timezone") from exc


class ReminderPayload(BaseModel):
    model_config = ConfigDict(extra="forbid")

    medicine_name: MedicineName
    local_time: str | None = None
    time: str | None = None
    scheduled_date: DateValue | None = None
    date: DateValue | None = None
    timezone: str = "Asia/Kolkata"
    recurrence: Recurrence
    instruction: InstructionsText | None = None
    instructions: InstructionsText | None = None

    @field_validator("local_time", "time")
    @classmethod
    def validate_24h_time(cls, value: str | None) -> str | None:
        if value is None:
            return None
        cleaned = value.strip()
        if not TIME_24H_PATTERN.fullmatch(cleaned):
            raise ValueError("Time must be unambiguous 24-hour HH:MM format")
        return cleaned

    @field_validator("timezone")
    @classmethod
    def validate_tz(cls, value: str) -> str:
        return validate_iana_timezone(value)

    @property
    def resolved_time(self) -> str:
        t = self.local_time or self.time
        if not t:
            raise ValueError("local_time is required")
        return t

    @property
    def resolved_date(self) -> DateValue | None:
        return self.scheduled_date or self.date

    @property
    def resolved_instructions(self) -> str | None:
        return self.instruction if self.instruction is not None else self.instructions

    def model_post_init(self, __context) -> None:
        if not (self.local_time or self.time):
            raise ValueError("local_time is required")
        if self.recurrence in ("once", "weekly") and self.resolved_date is None:
            raise ValueError("scheduled_date is required for once and weekly reminders")


class CreateReminderProposal(BaseModel):
    model_config = ConfigDict(extra="forbid")

    type: Literal["create_reminder"]
    draft_id: DraftId
    version: int = Field(ge=1, strict=True)
    requires_confirmation: ExplicitTrue
    expires_at: DateTimeValue | None = None
    reminder: ReminderPayload | None = None
    payload: ReminderPayload | None = None

    @property
    def resolved_payload(self) -> ReminderPayload:
        p = self.reminder or self.payload
        if p is None:
            raise ValueError("reminder payload is required")
        return p

    def model_post_init(self, __context) -> None:
        if self.reminder is None and self.payload is None:
            raise ValueError("reminder payload is required")


class ConfirmReminderRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    proposal: CreateReminderProposal
    confirmed: ExplicitTrue
    scheduled_locally: bool = False


class ActionDraftConfirmRequest(BaseModel):
    """Authoritative confirmation request: accepts only draft version and confirmation flag."""

    model_config = ConfigDict(extra="forbid")

    version: int = Field(ge=1, strict=True)
    confirmed: ExplicitTrue
    scheduled_locally: bool = False
    conversation_id: UUID | None = None


class ActionDraftCancelRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    version: int = Field(ge=1, strict=True)
    conversation_id: UUID


class DirectReminderCreate(BaseModel):
    model_config = ConfigDict(extra="forbid")

    medicine_name: MedicineName
    time: str
    date: DateValue
    timezone: str = "Asia/Kolkata"
    recurrence: Recurrence
    instructions: InstructionsText | None = None
    confirmed: ExplicitTrue

    @field_validator("time")
    @classmethod
    def validate_24h_time(cls, value: str) -> str:
        cleaned = value.strip()
        if not TIME_24H_PATTERN.fullmatch(cleaned):
            raise ValueError("Time must be unambiguous 24-hour HH:MM format")
        return cleaned

    @field_validator("timezone")
    @classmethod
    def validate_tz(cls, value: str) -> str:
        return validate_iana_timezone(value)


class ReminderUpdate(BaseModel):
    model_config = ConfigDict(extra="forbid")

    medicine_name: MedicineName | None = None
    time: str | None = None
    date: DateValue | None = None
    timezone: str | None = None
    recurrence: Recurrence | None = None
    instructions: InstructionsText | None = None
    enabled: bool | None = None

    @field_validator("time")
    @classmethod
    def validate_24h_time(cls, value: str | None) -> str | None:
        if value is None:
            return None
        cleaned = value.strip()
        if not TIME_24H_PATTERN.fullmatch(cleaned):
            raise ValueError("Time must be unambiguous 24-hour HH:MM format")
        return cleaned

    @field_validator("timezone")
    @classmethod
    def validate_tz(cls, value: str | None) -> str | None:
        if value is None:
            return None
        return validate_iana_timezone(value)


class ReminderRecord(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: UUID
    owner_id: UUID
    medicine_name: str
    time: str
    date: DateValue
    timezone: str
    recurrence: Recurrence
    instructions: str | None = None
    enabled: bool
    version: int
    confirmed_at: DateTimeValue
    created_at: DateTimeValue
    updated_at: DateTimeValue


class ConfirmReminderResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    request_id: UUID
    status: Literal["confirmed", "already_confirmed"]
    scheduled_locally: bool
    reminder: ReminderRecord


class ReminderEventCreate(BaseModel):
    model_config = ConfigDict(extra="forbid")

    action: ReminderEventAction
    recorded_at: DateTimeValue | None = None


class ReminderEventRecord(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: UUID
    owner_id: UUID
    reminder_id: UUID
    action: ReminderEventAction
    recorded_at: DateTimeValue


class TrustedContactCreate(BaseModel):
    model_config = ConfigDict(extra="forbid")

    contact_name: ContactName
    phone_number: str
    relationship: RelationshipText | None = None
    is_primary: bool = False

    @field_validator("phone_number")
    @classmethod
    def validate_phone(cls, value: str) -> str:
        cleaned = value.strip()
        digits = [c for c in cleaned if c.isdigit()]
        if not PHONE_PATTERN.fullmatch(cleaned) or len(digits) < 6 or len(digits) > 15:
            raise ValueError("Invalid phone number format")
        return cleaned


class TrustedContactUpdate(BaseModel):
    model_config = ConfigDict(extra="forbid")

    contact_name: ContactName | None = None
    phone_number: str | None = None
    relationship: RelationshipText | None = None
    is_primary: bool | None = None

    @field_validator("phone_number")
    @classmethod
    def validate_phone(cls, value: str | None) -> str | None:
        if value is None:
            return None
        cleaned = value.strip()
        digits = [c for c in cleaned if c.isdigit()]
        if not PHONE_PATTERN.fullmatch(cleaned) or len(digits) < 6 or len(digits) > 15:
            raise ValueError("Invalid phone number format")
        return cleaned


class TrustedContactRecord(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: UUID
    owner_id: UUID
    contact_name: str
    phone_number: str
    relationship: str | None = None
    is_primary: bool
    created_at: DateTimeValue
    updated_at: DateTimeValue
