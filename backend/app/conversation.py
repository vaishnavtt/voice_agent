from collections import deque
from collections.abc import Callable
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone
from time import monotonic
from typing import Literal
from uuid import UUID, uuid4

from .errors import ApiError, unavailable
from .providers import SUPPORTED_ACTIONS, ConversationProvider, Turn
from .schemas import ActionType, MessageInput, ReminderDraftPayload, ReminderProposalAction


@dataclass
class Conversation:
    messages: deque[Turn] = field(default_factory=lambda: deque(maxlen=12))
    touched: float = field(default_factory=monotonic)
    busy: bool = False


@dataclass
class StoredActionDraft:
    draft_id: UUID
    owner_id: UUID
    conversation_id: UUID
    action_type: ActionType
    payload: ReminderDraftPayload
    version: int
    created_at: datetime
    updated_at: datetime
    expires_at: datetime
    status: Literal["pending", "confirmed", "cancelled"] = "pending"

    def to_action(self) -> ReminderProposalAction:
        return ReminderProposalAction(
            type=self.action_type,
            draft_id=self.draft_id,
            version=self.version,
            requires_confirmation=True,
            expires_at=self.expires_at,
            reminder=self.payload,
        )


@dataclass(frozen=True)
class ConversationTurnOutcome:
    reply_text: str
    action: ReminderProposalAction | None = None


class ActionDraftStore:
    """Single-worker, memory-only store for validated unconfirmed action drafts."""

    MAX_DRAFTS = 1024

    def __init__(
        self,
        ttl: timedelta = timedelta(minutes=15),
        retention_after_expiry: timedelta = timedelta(minutes=30),
        clock: Callable[[], datetime] | None = None,
    ):
        self.ttl = ttl
        self.retention_after_expiry = retention_after_expiry
        self._clock = clock or (lambda: datetime.now(timezone.utc))
        self.drafts: dict[UUID, StoredActionDraft] = {}
        self.active_by_conversation: dict[tuple[UUID, UUID], UUID] = {}

    def _purge(self, now: datetime) -> None:
        cutoff = now - self.retention_after_expiry
        for draft_id, draft in list(self.drafts.items()):
            if draft.expires_at <= now:
                conv_key = (draft.owner_id, draft.conversation_id)
                if self.active_by_conversation.get(conv_key) == draft_id:
                    del self.active_by_conversation[conv_key]
            if draft.expires_at <= cutoff or (draft.status != "pending" and draft.updated_at <= cutoff):
                del self.drafts[draft_id]

    def propose_reminder(
        self, owner_id: UUID, conversation_id: UUID, payload: ReminderDraftPayload,
    ) -> StoredActionDraft:
        now = self._clock()
        self._purge(now)
        conv_key = (owner_id, conversation_id)
        active_id = self.active_by_conversation.get(conv_key)
        existing = self.drafts.get(active_id) if active_id is not None else None
        if (existing is not None and existing.owner_id == owner_id
                and existing.conversation_id == conversation_id
                and existing.action_type == "create_reminder"
                and existing.status == "pending" and existing.expires_at > now):
            if existing.payload != payload:
                existing.payload = payload
                existing.version += 1
            existing.updated_at = now
            existing.expires_at = now + self.ttl
            return existing

        if len(self.drafts) >= self.MAX_DRAFTS:
            for draft_id, draft in list(self.drafts.items()):
                if draft.status != "pending" or draft.expires_at <= now:
                    del self.drafts[draft_id]
                    if self.active_by_conversation.get((draft.owner_id, draft.conversation_id)) == draft_id:
                        del self.active_by_conversation[(draft.owner_id, draft.conversation_id)]
                    if len(self.drafts) < self.MAX_DRAFTS:
                        break
            if len(self.drafts) >= self.MAX_DRAFTS:
                raise unavailable()

        draft = StoredActionDraft(
            draft_id=uuid4(),
            owner_id=owner_id,
            conversation_id=conversation_id,
            action_type="create_reminder",
            payload=payload,
            version=1,
            created_at=now,
            updated_at=now,
            expires_at=now + self.ttl,
        )
        self.drafts[draft.draft_id] = draft
        self.active_by_conversation[conv_key] = draft.draft_id
        return draft

    def get_draft(self, owner_id: UUID, draft_id: UUID) -> StoredActionDraft | None:
        now = self._clock()
        self._purge(now)
        draft = self.drafts.get(draft_id)
        if draft is None or draft.owner_id != owner_id:
            return None
        return draft

    def verify_confirmable(self, owner_id: UUID, draft_id: UUID, version: int) -> StoredActionDraft:
        now = self._clock()
        self._purge(now)
        draft = self.drafts.get(draft_id)
        if draft is None:
            raise ApiError(404, "NOT_FOUND", "Reminder draft was not found.")
        if draft.owner_id != owner_id:
            raise ApiError(403, "FORBIDDEN", "You cannot access this reminder draft.")
        if draft.status != "pending" or draft.expires_at <= now or draft.version != version:
            raise ApiError(409, "STALE_DRAFT", "This reminder draft has changed or expired. Review the latest proposal.")
        return draft

    def mark_confirmed(self, owner_id: UUID, draft_id: UUID, version: int) -> StoredActionDraft:
        draft = self.verify_confirmable(owner_id, draft_id, version)
        draft.status = "confirmed"
        draft.updated_at = self._clock()
        conv_key = (draft.owner_id, draft.conversation_id)
        if self.active_by_conversation.get(conv_key) == draft.draft_id:
            del self.active_by_conversation[conv_key]
        return draft


