from collections import deque
from dataclasses import dataclass, field
from time import monotonic
from uuid import UUID

from .errors import ApiError, unavailable
from .providers import ConversationProvider, Turn
from .schemas import ConversationResult, MessageInput


@dataclass
class Conversation:
    messages: deque[Turn] = field(default_factory=lambda: deque(maxlen=12))
    touched: float = field(default_factory=monotonic)
    busy: bool = False


class ConversationService:
    """Single-worker, memory-only conversation history."""

    def __init__(self, provider: ConversationProvider):
        self.provider = provider
        self.conversations: dict[tuple[UUID, UUID], Conversation] = {}
        self.rate: dict[UUID, deque[float]] = {}
        self.inflight = 0

    async def send(self, user: UUID, conversation_id: UUID, message: MessageInput) -> ConversationResult:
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
            result = await self.provider.reply([*conversation.messages, incoming], message.locale, ())
            conversation.messages.extend((incoming, Turn("model", result.reply_text)))
            return result
        finally:
            self.inflight -= 1
            if conversation.messages:
                conversation.touched = monotonic()
                conversation.busy = False
            else:
                del self.conversations[key]
