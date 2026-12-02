import asyncio
from base64 import b64encode
from collections import deque
from datetime import timedelta
from io import BytesIO
import struct
from time import monotonic
from uuid import UUID
import wave

from fastapi import Request
from starlette.requests import ClientDisconnect
import httpx

from .config import Settings
from .errors import ApiError, timed_out, unavailable
from .schemas import Locale, SpeechTiming, SynthesisResult, TranscriptionResult, Viseme


SAMPLE_RATE = 16_000
MAX_AUDIO_SECONDS = 30
MAX_UPLOAD_BYTES = 1_000_000
MAX_SYNTHESIS_BYTES = 3_200_000
MAX_PROVIDER_CALLS = 4
MILLISECOND = timedelta(milliseconds=1)


def speech_unconfigured() -> ApiError:
    return ApiError(503, "PROVIDER_CONFIGURATION_ERROR", "Speech is not configured.")


def speech_response_error() -> ApiError:
    return ApiError(502, "PROVIDER_ERROR", "Speech returned an invalid response.", True)


async def read_wav(request: Request) -> bytes:
    media_type = request.headers.get("content-type", "").split(";", 1)[0].strip().lower()
    if media_type != "audio/wav":
        raise ApiError(415, "INVALID_INPUT", "Send a WAV audio file.")
    body = bytearray()
    try:
        async with asyncio.timeout(5):
            async for chunk in request.stream():
                if len(body) + len(chunk) > MAX_UPLOAD_BYTES:
                    raise ApiError(413, "INVALID_INPUT", "The audio file is too large.")
                body.extend(chunk)
    except TimeoutError:
        raise ApiError(408, "TIMEOUT", "The audio took too long to arrive.", True) from None
    except ClientDisconnect:
        raise ApiError(400, "INVALID_INPUT", "The audio upload was interrupted.") from None

    try:
        with wave.open(BytesIO(body), "rb") as source:
            frames = source.getnframes()
            if source.getnchannels() != 1 or source.getsampwidth() != 2 or source.getframerate() != SAMPLE_RATE:
                raise ValueError
            if not 1 <= frames <= SAMPLE_RATE * MAX_AUDIO_SECONDS:
                raise ValueError
            pcm = source.readframes(frames + 1)
            if len(pcm) != 2 * frames:
                raise ValueError
    except (wave.Error, EOFError, ValueError, struct.error):
        raise ApiError(422, "INVALID_INPUT", "Use up to 30 seconds of mono 16 kHz, 16-bit PCM WAV audio.") from None

    # Pass only validated samples and a standard WAV header to the selected provider.
    canonical = BytesIO()
    with wave.open(canonical, "wb") as target:
        target.setparams((1, 2, SAMPLE_RATE, 0, "NONE", "not compressed"))
        target.writeframes(pcm)
    return canonical.getvalue()


class SpeechRateLimit:
    def __init__(self) -> None:
        self.attempts: dict[UUID, deque[float]] = {}

    def check(self, user: UUID) -> None:
        now = monotonic()
        for owner, attempts in list(self.attempts.items()):
            while attempts and attempts[0] <= now - 60:
                attempts.popleft()
            if not attempts:
                del self.attempts[owner]
        if len(self.attempts) >= 1024 and user not in self.attempts:
            raise unavailable()
        attempts = self.attempts.setdefault(user, deque())
        if len(attempts) >= 10:
            raise ApiError(429, "RATE_LIMITED", "Wait a minute before using speech again.", True)
        attempts.append(now)


