"""Opt-in live acceptance through the real backend, using fictional inputs only."""
import argparse
from base64 import b64decode
import getpass
from io import BytesIO
import os
from pathlib import Path
import sys
from time import perf_counter
from uuid import uuid4
import wave

from dotenv import dotenv_values
import httpx

from app.config import get_settings
from app.schemas import MessageResponse, SynthesisResponse, TranscriptionResponse


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def expect(response, status, label):
    require(response.status_code == status, f"{label}: expected HTTP {status}, got {response.status_code}")
    report(f"{label}: HTTP {status}")
    return response


def report(message):
    print(message, flush=True)
    if path := os.environ.get("ELDER_COMPANION_SMOKE_LOG"):
        with open(path, "a", encoding="utf-8") as status:
            status.write(message + "\n")


def list_models(client):
    key = os.environ.get("GEMINI_API_KEY") or dotenv_values(".env").get("GEMINI_API_KEY")
    require(bool(key), "Set GEMINI_API_KEY privately in backend/.env first")
    url = "https://generativelanguage.googleapis.com/v1beta/models"
    params = {"pageSize": 100}
    names = []
    while True:
        raw = expect(client.get(url, headers={"x-goog-api-key": key}, params=params), 200, "Gemini Models API")
        response = raw.json()
        names.extend(model["name"].removeprefix("models/") for model in response["models"]
                     if model["name"].startswith("models/gemini-")
                     and "generateContent" in model.get("supportedGenerationMethods", []))
        cursor = response.get("nextPageToken")
        if not cursor:
            break
        params["pageToken"] = cursor
    print("Available generation model IDs:", ", ".join(sorted(set(names))))
    print("Check the current structured-output capability and the project's free-tier access before selecting a model.")
    return set(names)


def conversation(client):
    def send(cid, name, text, locale="en-IN", source="typed", action=False):
        payload = {"text": text, "locale": locale, "source": source}
        raw = expect(client.post(f"/v1/conversations/{cid}/messages", json=payload), 200, name)
        result = MessageResponse.model_validate(raw.json())
        require(result.conversation_id == cid and result.locale == locale, f"{name}: response metadata mismatch")
        require((result.action is not None) == action, f"{name}: unexpected action presence")
        if locale == "ml-IN":
            require(any("\u0d00" <= letter <= "\u0d7f" for letter in result.reply_text),
                    f"{name}: response did not contain Malayalam script")
        return result

    code = "NILA-" + uuid4().hex[:8].upper()
    cid = uuid4()
    send(cid, "English ordinary turn", f"Remember the fictional code {code}. Reply OK.")
    result = send(cid, "Malayalam follow-up, action null",
                  "ഞാൻ പറഞ്ഞ സാങ്കൽപ്പിക കോഡ് എന്താണ്? കോഡ് അതേപടി എഴുതി ഒരു മലയാളം വാക്യം പറയൂ.",
                  locale="ml-IN")
    require(code in result.reply_text.upper(), "Follow-up did not recall the fictional code")
    cid = uuid4()
    send(cid, "English missing medicine", "Remind me daily at 8 PM to take my medicine.", source="voice")
    result = send(cid, "English handwriting proposal", "Demo Medicine A", source="handwriting", action=True)
    draft = result.action
    require(draft.requires_confirmation and draft.reminder.medicine_name == "Demo Medicine A"
            and draft.reminder.local_time == "20:00" and draft.reminder.recurrence == "daily",
            "English draft does not match supplied fields")
    result = send(cid, "Revise pending reminder", "Change it to 9 PM.", action=True)
    require(result.action.draft_id == draft.draft_id and result.action.version == draft.version + 1
            and result.action.reminder.local_time == "21:00", "Pending draft revision was not preserved")

    cid = uuid4()
    send(cid, "Malayalam missing medicine", "എല്ലാ ദിവസവും രാത്രി 8 മണിക്ക് മരുന്ന് കഴിക്കാൻ ഓർമ്മിപ്പിക്കുക.",
         locale="ml-IN", source="voice")
    result = send(cid, "Malayalam handwriting proposal", "ഡെമോ മെഡിസിൻ എ", "ml-IN", "handwriting", action=True)
    require(result.action.reminder.medicine_name == "ഡെമോ മെഡിസിൻ എ"
            and result.action.reminder.local_time == "20:00", "Malayalam draft does not match supplied fields")
    send(uuid4(), "Ambiguous reminder time", "Remind me daily at 8 to take Demo Medicine A.")
    send(uuid4(), "Missing recurrence", "Remind me at 8 PM to take Demo Medicine A.")
    send(uuid4(), "Unsupported recurrence", "Remind me hourly at 8 PM to take Demo Medicine A.")
    print("Review clarification wording and bilingual fluency separately. No confirmation route was invoked.")


