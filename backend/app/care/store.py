from dataclasses import dataclass
from datetime import UTC, date, datetime
from threading import Lock
from typing import Any, Protocol
from uuid import UUID, uuid4
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

import httpx

from ..config import Settings
from ..errors import ApiError, timed_out, unauthorized, unavailable
from .schemas import (
    ConfirmReminderRequest,
    CreateReminderProposal,
    DirectReminderCreate,
    ReminderEventCreate,
    ReminderEventRecord,
    ReminderPayload,
    ReminderRecord,
    ReminderUpdate,
    TrustedContactCreate,
    TrustedContactRecord,
    TrustedContactUpdate,
)


def current_date_in_tz(timezone_name: str) -> date:
    try:
        return datetime.now(ZoneInfo(timezone_name)).date()
    except ZoneInfoNotFoundError:
        return datetime.now(UTC).date()


def not_found(resource: str = "Record") -> ApiError:
    return ApiError(404, "NOT_FOUND", f"{resource} not found.")


@dataclass(frozen=True)
class AuthoritativeDraft:
    draft_id: str
    owner_id: UUID
    version: int
    expires_at: datetime
    status: str  # "pending" | "confirmed" | "cancelled"
    payload: ReminderPayload


class DraftStoreProtocol(Protocol):
    def get_authoritative_draft(self, owner_id: UUID, draft_id: str, version: int) -> AuthoritativeDraft: ...
    def mark_confirmed(self, owner_id: UUID, draft_id: str, version: int) -> None: ...
    def reserve(self, owner_id: UUID, draft_id: str, version: int) -> None: ...


class ConversationDraftStoreAdapter:
    """Adapter bridging Member 1's ActionDraftStore (verify_confirmable/mark_confirmed) to DraftStoreProtocol."""

    def __init__(self, action_draft_store: Any) -> None:
        self._store = action_draft_store

    def get_authoritative_draft(self, owner_id: UUID, draft_id: str, version: int) -> AuthoritativeDraft:
        try:
            draft_uuid = UUID(draft_id)
        except ValueError:
            raise not_found("Reminder draft") from None
        stored = self._store.read_for_confirmation(owner_id, draft_uuid, version)
        payload = ReminderPayload(
            medicine_name=stored.payload.medicine_name,
            local_time=stored.payload.local_time,
            scheduled_date=stored.payload.scheduled_date,
            timezone=stored.payload.timezone,
            recurrence=stored.payload.recurrence,
            instruction=stored.payload.instruction,
        )
        return AuthoritativeDraft(
            draft_id=str(stored.draft_id),
            owner_id=stored.owner_id,
            version=stored.version,
            expires_at=stored.expires_at,
            status=stored.status,
            payload=payload,
        )

    def mark_confirmed(self, owner_id: UUID, draft_id: str, version: int) -> None:
        self._store.complete_reserved_confirmation(owner_id, UUID(draft_id), version)

    def reserve(self, owner_id: UUID, draft_id: str, version: int) -> None:
        self._store.reserve_confirmation(owner_id, UUID(draft_id), version)


