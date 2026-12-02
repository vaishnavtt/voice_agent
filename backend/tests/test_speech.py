from base64 import b64decode
from datetime import timedelta
from io import BytesIO
from threading import Event
from types import SimpleNamespace
import wave

import azure.cognitiveservices.speech as sdk
from fastapi.testclient import TestClient
import httpx
from pydantic import ValidationError
import pytest

from app.config import Settings
from app.main import create_app
from app import speech
from test_api import CONFIG, OWNER, token


STT = "/v1/speech/transcriptions"
TTS = "/v1/speech/synthesis"
KEY = "azure-test-fixture"
CONFIGURED = {**CONFIG, "azure_speech_key": KEY, "azure_speech_region": "centralindia",
              "speech_stt_provider": "azure", "speech_tts_provider": "azure"}


def wav(*, sample_rate=16_000, frames=1600):
    buffer = BytesIO()
    with wave.open(buffer, "wb") as target:
        target.setparams((1, 2, sample_rate, 0, "NONE", "not compressed"))
        target.writeframes(bytes(frames * 2))
    return buffer.getvalue()


@pytest.fixture
def speech_client():
    calls = []
    result = {"RecognitionStatus": "Success", "DisplayText": "നമസ്കാരം",
              "Offset": 200_000, "Duration": 600_000}
    upstream = SimpleNamespace(calls=calls, result=result, status=200)

    def provider(request):
        if request.url.host == "test.supabase.co":
            return httpx.Response(200, json={"id": str(OWNER)})
        calls.append(request)
        return httpx.Response(upstream.status, json=upstream.result)

    app = create_app(Settings(_env_file=None, **CONFIGURED), transport=httpx.MockTransport(provider))
    with TestClient(app) as client:
        yield client, upstream


def transcribe(client, locale="ml-IN", content=None, media_type="audio/wav"):
    return client.post(STT, params={"locale": locale}, content=wav() if content is None else content,
                       headers={"Authorization": token(), "Content-Type": media_type})


def synthesize(client, locale="en-IN", text="Hello & <welcome>"):
    return client.post(TTS, headers={"Authorization": token()}, json={"locale": locale, "text": text})


@pytest.mark.parametrize("locale,text", [("ml-IN", "നമസ്കാരം"), ("en-IN", "Hello")])
def test_transcription_forwards_valid_wav_and_sanitizes_response(speech_client, locale, text):
    client, upstream = speech_client
    upstream.result["DisplayText"] = text
    response = transcribe(client, locale)
    assert response.status_code == 200
    assert response.json() == {"request_id": response.headers["x-request-id"], "locale": locale,
                               "text": text, "timing": {"offset_ms": 20, "duration_ms": 60}}
    assert response.headers["cache-control"] == "no-store"
    request, = upstream.calls
    assert request.url.host == "centralindia.stt.speech.microsoft.com"
    assert request.url.params["language"] == locale
    assert request.headers["Ocp-Apim-Subscription-Key"] == KEY
    assert request.content == wav()


@pytest.mark.parametrize("content,media,locale,status", [
    (b"not a wav", "audio/wav", "ml-IN", 422),
    (wav()[:-2], "audio/wav", "ml-IN", 422),
    (wav(sample_rate=8000), "audio/wav", "ml-IN", 422),
    (wav(frames=480001), "audio/wav", "ml-IN", 422),
    (bytes(1_000_001), "audio/wav", "ml-IN", 413),
    (b"", "audio/mp3", "ml-IN", 415),
    (b"", "audio/wav", "en-US", 422),
], ids=["malformed", "truncated", "wrong-rate", "over-duration", "over-size", "wrong-media", "wrong-locale"])
def test_transcription_rejects_invalid_upload(speech_client, content, media, locale, status):
    client, upstream = speech_client
    assert transcribe(client, locale, content, media).status_code == status
    assert not upstream.calls


@pytest.mark.parametrize("status,result,expected,code", [
    (200, {"RecognitionStatus": "NoMatch"}, 422, "NO_SPEECH"),
    (200, {"RecognitionStatus": "Success"}, 502, "PROVIDER_ERROR"),
    (403, {"message": KEY}, 503, "PROVIDER_CONFIGURATION_ERROR"),
    (429, {"message": KEY}, 503, "PROVIDER_UNAVAILABLE"),
    (504, {"message": KEY}, 504, "TIMEOUT"),
])
def test_transcription_errors(speech_client, status, result, expected, code):
    client, upstream = speech_client
    upstream.status, upstream.result = status, result
    response = transcribe(client)
    assert response.status_code == expected
    assert response.json()["error"]["code"] == code
    assert KEY not in response.text
    assert len(upstream.calls) == 1