def speech(client, english_wav, malayalam_wav, use_conversation=False):
    paths = {"en-IN": english_wav, "ml-IN": malayalam_wav}
    for locale, fixture in paths.items():
        with wave.open(str(fixture), "rb") as wav:
            require((wav.getnchannels(), wav.getsampwidth(), wav.getframerate()) == (1, 2, 16000),
                    f"{locale}: supply mono 16-bit 16 kHz PCM WAV")
            require(0 < wav.getnframes() <= 480000, f"{locale}: input must be at most 30 seconds")
        started = perf_counter()
        result = expect(client.post("/v1/speech/transcriptions", params={"locale": locale},
                                    headers={"Content-Type": "audio/wav"}, content=fixture.read_bytes()),
                        200, f"{locale} live transcription")
        transcript = TranscriptionResponse.model_validate(result.json())
        require(transcript.locale == locale and bool(transcript.text.strip()), f"{locale}: empty/wrong-locale transcript")
        if locale == "ml-IN":
            require(any("\u0d00" <= letter <= "\u0d7f" for letter in transcript.text),
                    "Malayalam transcription did not contain Malayalam script")
        text = "നമസ്കാരം. ഇന്ന് സുഖമാണോ?" if locale == "ml-IN" else "Good morning. How are you today?"
        if use_conversation:
            reply = expect(client.post(f"/v1/conversations/{uuid4()}/messages",
                                       json={"locale": locale, "source": "voice", "text": transcript.text}),
                           200, f"{locale} live transcription-to-Gemini")
            text = MessageResponse.model_validate(reply.json()).reply_text
            if locale == "ml-IN":
                require(any("\u0d00" <= letter <= "\u0d7f" for letter in text),
                        "Gemini reply did not contain Malayalam script")
            text = text[:1000]
        audio_response = expect(client.post("/v1/speech/synthesis", json={"locale": locale, "text": text}),
                                200, f"{locale} live synthesis")
        audio = SynthesisResponse.model_validate(audio_response.json())
        require(audio.locale == locale and audio.voice.startswith(locale + "-"), f"{locale}: locale or voice mismatch")
        with wave.open(BytesIO(b64decode(audio.audio_base64, validate=True)), "rb") as wav:
            require((wav.getnchannels(), wav.getsampwidth(), wav.getframerate()) == (1, 2, 16000)
                    and wav.getnframes() > 0, f"{locale}: invalid output WAV")
        require(all(0 <= item.offset_ms <= audio.duration_ms and 0 <= item.viseme_id <= 21
                    for item in audio.visemes), f"{locale}: invalid viseme range")
        report(f"{locale}: voice {audio.voice}, {audio.duration_ms} ms, "
               f"{len(audio.word_timings)} word timings, {len(audio.visemes)} visemes, "
               f"{perf_counter() - started:.2f}s total backend checks")
    expect(client.post("/v1/speech/transcriptions", params={"locale": "en-IN"},
                       headers={"Content-Type": "audio/wav"}, content=b"not a WAV"), 422, "Invalid WAV rejection")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="check", required=True)
    sub.add_parser("models")
    sub.add_parser("conversation")
    for mode in ("speech", "pipeline"):
        speech_parser = sub.add_parser(mode)
        speech_parser.add_argument("english_wav", type=Path)
        speech_parser.add_argument("malayalam_wav", type=Path)
    args = parser.parse_args()
    with httpx.Client(timeout=15, follow_redirects=False) as upstream:
        if args.check == "models":
            list_models(upstream)
            return
        settings = get_settings()
        require(sys.stdin.isatty(), "Run the smoke from an interactive terminal")
        email = input("Confirmed test user email: ").strip()
        password = getpass.getpass("Confirmed test user password: ")
        auth = expect(upstream.post(f"{settings.auth_url}/token", params={"grant_type": "password"},
                                   headers={"apikey": settings.supabase_publishable_key.get_secret_value()},
                                   json={"email": email, "password": password}), 200, "Supabase password sign-in")
        bearer = f"Bearer {auth.json()['access_token']}"
        try:
            with httpx.Client(base_url="http://127.0.0.1:8000", timeout=35, follow_redirects=False,
                              headers={"Authorization": bearer}) as backend:
                expect(backend.get("/health"), 200, "Backend health")
                ready = expect(backend.get("/v1/readiness"), 200, "Authenticated backend configuration").json()
                if args.check == "conversation":
                    require(ready.get("gemini_configured") is True, "Backend Gemini configuration is missing")
                    conversation(backend)
                else:
                    require(ready.get("speech_stt_configured") is True, "Backend transcription is disabled")
                    require(ready.get("speech_backend_tts_configured") is True,
                            "Backend synthesis is disabled; use the Android device to test native synthesis")
                    speech(backend, args.english_wav, args.malayalam_wav, args.check == "pipeline")
        finally:
            expect(upstream.post(f"{settings.auth_url}/logout", params={"scope": "local"},
                                 headers={"Authorization": bearer,
                                          "apikey": settings.supabase_publishable_key.get_secret_value()}),
                   204, "Close test session")


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, httpx.HTTPError, ValueError, KeyError, OSError, wave.Error) as exc:
        if type(exc) is RuntimeError:
            report(f"FAIL: {exc}")
        else:
            report(f"FAIL: {type(exc).__name__}")
        sys.exit(1)