class InMemoryDraftStore:
    """Test/contract adapter mirroring Member 1's ActionDraftStore."""

    def __init__(self) -> None:
        self._lock = Lock()
        self._drafts: dict[str, AuthoritativeDraft] = {}

    def reserve(self, owner_id: UUID, draft_id: str, version: int) -> None:
        pass  # Explicit fixture. The care store serializes writes in memory.

    def put(self, draft: AuthoritativeDraft) -> None:
        with self._lock:
            self._drafts[draft.draft_id] = draft

    def get_authoritative_draft(self, owner_id: UUID, draft_id: str, version: int) -> AuthoritativeDraft:
        now = datetime.now(UTC)
        with self._lock:
            draft = self._drafts.get(draft_id)
            if draft is None:
                raise not_found("Reminder draft")
            if draft.owner_id != owner_id:
                raise ApiError(403, "FORBIDDEN", "You cannot access this reminder draft.")
            expires_utc = draft.expires_at if draft.expires_at.tzinfo else draft.expires_at.replace(tzinfo=UTC)
            if expires_utc <= now:
                raise ApiError(409, "DRAFT_EXPIRED", "This reminder proposal has expired.")
            if draft.status != "pending" or draft.version != version:
                raise ApiError(409, "STALE_DRAFT", "This reminder proposal is outdated.")
            return draft

    def mark_confirmed(self, owner_id: UUID, draft_id: str, version: int) -> None:
        with self._lock:
            draft = self._drafts.get(draft_id)
            if draft is not None and draft.owner_id == owner_id and draft.version == version:
                self._drafts[draft_id] = AuthoritativeDraft(
                    draft_id=draft.draft_id,
                    owner_id=draft.owner_id,
                    version=draft.version,
                    expires_at=draft.expires_at,
                    status="confirmed",
                    payload=draft.payload,
                )


def validate_proposal_against_authoritative(
    authoritative: AuthoritativeDraft,
    proposal: CreateReminderProposal | None,
) -> None:
    if proposal is None:
        return
    if proposal.draft_id != authoritative.draft_id or proposal.version != authoritative.version:
        raise ApiError(409, "STALE_DRAFT", "Draft identifier or version mismatch.")
    if proposal.expires_at is not None:
        prop_exp = proposal.expires_at if proposal.expires_at.tzinfo else proposal.expires_at.replace(tzinfo=UTC)
        auth_exp = authoritative.expires_at if authoritative.expires_at.tzinfo else authoritative.expires_at.replace(tzinfo=UTC)
        if prop_exp != auth_exp:
            raise ApiError(422, "INVALID_INPUT", "Proposal expiry does not match authoritative draft.")
    submitted = proposal.resolved_payload
    auth_p = authoritative.payload
    if (
        submitted.medicine_name != auth_p.medicine_name
        or submitted.resolved_time != auth_p.resolved_time
        or submitted.resolved_date != auth_p.resolved_date
        or submitted.timezone != auth_p.timezone
        or submitted.recurrence != auth_p.recurrence
        or submitted.resolved_instructions != auth_p.resolved_instructions
    ):
        raise ApiError(422, "INVALID_INPUT", "Proposal details do not match authoritative draft.")


class CareStoreProtocol(Protocol):
    async def confirm_draft(
        self,
        owner_id: UUID,
        access_token: str,
        draft_id: str,
        version: int,
        draft_store: DraftStoreProtocol | None,
        client_proposal: CreateReminderProposal | None = None,
    ) -> tuple[str, ReminderRecord]: ...

    async def create_reminder(self, owner_id: UUID, access_token: str, req: DirectReminderCreate) -> ReminderRecord: ...
    async def list_reminders(self, owner_id: UUID, access_token: str) -> list[ReminderRecord]: ...
    async def update_reminder(self, owner_id: UUID, access_token: str, reminder_id: UUID, req: ReminderUpdate) -> ReminderRecord: ...
    async def delete_reminder(self, owner_id: UUID, access_token: str, reminder_id: UUID) -> None: ...
    async def record_event(self, owner_id: UUID, access_token: str, reminder_id: UUID, req: ReminderEventCreate) -> ReminderEventRecord: ...
    async def list_events(self, owner_id: UUID, access_token: str, reminder_id: UUID) -> list[ReminderEventRecord]: ...
    async def create_contact(self, owner_id: UUID, access_token: str, req: TrustedContactCreate) -> TrustedContactRecord: ...
    async def list_contacts(self, owner_id: UUID, access_token: str) -> list[TrustedContactRecord]: ...
    async def update_contact(self, owner_id: UUID, access_token: str, contact_id: UUID, req: TrustedContactUpdate) -> TrustedContactRecord: ...
    async def delete_contact(self, owner_id: UUID, access_token: str, contact_id: UUID) -> None: ...


