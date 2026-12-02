import re
from uuid import UUID

from fastapi import APIRouter, Request, status

from ..errors import ApiError, unauthorized
from .schemas import (
    ActionDraftCancelRequest,
    ActionDraftConfirmRequest,
    ConfirmReminderRequest,
    ConfirmReminderResponse,
    DirectReminderCreate,
    ReminderEventCreate,
    ReminderEventRecord,
    ReminderRecord,
    ReminderUpdate,
    TrustedContactCreate,
    TrustedContactRecord,
    TrustedContactUpdate,
)
from .store import CareStoreProtocol, DraftStoreProtocol


TOKEN_PATTERN = re.compile(r"Bearer ([A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+)", re.I)


async def require_authenticated_user(request: Request) -> tuple[UUID, str]:
    authorization = request.headers.get("authorization", "")
    match = TOKEN_PATTERN.fullmatch(authorization) if len(authorization) <= 8192 else None
    if not match:
        raise unauthorized()
    token = match[1]
    user = await request.app.state.auth.authenticate(token)
    return user, token


def create_care_router(
    store: CareStoreProtocol | None = None,
    draft_store: DraftStoreProtocol | None = None,
) -> APIRouter:
    router = APIRouter(tags=["care"])

    def get_store(request: Request) -> CareStoreProtocol:
        return store if store is not None else request.app.state.care_store

    def get_draft_store(request: Request) -> DraftStoreProtocol | None:
        return draft_store if draft_store is not None else getattr(request.app.state, "draft_store", None)

    @router.post("/v1/care/reminders/confirm", response_model=ConfirmReminderResponse)
    async def confirm_reminder(body: ConfirmReminderRequest, request: Request):
        user, token = await require_authenticated_user(request)
        outcome, record = await get_store(request).confirm_draft(
            user,
            token,
            body.proposal.draft_id,
            body.proposal.version,
            get_draft_store(request),
            client_proposal=body.proposal,
        )
        return ConfirmReminderResponse(
            request_id=request.state.request_id,
            status=outcome,
            scheduled_locally=False,
            reminder=record,
        )

    @router.post("/v1/action-drafts/{draft_id}/confirm", response_model=ConfirmReminderResponse)
    async def confirm_action_draft(draft_id: str, body: ActionDraftConfirmRequest, request: Request):
        cleaned_draft_id = draft_id.strip()
        if not cleaned_draft_id or len(cleaned_draft_id) > 128:
            raise ApiError(422, "INVALID_INPUT", "Invalid draft_id.")
        user, token = await require_authenticated_user(request)
        if body.conversation_id is not None:
            try:
                draft_uuid = UUID(cleaned_draft_id)
            except ValueError:
                raise ApiError(404, "NOT_FOUND", "Reminder draft was not found.") from None
            request.app.state.action_drafts.read_for_confirmation(user, draft_uuid, body.version, body.conversation_id)
        outcome, record = await get_store(request).confirm_draft(
            user,
            token,
            cleaned_draft_id,
            body.version,
            get_draft_store(request),
        )
        return ConfirmReminderResponse(
            request_id=request.state.request_id,
            status=outcome,
            scheduled_locally=False,
            reminder=record,
        )

    @router.post("/v1/action-drafts/{draft_id}/cancel")
    async def cancel_action_draft(draft_id: UUID, body: ActionDraftCancelRequest, request: Request):
        user, _ = await require_authenticated_user(request)
        request.app.state.action_drafts.cancel_pending(user, draft_id, body.version, body.conversation_id)
        return {"status": "cancelled"}

    @router.get("/v1/care/reminders", response_model=list[ReminderRecord])
    async def list_reminders(request: Request):
        user, token = await require_authenticated_user(request)
        return await get_store(request).list_reminders(user, token)

    @router.post("/v1/care/reminders", response_model=ReminderRecord, status_code=status.HTTP_201_CREATED)
    async def create_reminder(body: DirectReminderCreate, request: Request):
        user, token = await require_authenticated_user(request)
        return await get_store(request).create_reminder(user, token, body)

    @router.patch("/v1/care/reminders/{reminder_id}", response_model=ReminderRecord)
    async def update_reminder(reminder_id: UUID, body: ReminderUpdate, request: Request):
        user, token = await require_authenticated_user(request)
        return await get_store(request).update_reminder(user, token, reminder_id, body)

    @router.delete("/v1/care/reminders/{reminder_id}", status_code=status.HTTP_204_NO_CONTENT)
    async def delete_reminder(reminder_id: UUID, request: Request):
        user, token = await require_authenticated_user(request)
        await get_store(request).delete_reminder(user, token, reminder_id)

    @router.post(
        "/v1/care/reminders/{reminder_id}/events",
        response_model=ReminderEventRecord,
        status_code=status.HTTP_201_CREATED,
    )
    async def record_reminder_event(reminder_id: UUID, body: ReminderEventCreate, request: Request):
        user, token = await require_authenticated_user(request)
        return await get_store(request).record_event(user, token, reminder_id, body)

    @router.get("/v1/care/reminders/{reminder_id}/events", response_model=list[ReminderEventRecord])
    async def list_reminder_events(reminder_id: UUID, request: Request):
        user, token = await require_authenticated_user(request)
        return await get_store(request).list_events(user, token, reminder_id)

    @router.get("/v1/care/contacts", response_model=list[TrustedContactRecord])
    async def list_contacts(request: Request):
        user, token = await require_authenticated_user(request)
        return await get_store(request).list_contacts(user, token)

    @router.post("/v1/care/contacts", response_model=TrustedContactRecord, status_code=status.HTTP_201_CREATED)
    async def create_contact(body: TrustedContactCreate, request: Request):
        user, token = await require_authenticated_user(request)
        return await get_store(request).create_contact(user, token, body)

    @router.patch("/v1/care/contacts/{contact_id}", response_model=TrustedContactRecord)
    async def update_contact(contact_id: UUID, body: TrustedContactUpdate, request: Request):
        user, token = await require_authenticated_user(request)
        return await get_store(request).update_contact(user, token, contact_id, body)

    @router.delete("/v1/care/contacts/{contact_id}", status_code=status.HTTP_204_NO_CONTENT)
    async def delete_contact(contact_id: UUID, request: Request):
        user, token = await require_authenticated_user(request)
        await get_store(request).delete_contact(user, token, contact_id)

    return router
