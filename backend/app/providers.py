import asyncio
from collections.abc import Sequence
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from email.utils import parsedate_to_datetime
from typing import Literal, Protocol

import httpx
from pydantic import ValidationError

from .config import Settings
from .errors import ApiError, timed_out, unavailable
from .schemas import ConversationResult, Locale


SUPPORTED_ACTIONS: tuple[str, ...] = ("create_reminder",)
_IST = timezone(timedelta(hours=5, minutes=30))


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
        unsupported = set(allowed_actions) - set(SUPPORTED_ACTIONS)
        if unsupported:
            raise ValueError(f"Unsupported allowed actions: {sorted(unsupported)}")
        allow_reminder = "create_reminder" in allowed_actions
        language = {"en-IN": "English", "ml-IN": "Malayalam"}[locale]
        system_text = self._system_instruction(language, allow_reminder)
        generation_config = self._generation_config(allow_reminder)
        payload = {
            "systemInstruction": {"parts": [{"text": system_text}]},
            "contents": [{"role": turn.role, "parts": [{"text": turn.text}]} for turn in messages],
            "generationConfig": generation_config,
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
            result = ConversationResult.model_validate_json(text)
            if result.proposed_action is not None and result.proposed_action.type not in allowed_actions:
                raise ValueError("Action type not allowed")
            return result
        except (ValueError, KeyError, IndexError, TypeError, AttributeError, ValidationError):
            raise ApiError(502, "PROVIDER_ERROR", "The companion returned an unreadable reply.", True) from None

    @staticmethod
    def _system_instruction(language: str, allow_reminder: bool) -> str:
        base = (
            f"Reply in {language}. You are an AI companion for older adults. "
            "Use short, respectful sentences. Do not claim to be human or a clinician. "
            "Do not diagnose, prescribe, or change medication or doses. "
            "For urgent danger, encourage contacting local emergency services or a trusted person. "
            "You cannot place calls, send alerts, or directly save or schedule reminders. "
            "Never claim you already placed a call, sent an alert, or saved or scheduled a reminder."
        )
        if not allow_reminder:
            return base
        today_ist = datetime.now(_IST).date().isoformat()
        return (
            f"{base} "
            f"Today's date in Asia/Kolkata is {today_ist}. "
            "Distinguish ordinary conversation from a user's request to create or update a medicine reminder. "
            "For ordinary conversation, always set proposed_action to null. "
            "When the user asks to set or update a medicine reminder, only populate proposed_action "
            "with type 'create_reminder' once ALL required details are explicitly known from the user: "
            "medicine_name (the exact name stated by the user; never invent a medicine name, dose, or instruction, "
            "and never use a placeholder like 'medicine' or 'tablet'), "
            "local_time (specific 24-hour HH:MM such as '20:00' for 8 PM or '08:00' for 8 AM), "
            "recurrence ('daily', 'once', or 'weekly'), and timezone (IANA name, default 'Asia/Kolkata'). "
            "For 'once' or 'weekly', require a specific date supplied by the user as YYYY-MM-DD. "
            "For 'weekly' it is the first occurrence, and its weekday defines the repeat day. For 'daily' set it to null. "
            "Set instruction only if the user explicitly gave one (such as 'after food'); otherwise null. "
            "If the medicine name, exact time including AM/PM, or recurrence (such as every day vs once) is missing or ambiguous, "
            "set proposed_action to null and ask a short clarifying question in reply_text. "
            "When proposed_action is populated, summarize the medicine name, time, and recurrence clearly in reply_text "
            "and ask the user to review and confirm the reminder draft. "
            "If the user wants to cancel a reminder or draft, set proposed_action to null and direct them to "
            "the Reminders module. Do not claim the cancellation has been carried out. "
            "Do not re-emit proposed_action on subsequent ordinary turns unless the user asks to create or revise a reminder."
        )

    @staticmethod
    def _generation_config(allow_reminder: bool) -> dict:
        if not allow_reminder:
            return {
                "maxOutputTokens": 1024,
                "responseMimeType": "application/json",
                "responseSchema": {
                    "type": "OBJECT",
                    "properties": {"reply_text": {"type": "STRING"}},
                    "required": ["reply_text"],
                },
            }
        return {
            "maxOutputTokens": 1024,
            "responseMimeType": "application/json",
            "responseSchema": {
                "type": "OBJECT",
                "properties": {
                    "reply_text": {"type": "STRING"},
                    "proposed_action": {
                        "type": "OBJECT",
                        "nullable": True,
                        "properties": {
                            "type": {"type": "STRING", "enum": ["create_reminder"]},
                            "medicine_name": {"type": "STRING"},
                            "local_time": {"type": "STRING"},
                            "timezone": {"type": "STRING"},
                            "recurrence": {"type": "STRING", "enum": ["daily", "once", "weekly"]},
                            "scheduled_date": {"type": "STRING", "nullable": True},
                            "instruction": {"type": "STRING", "nullable": True},
                        },
                        "required": ["type", "medicine_name", "local_time", "timezone", "recurrence"],
                    },
                },
                "required": ["reply_text", "proposed_action"],
            },
        }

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