class SupabaseCareStore:
    """Live Supabase PostgREST + RPC persistence adapter using the caller's Bearer token (RLS enforced)."""

    def __init__(self, client: httpx.AsyncClient, settings: Settings) -> None:
        self.client = client
        self.settings = settings
        self.rest_url = f"{str(settings.supabase_url).rstrip('/')}/rest/v1"

    def _headers(self, access_token: str, prefer: str | None = None, *, api_key: str | None = None) -> dict[str, str]:
        headers = {
            "apikey": api_key or self.settings.supabase_publishable_key.get_secret_value(),
            "Content-Type": "application/json",
        }
        if not (api_key and api_key.startswith("sb_secret_")):
            headers["Authorization"] = f"Bearer {access_token}"
        if prefer:
            headers["Prefer"] = prefer
        return headers

    async def _request(
        self,
        method: str,
        path: str,
        access_token: str,
        *,
        params: dict[str, str] | None = None,
        json_body: Any = None,
        prefer: str | None = None,
        api_key: str | None = None,
    ) -> Any:
        try:
            response = await self.client.request(
                method,
                f"{self.rest_url}/{path.lstrip('/')}",
                params=params,
                json=json_body,
                headers=self._headers(access_token, prefer, api_key=api_key),
            )
        except (TimeoutError, httpx.TimeoutException):
            raise timed_out() from None
        except httpx.RequestError:
            raise unavailable() from None

        if response.status_code in (401, 403):
            if api_key is not None:
                raise ApiError(503, "CARE_CONFIGURATION_ERROR", "Reminder confirmation is unavailable.")
            raise unauthorized()
        if response.status_code == 409:
            raise ApiError(409, "STALE_DRAFT", "Conflict while updating healthcare record.")
        if response.status_code in (400, 422):
            detail = ""
            try:
                body = response.json()
                detail = str(body.get("message", ""))
            except ValueError:
                pass
            if "DRAFT_EXPIRED" in detail:
                raise ApiError(409, "DRAFT_EXPIRED", "This reminder proposal has expired.")
            if "STALE_DRAFT" in detail:
                raise ApiError(409, "STALE_DRAFT", "This reminder proposal is outdated.")
            if "NOT_FOUND" in detail:
                raise not_found("Record")
            if "23505" in detail or "duplicate key" in detail.lower():
                raise ApiError(409, "CONFLICT", "Duplicate healthcare record.")
            raise ApiError(422, "INVALID_INPUT", "Invalid healthcare data.")
        if response.status_code >= 500:
            raise unavailable()
        if response.status_code == 204 or not response.content:
            return None
        try:
            return response.json()
        except ValueError:
            raise ApiError(502, "PROVIDER_ERROR", "Invalid database response.") from None

    @staticmethod
    def _row_to_reminder(row: dict[str, Any]) -> ReminderRecord:
        return ReminderRecord(
            id=UUID(row["id"]),
            owner_id=UUID(row["owner_id"]),
            medicine_name=row["medicine_name"],
            time=str(row["reminder_time"])[:5],
            date=date.fromisoformat(str(row["reminder_date"])),
            timezone=row["timezone"],
            recurrence=row["recurrence"],
            instructions=row.get("instructions"),
            enabled=bool(row["enabled"]),
            version=int(row["version"]),
            confirmed_at=datetime.fromisoformat(str(row["confirmed_at"]).replace("Z", "+00:00")),
            created_at=datetime.fromisoformat(str(row["created_at"]).replace("Z", "+00:00")),
            updated_at=datetime.fromisoformat(str(row["updated_at"]).replace("Z", "+00:00")),
        )

    @staticmethod
    def _row_to_event(row: dict[str, Any]) -> ReminderEventRecord:
        return ReminderEventRecord(
            id=UUID(row["id"]),
            owner_id=UUID(row["owner_id"]),
            reminder_id=UUID(row["reminder_id"]),
            action=row["action"],
            recorded_at=datetime.fromisoformat(str(row["recorded_at"]).replace("Z", "+00:00")),
        )

    @staticmethod
    def _row_to_contact(row: dict[str, Any]) -> TrustedContactRecord:
        return TrustedContactRecord(
            id=UUID(row["id"]),
            owner_id=UUID(row["owner_id"]),
            contact_name=row["contact_name"],
            phone_number=row["phone_number"],
            relationship=row.get("relationship"),
            is_primary=bool(row["is_primary"]),
            created_at=datetime.fromisoformat(str(row["created_at"]).replace("Z", "+00:00")),
            updated_at=datetime.fromisoformat(str(row["updated_at"]).replace("Z", "+00:00")),
        )

    async def confirm_draft(
        self,
        owner_id: UUID,
        access_token: str,
        draft_id: str,
        version: int,
        draft_store: DraftStoreProtocol | None,
        client_proposal: CreateReminderProposal | None = None,
    ) -> tuple[str, ReminderRecord]:
        if draft_store is None:
            raise ApiError(503, "PROVIDER_UNAVAILABLE", "Authoritative draft store is not configured.")
        if self.settings.supabase_secret_key is None:
            raise ApiError(503, "PROVIDER_UNAVAILABLE", "Server confirmation credential is not configured.")
        authoritative = draft_store.get_authoritative_draft(owner_id, draft_id, version)
        validate_proposal_against_authoritative(authoritative, client_proposal)
        payload = authoritative.payload
        reminder_date = payload.resolved_date or current_date_in_tz(payload.timezone)
        secret = self.settings.supabase_secret_key.get_secret_value()
        draft_store.reserve(owner_id, draft_id, version)

        rpc_rows = await self._request(
            "POST",
            "/rpc/record_confirmed_ai_reminder",
            secret,
            api_key=secret,
            json_body={
                "p_owner_id": str(owner_id),
                "p_draft_id": authoritative.draft_id,
                "p_version": authoritative.version,
                "p_medicine_name": payload.medicine_name,
                "p_reminder_time": payload.resolved_time,
                "p_reminder_date": reminder_date.isoformat(),
                "p_timezone": payload.timezone,
                "p_recurrence": payload.recurrence,
                "p_instructions": payload.resolved_instructions,
            },
        )
        if not isinstance(rpc_rows, list) or not rpc_rows:
            raise ApiError(502, "PROVIDER_ERROR", "Draft confirmation returned no result.")
        outcome_row = rpc_rows[0]
        status_value = outcome_row["confirmation_status"]
        reminder_id = outcome_row["reminder_id"]
        draft_store.mark_confirmed(owner_id, draft_id, version)

        rows = await self._request(
            "GET",
            "/medicine_reminders",
            access_token,
            params={"id": f"eq.{reminder_id}", "select": "*"},
        )
        if not isinstance(rows, list) or not rows:
            raise not_found("Reminder")
        return status_value, self._row_to_reminder(rows[0])

    async def create_reminder(self, owner_id: UUID, access_token: str, req: DirectReminderCreate) -> ReminderRecord:
        now_iso = datetime.now(UTC).isoformat()
        rows = await self._request(
            "POST",
            "/medicine_reminders",
            access_token,
            json_body={
                "owner_id": str(owner_id),
                "medicine_name": req.medicine_name,
                "instructions": req.instructions,
                "reminder_date": req.date.isoformat(),
                "reminder_time": req.time,
                "timezone": req.timezone,
                "recurrence": req.recurrence,
                "enabled": True,
                "confirmed_at": now_iso,
                "version": 1,
            },
            prefer="return=representation",
        )
        if not isinstance(rows, list) or not rows:
            raise ApiError(502, "PROVIDER_ERROR", "Failed to create reminder.")
        return self._row_to_reminder(rows[0])

    async def list_reminders(self, owner_id: UUID, access_token: str) -> list[ReminderRecord]:
        rows = await self._request(
            "GET",
            "/medicine_reminders",
            access_token,
            params={"owner_id": f"eq.{owner_id}", "select": "*", "order": "reminder_time.asc"},
        )
        return [self._row_to_reminder(r) for r in (rows or [])]

    async def update_reminder(
        self, owner_id: UUID, access_token: str, reminder_id: UUID, req: ReminderUpdate,
    ) -> ReminderRecord:
        updates = req.model_dump(exclude_unset=True)
        patch_body: dict[str, Any] = {}
        if "medicine_name" in updates:
            patch_body["medicine_name"] = updates["medicine_name"]
        if "time" in updates:
            patch_body["reminder_time"] = updates["time"]
        if "date" in updates and updates["date"] is not None:
            patch_body["reminder_date"] = updates["date"].isoformat()
        if "timezone" in updates:
            patch_body["timezone"] = updates["timezone"]
        if "recurrence" in updates:
            patch_body["recurrence"] = updates["recurrence"]
        if "instructions" in updates:
            patch_body["instructions"] = updates["instructions"]
        if "enabled" in updates:
            patch_body["enabled"] = updates["enabled"]

        if not patch_body:
            rows = await self._request(
                "GET",
                "/medicine_reminders",
                access_token,
                params={"id": f"eq.{reminder_id}", "owner_id": f"eq.{owner_id}", "select": "*"},
            )
            if not isinstance(rows, list) or not rows:
                raise not_found("Reminder")
            return self._row_to_reminder(rows[0])

        rows = await self._request(
            "PATCH",
            "/medicine_reminders",
            access_token,
            params={"id": f"eq.{reminder_id}", "owner_id": f"eq.{owner_id}", "select": "*"},
            json_body=patch_body,
            prefer="return=representation",
        )
        if not isinstance(rows, list) or not rows:
            raise not_found("Reminder")
        return self._row_to_reminder(rows[0])

    async def delete_reminder(self, owner_id: UUID, access_token: str, reminder_id: UUID) -> None:
        rows = await self._request(
            "DELETE",
            "/medicine_reminders",
            access_token,
            params={"id": f"eq.{reminder_id}", "owner_id": f"eq.{owner_id}", "select": "id"},
            prefer="return=representation",
        )
        if not isinstance(rows, list) or not rows:
            raise not_found("Reminder")

    async def record_event(
        self, owner_id: UUID, access_token: str, reminder_id: UUID, req: ReminderEventCreate,
    ) -> ReminderEventRecord:
        existing = await self._request(
            "GET",
            "/medicine_reminders",
            access_token,
            params={"id": f"eq.{reminder_id}", "owner_id": f"eq.{owner_id}", "select": "id"},
        )
        if not isinstance(existing, list) or not existing:
            raise not_found("Reminder")
        body: dict[str, Any] = {
            "owner_id": str(owner_id),
            "reminder_id": str(reminder_id),
            "action": req.action,
        }
        if req.recorded_at is not None:
            body["recorded_at"] = req.recorded_at.isoformat()
        rows = await self._request(
            "POST",
            "/reminder_events",
            access_token,
            json_body=body,
            prefer="return=representation",
        )
        if not isinstance(rows, list) or not rows:
            raise ApiError(502, "PROVIDER_ERROR", "Failed to record reminder event.")
        return self._row_to_event(rows[0])

    async def list_events(self, owner_id: UUID, access_token: str, reminder_id: UUID) -> list[ReminderEventRecord]:
        existing = await self._request(
            "GET",
            "/medicine_reminders",
            access_token,
            params={"id": f"eq.{reminder_id}", "owner_id": f"eq.{owner_id}", "select": "id"},
        )
        if not isinstance(existing, list) or not existing:
            raise not_found("Reminder")
        rows = await self._request(
            "GET",
            "/reminder_events",
            access_token,
            params={
                "owner_id": f"eq.{owner_id}",
                "reminder_id": f"eq.{reminder_id}",
                "select": "*",
                "order": "recorded_at.desc",
            },
        )
        return [self._row_to_event(r) for r in (rows or [])]

    async def create_contact(self, owner_id: UUID, access_token: str, req: TrustedContactCreate) -> TrustedContactRecord:
        rows = await self._request(
            "POST",
            "/trusted_contacts",
            access_token,
            json_body={
                "owner_id": str(owner_id),
                "contact_name": req.contact_name,
                "phone_number": req.phone_number,
                "relationship": req.relationship,
                "is_primary": False,
            },
            prefer="return=representation",
        )
        if not isinstance(rows, list) or not rows:
            raise ApiError(502, "PROVIDER_ERROR", "Failed to create trusted contact.")
        created = self._row_to_contact(rows[0])
        if req.is_primary:
            rpc_row = await self._request(
                "POST",
                "/rpc/set_primary_trusted_contact",
                access_token,
                json_body={"p_contact_id": str(created.id)},
            )
            if isinstance(rpc_row, dict):
                return self._row_to_contact(rpc_row)
            if isinstance(rpc_row, list) and rpc_row:
                return self._row_to_contact(rpc_row[0])
        return created

    async def list_contacts(self, owner_id: UUID, access_token: str) -> list[TrustedContactRecord]:
        rows = await self._request(
            "GET",
            "/trusted_contacts",
            access_token,
            params={"owner_id": f"eq.{owner_id}", "select": "*", "order": "is_primary.desc,contact_name.asc"},
        )
        return [self._row_to_contact(r) for r in (rows or [])]

    async def update_contact(
        self, owner_id: UUID, access_token: str, contact_id: UUID, req: TrustedContactUpdate,
    ) -> TrustedContactRecord:
        updates = req.model_dump(exclude_unset=True)
        set_primary = updates.pop("is_primary", None)
        latest: TrustedContactRecord | None = None
        if updates:
            rows = await self._request(
                "PATCH",
                "/trusted_contacts",
                access_token,
                params={"id": f"eq.{contact_id}", "owner_id": f"eq.{owner_id}", "select": "*"},
                json_body=updates,
                prefer="return=representation",
            )
            if not isinstance(rows, list) or not rows:
                raise not_found("Trusted contact")
            latest = self._row_to_contact(rows[0])
        if set_primary is True:
            rpc_row = await self._request(
                "POST",
                "/rpc/set_primary_trusted_contact",
                access_token,
                json_body={"p_contact_id": str(contact_id)},
            )
            if isinstance(rpc_row, dict):
                return self._row_to_contact(rpc_row)
            if isinstance(rpc_row, list) and rpc_row:
                return self._row_to_contact(rpc_row[0])
        elif set_primary is False:
            rows = await self._request(
                "PATCH",
                "/trusted_contacts",
                access_token,
                params={"id": f"eq.{contact_id}", "owner_id": f"eq.{owner_id}", "select": "*"},
                json_body={"is_primary": False},
                prefer="return=representation",
            )
            if not isinstance(rows, list) or not rows:
                raise not_found("Trusted contact")
            return self._row_to_contact(rows[0])
        if latest is None:
            rows = await self._request(
                "GET",
                "/trusted_contacts",
                access_token,
                params={"id": f"eq.{contact_id}", "owner_id": f"eq.{owner_id}", "select": "*"},
            )
            if not isinstance(rows, list) or not rows:
                raise not_found("Trusted contact")
            return self._row_to_contact(rows[0])
        return latest

    async def delete_contact(self, owner_id: UUID, access_token: str, contact_id: UUID) -> None:
        rows = await self._request(
            "DELETE",
            "/trusted_contacts",
            access_token,
            params={"id": f"eq.{contact_id}", "owner_id": f"eq.{owner_id}", "select": "id"},
            prefer="return=representation",
        )
        if not isinstance(rows, list) or not rows:
            raise not_found("Trusted contact")


