"""Local speech adapters. Model preparation is explicit, so inference stays offline."""
import asyncio
from base64 import b64encode
from io import BytesIO
import logging
import os
from pathlib import Path
import re
import sys
from typing import Callable, TypeVar
import unicodedata
import wave

from .config import Settings
from .errors import ApiError, timed_out, unavailable
from .schemas import Locale, SpeechTiming, SynthesisResult, TranscriptionResult
from .speech import MAX_SYNTHESIS_BYTES, SAMPLE_RATE, speech_response_error, speech_unconfigured

logger = logging.getLogger("uvicorn.error")
T = TypeVar("T")

MALAYALAM_MODELS = ("medium-ml-rmft", "vegam-medium-ml", "small-malayalam-v2")
_CUDA_DLL_HANDLES: list[object] = []
_CUDA_DLLS_REGISTERED = False

_CHILLU_COMPAT = {
    "\u0d23\u0d4d\u200d": "\u0d7a",  # ണ്‍ -> ൺ
    "\u0d28\u0d4d\u200d": "\u0d7b",  # ന്‍ -> ൻ
    "\u0d30\u0d4d\u200d": "\u0d7c",  # ര്‍ -> ർ
    "\u0d32\u0d4d\u200d": "\u0d7d",  # ല്‍ -> ൽ
    "\u0d33\u0d4d\u200d": "\u0d7e",  # ള്‍ -> ൾ
}

_EN_ONES = (
    "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
    "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
)
_EN_TENS = ("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")

_ML_DIGITS = ("പൂജ്യം", "ഒന്ന്", "രണ്ട്", "മൂന്ന്", "നാല്", "അഞ്ച്", "ആറ്", "ഏഴ്", "എട്ട്", "ഒമ്പത്")
_ML_TEENS = {
    10: "പത്ത്", 11: "പതിനൊന്ന്", 12: "പന്ത്രണ്ട്", 13: "പതിമൂന്ന്", 14: "പതിനാല്",
    15: "പതിനഞ്ച്", 16: "പതിനാറ്", 17: "പതിനേഴ്", 18: "പതിനെട്ട്", 19: "പത്തൊമ്പത്",
}
_ML_TENS_COMB = {
    20: "ഇരുപത്തി", 30: "മുപ്പത്തി", 40: "നാൽപ്പത്തി", 50: "അമ്പത്തി",
    60: "അറുപത്തി", 70: "എഴുപത്തി", 80: "എൺപത്തി", 90: "തൊണ്ണൂറ്റി",
}
_ML_TENS_EXACT = {
    20: "ഇരുപത്", 30: "മുപ്പത്", 40: "നാൽപ്പത്", 50: "അമ്പത്",
    60: "അറുപത്", 70: "എഴുപത്", 80: "എൺപത്", 90: "തൊണ്ണൂറ്",
}
_ML_HUNDREDS = {
    1: "നൂറ്", 2: "ഇരുന്നൂറ്", 3: "മുന്നൂറ്", 4: "നാനൂറ്", 5: "അഞ്ഞൂറ്",
    6: "അറുനൂറ്", 7: "എഴുനൂറ്", 8: "എണ്ണൂറ്", 9: "തൊള്ളായിരം",
}
_ML_HUNDREDS_COMB = {
    1: "നൂറ്റി", 2: "ഇരുന്നൂറ്റി", 3: "മുന്നൂറ്റി", 4: "നാനൂറ്റി", 5: "അഞ്ഞൂറ്റി",
    6: "അറുനൂറ്റി", 7: "എഴുനൂറ്റി", 8: "എണ്ണൂറ്റി", 9: "തൊള്ളായിരത്തി",
}
_LATIN_TO_ML_LETTER = {
    "A": "എ", "B": "ബി", "C": "സി", "D": "ഡി", "E": "ഇ", "F": "എഫ്", "G": "ജി",
    "H": "എച്ച്", "I": "ഐ", "J": "ജെ", "K": "കെ", "L": "എൽ", "M": "എം", "N": "എൻ",
    "O": "ഒ", "P": "പി", "Q": "ക്യു", "R": "ആർ", "S": "എസ്", "T": "ടി", "U": "യു",
    "V": "വി", "W": "ഡബ്ല്യു", "X": "എക്സ്", "Y": "വൈ", "Z": "ഇസഡ്",
}


