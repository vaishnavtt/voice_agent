import asyncio
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
import logging
import re
from time import monotonic
from uuid import UUID, uuid4

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
import httpx
from starlette.exceptions import HTTPException

from .auth import SupabaseAuthenticator
from .care import (CareStoreProtocol, ConversationDraftStoreAdapter, DraftStoreProtocol,
                   SupabaseCareStore, create_care_router)
from .config import Settings, get_settings
from .conversation import ActionDraftStore, ConversationService
from .errors import ApiError, unauthorized
from .local_speech import FasterWhisperSpeech, MmsSpeech
from .providers import GeminiProvider
from .schemas import (Locale, MessageInput, MessageResponse, SpeechSynthesisInput,
                      SynthesisResponse, TranscriptionResponse)
from .speech import AzureSpeech, SpeechRateLimit, read_wav, speech_unconfigured


logger = logging.getLogger("uvicorn.error")
TOKEN = re.compile(r"Bearer ([A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+)", re.I)


async def authenticated_user(request: Request) -> UUID:
    authorization = request.headers.get("authorization", "")
    match = TOKEN.fullmatch(authorization) if len(authorization) <= 8192 else None
    if not match:
        raise unauthorized()
    return await request.app.state.auth.authenticate(match[1])


async def speech_for_request(request: Request, operation: str):
    user = await authenticated_user(request)
    speech = getattr(request.app.state, operation)
    if speech is None:
        raise speech_unconfigured()
    request.app.state.speech_rate.check(user)
    return speech


def error_response(request_id: str, error: ApiError) -> JSONResponse:
    headers = {"Cache-Control": "no-store"}
    if error.status == 401:
        headers["WWW-Authenticate"] = "Bearer"
    if error.status == 429:
        headers["Retry-After"] = "60"
    return JSONResponse({"error": {"code": error.code, "message": error.message,
                                   "retryable": error.retryable},
                         "request_id": request_id}, status_code=error.status, headers=headers)


class RequestBoundary:
    def __init__(self, app):
        self.app = app

    async def __call__(self, scope, receive, send):
        if scope["type"] != "http":
            await self.app(scope, receive, send)
            return
        request_id = str(uuid4())
        scope.setdefault("state", {})["request_id"] = request_id
        started = monotonic()
        status = 0

        async def send_with_id(message):
            nonlocal status
            if message["type"] == "http.response.start":
                status = message["status"]
                message["headers"].append((b"x-request-id", request_id.encode("ascii")))
                if scope["path"].startswith("/v1/") and status < 400:
                    message["headers"].append((b"cache-control", b"no-store"))
            await send(message)

        try:
            path = scope["path"]
            if scope["method"] in ("POST", "PATCH") and (
                path.startswith(("/v1/conversations/", "/v1/care/", "/v1/action-drafts/"))
                or path.rstrip("/") == "/v1/speech/synthesis"
            ):
                content_type = Request(scope).headers.get("content-type", "").split(";", 1)[0]
                if content_type.strip().lower() != "application/json":
                    raise ApiError(415, "INVALID_INPUT", "Send a JSON message.")
                body = bytearray()
                try:
                    async with asyncio.timeout(5):
                        while True:
                            chunk = await receive()
                            if chunk["type"] == "http.disconnect":
                                return
                            if len(body) + len(chunk["body"]) > 16_384:
                                raise ApiError(413, "INVALID_INPUT", "The message is too large.")
                            body.extend(chunk["body"])
                            if not chunk.get("more_body"):
                                break
                except TimeoutError:
                    raise ApiError(408, "TIMEOUT", "The message took too long to arrive.", True) from None

                async def replay():
                    nonlocal body
                    if body is None:
                        return await receive()
                    data = bytes(body)
                    body = None
                    return {"type": "http.request", "body": data, "more_body": False}

                await self.app(scope, replay, send_with_id)
            else:
                await self.app(scope, receive, send_with_id)
        except ApiError as exc:
            await error_response(request_id, exc)(scope, receive, send_with_id)
        except Exception:
            if status:
                raise
            await error_response(request_id, ApiError(500, "INTERNAL_ERROR", "Something went wrong."))(
                scope, receive, send_with_id,
            )
        finally:
            logger.info("request_id=%s status=%s elapsed_ms=%d",
                        request_id, status, (monotonic() - started) * 1000)