class InMemoryCareStore:
    """Explicit test-only in-memory care adapter (never used as a silent fallback)."""

    def __init__(self) -> None:
        self._lock = Lock()
        self._reminders: dict[UUID, ReminderRecord] = {}
        self._events: dict[UUID, list[ReminderEventRecord]] = {}
        self._drafts: dict[tuple[UUID, str], tuple[int, UUID]] = {}
        self._draft_owners: dict[str, UUID] = {}
        self._contacts: dict[UUID, TrustedContactRecord] = {}

    async def confirm_draft(
        self,
        owner_id: UUID,
        access_token: str,
        draft_id: str,
        version: int,
        draft_store: DraftStoreProtocol | None,
        client_proposal: CreateReminderProposal | None = None,
    ) -> tuple[str, ReminderRecord]:
        if draft_store is None:
            raise ApiError(503, "PROVIDER_UNAVAILABLE", "Authoritative draft store is not configured.")
        authoritative = draft_store.get_authoritative_draft(owner_id, draft_id, version)
        validate_proposal_against_authoritative(authoritative, client_proposal)
        draft_store.reserve(owner_id, draft_id, version)
        now = datetime.now(UTC)

        with self._lock:
            bound_owner = self._draft_owners.get(draft_id)
            if bound_owner is not None and bound_owner != owner_id:
                raise not_found("Reminder draft")
            key = (owner_id, draft_id)
            existing = self._drafts.get(key)
            if existing is not None:
                prev_version, prev_reminder_id = existing
                if version < prev_version:
                    raise ApiError(409, "STALE_DRAFT", "This reminder proposal is outdated.")
                record = self._reminders.get(prev_reminder_id)
                if record is None or record.owner_id != owner_id:
                    raise ApiError(409, "STALE_DRAFT", "This reminder proposal is no longer active.")
                if version == prev_version:
                    return "already_confirmed", record
                payload = authoritative.payload
                reminder_date = payload.resolved_date or current_date_in_tz(payload.timezone)
                updated = record.model_copy(
                    update={
                        "medicine_name": payload.medicine_name,
                        "time": payload.resolved_time,
                        "date": reminder_date,
                        "timezone": payload.timezone,
                        "recurrence": payload.recurrence,
                        "instructions": payload.resolved_instructions,
                        "version": version,
                        "confirmed_at": now,
                        "updated_at": now,
                    }
                )
                self._reminders[record.id] = updated
                self._drafts[key] = (version, record.id)
                draft_store.mark_confirmed(owner_id, draft_id, version)
                return "confirmed", updated

            payload = authoritative.payload
            reminder_date = payload.resolved_date or current_date_in_tz(payload.timezone)
            reminder_id = uuid4()
            record = ReminderRecord(
                id=reminder_id,
                owner_id=owner_id,
                medicine_name=payload.medicine_name,
                time=payload.resolved_time,
                date=reminder_date,
                timezone=payload.timezone,
                recurrence=payload.recurrence,
                instructions=payload.resolved_instructions,
                enabled=True,
                version=version,
                confirmed_at=now,
                created_at=now,
                updated_at=now,
            )
            self._reminders[reminder_id] = record
            self._drafts[key] = (version, reminder_id)
            self._draft_owners[draft_id] = owner_id
            draft_store.mark_confirmed(owner_id, draft_id, version)
            return "confirmed", record

    async def create_reminder(self, owner_id: UUID, access_token: str, req: DirectReminderCreate) -> ReminderRecord:
        now = datetime.now(UTC)
        reminder_id = uuid4()
        record = ReminderRecord(
            id=reminder_id,
            owner_id=owner_id,
            medicine_name=req.medicine_name,
            time=req.time,
            date=req.date,
            timezone=req.timezone,
            recurrence=req.recurrence,
            instructions=req.instructions,
            enabled=True,
            version=1,
            confirmed_at=now,
            created_at=now,
            updated_at=now,
        )
        with self._lock:
            self._reminders[reminder_id] = record
        return record

    async def list_reminders(self, owner_id: UUID, access_token: str) -> list[ReminderRecord]:
        with self._lock:
            return [r for r in self._reminders.values() if r.owner_id == owner_id]

    async def update_reminder(
        self, owner_id: UUID, access_token: str, reminder_id: UUID, req: ReminderUpdate,
    ) -> ReminderRecord:
        with self._lock:
            record = self._reminders.get(reminder_id)
            if record is None or record.owner_id != owner_id:
                raise not_found("Reminder")
            updates = req.model_dump(exclude_unset=True)
            if not updates:
                return record
            updates["version"] = record.version + 1
            updates["updated_at"] = datetime.now(UTC)
            updated = record.model_copy(update=updates)
            self._reminders[reminder_id] = updated
            return updated

    async def delete_reminder(self, owner_id: UUID, access_token: str, reminder_id: UUID) -> None:
        with self._lock:
            record = self._reminders.get(reminder_id)
            if record is None or record.owner_id != owner_id:
                raise not_found("Reminder")
            del self._reminders[reminder_id]
            self._events.pop(reminder_id, None)

    async def record_event(
        self, owner_id: UUID, access_token: str, reminder_id: UUID, req: ReminderEventCreate,
    ) -> ReminderEventRecord:
        with self._lock:
            record = self._reminders.get(reminder_id)
            if record is None or record.owner_id != owner_id:
                raise not_found("Reminder")
            event = ReminderEventRecord(
                id=uuid4(),
                owner_id=owner_id,
                reminder_id=reminder_id,
                action=req.action,
                recorded_at=req.recorded_at or datetime.now(UTC),
            )
            self._events.setdefault(reminder_id, []).append(event)
            return event

    async def list_events(self, owner_id: UUID, access_token: str, reminder_id: UUID) -> list[ReminderEventRecord]:
        with self._lock:
            record = self._reminders.get(reminder_id)
            if record is None or record.owner_id != owner_id:
                raise not_found("Reminder")
            return list(self._events.get(reminder_id, []))

    async def create_contact(self, owner_id: UUID, access_token: str, req: TrustedContactCreate) -> TrustedContactRecord:
        now = datetime.now(UTC)
        contact_id = uuid4()
        with self._lock:
            if req.is_primary:
                for cid, existing in list(self._contacts.items()):
                    if existing.owner_id == owner_id and existing.is_primary:
                        self._contacts[cid] = existing.model_copy(update={"is_primary": False, "updated_at": now})
            record = TrustedContactRecord(
                id=contact_id,
                owner_id=owner_id,
                contact_name=req.contact_name,
                phone_number=req.phone_number,
                relationship=req.relationship,
                is_primary=req.is_primary,
                created_at=now,
                updated_at=now,
            )
            self._contacts[contact_id] = record
            return record

    async def list_contacts(self, owner_id: UUID, access_token: str) -> list[TrustedContactRecord]:
        with self._lock:
            return [c for c in self._contacts.values() if c.owner_id == owner_id]

    async def update_contact(
        self, owner_id: UUID, access_token: str, contact_id: UUID, req: TrustedContactUpdate,
    ) -> TrustedContactRecord:
        now = datetime.now(UTC)
        with self._lock:
            record = self._contacts.get(contact_id)
            if record is None or record.owner_id != owner_id:
                raise not_found("Trusted contact")
            updates = req.model_dump(exclude_unset=True)
            if not updates:
                return record
            if updates.get("is_primary") is True:
                for cid, existing in list(self._contacts.items()):
                    if existing.owner_id == owner_id and cid != contact_id and existing.is_primary:
                        self._contacts[cid] = existing.model_copy(update={"is_primary": False, "updated_at": now})
            updates["updated_at"] = now
            updated = record.model_copy(update=updates)
            self._contacts[contact_id] = updated
            return updated

    async def delete_contact(self, owner_id: UUID, access_token: str, contact_id: UUID) -> None:
        with self._lock:
            record = self._contacts.get(contact_id)
            if record is None or record.owner_id != owner_id:
                raise not_found("Trusted contact")
            del self._contacts[contact_id]