class ConversationService:
    """Single-worker, memory-only conversation history."""

    def __init__(
        self,
        provider: ConversationProvider,
        drafts: ActionDraftStore | None = None,
        allowed_actions: tuple[str, ...] = SUPPORTED_ACTIONS,
    ):
        unsupported = set(allowed_actions) - set(SUPPORTED_ACTIONS)
        if unsupported:
            raise ValueError(f"Unsupported allowed actions: {sorted(unsupported)}")
        self.provider = provider
        self.drafts = drafts if drafts is not None else ActionDraftStore()
        self.allowed_actions = allowed_actions
        self.conversations: dict[tuple[UUID, UUID], Conversation] = {}
        self.rate: dict[UUID, deque[float]] = {}
        self.inflight = 0

    async def send(self, user: UUID, conversation_id: UUID, message: MessageInput) -> ConversationTurnOutcome:
        now = monotonic()
        for owner, attempts in list(self.rate.items()):
            while attempts and attempts[0] <= now - 60:
                attempts.popleft()
            if not attempts:
                del self.rate[owner]
        if len(self.rate) >= 1024 and user not in self.rate:
            raise unavailable()
        attempts = self.rate.setdefault(user, deque())
        if len(attempts) >= 10:
            raise ApiError(429, "RATE_LIMITED", "Wait a minute before sending another message.", True)
        attempts.append(now)

        for key, conversation in list(self.conversations.items()):
            if not conversation.busy and conversation.touched < now - 1800:
                del self.conversations[key]
        key = (user, conversation_id)
        conversation = self.conversations.get(key)
        if conversation is not None and conversation.busy:
            raise ApiError(409, "CONFLICT", "Wait for the previous reply before sending again.", True)
        if self.inflight >= 32:
            raise unavailable()
        if conversation is None:
            if len(self.conversations) >= 256:
                raise unavailable()
            conversation = self.conversations[key] = Conversation()

        conversation.busy = True
        self.inflight += 1
        incoming = Turn("user", message.text)
        try:
            result = await self.provider.reply(
                [*conversation.messages, incoming], message.locale, self.allowed_actions,
            )
            action: ReminderProposalAction | None = None
            if result.proposed_action is not None:
                if result.proposed_action.type not in self.allowed_actions:
                    raise ApiError(502, "PROVIDER_ERROR", "The companion returned an unreadable reply.", True)
                payload = ReminderDraftPayload.model_validate(
                    result.proposed_action.model_dump(exclude={"type"}),
                )
                draft = self.drafts.propose_reminder(user, conversation_id, payload)
                action = draft.to_action()
            conversation.messages.extend((incoming, Turn("model", result.reply_text)))
            return ConversationTurnOutcome(reply_text=result.reply_text, action=action)
        finally:
            self.inflight -= 1
            if conversation.messages:
                conversation.touched = monotonic()
                conversation.busy = False
            else:
                del self.conversations[key]
