# Member 1 status

**PARTIAL.** The full-body companion and Android voice pipeline are implemented. The provider-backed end-to-end demo still needs live credentials and physical-phone acceptance.

## Implementation

- Talk requests foreground microphone permission. AudioRecord captures mono PCM at 16 kHz and 16 bits for up to 30 seconds, then wraps it in WAV. Cancel, backgrounding, empty audio and repeated taps are handled without persisting recordings.
- The existing Azure transcription endpoint supplies an editable Malayalam or English draft. Send uses the existing Gemini conversation endpoint. Typed, voice and confirmed handwriting input retain the same authenticated conversation ID.
- The actual reply remains readable as a caption while the Android app requests synthesized WAV audio from Azure. Playback uses AudioTrack in memory with audio focus, pause, resume, stop, mute and replay. The mic is unavailable while an operation or playback is active.
- The 3.7-second entrance advances from a distant walk into a greeting wave, then yields to idle, listening, thinking, speaking and error. Opposite arm swing, alternating swing/stance legs and a floor shadow supplement perspective scaling. The entrance is consumed once per ViewModel session. Skip, reduced motion, leaving Home and backgrounding settle it immediately.
- Mouth position follows the AudioTrack sample position. Valid Azure viseme timestamps drive mouth shapes with short transitions. The fallback uses 20 ms RMS windows from the WAV with a silence gate. Amplitude-driven movement approximates openness. It does not identify phonemes.

## Character and provenance

The original full-body artwork at `android/app/src/main/res/drawable-nodpi/companion_full_body.png` was generated for the project with the built-in OpenAI ImageGen tool. Use is subject to the applicable OpenAI terms. No third-party character or animation asset was incorporated. The 1024 × 1536 transparent image is 1.96 MB on disk. Compose clips the same texture into a head and torso plus upper and lower arms, hands, thighs, lower legs and shoes. Overlapping masks and joint transforms keep the outfit and identity consistent. Eyelid, gaze and mouth paths are anchored to the head and move with it. This is a frontal 2.5D rig. It has no free-view rotation or full 3D gait and still needs performance and visual review on a physical phone.

### ImageGen prompt

```text
Use case: stylized-concept. Original full-body rig-ready character for a friendly bilingual elderly virtual companion. One handsome friendly elderly South Indian human male with swept silver-white hair, neatly groomed white beard and white moustache, round brown wire eyeglasses, expressive warm brown eyes, subtle closed-lip smile with lips visible beneath moustache. Brand-new outfit: sage-green knitted button-front cardigan, cream collared shirt, beige tailored trousers, brown leather casual shoes. High-quality stylized 3D animation character, grounded natural elderly human proportions, polished soft studio lighting, clean dimensional materials. Direct front orthographic view, upright symmetric relaxed A-pose for articulated rigging: BOTH arms angled out from body about 23 degrees from vertical, elbows relaxed nearly straight, relaxed open natural hands clearly separated by generous transparent gaps from torso and thighs. Both full straight legs separated by a clearly transparent narrow gap all the way below crotch, shoes independently visible facing almost forward; feet level. Entire head, both hands, both shoes fully in frame, centered vertically with a small margin and all margins clear. Absolutely no flooring, ground shadow, background, props, text, logo, extra views or objects. Single full-body character cutout on true transparent alpha. Portrait-oriented 2:3 canvas.
```

## Verification

- `python -m pytest -q -p no:cacheprovider` passed 52 backend tests, including the 22 Azure Speech tests. `pip check` passed.
- `gradlew.bat --offline --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug` passed. Six JVM tests passed, covering gait, monotonic entrance state, perspective, WAV and both mouth timelines. Lint reported no issues.
- Both signed APKs installed on the Android 14/API 34 AOSP emulator. Debug instrumentation used Android HTTP and AudioTrack against the explicit test-only FastAPI fixture, with mocked authentication and AI providers. It verified invalid-token rejection, English and Malayalam transcription paths, editable voice input, shared typed/voice/handwriting context, an offline error and retry, amplitude and viseme playback, silence, pause, replay and cancel, and native AudioRecord open/release. The playback fixtures were synthetic English and Malayalam utterances from eSpeak NG 1.52.0, generated locally in ignored `provider-fixtures/`. Reproducing the instrumentation without those clips uses a test-only tone. Neither fixture is used by production.
- UI Automator found and tapped Skip, verified Talk and Type at 360 × 680 and 150% font scale, and confirmed that navigating back Home did not replay the entrance. Instrumentation found that idle frames changed during normal motion and stayed identical with reduced motion enabled. The conversation stage shrinks on compact screens and yields its space to the composer when the keyboard opens.
- Emulator software captures were reviewed for the distant, walking, arrived, greeting and speaking poses. The initial wave clipped the hand in some frames. The revised shoulder and elbow sequence retained both hands and shoes in the reviewed poses. The foreground boundary check on 32 sampled frames measured at least 16 px of lateral clearance at the test viewport size.
- The individual PNGs, `companion-contact-sheet.png` and silent `companion-preview.gif` are under ignored `.tooling/full-body-evidence/`. The headless AOSP Automated Test Device uses software captures of the Compose view. The GIF is made from sampled emulator frames and provides no real-time frame-rate or hardware recording evidence.
- Live Azure STT and TTS, real regional voice/viseme availability by locale, the live Supabase/Gemini round trip, spoken microphone capture on a physical phone, and TalkBack remain pending.

