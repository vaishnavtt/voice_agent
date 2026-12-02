import asyncio
from collections.abc import Sequence
from dataclasses import dataclass
from datetime import datetime, timezone
from email.utils import parsedate_to_datetime
from typing import Literal, Protocol

import httpx
from pydantic import ValidationError

from .config import Settings
from .errors import ApiError, timed_out, unavailable
from .schemas import ConversationResult, Locale


@dataclass(frozen=True)
class Turn:
    role: Literal["user", "model"]
    text: str


class ConversationProvider(Protocol):
    async def reply(
        self, messages: Sequence[Turn], locale: Locale, allowed_actions: tuple[str, ...],
    ) -> ConversationResult: ...


def retry_delay(response: httpx.Response) -> float:
    value = response.headers.get("Retry-After")
    if value is None:
        return 0.25
    try:
        if value.isdecimal():
            return float(value)
        when = parsedate_to_datetime(value)
        return max(0, (when - datetime.now(timezone.utc)).total_seconds())
    except (ValueError, TypeError, OverflowError):
        return float("inf")


class GeminiProvider:
    def __init__(self, client: httpx.AsyncClient, settings: Settings):
        self.client = client
        self.settings = settings

    async def reply(
        self, messages: Sequence[Turn], locale: Locale, allowed_actions: tuple[str, ...],
    ) -> ConversationResult:
        if allowed_actions:
            raise ValueError("Phase 1 only supports conversation")
        language = {"en-IN": "English", "ml-IN": "Malayalam"}[locale]
        payload = {
            "systemInstruction": {"parts": [{"text": (
                f"Reply in {language}. You are an AI companion for older adults. "
                "Use short, respectful sentences. Do not claim to be human or a clinician. "
                "Do not diagnose, prescribe, or change medication. "
                "For urgent danger, encourage contacting local emergency services or a trusted person. "
                "You cannot place calls, send alerts, schedule reminders, or perform any actions. "
                "Never claim you did any of those things."
            )}]},
            "contents": [{"role": turn.role, "parts": [{"text": turn.text}]} for turn in messages],
            "generationConfig": {
                "maxOutputTokens": 1024,
                "responseMimeType": "application/json",
                "responseSchema": {
                    "type": "OBJECT",
                    "properties": {"reply_text": {"type": "STRING"}},
                    "required": ["reply_text"],
                },
            },
        }
        try:
            async with asyncio.timeout(self.settings.provider_timeout_seconds):
                response = await self._generate(payload)
        except (TimeoutError, httpx.TimeoutException):
            raise timed_out() from None
        except httpx.RequestError:
            raise unavailable() from None
        if response.status_code in (400, 401, 403, 404):
            raise ApiError(503, "PROVIDER_CONFIGURATION_ERROR", "Conversation is unavailable.")
        if response.status_code != 200:
            raise unavailable()

        try:
            candidate = response.json()["candidates"][0]
            if candidate.get("finishReason") == "SAFETY":
                raise ApiError(422, "CONTENT_UNAVAILABLE", "Try rephrasing your message.")
            if candidate.get("finishReason") != "STOP":
                raise ValueError
            text = "".join(
                part["text"] for part in candidate["content"]["parts"]
                if "text" in part and part.get("thought") is not True
            )
            return ConversationResult.model_validate_json(text)
        except (ValueError, KeyError, IndexError, TypeError, AttributeError, ValidationError):
            raise ApiError(502, "PROVIDER_ERROR", "The companion returned an unreadable reply.", True) from None

    async def _generate(self, payload: dict) -> httpx.Response:
        url = (f"https://generativelanguage.googleapis.com/v1beta/models/"
               f"{self.settings.gemini_model}:generateContent")
        headers = {"x-goog-api-key": self.settings.gemini_api_key.get_secret_value()}
        for attempt in range(self.settings.max_transient_retries + 1):
            try:
                response = await self.client.post(url, headers=headers, json=payload)
            except (httpx.ConnectError, httpx.ConnectTimeout):
                if attempt == self.settings.max_transient_retries:
                    raise
                await asyncio.sleep(0.25)
                continue
            if response.status_code not in (429, 500, 502, 503, 504):
                return response
            delay = retry_delay(response)
            if attempt == self.settings.max_transient_retries or delay > 1:
                return response
            await asyncio.sleep(delay)
        raise AssertionError("Retry budget must include an initial attempt")