def _register_cuda_dlls() -> None:
    """Expose pip-installed NVIDIA CUDA 12 DLL directories to Windows CTranslate2."""
    global _CUDA_DLLS_REGISTERED
    if _CUDA_DLLS_REGISTERED or os.name != "nt":
        _CUDA_DLLS_REGISTERED = True
        return
    candidates = [
        Path(sys.prefix) / "Lib" / "site-packages" / "nvidia",
        Path(__file__).resolve().parents[2] / ".venv" / "Lib" / "site-packages" / "nvidia",
    ]
    seen_roots: set[Path] = set()
    existing_path = os.environ.get("PATH", "")
    path_entries = existing_path.split(os.pathsep) if existing_path else []
    for root in candidates:
        resolved = root.resolve()
        if resolved in seen_roots or not resolved.is_dir():
            continue
        seen_roots.add(resolved)
        for dll_dir in sorted(resolved.glob("*/bin")):
            if not dll_dir.is_dir():
                continue
            dll_str = str(dll_dir)
            if hasattr(os, "add_dll_directory"):
                try:
                    _CUDA_DLL_HANDLES.append(os.add_dll_directory(dll_str))
                except OSError:
                    pass
            if dll_str not in path_entries:
                path_entries.insert(0, dll_str)
    os.environ["PATH"] = os.pathsep.join(path_entries)
    _CUDA_DLLS_REGISTERED = True


def _normalize_pcm(samples):
    """Safely amplify quiet speech without boosting pure noise or clipping peaks."""
    import numpy as np

    if not samples.size:
        return samples
    peak = float(np.max(np.abs(samples)))
    if 0.01 <= peak < 0.7:
        return np.clip(samples * min(4.0, 0.7 / peak), -1.0, 1.0)
    return samples


def _int_to_en_words(value: int) -> str:
    if value < 0 or value > 999999:
        return " ".join(_EN_ONES[int(ch)] for ch in str(abs(value)))
    if value < 20:
        return _EN_ONES[value]
    if value < 100:
        tens, rem = divmod(value, 10)
        return _EN_TENS[tens] if rem == 0 else f"{_EN_TENS[tens]} {_EN_ONES[rem]}"
    if value < 1000:
        hundreds, rem = divmod(value, 100)
        prefix = f"{_EN_ONES[hundreds]} hundred"
        return prefix if rem == 0 else f"{prefix} {_int_to_en_words(rem)}"
    thousands, rem = divmod(value, 1000)
    prefix = f"{_int_to_en_words(thousands)} thousand"
    return prefix if rem == 0 else f"{prefix} {_int_to_en_words(rem)}"


def _int_to_ml_words(value: int) -> str:
    if value < 0 or value > 99999:
        return " ".join(_ML_DIGITS[int(ch)] for ch in str(abs(value)))
    if value < 10:
        return _ML_DIGITS[value]
    if value < 20:
        return _ML_TEENS[value]
    if value < 100:
        tens, rem = divmod(value, 10)
        base = tens * 10
        return _ML_TENS_EXACT[base] if rem == 0 else f"{_ML_TENS_COMB[base]}{_ML_DIGITS[rem]}"
    if value < 1000:
        hundreds, rem = divmod(value, 100)
        return _ML_HUNDREDS[hundreds] if rem == 0 else f"{_ML_HUNDREDS_COMB[hundreds]} {_int_to_ml_words(rem)}"
    thousands, rem = divmod(value, 1000)
    t_word = "ആയിരം" if thousands == 1 else f"{_int_to_ml_words(thousands)} ആയിരം"
    return t_word if rem == 0 else f"{t_word} {_int_to_ml_words(rem)}"


