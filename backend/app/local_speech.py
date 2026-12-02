"""Local speech adapters. Model preparation is explicit, so inference stays offline."""
import asyncio
from base64 import b64encode
from io import BytesIO
import logging
import os
from typing import Callable, TypeVar
import unicodedata
import wave

from .config import Settings
from .errors import ApiError, timed_out, unavailable
from .schemas import Locale, SpeechTiming, SynthesisResult, TranscriptionResult
from .speech import MAX_SYNTHESIS_BYTES, SAMPLE_RATE, speech_response_error, speech_unconfigured

logger = logging.getLogger("uvicorn.error")
T = TypeVar("T")


class LocalInference:
    """Admit one native job and keep its slot occupied after client cancellation."""

    def __init__(self, timeout: float):
        self.timeout = timeout
        self.job: asyncio.Task | None = None

    async def run(self, work: Callable[[], T]) -> T:
        if self.job is not None and not self.job.done():
            raise unavailable()
        job = asyncio.create_task(asyncio.to_thread(work))
        self.job = job
        job.add_done_callback(self._finish)
        try:
            async with asyncio.timeout(self.timeout):
                return await asyncio.shield(job)
        except TimeoutError:
            raise timed_out() from None

    def _finish(self, job: asyncio.Task) -> None:
        if not job.cancelled():
            job.exception()
        if self.job is job:
            self.job = None


class FasterWhisperSpeech:
    def __init__(self, settings: Settings):
        self.model_name = settings.whisper_model
        self.directory = settings.speech_model_dir
        self.malayalam_model = settings.whisper_malayalam_model
        self.preference = settings.whisper_device
        self.device: str | None = None
        self.models = {}
        self.worker = LocalInference(settings.local_speech_timeout_seconds)

    async def transcribe(self, audio: bytes, locale: Locale) -> TranscriptionResult:
        return await self.worker.run(lambda: self._transcribe(audio, locale))

    def _load(self, model_name: str, device: str) -> None:
        try:
            from faster_whisper import WhisperModel
            model = WhisperModel(
                str(self._path(model_name)), device=device, compute_type="int8_float16" if device == "cuda" else "int8",
                cpu_threads=min(4, os.cpu_count() or 1), num_workers=1, local_files_only=True,
            )
            if model_name == "small-malayalam-v2":
                model.max_length = 888
        except (ImportError, OSError, RuntimeError, ValueError):
            raise unavailable() from None
        self.models[model_name] = model
        self.device = device
        logger.info("Local STT loaded model=%s device=%s", model_name, device)

    def _path(self, model_name: str):
        if model_name == "small-malayalam-v2":
            return self.directory / "whisper-malayalam-converted"
        return self.directory / f"whisper-{model_name}"

    def _select_device(self) -> str:
        if self.preference != "auto":
            return self.preference
        try:
            from ctranslate2 import get_cuda_device_count, get_supported_compute_types
            if get_cuda_device_count() and "int8_float16" in get_supported_compute_types("cuda"):
                return "cuda"
        except (ImportError, OSError, RuntimeError, ValueError):
            pass
        return "cpu"

    def _recognize(self, audio: bytes, locale: Locale, model_name: str):
        import numpy as np

        with wave.open(BytesIO(audio), "rb") as source:
            samples = np.frombuffer(source.readframes(source.getnframes()), dtype="<i2").astype(np.float32)
        samples /= 32768.0
        tuned = model_name == "small-malayalam-v2"
        stream, _ = self.models[model_name].transcribe(
            samples, language="ml" if locale == "ml-IN" else "en",
            beam_size=1 if tuned else 3, vad_filter=True, condition_on_previous_text=False,
            without_timestamps=tuned, max_new_tokens=884 if tuned else None, temperature=0.0,
        )
        return [segment for segment in stream if segment.text.strip()]

    def _transcribe(self, audio: bytes, locale: Locale) -> TranscriptionResult:
        model_name = self.malayalam_model if locale == "ml-IN" and self.malayalam_model != "shared" else self.model_name
        path = self._path(model_name)
        if not all((path / name).is_file() for name in ("model.bin", "config.json", "tokenizer.json")):
            raise speech_unconfigured()
        device = self.device or self._select_device()
        try:
            if model_name not in self.models:
                self._load(model_name, device)
            segments = self._recognize(audio, locale, model_name)
        except (ApiError, RuntimeError, OSError, ValueError):
            if self.preference != "auto" or device != "cuda":
                raise unavailable() from None
            self.models.clear()
            self.device = "cpu"
            logger.warning("Local Whisper CUDA unavailable; continuing on CPU")
            self._load(model_name, "cpu")
            try:
                segments = self._recognize(audio, locale, model_name)
            except (RuntimeError, OSError, ValueError):
                raise unavailable() from None
        if not segments:
            raise ApiError(422, "NO_SPEECH", "No speech was recognized. Try recording again.")
        text = " ".join(segment.text.strip() for segment in segments)
        if locale == "ml-IN" and not any("\u0d00" <= letter <= "\u0d7f" for letter in text):
            if any("\u0900" <= letter <= "\u097f" for letter in text):
                raise ApiError(422, "NO_SPEECH", "No Malayalam speech was recognized. Try recording again.")
        if len(text) > 3000:
            raise speech_response_error()
        start, end = segments[0].start, segments[-1].end
        timing = SpeechTiming(offset_ms=round(start * 1000), duration_ms=round((end - start) * 1000)) \
            if 0 <= start <= end <= 30 else None
        return TranscriptionResult(text=text, timing=timing)


