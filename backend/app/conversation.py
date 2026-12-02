from collections import deque
from collections.abc import Callable
from dataclasses import dataclass, field, replace
from datetime import datetime, timedelta, timezone
import re
from time import monotonic
from typing import Literal
from unicodedata import normalize
from uuid import UUID, uuid4

from .errors import ApiError, unavailable
from .providers import SUPPORTED_ACTIONS, ConversationProvider, Turn
from .schemas import ActionType, MessageInput, ReminderDraftPayload, ReminderProposalAction


_SPOKEN_TIME = re.compile(
    r"(?<![\d:])(?:(?P<prefix>\bat\s+|രാവിലെ\s+|വൈകിട്ട്\s+|രാത്രി\s+)"
    r"(?P<hour>\d{1,2})(?::(?P<minute>\d{2}))?\s*(?P<period>am\b|pm\b)?"
    r"|(?P<clock>\d{1,2}:\d{2})\s*(?P<clock_period>am\b|pm\b)?"
    r"|(?P<hour_only>\d{1,2})\s*(?P<hour_period>am\b|pm\b|മണിക്ക്))(?![\d:])"
)
_RECURRENCES = {
    "daily": re.compile(r"\b(?:daily|every day|each day|once (?:a|per) day)\b|എല്ലാ ദിവസവും|ദിവസേന"),
    "once": re.compile(r"\b(?:one[- ]time|once)(?! (?:a|per|every|daily|weekly)\b)\b|ഒറ്റത്തവണ|ഒരു തവണ"),
    "weekly": re.compile(r"\b(?:weekly|every week|each week|once (?:a|per) week)\b|എല്ലാ ആഴ്ചയും|ആഴ്ചതോറും"),
    "unsupported": re.compile(r"\b(?:hourly|monthly|yearly|every (?:hour|month|year|other day))\b|മാസംതോറും|മണിക്കൂറിൽ"),
}


def _user_text(text: str) -> str:
    return " ".join(normalize("NFKC", text).casefold().split())


def _mentioned_time(match: re.Match[str]) -> str | None:
    clock = match["clock"]
    hour, minute = clock.split(":") if clock else (match["hour"] or match["hour_only"], match["minute"])
    period = match["period"] or match["clock_period"] or match["hour_period"]
    prefix = (match["prefix"] or "").strip()
    if prefix == "രാവിലെ":
        period = "am"
    elif prefix in {"വൈകിട്ട്", "രാത്രി"}:
        period = "pm"
    hours, minutes = int(hour), int(minute or 0)
    if period in {"am", "pm"} and 1 <= hours <= 12 and 0 <= minutes < 60:
        return f"{hours % 12 + (12 if period == 'pm' else 0):02d}:{minutes:02d}"
    if period is None and len(hour) == 2 and minute is not None and 0 <= hours < 24 and 0 <= minutes < 60:
        return f"{hours:02d}:{minutes:02d}"
    return None


def _proposal_reply(
    payload: ReminderDraftPayload, context: list[Turn], locale: str,
) -> tuple[bool, str]:
    user_turns = [_user_text(turn.text) for turn in context if turn.role == "user"]
    malayalam = locale == "ml-IN"
    medicine = re.compile(rf"(?<!\w){re.escape(_user_text(payload.medicine_name))}(?!\w)")
    if not any(medicine.search(text) for text in user_turns):
        return False, "മരുന്നിന്റെ പേര് വ്യക്തമാക്കാമോ?" if malayalam else "What is the exact name of the medicine?"
    for turn in reversed(user_turns):
        times = {_mentioned_time(match) for match in _SPOKEN_TIME.finditer(turn)}
        if times:
            break
    else:
        times = set()
    if times != {payload.local_time}:
        return False, (
            "ഓർമ്മപ്പെടുത്തേണ്ട സമയം വ്യക്തമാക്കാമോ? ഉദാഹരണം: രാവിലെ 8 മണി അല്ലെങ്കിൽ 20:00."
            if malayalam else "What time should I use? For example, 8 AM or 20:00."
        )
    for turn in reversed(user_turns):
        recurrences = {kind for kind, pattern in _RECURRENCES.items() if pattern.search(turn)}
        if recurrences:
            break
    else:
        recurrences = set()
    if recurrences != {payload.recurrence}:
        return False, (
            "ഒറ്റത്തവണയോ ദിവസേനയോ ആഴ്ചതോറുമോ ഓർമ്മിപ്പിക്കണോ?"
            if malayalam else "Should I remind you once, daily, or weekly?"
        )
    if payload.recurrence != "daily" and (
        payload.scheduled_date is None or not any(
            re.search(rf"(?<![0-9]){re.escape(payload.scheduled_date)}(?![0-9])", text)
            for text in user_turns
        )
    ):
        return False, (
            "ആദ്യ ഓർമ്മപ്പെടുത്തലിന്റെ തീയതി YYYY-MM-DD രൂപത്തിൽ നൽകാമോ?"
            if malayalam else "What date should the first reminder occur? Use YYYY-MM-DD."
        )
    if payload.instruction and not any(_user_text(payload.instruction) in text for text in user_turns):
        return False, (
            "ഓർമ്മപ്പെടുത്തലിൽ ചേർക്കേണ്ട നിർദേശം വ്യക്തമാക്കാമോ?"
            if malayalam else "What instruction would you like on the reminder?"
        )
    return True, (
        "ഓർമ്മപ്പെടുത്തലിന്റെ കരട് തയ്യാറാണ്. വിവരങ്ങൾ പരിശോധിക്കുക. ഇത് ഇതുവരെ ഷെഡ്യൂൾ ചെയ്തിട്ടില്ല."
        if malayalam else "Your reminder draft is ready to review. It hasn’t been scheduled."
    )