def prepare_tts_text(text: str, locale: Locale) -> str:
    """Normalize script, chillus, numbers, times, and symbols before MMS VITS tokenization."""
    cleaned = unicodedata.normalize("NFC", text)
    for seq, chillu in _CHILLU_COMPAT.items():
        cleaned = cleaned.replace(seq, chillu)
    cleaned = cleaned.replace("\u200c", "").replace("\u200d", "")
    cleaned = cleaned.replace("’", "'").replace("‘", "'").replace("“", '"').replace("”", '"')
    cleaned = cleaned.replace("—", ", ").replace("–", " - ").replace("·", ", ")

    if locale == "en-IN":
        def _format_en_time(hour: int, minute: int, meridiem: str) -> str:
            if not meridiem:
                if hour == 0:
                    hour, meridiem = 12, "AM"
                elif hour == 12:
                    meridiem = "PM"
                elif hour > 12:
                    hour, meridiem = hour - 12, "PM"
            elif hour > 12:
                hour = hour - 12
            elif hour == 0:
                hour = 12
            hour_word = _int_to_en_words(hour)
            if minute == 0:
                parts = [hour_word]
            elif minute < 10:
                parts = [hour_word, "oh", _int_to_en_words(minute)]
            else:
                parts = [hour_word, _int_to_en_words(minute)]
            if meridiem:
                parts.append(meridiem.lower())
            return " ".join(parts)

        cleaned = re.sub(
            r"\b([01]?\d|2[0-3]):([0-5]\d)\s*(AM|PM|am|pm)?\b",
            lambda m: _format_en_time(int(m.group(1)), int(m.group(2)), (m.group(3) or "").upper()),
            cleaned,
        )
        cleaned = re.sub(
            r"\b(1[0-2]|[1-9])\s*(AM|PM|am|pm)\b",
            lambda m: _format_en_time(int(m.group(1)), 0, m.group(2).upper()),
            cleaned,
        )
        cleaned = re.sub(r"\b(\d+)\s*mg\b", r"\1 milligrams", cleaned, flags=re.IGNORECASE)
        cleaned = re.sub(r"\b(\d+)\s*ml\b", r"\1 milliliters", cleaned, flags=re.IGNORECASE)
        cleaned = re.sub(r"(\d+)%", lambda m: f"{m.group(1)} percent", cleaned)
        cleaned = re.sub(r"\b\d+\b", lambda m: _int_to_en_words(int(m.group(0))), cleaned)
        cleaned = re.sub(r"[^a-zA-Z'\-\s]", " ", cleaned)
        return " ".join(cleaned.split())

    # ml-IN normalization: expand clock times, numbers, units, and Latin identifiers into readable Malayalam
    def _ml_time(match: re.Match[str]) -> str:
        hour = int(match.group(1))
        minute = int(match.group(2))
        meridiem = (match.group(3) or "").upper()
        period = ""
        if meridiem == "AM" and not re.search(r"(രാവിലെ|പുലർച്ചെ)\s*$", cleaned[:match.start()]):
            period = "രാവിലെ " if hour < 12 else ""
        elif meridiem == "PM" and not re.search(r"(രാത്രി|വൈകിട്ട്|വൈകുന്നേരം|ഉച്ചയ്ക്ക്)\s*$", cleaned[:match.start()]):
            period = "ഉച്ചയ്ക്ക് " if hour in (12, 1, 2, 3) else ("വൈകിട്ട് " if hour in (4, 5, 6) else "രാത്രി ")
        elif not meridiem and hour >= 12 and not re.search(r"(രാത്രി|വൈകിട്ട്|വൈകുന്നേരം|ഉച്ചയ്ക്ക്)\s*$", cleaned[:match.start()]):
            if hour == 12 or 12 < hour <= 15:
                period = "ഉച്ചയ്ക്ക് "
            elif 16 <= hour <= 18:
                period = "വൈകിട്ട് "
            elif hour >= 19:
                period = "രാത്രി "
        h12 = hour % 12 or 12
        h_word = _int_to_ml_words(h12)
        if minute == 0:
            return f"{period}{h_word}"
        return f"{period}{h_word} {_int_to_ml_words(minute)}"

    cleaned = re.sub(r"\b([01]?\d|2[0-3]):([0-5]\d)\s*(AM|PM|am|pm)?\b", _ml_time, cleaned)
    cleaned = re.sub(r"\b(\d+)\s*mg\b", r"\1 മില്ലിഗ്രാം", cleaned, flags=re.IGNORECASE)
    cleaned = re.sub(r"\b(\d+)\s*ml\b", r"\1 മില്ലിലിറ്റർ", cleaned, flags=re.IGNORECASE)
    cleaned = re.sub(r"\b\d+\b", lambda m: _int_to_ml_words(int(m.group(0))), cleaned)
    cleaned = re.sub(r"\bAM\b", "എ എം", cleaned, flags=re.IGNORECASE)
    cleaned = re.sub(r"\bPM\b", "പി എം", cleaned, flags=re.IGNORECASE)
    cleaned = re.sub(
        r"\b([A-Za-z]+)\b",
        lambda m: " ".join(_LATIN_TO_ML_LETTER[ch.upper()] for ch in m.group(1) if ch.upper() in _LATIN_TO_ML_LETTER),
        cleaned,
    )
    cleaned = re.sub(r"[^\u0d00-\u0d7f\s\-']", " ", cleaned)
    return " ".join(cleaned.split())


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
    """Local Faster-Whisper speech recognition with automatic GPU -> CPU fallback."""

    _MALAYALAM_DIRS = {
        "medium-ml-rmft": ("whisper-medium-ml-rmft-int8",),
        "vegam-medium-ml": ("whisper-vegam-medium-fixed", "whisper-vegam-medium-int8"),
        "small-malayalam-v2": ("whisper-malayalam-converted",),
    }

    def __init__(self, settings: Settings):
        self.model_name = settings.whisper_model
        self.directory = settings.speech_model_dir
        self.malayalam_model = settings.whisper_malayalam_model
        self.preference = settings.whisper_device
        self.device: str | None = None
        self.devices: dict[str, str] = {}
        self.models = {}
        self.worker = LocalInference(settings.local_speech_timeout_seconds)

    async def transcribe(self, audio: bytes, locale: Locale) -> TranscriptionResult:
        return await self.worker.run(lambda: self._transcribe(audio, locale))

    def warm(self) -> None:
        """Optionally preload configured Whisper models during server startup."""
        import numpy as np

        for locale in ("en-IN", "ml-IN"):
            model_name = self._model_for_locale(locale)
            path = self._path(model_name)
            if not self._has_required_files(path):
                continue
            device = self.devices.get(model_name) or self._select_device()
            try:
                if model_name not in self.models:
                    self._load(model_name, device)
                if device == "cuda":
                    # Warm CUDA convolution/GEMM plans once with 1s silence.
                    list(self.models[model_name].transcribe(
                        np.zeros(SAMPLE_RATE, dtype=np.float32),
                        language="ml" if locale == "ml-IN" else "en",
                        beam_size=1, vad_filter=False, without_timestamps=True, temperature=0.0,
                    )[0])
            except (ApiError, RuntimeError, OSError, ValueError):
                logger.warning("Prewarm failed for model=%s device=%s", model_name, device)

    def _model_for_locale(self, locale: Locale) -> str:
        return self.malayalam_model if locale == "ml-IN" and self.malayalam_model != "shared" else self.model_name

    @staticmethod
    def _has_required_files(path: Path) -> bool:
        return all((path / name).is_file() for name in ("model.bin", "config.json", "tokenizer.json"))

    def _load(self, model_name: str, device: str) -> None:
        if device == "cuda":
            _register_cuda_dlls()
        try:
            from faster_whisper import WhisperModel

            model = WhisperModel(
                str(self._path(model_name)),
                device=device,
                compute_type="int8_float16" if device == "cuda" else "int8",
                cpu_threads=min(4, os.cpu_count() or 1),
                num_workers=1,
                local_files_only=True,
            )
            if model_name in MALAYALAM_MODELS:
                # CTranslate2 halves Whisper's max_length internally (448 -> 224), truncating Malayalam BPE output.
                model.max_length = 888
        except (ImportError, OSError, RuntimeError, ValueError):
            raise unavailable() from None
        self.models[model_name] = model
        self.device = device
        self.devices[model_name] = device
        logger.info("Local STT loaded model=%s device=%s", model_name, device)

    def _path(self, model_name: str) -> Path:
        candidates = self._MALAYALAM_DIRS.get(model_name)
        if candidates:
            for folder in candidates:
                candidate = self.directory / folder
                if self._has_required_files(candidate):
                    return candidate
            return self.directory / candidates[0]
        return self.directory / f"whisper-{model_name}"

    def _select_device(self) -> str:
        if self.preference != "auto":
            if self.preference == "cuda":
                _register_cuda_dlls()
            return self.preference
        _register_cuda_dlls()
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
        samples = _normalize_pcm(samples / 32768.0)
        tuned = model_name in MALAYALAM_MODELS
        beam_size = 1 if model_name == "small-malayalam-v2" else 3
        stream, _ = self.models[model_name].transcribe(
            samples,
            language="ml" if locale == "ml-IN" else "en",
            beam_size=beam_size,
            vad_filter=True,
            condition_on_previous_text=False,
            without_timestamps=True,
            max_new_tokens=884 if tuned else None,
            temperature=0.0,
        )
        return [segment for segment in stream if segment.text.strip()]

    def _transcribe(self, audio: bytes, locale: Locale) -> TranscriptionResult:
        model_name = self._model_for_locale(locale)
        path = self._path(model_name)
        if not self._has_required_files(path):
            raise speech_unconfigured()
        device = self.devices.get(model_name) or self.device or self._select_device()
        try:
            if model_name not in self.models:
                self._load(model_name, device)
            segments = self._recognize(audio, locale, model_name)
        except (ApiError, RuntimeError, OSError, ValueError):
            if self.preference != "auto" or device != "cuda":
                raise unavailable() from None
            self.models.pop(model_name, None)
            self.device = "cpu"
            self.devices[model_name] = "cpu"
            logger.warning("Local Whisper CUDA unavailable; continuing on CPU")
            self._load(model_name, "cpu")
            try:
                segments = self._recognize(audio, locale, model_name)
            except (RuntimeError, OSError, ValueError):
                raise unavailable() from None
        if not segments:
            raise ApiError(422, "NO_SPEECH", "No speech was recognized. Try recording again.")
        text = unicodedata.normalize("NFC", " ".join(segment.text.strip() for segment in segments))
        if locale == "ml-IN" and not any("\u0d00" <= letter <= "\u0d7f" for letter in text):
            if any("\u0900" <= letter <= "\u097f" for letter in text):
                raise ApiError(422, "NO_SPEECH", "No Malayalam speech was recognized. Try recording again.")
        if len(text) > 3000:
            raise speech_response_error()
        start, end = segments[0].start, segments[-1].end
        timing = SpeechTiming(offset_ms=round(start * 1000), duration_ms=round((end - start) * 1000)) \
            if 0 <= start <= end <= 30 else None
        return TranscriptionResult(text=text, timing=timing)