class MmsSpeech:
    """Opt-in local VITS fallback for non-commercial demos."""

    def __init__(self, settings: Settings):
        self.directory = settings.speech_model_dir
        self.models = {}
        self.worker = LocalInference(settings.local_speech_timeout_seconds)

    async def synthesize(self, text: str, locale: Locale) -> SynthesisResult:
        return await self.worker.run(lambda: self._synthesize(text, locale))

    def _synthesize(self, text: str, locale: Locale) -> SynthesisResult:
        language = "mal" if locale == "ml-IN" else "eng"
        directory = self.directory / f"facebook-mms-{language}"
        if not (directory / "model.safetensors").is_file():
            raise speech_unconfigured()
        try:
            import numpy as np
            import torch
            from transformers import VitsModel, VitsTokenizer, logging as transformers_logging
        except (ImportError, OSError):
            raise speech_unconfigured() from None
        try:
            if locale not in self.models:
                transformers_logging.set_verbosity_error()
                torch.set_num_threads(min(4, os.cpu_count() or 1))
                tokenizer = VitsTokenizer.from_pretrained(directory, local_files_only=True)
                model = VitsModel.from_pretrained(directory, local_files_only=True, use_safetensors=True).eval()
                self.models[locale] = tokenizer, model
            tokenizer, model = self.models[locale]
            inputs = tokenizer(unicodedata.normalize("NFC", text), return_tensors="pt")
            if inputs["input_ids"].numel() < 2:
                raise speech_response_error()
            with torch.inference_mode():
                samples = model(**inputs).waveform[0].cpu().numpy()
        except (RuntimeError, OSError, ValueError):
            raise unavailable() from None
        rate = model.config.sampling_rate
        if not 8000 <= rate <= 48000 or not samples.size or not np.isfinite(samples).all():
            raise speech_response_error()
        count = int(samples.size * SAMPLE_RATE / rate)
        if not 16 <= count <= (MAX_SYNTHESIS_BYTES - 44) // 2 or float(np.max(np.abs(samples))) < 0.001:
            raise speech_response_error()
        if rate != SAMPLE_RATE:
            samples = np.interp(np.arange(count) * rate / SAMPLE_RATE, np.arange(samples.size), samples)
        pcm = np.rint(samples.clip(-1, 1) * 32767).astype("<i2").tobytes()
        with BytesIO() as data:
            with wave.open(data, "wb") as output:
                output.setparams((1, 2, SAMPLE_RATE, 0, "NONE", "not compressed"))
                output.writeframes(pcm)
            audio = b64encode(data.getvalue()).decode("ascii")
        return SynthesisResult(voice=f"{locale}-mms", audio_base64=audio,
                               duration_ms=len(pcm) * 500 // SAMPLE_RATE, word_timings=[], visemes=[])