@dataclass
class Conversation:
    messages: deque[Turn] = field(default_factory=lambda: deque(maxlen=12))
    touched: float = field(default_factory=monotonic)
    busy: bool = False


@dataclass(frozen=True)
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
    confirmation_started: bool = False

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
            if existing.payload == payload:
                return existing
            if existing.confirmation_started:
                raise ApiError(409, "STALE_DRAFT", "Finish the current reminder confirmation first.")
            revised = replace(existing, payload=payload, version=existing.version + 1,
                              updated_at=now, expires_at=now + self.ttl)
            self.drafts[revised.draft_id] = revised
            return revised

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
        return self._finish_confirmation(draft)

    def read_for_confirmation(self, owner_id: UUID, draft_id: UUID, version: int,
                              conversation_id: UUID | None = None) -> StoredActionDraft:
        now = self._clock()
        self._purge(now)
        draft = self.drafts.get(draft_id)
        if draft is None:
            raise ApiError(404, "NOT_FOUND", "Reminder draft was not found.")
        if draft.owner_id != owner_id:
            raise ApiError(403, "FORBIDDEN", "You cannot access this reminder draft.")
        if draft.version != version or draft.status == "cancelled" or (
            conversation_id is not None and conversation_id != draft.conversation_id
        ):
            raise ApiError(409, "STALE_DRAFT", "This reminder proposal is outdated.")
        if draft.status == "pending" and draft.expires_at <= now:
            raise ApiError(409, "DRAFT_EXPIRED", "This reminder proposal has expired.")
        return draft

    def reserve_confirmation(self, owner_id: UUID, draft_id: UUID, version: int) -> None:
        draft = self.read_for_confirmation(owner_id, draft_id, version)
        if not draft.confirmation_started:
            self.drafts[draft_id] = replace(draft, confirmation_started=True)

    def complete_reserved_confirmation(self, owner_id: UUID, draft_id: UUID, version: int) -> None:
        draft = self.drafts.get(draft_id)
        if draft and draft.owner_id == owner_id and draft.version == version and draft.confirmation_started:
            self._finish_confirmation(draft)

    def cancel_pending(self, owner_id: UUID, draft_id: UUID, version: int, conversation_id: UUID) -> None:
        draft = self.read_for_confirmation(owner_id, draft_id, version, conversation_id)
        if draft.confirmation_started or draft.status != "pending":
            raise ApiError(409, "STALE_DRAFT", "This draft can no longer be cancelled.")
        self.drafts[draft_id] = replace(draft, status="cancelled", updated_at=self._clock())
        self.active_by_conversation.pop((owner_id, conversation_id), None)

    def _finish_confirmation(self, draft: StoredActionDraft) -> StoredActionDraft:
        draft = replace(draft, status="confirmed", updated_at=self._clock())
        self.drafts[draft.draft_id] = draft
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
            context = [*conversation.messages, incoming]
            result = await self.provider.reply(context, message.locale, self.allowed_actions)
            reply_text = result.reply_text
            action: ReminderProposalAction | None = None
            if result.proposed_action is not None:
                if result.proposed_action.type not in self.allowed_actions:
                    raise ApiError(502, "PROVIDER_ERROR", "The companion returned an unreadable reply.", True)
                payload = ReminderDraftPayload.model_validate(
                    result.proposed_action.model_dump(exclude={"type"}),
                )
                can_propose, reply_text = _proposal_reply(payload, context, message.locale)
                if can_propose:
                    draft = self.drafts.propose_reminder(user, conversation_id, payload)
                    action = draft.to_action()
            conversation.messages.extend((incoming, Turn("model", reply_text)))
            return ConversationTurnOutcome(reply_text=reply_text, action=action)
        finally:
            self.inflight -= 1
            if conversation.messages:
                conversation.touched = monotonic()
                conversation.busy = False
            else:
                del self.conversations[key]