def _condition_tts_waveform(samples, sample_rate: int):
    """Trim dead silence beyond 80 ms, normalize headroom, and resample cleanly to 16 kHz PCM16."""
    import av
    import numpy as np

    samples = samples.astype(np.float32, copy=False)
    samples = samples - float(np.mean(samples))
    active = np.where(np.abs(samples) >= 0.01)[0]
    if active.size:
        pad = int(sample_rate * 0.08)
        start = max(0, int(active[0]) - pad)
        end = min(samples.size, int(active[-1]) + pad + 1)
        samples = samples[start:end]
    peak = float(np.max(np.abs(samples))) if samples.size else 0.0
    if peak < 0.001:
        return None
    if peak > 0.9 or peak < 0.55:
        samples = np.clip(samples * (0.75 / peak), -0.98, 0.98)
    else:
        samples = np.clip(samples, -0.98, 0.98)
    if sample_rate == SAMPLE_RATE:
        return np.rint(samples * 32767.0).astype("<i2").tobytes()
    frame = av.AudioFrame.from_ndarray(samples.reshape(1, -1), format="flt", layout="mono")
    frame.sample_rate = sample_rate
    resampler = av.audio.resampler.AudioResampler(format="s16", layout="mono", rate=SAMPLE_RATE)
    chunks = [out.to_ndarray().reshape(-1) for out in resampler.resample(frame)]
    chunks.extend(out.to_ndarray().reshape(-1) for out in resampler.resample(None))
    if not chunks:
        return None
    return np.concatenate(chunks).astype("<i2").tobytes()