## Reproduce and integrate

Run the test backend from `backend/` with `..\.venv\Scripts\python.exe -m uvicorn companion_runtime_fixture:app --app-dir tests --host 127.0.0.1 --port 8000`. Install the debug APK and instrumentation APK, run `adb reverse tcp:8000 tcp:8000`, grant microphone permission on the test emulator, then run `adb shell am instrument -w -r -e mode companion org.eldercompanion.app.test/org.eldercompanion.app.TransportSmoke`. Use `-e mode arrival` with the same runner to capture the full-body renderer and test idle motion. The PNGs are in the app's `cache/arrival-evidence`.

For the live demo, set `GEMINI_API_KEY`, `GEMINI_MODEL`, `AZURE_SPEECH_KEY`, `AZURE_SPEECH_REGION`, `SUPABASE_URL` and `SUPABASE_PUBLISHABLE_KEY` in the ignored `backend/.env`. Member 2 supplies a confirmed Supabase test account and its project URL and publishable key for the Android build. Start the normal backend, install the rebuilt debug app, set the USB reverse mapping, then test Talk in each language. Confirm the editable transcript, listen to the reply, and inspect the synthesis response for timing and viseme events separately per language. See [SETUP.md](SETUP.md).

Member 2 can use `withAuthenticatedSession` for scoped requests and `prepareConfirmedInput(text, InputSource.HANDWRITING, locale)` to hand an accepted candidate into the shared draft. The user sends it explicitly. Write, Reminders and Help preserve the app-shell integration points. A future structured reminder draft needs a separate healthcare confirmation handoff. See [API_CONTRACT.md](API_CONTRACT.md).

## Member 2 handoff

- The handwriting interface is ready for an adapter. It requires an authenticated, idle conversation and an empty draft. It opens an editable preview with `source: handwriting` and keeps the active account and conversation UUID. The Write, Reminders and Help controls are disabled integration slots until their destinations are wired.
- The agreed future `action` is `{"type":"create_reminder","draft_id":"<server-issued UUID>","version":1,"requires_confirmation":true}`. The server must validate and bind the draft to its owner. Member 2 owns explicit confirmation of that exact version through the planned `/v1/action-drafts/{id}/confirm` endpoint, plus persistence and scheduling. The current server and Android decoder expect `action: null`. Typed action decoding, the draft-detail handoff and the confirmation endpoint still need joint wiring before a proposal can be emitted.

## Final pre-publication verification

- Rechecked checkpoint `c3e5ff0` with 52 passing backend tests, six passing Android JVM tests and clean Android lint. Both signed APKs installed on the API 34 emulator.
- The `companion` and `arrival` instrumentation modes passed. They exercised confirmed handwriting in the active conversation, real emulator AudioRecord open/release, AudioTrack playback of English and Malayalam fixtures, viseme and amplitude mouth movement, silence, pause, replay, cancellation, walk-in, greeting and reduced motion. The FastAPI fixture supplied the authenticated provider responses. Debug APK SHA-256 `E1E35412319845CBE98FF0187A3A8A938BEE8D5E81704C68F7C47AB0E7A4FD75`.
- Live requests were skipped because `GEMINI_API_KEY`, `GEMINI_MODEL`, `AZURE_SPEECH_KEY`, `AZURE_SPEECH_REGION`, `SUPABASE_URL` and `SUPABASE_PUBLISHABLE_KEY` were missing. No confirmed Supabase test login or existing test bearer token was available. Live multi-turn context, recognition and synthesis in each language, actual Azure viseme availability, and the full spoken round trip on a physical device remain unverified.