@pytest.mark.parametrize("path,body,media", [
    (STT + "?locale=ml-IN", wav(), "audio/wav"),
    (TTS, b'{"text":"Hello","locale":"en-IN"}', "application/json"),
], ids=["transcription", "synthesis"])
def test_speech_requires_authentication(speech_client, path, body, media):
    client, upstream = speech_client
    response = client.post(path, content=body, headers={"Content-Type": media})
    assert response.status_code == 401
    assert not upstream.calls


def test_azure_credentials_are_optional_as_a_pair():
    defaults = Settings(_env_file=None, **CONFIG, azure_speech_key="", azure_speech_region="", azure_tts_voice_ml="")
    assert defaults.azure_speech_key is None
    assert defaults.azure_tts_voice_ml == "ml-IN-SobhanaNeural"
    with pytest.raises(ValidationError):
        Settings(**CONFIG, azure_speech_key=KEY, azure_speech_region="")
    with pytest.raises(ValidationError):
        Settings(**CONFIGURED | {"azure_speech_region": "centralindia.evil.test"})


def test_speech_unconfigured_keeps_backend_available():
    transport = httpx.MockTransport(lambda _: httpx.Response(200, json={"id": str(OWNER)}))
    app = create_app(Settings(_env_file=None, **CONFIG), transport=transport)
    with TestClient(app) as client:
        assert client.get("/health").status_code == 200
        response = synthesize(client)
    assert response.status_code == 503
    assert response.json()["error"]["code"] == "PROVIDER_CONFIGURATION_ERROR"


def test_synthesis_returns_voice_audio_and_timing(speech_client, monkeypatch):
    client, _ = speech_client

    class Synthesizer:
        def __init__(self, speech_config, audio_config):
            assert audio_config is None
            self.voice = speech_config.speech_synthesis_voice_name
            self.synthesis_word_boundary = SimpleNamespace(connect=self.connect_word)
            self.viseme_received = SimpleNamespace(connect=self.connect_viseme)

        def connect_word(self, handler):
            self.word = handler

        def connect_viseme(self, handler):
            self.viseme = handler

        def speak_text_async(self, text):
            assert text == "Hello & <welcome>"
            self.word(SimpleNamespace(boundary_type=sdk.SpeechSynthesisBoundaryType.Word,
                                      audio_offset=220_000, duration=timedelta(milliseconds=45)))
            if self.voice.startswith("en-IN"):
                self.viseme(SimpleNamespace(audio_offset=240_000, viseme_id=6))
            return SimpleNamespace(get=lambda: SimpleNamespace(
                reason=sdk.ResultReason.SynthesizingAudioCompleted, audio_data=wav(),
                audio_duration=timedelta(milliseconds=100)))

    monkeypatch.setattr(sdk, "SpeechSynthesizer", Synthesizer)
    for locale, voice in (("en-IN", "en-IN-NeerjaNeural"), ("ml-IN", "ml-IN-SobhanaNeural")):
        response = synthesize(client, locale)
        assert response.status_code == 200
        data = response.json()
        assert data["request_id"] == response.headers["x-request-id"]
        assert (data["voice"], data["locale"], data["duration_ms"]) == (voice, locale, 100)
        assert data["content_type"] == "audio/wav"
        assert b64decode(data["audio_base64"]) == wav()
        assert data["word_timings"] == [{"offset_ms": 22, "duration_ms": 45}]
        assert data["visemes"] == ([{"offset_ms": 24, "viseme_id": 6}] if locale == "en-IN" else [])


def test_synthesis_rejects_invalid_text(speech_client):
    client, _ = speech_client
    assert synthesize(client, text=" \t ").status_code == 422
    assert synthesize(client, text="a" * 1001).status_code == 422


def test_synthesis_cancellation_redacts_provider_details(speech_client, monkeypatch):
    client, _ = speech_client
    signal = SimpleNamespace(connect=lambda handler: None)
    result = SimpleNamespace(
        reason=sdk.ResultReason.Canceled,
        cancellation_details=SimpleNamespace(error_code=sdk.CancellationErrorCode.Forbidden, error_details=KEY),
    )
    synthesizer = SimpleNamespace(
        synthesis_word_boundary=signal, viseme_received=signal,
        speak_text_async=lambda text: SimpleNamespace(get=lambda: result),
    )
    monkeypatch.setattr(sdk, "SpeechSynthesizer", lambda **kwargs: synthesizer)
    response = synthesize(client)
    assert response.status_code == 503
    assert response.json()["error"]["code"] == "PROVIDER_CONFIGURATION_ERROR"
    assert KEY not in response.text


def test_synthesis_timeout_keeps_native_worker_bounded(speech_client, monkeypatch):
    client, _ = speech_client
    released = Event()
    client.app.state.synthesizer.timeout = 0.05
    monkeypatch.setattr(speech, "MAX_PROVIDER_CALLS", 1)
    monkeypatch.setattr(speech.AzureSpeech, "_synthesize", lambda *args: released.wait(3))
    try:
        assert synthesize(client).status_code == 504
        assert synthesize(client).status_code == 503
    finally:
        released.set()
