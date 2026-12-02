import asyncio
from threading import Event
from types import SimpleNamespace

from fastapi.testclient import TestClient
import httpx
import pytest

from app.config import Settings
from app.errors import ApiError
from app.local_speech import FasterWhisperSpeech, LocalInference
from app.main import create_app
from test_api import CONFIG, OWNER
from test_speech import transcribe


def test_default_provider_handles_verified_audio_without_azure(monkeypatch, tmp_path):
    settings = Settings(_env_file=None, speech_model_dir=tmp_path, whisper_malayalam_model="shared", **CONFIG)
    directory = tmp_path / "whisper-small"
    directory.mkdir()
    for name in ("model.bin", "config.json", "tokenizer.json"):
        (directory / name).touch()
    loaded = []

    def load(self, model_name, device):
        loaded.append(device)
        self.device = device
        self.models[model_name] = object()

    def recognize(self, audio, locale, model_name):
        assert audio.startswith(b"RIFF")
        return [SimpleNamespace(text={"ml-IN": "നമസ്കാരം", "en-IN": "Hello"}[locale], start=0.01, end=0.08)]

    monkeypatch.setattr(FasterWhisperSpeech, "_select_device", lambda self: "cpu")
    monkeypatch.setattr(FasterWhisperSpeech, "_load", load)
    monkeypatch.setattr(FasterWhisperSpeech, "_recognize", recognize)

    def auth_only(request):
        assert request.url.host == "test.supabase.co"
        return httpx.Response(200, json={"id": str(OWNER)})

    with TestClient(create_app(settings, transport=httpx.MockTransport(auth_only))) as client:
        for locale, expected in (("ml-IN", "നമസ്കാരം"), ("en-IN", "Hello")):
            result = transcribe(client, locale)
            assert result.status_code == 200
            assert result.json()["text"] == expected
            assert result.json()["timing"] == {"offset_ms": 10, "duration_ms": 70}
    assert loaded == ["cpu"]


def test_timeout_keeps_single_native_slot_until_worker_finishes():
    release = Event()
    entered = Event()

    def work():
        entered.set()
        release.wait(2)

    async def run():
        worker = LocalInference(0.1)
        first = asyncio.create_task(worker.run(work))
        try:
            await asyncio.to_thread(entered.wait, 1)
            with pytest.raises(ApiError) as timeout:
                await first
            assert timeout.value.status == 504
            with pytest.raises(ApiError) as busy:
                await worker.run(lambda: None)
            assert busy.value.status == 503
        finally:
            release.set()
            job = worker.job
            if job is not None:
                await job

    asyncio.run(run())
