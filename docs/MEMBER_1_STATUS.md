# Member 1 status

**PARTIAL.** The Android voice pipeline and companion renderer are implemented. The provider-backed end-to-end demo still needs live credentials and physical-phone acceptance.

## Implementation

- Talk requests foreground microphone permission. AudioRecord captures mono PCM at 16 kHz and 16 bits for up to 30 seconds, then wraps it in WAV. Cancel, backgrounding, empty audio and repeated taps are handled without persisting recordings.
- The existing Azure transcription endpoint supplies an editable Malayalam or English draft. Send uses the existing Gemini conversation endpoint. Typed, voice and confirmed handwriting input retain the same authenticated conversation ID.
- The actual reply remains readable as a caption while the Android app requests synthesized WAV audio from Azure. Playback uses AudioTrack in memory with audio focus, pause, resume, stop, mute and replay. The mic is unavailable while an operation or playback is active.
- Idle, listening, thinking, speaking and error visuals follow the real operation state. Mouth position follows the AudioTrack sample position. Valid Azure viseme timestamps drive mouth shapes with short transitions. The fallback uses 20 ms RMS windows from the WAV with a silence gate. Amplitude-driven movement approximates openness. It does not identify phonemes.

## Character and provenance

The original raster portrait at `android/app/src/main/res/drawable-nodpi/companion_portrait.png` was generated with the built-in OpenAI ImageGen tool. The supplied attachment contained the written brief. A reference image was unavailable. The prompt asked for a transparent, front-facing elderly South Indian man with swept white-grey hair, white beard and moustache, round bronze glasses, a terracotta vest over an ivory shirt, and a warm expression in a grounded stylized 3D render. Use of the generated artwork is subject to the applicable OpenAI terms. No third-party portrait or animation asset was incorporated. Compose layers the same portrait with eyelid and mouth paths, head tilt and breathing. Reduced motion suppresses decorative movement.

## Verification

- `python -m pytest -q -p no:cacheprovider` passed 52 backend tests, including the 22 Azure Speech tests. `pip check` passed.
- `gradlew.bat --offline --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug` passed. Three JVM tests passed and lint reported zero errors and zero warnings.
- Both signed APKs installed on the Android 14/API 34 AOSP emulator. Debug instrumentation used Android HTTP and AudioTrack against the explicit test-only FastAPI fixture, with mocked authentication and AI providers. It verified invalid-token rejection, English and Malayalam transcription paths, editable voice input, shared typed/voice/handwriting context, an offline error and retry, amplitude and viseme playback, silence, pause, replay and cancel, and native AudioRecord open/release. The playback fixtures were synthetic English and Malayalam utterances from eSpeak NG 1.52.0, generated locally in ignored `provider-fixtures/`. Reproducing the instrumentation without those clips uses a test-only tone. Neither fixture is used by production.
- UI Automator verified English and Malayalam home controls and the Malayalam Talk label at 150% system font scale. A software snapshot of the Android view confirmed the portrait and visible controls on the compact emulator.
- Live Azure STT and TTS, real regional voice/viseme availability by locale, the live Supabase/Gemini round trip, spoken microphone capture on a physical phone, and TalkBack remain pending.

## Reproduce and integrate

Run the test backend from `backend/` with `..\.venv\Scripts\python.exe -m uvicorn companion_runtime_fixture:app --app-dir tests --host 127.0.0.1 --port 8000`. Install the debug APK and instrumentation APK, run `adb reverse tcp:8000 tcp:8000`, grant microphone permission on the test emulator, then run `adb shell am instrument -w -r -e mode companion org.eldercompanion.app.test/org.eldercompanion.app.TransportSmoke`.

For the live demo, set `GEMINI_API_KEY`, `GEMINI_MODEL`, `AZURE_SPEECH_KEY`, `AZURE_SPEECH_REGION`, `SUPABASE_URL` and `SUPABASE_PUBLISHABLE_KEY` in the ignored `backend/.env`. Member 2 supplies a confirmed Supabase test account and its project URL and publishable key for the Android build. Start the normal backend, install the rebuilt debug app, set the USB reverse mapping, then test Talk in each language. Confirm the editable transcript, listen to the reply, and inspect the synthesis response for timing and viseme events separately per language. See [SETUP.md](SETUP.md).

Member 2 can use `withAuthenticatedSession` for scoped requests and `prepareConfirmedInput(text, InputSource.HANDWRITING, locale)` to hand an accepted candidate into the shared draft. The user sends it explicitly. Write, Reminders and Help preserve the app-shell integration points. A future structured reminder draft needs a separate healthcare confirmation handoff. See [API_CONTRACT.md](API_CONTRACT.md).