class AzureSpeech:
    def __init__(self, client: httpx.AsyncClient, settings: Settings):
        assert settings.azure_speech_key is not None and settings.azure_speech_region is not None
        self.client = client
        self.key = settings.azure_speech_key
        self.region = settings.azure_speech_region
        self.timeout = settings.provider_timeout_seconds
        self.voices = {"ml-IN": settings.azure_tts_voice_ml, "en-IN": settings.azure_tts_voice_en}
        self._transcription_slots = asyncio.Semaphore(MAX_PROVIDER_CALLS)
        self._synthesis_jobs: set[asyncio.Task[SynthesisResult]] = set()

    async def transcribe(self, audio: bytes, locale: Locale) -> TranscriptionResult:
        if self._transcription_slots.locked():
            raise unavailable()
        url = (f"https://{self.region}.stt.speech.microsoft.com"
               "/speech/recognition/conversation/cognitiveservices/v1")
        try:
            async with self._transcription_slots, asyncio.timeout(self.timeout):
                response = await self.client.post(
                    url, params={"language": locale, "format": "simple"}, content=audio,
                    headers={"Ocp-Apim-Subscription-Key": self.key.get_secret_value(),
                             "Content-Type": "audio/wav; codecs=audio/pcm; samplerate=16000",
                             "Accept": "application/json"},
                )
        except (TimeoutError, httpx.TimeoutException):
            raise timed_out() from None
        except httpx.RequestError:
            raise unavailable() from None

        status = response.status_code
        if status in (401, 403, 404):
            raise speech_unconfigured()
        if status in (408, 504):
            raise timed_out()
        if status == 429 or status >= 500:
            raise unavailable()
        if status != 200:
            raise speech_response_error()

        try:
            result = response.json()
            recognition = result["RecognitionStatus"]
            if recognition in ("NoMatch", "InitialSilenceTimeout", "BabbleTimeout"):
                raise ApiError(422, "NO_SPEECH", "No speech was recognized. Try recording again.")
            if recognition != "Success" or not isinstance(result["DisplayText"], str):
                raise ValueError
            text = result["DisplayText"].strip()
            if not text or len(text) > 3000:
                raise ValueError
            offset, duration = result.get("Offset"), result.get("Duration")
            timing = None
            if (type(offset) is int and type(duration) is int
                    and 0 <= offset + duration <= MAX_AUDIO_SECONDS * 10_000_000
                    and offset >= 0 and duration >= 0):
                timing = SpeechTiming(offset_ms=offset // 10_000, duration_ms=duration // 10_000)
            return TranscriptionResult(text=text, timing=timing)
        except (ValueError, TypeError, KeyError):
            raise speech_response_error() from None

    async def synthesize(self, text: str, locale: Locale) -> SynthesisResult:
        if len(self._synthesis_jobs) >= MAX_PROVIDER_CALLS:
            raise unavailable()
        job = asyncio.create_task(asyncio.to_thread(self._synthesize, text, self.voices[locale]))
        self._synthesis_jobs.add(job)
        job.add_done_callback(self._finish_synthesis)
        try:
            async with asyncio.timeout(self.timeout):
                return await asyncio.shield(job)
        except TimeoutError:
            # Keep the native call's slot occupied until it actually finishes.
            raise timed_out() from None

    def _finish_synthesis(self, job: asyncio.Task[SynthesisResult]) -> None:
        self._synthesis_jobs.discard(job)
        if not job.cancelled():
            job.exception()

    def _synthesize(self, text: str, voice: str) -> SynthesisResult:
        try:
            import azure.cognitiveservices.speech as sdk
        except (ImportError, OSError):
            raise speech_unconfigured() from None

        words: list[SpeechTiming] = []
        visemes: list[Viseme] = []

        def on_word(event: sdk.SpeechSynthesisWordBoundaryEventArgs) -> None:
            if event.boundary_type == sdk.SpeechSynthesisBoundaryType.Word and len(words) < 1000:
                words.append(SpeechTiming(offset_ms=event.audio_offset // 10_000,
                                          duration_ms=event.duration // MILLISECOND))

        def on_viseme(event: sdk.SpeechSynthesisVisemeEventArgs) -> None:
            if len(visemes) < 8000:
                visemes.append(Viseme(offset_ms=event.audio_offset // 10_000, viseme_id=event.viseme_id))

        try:
            config = sdk.SpeechConfig(subscription=self.key.get_secret_value(), region=self.region)
            config.speech_synthesis_voice_name = voice
            config.set_speech_synthesis_output_format(sdk.SpeechSynthesisOutputFormat.Riff16Khz16BitMonoPcm)
            config.set_property(sdk.PropertyId.SpeechServiceResponse_RequestWordBoundary, "true")
            config.set_property(sdk.PropertyId.SpeechSynthesis_FrameTimeoutInterval, str(int(self.timeout * 1000)))
            synthesizer = sdk.SpeechSynthesizer(speech_config=config, audio_config=None)
            synthesizer.synthesis_word_boundary.connect(on_word)
            synthesizer.viseme_received.connect(on_viseme)
            result = synthesizer.speak_text_async(text).get()
            if result.reason != sdk.ResultReason.SynthesizingAudioCompleted:
                details = result.cancellation_details
                code = details.error_code if details is not None else None
                if code in (sdk.CancellationErrorCode.AuthenticationFailure, sdk.CancellationErrorCode.Forbidden):
                    raise speech_unconfigured()
                if code == sdk.CancellationErrorCode.ServiceTimeout:
                    raise timed_out()
                if code == sdk.CancellationErrorCode.BadRequest:
                    raise speech_response_error()
                raise unavailable()
            audio = result.audio_data
            duration_ms = result.audio_duration // MILLISECOND
        except (RuntimeError, ValueError, OSError):
            raise unavailable() from None

        if not 44 < len(audio) <= MAX_SYNTHESIS_BYTES or not audio.startswith(b"RIFF") or duration_ms <= 0:
            raise speech_response_error()
        return SynthesisResult(
            voice=voice, audio_base64=b64encode(audio).decode("ascii"), duration_ms=duration_ms,
            word_timings=sorted(words, key=lambda item: item.offset_ms),
            visemes=sorted(visemes, key=lambda item: item.offset_ms),
        )