def create_app(
    settings: Settings | None = None,
    *,
    transport: httpx.AsyncBaseTransport | None = None,
    care_store: CareStoreProtocol | None = None,
    draft_store: DraftStoreProtocol | None = None,
) -> FastAPI:
    @asynccontextmanager
    async def lifespan(app: FastAPI) -> AsyncIterator[None]:
        config = settings if settings is not None else get_settings()
        async with httpx.AsyncClient(transport=transport, follow_redirects=False,
                                     timeout=httpx.Timeout(config.provider_timeout_seconds, connect=10),
                                     limits=httpx.Limits(max_connections=64)) as client:
            app.state.auth = SupabaseAuthenticator(client, config)
            app.state.action_drafts = ActionDraftStore()
            app.state.conversations = ConversationService(
                GeminiProvider(client, config), drafts=app.state.action_drafts,
            )
            azure = (AzureSpeech(client, config)
                     if "azure" in (config.speech_stt_provider, config.speech_tts_provider) else None)
            app.state.transcriber = {"azure": azure, "disabled": None}.get(config.speech_stt_provider)
            if config.speech_stt_provider == "faster_whisper":
                app.state.transcriber = FasterWhisperSpeech(config)
            app.state.synthesizer = azure if config.speech_tts_provider == "azure" else None
            if config.speech_tts_provider == "mms":
                app.state.synthesizer = MmsSpeech(config)
            if config.speech_prewarm:
                for component in (app.state.transcriber, app.state.synthesizer):
                    if hasattr(component, "warm"):
                        await asyncio.to_thread(component.warm)
            app.state.speech_rate = SpeechRateLimit()
            app.state.care_store = care_store if care_store is not None else SupabaseCareStore(client, config)
            app.state.draft_store = (draft_store if draft_store is not None
                                     else ConversationDraftStoreAdapter(app.state.action_drafts))
            yield

    app = FastAPI(title="Elder Companion", lifespan=lifespan)
    app.add_middleware(RequestBoundary)
    app.include_router(create_care_router())

    @app.exception_handler(ApiError)
    async def application_error(request: Request, exc: ApiError):
        return error_response(request.state.request_id, exc)

    @app.exception_handler(RequestValidationError)
    async def validation_error(request: Request, exc: RequestValidationError):
        return error_response(request.state.request_id, ApiError(422, "INVALID_INPUT", "Check the message fields."))

    @app.exception_handler(HTTPException)
    async def http_error(request: Request, exc: HTTPException):
        return error_response(request.state.request_id, ApiError(exc.status_code, "HTTP_ERROR", "Request unavailable."))

    @app.get("/health")
    async def health() -> dict[str, str]:
        return {"status": "ok"}

    @app.get("/v1/readiness")
    async def readiness(request: Request) -> dict[str, bool | str]:
        await authenticated_user(request)
        transcriber, synthesizer = request.app.state.transcriber, request.app.state.synthesizer
        config = settings if settings is not None else get_settings()
        return {
            "gemini_configured": True,
            "azure_speech_configured": isinstance(transcriber, AzureSpeech) or isinstance(synthesizer, AzureSpeech),
            "speech_stt_provider": config.speech_stt_provider,
            "speech_tts_provider": config.speech_tts_provider,
            "speech_stt_configured": transcriber is not None,
            "speech_backend_tts_configured": synthesizer is not None,
        }

    @app.post("/v1/conversations/{conversation_id}/messages", response_model=MessageResponse)
    async def send_message(conversation_id: UUID, message: MessageInput, request: Request):
        user = await authenticated_user(request)
        result = await request.app.state.conversations.send(user, conversation_id, message)
        return MessageResponse(
            request_id=request.state.request_id,
            conversation_id=conversation_id,
            reply_text=result.reply_text,
            locale=message.locale,
            action=result.action,
        )

    @app.post("/v1/speech/transcriptions", response_model=TranscriptionResponse, openapi_extra={
        "requestBody": {"required": True, "content": {"audio/wav": {"schema": {"type": "string", "format": "binary"}}}},
    })
    async def transcribe(request: Request, locale: Locale):
        speech = await speech_for_request(request, "transcriber")
        result = await speech.transcribe(await read_wav(request), locale)
        return TranscriptionResponse(request_id=request.state.request_id, locale=locale, **result.model_dump())

    @app.post("/v1/speech/synthesis", response_model=SynthesisResponse)
    async def synthesize(request: Request, message: SpeechSynthesisInput):
        speech = await speech_for_request(request, "synthesizer")
        result = await speech.synthesize(message.text, message.locale)
        return SynthesisResponse(request_id=request.state.request_id, locale=message.locale, **result.model_dump())

    return app


app = create_app()
