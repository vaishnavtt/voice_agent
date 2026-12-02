"""Explicit localhost-only instrumentation fixture. No external provider calls."""
from base64 import b64encode
from io import BytesIO
import json
from math import pi, sin
from pathlib import Path
import struct
import wave

import httpx

from app.care.store import InMemoryCareStore
from app.config import Settings
from app.main import create_app
from app.schemas import SpeechTiming, SynthesisResult, Viseme
from app.speech import AzureSpeech


OWNER = "f932441f-317c-4769-9155-0dfaf35bda11"
RATE = 16000


def provider(request: httpx.Request) -> httpx.Response:
    if request.url.host == "test.supabase.co":
        return httpx.Response(200, json={"id": OWNER})
    if request.url.host == "centralindia.stt.speech.microsoft.com":
        with wave.open(BytesIO(request.content)) as audio:
            assert audio.getframerate() == RATE and audio.getnchannels() == 1
            assert audio.getsampwidth() == 2 and audio.getnframes() > 0
        locale = request.url.params["language"]
        return httpx.Response(200, json={
            "RecognitionStatus": "Success",
            "DisplayText": {"ml-IN": "നമസ്കാരം", "en-IN": "Good morning"}[locale],
        })
    assert request.url.host == "generativelanguage.googleapis.com"
    contents = json.loads(request.content)["contents"]
    last_text = contents[-1]["parts"][0]["text"]
    count = len(contents)
    body: dict = {"reply_text": f"Fixture context entries: {count}", "proposed_action": None}
    if last_text == "Remind me to take my medicine daily at 8 PM.":
        body = {"reply_text": "Fixture reminder prompt: What is the name of your medicine?", "proposed_action": None}
    elif count == 3 and last_text == "Demo Medicine A":
        body = {
            "reply_text": "Fixture reminder ready: Demo Medicine A every day at 20:00.",
            "proposed_action": {
                "type": "create_reminder",
                "medicine_name": "Demo Medicine A",
                "local_time": "20:00",
                "timezone": "Asia/Kolkata",
                "recurrence": "daily",
                "scheduled_date": None,
                "instruction": None,
            },
        }
    elif count == 5 and last_text == "Change it to 9 PM":
        body = {
            "reply_text": "Fixture reminder updated: Demo Medicine A every day at 21:00.",
            "proposed_action": {
                "type": "create_reminder",
                "medicine_name": "Demo Medicine A",
                "local_time": "21:00",
                "timezone": "Asia/Kolkata",
                "recurrence": "daily",
                "scheduled_date": None,
                "instruction": None,
            },
        }
    elif last_text == "രാത്രി 8 മണിക്ക് എന്റെ മരുന്ന് കഴിക്കാൻ ഓർമ്മിപ്പിക്കുക":
        body = {"reply_text": "Fixture reminder ml prompt: മരുന്നിന്റെ പേര് എന്താണ്?", "proposed_action": None}
    elif count == 3 and last_text == "ഡെമോ മെഡിസിൻ എ, എല്ലാ ദിവസവും":
        body = {
            "reply_text": "Fixture reminder ml ready: ഡെമോ മെഡിസിൻ എ 20:00.",
            "proposed_action": {
                "type": "create_reminder",
                "medicine_name": "ഡെമോ മെഡിസിൻ എ",
                "local_time": "20:00",
                "timezone": "Asia/Kolkata",
                "recurrence": "daily",
                "scheduled_date": None,
                "instruction": None,
            },
        }
    return httpx.Response(200, json={
        "candidates": [{"finishReason": "STOP", "content": {"parts": [
            {"text": json.dumps(body)}
        ]}}]
    })


def synthesize_fixture(adapter, text: str, voice: str) -> SynthesisResult:
    del adapter
    assert text.startswith(("Fixture context entries:", "Fixture reminder")) or text in {
        "Your reminder draft is ready to review. It hasn’t been scheduled.",
        "ഓർമ്മപ്പെടുത്തലിന്റെ കരട് തയ്യാറാണ്. വിവരങ്ങൾ പരിശോധിക്കുക. ഇത് ഇതുവരെ ഷെഡ്യൂൾ ചെയ്തിട്ടില്ല.",
    }
    locale = "en-IN" if voice.startswith("en-IN") else "ml-IN"
    path = Path(__file__).resolve().parents[2] / "provider-fixtures" / f"companion-{locale}.wav"
    if path.exists():
        with wave.open(str(path)) as fixture:
            assert (fixture.getnchannels(), fixture.getsampwidth(), fixture.getframerate()) == (1, 2, RATE)
            voiced = fixture.readframes(fixture.getnframes())
    else:
        voiced = b"".join(struct.pack("<h", int(9500 * sin(2 * pi * 220 * i / RATE)))
                          for i in range(RATE))
    pcm = bytes(RATE) + voiced + bytes(RATE)
    output = BytesIO()
    with wave.open(output, "wb") as audio:
        audio.setparams((1, 2, RATE, 0, "NONE", "not compressed"))
        audio.writeframes(pcm)
    return SynthesisResult(
        voice=voice, audio_base64=b64encode(output.getvalue()).decode(),
        duration_ms=len(pcm) * 1000 // (RATE * 2),
        word_timings=[SpeechTiming(offset_ms=500, duration_ms=300)],
        visemes=[Viseme(offset_ms=500, viseme_id=2)] if locale == "en-IN" else [],
    )


AzureSpeech._synthesize = synthesize_fixture
app = create_app(Settings(
    _env_file=None, speech_stt_provider="azure", speech_tts_provider="azure",
    gemini_api_key="fixture-key", gemini_model="gemini-fixture",
    supabase_url="https://test.supabase.co", supabase_publishable_key="sb_publishable_fixture",
    azure_speech_key="azure-fixture-key", azure_speech_region="centralindia",
), transport=httpx.MockTransport(provider), care_store=InMemoryCareStore())
