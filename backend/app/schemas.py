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
    source: Literal["typed", "voice", "handwriting"]


class ConversationResult(BaseModel):
    model_config = ConfigDict(extra="forbid")
    reply_text: ReplyText


class MessageResponse(ConversationResult):
    request_id: UUID
    conversation_id: UUID
    locale: Locale
    action: None = None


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