class MmsSpeech:
    """Opt-in local VITS fallback for non-commercial demos."""

    def __init__(self, settings: Settings):
        self.directory = settings.speech_model_dir
        self.models = {}
        self.worker = LocalInference(settings.local_speech_timeout_seconds)

    async def synthesize(self, text: str, locale: Locale) -> SynthesisResult:
        return await self.worker.run(lambda: self._synthesize(text, locale))

    def warm(self) -> None:
        """Optionally preload MMS VITS models during server startup."""
        for locale in ("en-IN", "ml-IN"):
            language = "mal" if locale == "ml-IN" else "eng"
            directory = self.directory / f"facebook-mms-{language}"
            if (directory / "model.safetensors").is_file() and locale not in self.models:
                try:
                    self._load_locale(locale, directory)
                except (ImportError, OSError, RuntimeError, ValueError):
                    logger.warning("MMS prewarm failed for locale=%s", locale)

    def _load_locale(self, locale: Locale, directory: Path):
        import torch
        from transformers import VitsModel, VitsTokenizer, logging as transformers_logging

        transformers_logging.set_verbosity_error()
        torch.set_num_threads(min(4, os.cpu_count() or 1))
        tokenizer = VitsTokenizer.from_pretrained(directory, local_files_only=True)
        model = VitsModel.from_pretrained(directory, local_files_only=True, use_safetensors=True).eval()
        self.models[locale] = tokenizer, model
        return tokenizer, model

    def _synthesize(self, text: str, locale: Locale) -> SynthesisResult:
        language = "mal" if locale == "ml-IN" else "eng"
        directory = self.directory / f"facebook-mms-{language}"
        if not (directory / "model.safetensors").is_file():
            raise speech_unconfigured()
        try:
            import numpy as np
            import torch
        except (ImportError, OSError):
            raise speech_unconfigured() from None
        try:
            tokenizer, model = self.models.get(locale) or self._load_locale(locale, directory)
            spoken_text = prepare_tts_text(text, locale)
            inputs = tokenizer(spoken_text, return_tensors="pt")
            if inputs["input_ids"].numel() < 2:
                raise speech_response_error()
            with torch.inference_mode():
                samples = model(**inputs).waveform[0].cpu().numpy()
        except ApiError:
            raise
        except (RuntimeError, OSError, ValueError):
            raise unavailable() from None
        rate = model.config.sampling_rate
        if not 8000 <= rate <= 48000 or not samples.size or not np.isfinite(samples).all():
            raise speech_response_error()
        pcm = _condition_tts_waveform(samples, rate)
        if pcm is None or not 32 <= len(pcm) <= MAX_SYNTHESIS_BYTES - 44:
            raise speech_response_error()
        with BytesIO() as data:
            with wave.open(data, "wb") as output:
                output.setparams((1, 2, SAMPLE_RATE, 0, "NONE", "not compressed"))
                output.writeframes(pcm)
            audio = b64encode(data.getvalue()).decode("ascii")
        return SynthesisResult(
            voice=f"{locale}-mms",
            audio_base64=audio,
            duration_ms=len(pcm) * 500 // SAMPLE_RATE,
            word_timings=[],
            visemes=[],
        )
