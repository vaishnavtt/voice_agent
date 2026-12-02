import asyncio
from threading import Event
from types import SimpleNamespace

from fastapi.testclient import TestClient
import httpx
import pytest

from app.config import Settings
from app.errors import ApiError
from app.local_speech import FasterWhisperSpeech, LocalInference, _normalize_pcm, prepare_tts_text
from app.main import create_app
from test_api import CONFIG, OWNER
from test_speech import transcribe, wav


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


def test_cuda_fallback_to_cpu_when_auto_device_fails(monkeypatch, tmp_path):
    settings = Settings(_env_file=None, speech_model_dir=tmp_path, whisper_device="auto", **CONFIG)
    directory = tmp_path / "whisper-medium-ml-rmft-int8"
    directory.mkdir()
    for name in ("model.bin", "config.json", "tokenizer.json"):
        (directory / name).touch()

    attempts = []

    def load(self, model_name, device):
        attempts.append(("load", model_name, device))
        if device == "cuda":
            raise RuntimeError("cublas64_12.dll missing")
        self.device = device
        self.devices[model_name] = device
        self.models[model_name] = object()

    def recognize(self, audio, locale, model_name):
        attempts.append(("rec", model_name, self.devices.get(model_name)))
        return [SimpleNamespace(text="രാത്രി എട്ട് മണിക്ക്", start=0.05, end=0.9)]

    monkeypatch.setattr(FasterWhisperSpeech, "_select_device", lambda self: "cuda")
    monkeypatch.setattr(FasterWhisperSpeech, "_load", load)
    monkeypatch.setattr(FasterWhisperSpeech, "_recognize", recognize)

    speech = FasterWhisperSpeech(settings)
    result = asyncio.run(speech.transcribe(wav(), "ml-IN"))
    assert result.text == "രാത്രി എട്ട് മണിക്ക്"
    assert attempts == [
        ("load", "medium-ml-rmft", "cuda"),
        ("load", "medium-ml-rmft", "cpu"),
        ("rec", "medium-ml-rmft", "cpu"),
    ]


def test_explicit_cuda_does_not_silently_fallback(monkeypatch, tmp_path):
    settings = Settings(_env_file=None, speech_model_dir=tmp_path, whisper_device="cuda", **CONFIG)
    directory = tmp_path / "whisper-medium-ml-rmft-int8"
    directory.mkdir()
    for name in ("model.bin", "config.json", "tokenizer.json"):
        (directory / name).touch()

    def load(self, model_name, device):
        raise RuntimeError("CUDA init failure")

    monkeypatch.setattr(FasterWhisperSpeech, "_select_device", lambda self: "cuda")
    monkeypatch.setattr(FasterWhisperSpeech, "_load", load)

    speech = FasterWhisperSpeech(settings)
    with pytest.raises(ApiError) as err:
        asyncio.run(speech.transcribe(wav(), "ml-IN"))
    assert err.value.status == 503


def test_malayalam_model_selection_paths(tmp_path):
    for variant, expected in (
        ("medium-ml-rmft", "whisper-medium-ml-rmft-int8"),
        ("vegam-medium-ml", "whisper-vegam-medium-fixed"),
        ("small-malayalam-v2", "whisper-malayalam-converted"),
        ("shared", "whisper-small"),
    ):
        settings = Settings(_env_file=None, speech_model_dir=tmp_path, whisper_malayalam_model=variant, **CONFIG)
        speech = FasterWhisperSpeech(settings)
        assert speech._path(speech._model_for_locale("ml-IN")) == tmp_path / expected


def test_prepare_tts_text_expands_numbers_times_and_chillus():
    en = prepare_tts_text("Take Demo Medicine A at 8:00 PM (20:00) - 500mg, 7 or 9 tablets.", "en-IN")
    assert "eight pm" in en
    assert "five hundred milligrams" in en
    assert "seven" in en and "nine" in en
    assert not any(digit in en for digit in "0123456789")

    ml = prepare_tts_text("രാത്രി 8 മണിക്ക് ഡെമോ മെഡിസിൻ A 7:30 നു കഴിക്കൂ.", "ml-IN")
    assert "എട്ട്" in ml
    assert "ഏഴ് മുപ്പത്" in ml
    assert "എ" in ml
    assert not any(digit in ml for digit in "0123456789")

    # Old ZWJ chillu gets converted cleanly to atomic Unicode chillu
    ml_chillu = prepare_tts_text("വൈകുന്നേരം അഞ്ച്\u200d മണിക്ക് അവന്‍ വന്നു", "ml-IN")
    assert "\u200d" not in ml_chillu
    assert "അവൻ" in ml_chillu


def test_normalize_pcm_scales_quiet_signal_without_clipping():
    import numpy as np

    quiet = np.array([0.0, 0.05, -0.05], dtype=np.float32)
    boosted = _normalize_pcm(quiet)
    assert float(np.max(np.abs(boosted))) == pytest.approx(0.2, abs=1e-4)

    silence = np.array([0.0, 0.001, -0.001], dtype=np.float32)
    assert np.allclose(_normalize_pcm(silence), silence)
