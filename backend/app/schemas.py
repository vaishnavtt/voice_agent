from typing import Annotated, Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, StringConstraints


Locale = Literal["en-IN", "ml-IN"]
InputText = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=2000)]
ReplyText = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=3000)]


class MessageInput(BaseModel):
    model_config = ConfigDict(extra="forbid")
    text: InputText
    locale: Locale
    source: Literal["typed"]


class ConversationResult(BaseModel):
    model_config = ConfigDict(extra="forbid")
    reply_text: ReplyText


class MessageResponse(ConversationResult):
    request_id: UUID
    conversation_id: UUID
    locale: Locale
    action: None = None
