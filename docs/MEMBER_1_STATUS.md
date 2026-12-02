# Member 1 status

**PARTIAL.** The Azure-free speech stack is implemented and the signed APK is ready for device acceptance. Real human recordings, live Gemini and offline MMS have been exercised. Malayalam transcription still needs quality review, and native voice availability, Android account acceptance and phone microphone-to-playback tests remain pending. The currently published healthcare branch has no Phase 2 delta to integrate.

## Implemented features

- Talk requests foreground microphone permission. `AudioRecord` captures mono PCM at 16 kHz and 16 bits for up to 30 seconds, then wraps it in WAV. Cancel, backgrounding, empty audio and repeated taps are handled without persisting recordings.
- Local Faster-Whisper supplies an editable Malayalam or English draft through the existing authenticated endpoint. Send uses Gemini. Typed, voice and confirmed handwriting input share the authenticated conversation ID and multi-turn history.
- Android renders the dynamic reply with an available downloaded exact-locale voice. The development backend enables Meta MMS as a non-commercial offline fallback. Playback uses `AudioTrack` with audio focus, pause, resume, stop, mute and replay. The mic is unavailable while an operation or playback is active.
- The 3.7-second entrance advances from a distant walk into a greeting wave, then yields to idle, listening, thinking, speaking and error. Opposite arm swing, alternating swing/stance legs and a floor shadow supplement perspective scaling. The entrance is consumed once per ViewModel session. Skip, reduced motion, leaving Home and backgrounding settle it immediately.
- Mouth position follows the `AudioTrack` sample position. Android TTS and MMS use 20 ms RMS windows with a silence gate. Optional Azure audio can still supply visemes. WAV amplitude estimates mouth opening.
- **Structured Gemini reminder proposals (`backend/app/schemas.py`, `providers.py`, `conversation.py`, `main.py`):**
  - `GeminiProvider` enables `allowed_actions=("create_reminder",)` with an updated `responseSchema` supporting nullable `proposed_action`.
  - Distinguishes ordinary conversation (`proposed_action: null`) from medicine reminder creation/revision in both `en-IN` and `ml-IN`.
  - Validates proposal fields with Pydantic and IANA timezone data. The backend checks that the medicine, exact time, relevant date and any instruction are grounded in user turns. It returns a localized clarification when grounding fails. One-off and weekly proposals need a first occurrence date in `YYYY-MM-DD`.
  - The proposal reply explicitly says scheduling is pending. The read-only banner displays time zone and relevant date inside the scrollable transcript.
  - Rejects malformed JSON, invalid fields, and unsupported action types with HTTP `502 PROVIDER_ERROR` without mutating conversation history.
  - `ActionDraftStore` issues UUIDs, keeps immutable stored snapshots and enforces ownership and 15-minute expiry. Identical replies retain the same version and expiry. Revisions increment the version and refresh expiry.
- **Android action decoding & healthcare handoff (`Api.kt`, `CompanionModel.kt`, `MainActivity.kt`, `companion/ReminderHandoff.kt`):**
  - `Api.send` returns `ConversationReply(replyText, action)` and strictly validates every field of `action` (`type == "create_reminder"`, `draft_id` UUID, exact int `version >= 1`, `requires_confirmation == true`, ISO-8601 `expires_at`, and `reminder` payload), throwing `ApiFailure(Failure.SERVICE)` on malformed or unsupported payloads.
  - Android uses the session JWT subject for local binding. FastAPI verifies identity independently. The coordinator rejects duplicate handoffs and requires the exact active, unexpired proposal for confirmation. The model clears expired drafts while idle and ignores old account-session results.
  - `ConversationScreen` displays a read-only `ReminderDraftBanner` when `pendingReminderDraft != null` (clearly labeled as unscheduled until confirmed in Member 2's Reminders module).
  - `reportReminderSchedulingResult(draft, result)` accepts only the current exact draft in the current session. Verified success and cancellation consume it. Failure keeps the draft available for retry. The localized status comes from the healthcare adapter, which still needs wiring. No cloud model or conversation turn can invoke this receiver.
  - The backend asks for an explicit supported recurrence when Gemini proposes an assumed or conflicting recurrence.

## Actual action response schema

`POST /v1/conversations/{conversation_id}/messages` returns:

- `request_id`: server-generated UUID string
- `conversation_id`: echoed conversation UUID string
- `reply_text`: non-empty companion reply (`1..3000` characters)
- `locale`: `"en-IN"` or `"ml-IN"`
- `action`: either `null` or a `ReminderProposalAction` object:
  - `type`: `"create_reminder"`
  - `draft_id`: server-issued UUID string
  - `version`: integer `>= 1`
  - `requires_confirmation`: boolean `true` (always `true`)
  - `expires_at`: UTC ISO-8601 timestamp (`datetime`)
  - `reminder`: validated `ReminderDraftPayload`:
    - `medicine_name`: `1..120` chars, non-generic, contains alphanumeric characters
    - `local_time`: 24-hour `"HH:MM"` (`^([01]\d|2[0-3]):[0-5]\d$`)
    - `timezone`: validated IANA time zone (default `"Asia/Kolkata"`)
    - `recurrence`: `"daily"` | `"once"` | `"weekly"`
    - `scheduled_date`: required first occurrence date in `"YYYY-MM-DD"` for `"once"` and `"weekly"`. Daily proposals use `null`.
    - `instruction`: `1..200` chars or `null` (only user-provided instruction, never inferred)

### Example valid reminder proposal

```json
{
  "request_id": "2c8c9c70-0d1c-4a6b-9f5c-8a53a5458d4b",
  "conversation_id": "8e3b7a1e-4b3b-4d4a-8c3e-6c0b2b53c2f1",
  "reply_text": "Your reminder draft is ready to review. It hasn’t been scheduled.",
  "locale": "en-IN",
  "action": {
    "type": "create_reminder",
    "draft_id": "a7d1e8c4-5f0d-4292-b78c-1f4d6289e110",
    "version": 1,
    "requires_confirmation": true,
    "expires_at": "2026-12-02T16:15:00Z",
    "reminder": {
      "medicine_name": "Demo Medicine A",
      "local_time": "20:00",
      "timezone": "Asia/Kolkata",
      "recurrence": "daily",
      "scheduled_date": null,
      "instruction": null
    }
  }
}
```

### Example ordinary conversation response

```json
{
  "request_id": "9f1e2d3c-4b5a-4678-9abc-def012345678",
  "conversation_id": "8e3b7a1e-4b3b-4d4a-8c3e-6c0b2b53c2f1",
  "reply_text": "Good morning. How are you feeling today?",
  "locale": "en-IN",
  "action": null
}
```

## Android healthcare handoff interface

Defined in `android/app/src/main/java/org/eldercompanion/app/companion/ReminderHandoff.kt` and exposed by `CompanionModel`:

- Models: `ValidatedReminderDraft(ownerUserId, conversationId, draftId, version, requiresConfirmation, expiresAtEpochMillis, locale, reminder)`, `ReminderDetails`, `ReminderRecurrence`, `DraftRejectionReason`, `HandoffOutcome` (`Accepted` / `Rejected`).
- Callback boundary: `fun interface ReminderDraftReceiver { fun onReminderDraftProposed(draft: ValidatedReminderDraft) }`.
- `CompanionModel` API for Member 2:
  - `val pendingReminderDraft: ValidatedReminderDraft?` — Compose state holding the latest validated unconfirmed draft for the active user/conversation.
  - `fun setReminderDraftReceiver(receiver: ReminderDraftReceiver)` — registers Member 2's confirmation module listener (or pass `reminderHandoff` to `CompanionModel` constructor).
  - `fun validateReminderDraftForConfirmation(draft: ValidatedReminderDraft): HandoffOutcome` — re-verifies active user, conversation, latest draft version, and expiry immediately before confirmation.
  - `fun consumeReminderDraft(draftId: UUID, version: Int): Boolean` — clears `pendingReminderDraft` once confirmed or dismissed without allowing duplicate replay.
  - `suspend fun <T> withAuthenticatedSession(request: suspend (String) -> T): T` — provides the active bearer token for scoped healthcare HTTP calls.
  - `fun prepareConfirmedInput(text: String, source: InputSource, inputLocale: String): Boolean` — injects an accepted ML Kit handwriting candidate (`InputSource.HANDWRITING`) into the shared composer draft while keeping the same account and conversation UUID.

## Integration instruction for Member 2

1. **Android UI and confirmation wiring.** Observe `model.pendingReminderDraft` or use the receiver to open the review screen. Revalidate the exact draft immediately before sending its version through `withAuthenticatedSession`. Persist the confirmed reminder in Room and register the alarm. Return the actual outcome to the UI, then consume the draft on success. Use a stable local record and alarm ID for retries.
2. **Handwriting wiring:** After ML Kit recognizes a candidate, call `model.prepareConfirmedInput(text, InputSource.HANDWRITING, model.locale)` to place the editable text into the shared conversation composer; the user explicitly taps Send.
3. **Backend confirmation route.** Follow the atomic ownership, version, expiry and retry requirements in [API_CONTRACT.md](API_CONTRACT.md) before wiring `ActionDraftStore` to persistence. A scheduling result producer and jointly agreed response model are still needed.

## Remaining Member 2 dependencies

- Backend `/v1/action-drafts/{id}/confirm`, `/v1/reminders`, `/v1/care-links`, `/v1/alerts`, and Supabase migrations/RLS policies (`backend/app/care/`, `supabase/`).
- Android healthcare confirmation screen, Room persistence, `AlarmManager` scheduling/rescheduling, ML Kit handwriting pad integration, Supabase auth project setup, and SOS/caregiver flows (`healthcare/`, `handwriting/`, `auth/`).
- Joint replacement of the disabled `Write`, `Reminders`, and `Help` slots in `MainActivity.kt` once destinations are ready.

## Character and provenance

The original full-body artwork at `android/app/src/main/res/drawable-nodpi/companion_full_body.png` was generated for the project with the built-in OpenAI ImageGen tool. Use is subject to the applicable OpenAI terms. No third-party character or animation asset was incorporated. The 1024 × 1536 transparent image is 1.96 MB on disk. Compose clips the same texture into a head and torso plus upper and lower arms, hands, thighs, lower legs and shoes. Overlapping masks and joint transforms keep the outfit and identity consistent. Eyelid, gaze and mouth paths are anchored to the head and move with it. This is a frontal 2.5D rig. It has no free-view rotation or full 3D gait and still needs performance and visual review on a physical phone.

### ImageGen prompt

```text
Use case: stylized-concept. Original full-body rig-ready character for a friendly bilingual elderly virtual companion. One handsome friendly elderly South Indian human male with swept silver-white hair, neatly groomed white beard and white moustache, round brown wire eyeglasses, expressive warm brown eyes, subtle closed-lip smile with lips visible beneath moustache. Brand-new outfit: sage-green knitted button-front cardigan, cream collared shirt, beige tailored trousers, brown leather casual shoes. High-quality stylized 3D animation character, grounded natural elderly human proportions, polished soft studio lighting, clean dimensional materials. Direct front orthographic view, upright symmetric relaxed A-pose for articulated rigging: BOTH arms angled out from body about 23 degrees from vertical, elbows relaxed nearly straight, relaxed open natural hands clearly separated by generous transparent gaps from torso and thighs. Both full straight legs separated by a clearly transparent narrow gap all the way below crotch, shoes independently visible facing almost forward; feet level. Entire head, both hands, both shoes fully in frame, centered vertically with a small margin and all margins clear. Absolutely no flooring, ground shadow, background, props, text, logo, extra views or objects. Single full-body character cutout on true transparent alpha. Portrait-oriented 2:3 canvas.
```

## Verification and actual test results

The backend and emulator probes used controlled provider fixtures. The local HTTP exchange, APK installation and emulator rendering/playback were real.

- **Backend** — `..\.venv\Scripts\python.exe -m pytest -q -p no:cacheprovider --tb=short` from `backend/` passed **81 tests**. `compileall` and `pip check` passed.
- **Android** — `gradlew.bat --offline --no-daemon --console=plain :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug` passed. **12 JVM tests passed** including native PCM normalization. Lint reported no issues. Both APKs passed v2 signature verification and installed. Debug app SHA-256 is `269da72b7dba7d1c1c6b5abf79127f1623232d470c63fa67c19690ad010b080d`.
- **Android 14 / API 34 emulator instrumentation (`elder-phase1-api34`, `companion_runtime_fixture.py` over `adb reverse tcp:8000 tcp:8000`):**
  - Default `TransportSmoke`: **PASS** (`Android reached FastAPI and invalid access was rejected.`).
  - `-e mode companion`: **PASS**. Over fixture HTTP, verified bilingual cross-mode handoff, stale and duplicate result rejection, success/failure/cancelled callbacks, speech and mouth timing, and offline retry. The model cleared auth, draft, history and replay state on logout. A fixture sign-in started a fresh conversation ID with no prior context.
  - `-e mode arrival`: **PASS** (`Captured entrance, greeting, activity states and AudioTrack-driven speaking frames. Idle and reduced motion passed.`).
  - Both APKs installed on a fresh emulator userdata image. The previous instance had an app signed with a different debug key and was preserved. `MainActivity` cold-launch activity start reported 2510 ms.
  - UI Automator reached Malayalam sign-in by scrolling at 150% font scale. See [Project completion status](PROJECT_COMPLETION_STATUS.md) for the branch audit and evidence by acceptance scenario.

## Live provider status

- **Live Supabase sign-in and identity.** The confirmed development account signed in with email/password (HTTP 200). The live Auth `/user` response (HTTP 200) matched the confirmed account and the JWT subject. The bearer session had a valid session ID, expected issuer, audience and role, and a future expiry.
- **Backend authentication.** The auth-only FastAPI probe used the real Supabase Auth service and returned HTTP 200 on `/health`. A valid bearer passed authentication at the protected synthesis route and reached the Azure configuration gate. FastAPI returned HTTP 401 for missing, malformed, synthetic expired-claim and invalid-signature tokens. Live Auth rejected the invalid signature with HTTP 403. The expired-claim test exercised the local expiry check without waiting for a live session to expire.
- **Logout and test scope.** Live Supabase logout for the probe's session returned HTTP 204. Its refresh token was then rejected with HTTP 400. The probe supplied test-only Gemini settings in memory and limited its upstream to Supabase Auth. Standard startup still requires `GEMINI_API_KEY` and `GEMINI_MODEL`. The focused automated auth/configuration suite passed **19 tests** with mocked upstreams where applicable.
- **Android.** The configured debug APK installed and opened its sign-in form on Android 14. Live sign-in and local logout in the app require a separate private credential entry. The app's Sign out clears its in-memory session. The separate probe verified revocation of its own Supabase refresh token.
- **Local configuration.** The project URL and publishable key live in ignored `backend/.env`. The tracked example stayed blank. Both Android Gradle values matched the backend configuration. Git checks found neither value in the tracked index.
- **Live Gemini.** The configured 3.5 Flash-Lite provider passed ordinary English, a Malayalam follow-up recalling the fictional code, a valid unscheduled structured draft and a missing-details clarification check. The adapter measured 0.71–1.08 seconds per turn on those four requests. This provider-level test used real Gemini. The private live HTTP smoke has a separate Supabase sign-in step.
- **Real recognition.** Two human FLEURS English clips (10.56 s and 8.76 s) produced 1/19 and 3/21 normalized word edits. Small v2 produced Malayalam script on both real Malayalam clips (6.84 s and 8.94 s), with 5/5 and 8/11 normalized word edits. The shared small model returned Devanagari for these Malayalam clips. The tuned checkpoint improved script and word error counts, with poor accuracy remaining on this small read-speech sample. Clips are from Google FLEURS test splits (CC BY 4.0); phone speech quality needs separate evidence.
- **Performance.** The detected RTX 4050 did not have a working CUDA inference path in this environment. Automatic CPU int8 fallback ran English in 11.06 s cold and 3.41 s warm, and Malayalam in 5.75 s and 7.20 s. These two samples per language illustrate latency and are not a statistical estimate.
- **Real synthesis.** The emulator has no installed native TTS service. CPU Meta MMS generated valid mono 16 kHz WAV in both languages. For short greetings, first English synthesis including runtime startup took 21.47 s and warm English took 1.66 s. The first Malayalam model call took 2.38 s and warm Malayalam took 1.58 s. Both exported zero visemes. Phone voice availability, Indian-English accent and apparent male voice fit need listening checks.

Azure credentials are optional and the development backend uses local speech. Use the approved device test procedure for actual Talk-to-mouth acceptance. [Member 2 phone test guide](MEMBER_2_VOICE_TEST_GUIDE.md)

Direct adapter integration generated the actual Gemini reply from one human utterance per language and passed it to MMS. English took 10.44 s STT, 4.74 s Gemini and 17.46 s MMS (cold process). Malayalam took 5.50 s STT, 1.88 s Gemini and 2.58 s MMS. The generated WAVs were 3.95 s and 3.06 s respectively. Android played both generated WAVs via the isolated fixture transport, with visible amplitude-driven mouth movement and return to idle. The normal backend rejected the emulator's invalid bearer. Private live sign-in was pending, so the provider and Android playback checks were run separately from the authenticated phone microphone path.

On this workspace, dot-source `. ./.tooling/configure-android-supabase.ps1` from the repository root before running Gradle in PowerShell. The ignored helper reads the two public values from `backend/.env`. To repeat the Supabase test, run `.\.venv\Scripts\python.exe .tooling/verify-live-supabase.py --sign-in` interactively from the repository root. It prompts privately for the password and verifies Supabase sign-in and backend token validation before Gemini is configured. Use [SETUP.md](SETUP.md) for the full conversation smoke.

## Known limitations

- `ActionDraftStore` and `ConversationService` history are memory-only (`max_drafts=1024`, 15-minute draft TTL, single backend worker); server restarts clear pending drafts and conversation turns until Member 2 adds database persistence.
- `ReminderDraftBanner` is a read-only preview of the pending proposal; confirmation, editing on screen, Room storage, and `AlarmManager` scheduling are not implemented here because Member 2 owns them.
- `companion` instrumentation exercises 10 speech fixture requests (matching the 10 req/min per-user speech rate limit), so running `-e mode arrival` immediately afterward within 60 seconds hits HTTP `429 RATE_LIMITED` unless the fixture server is restarted or 60 seconds elapse.
- The time guard accepts explicit numeric AM/PM or 24-hour times plus common Malayalam numeric time phrases. It asks the user to restate unsupported or ambiguous expressions. The healthcare scheduler still owns checking future alarm times and local clock transitions.
- Existing `companion` character arrival, visual captures, and `ml-IN` eSpeak fixture notes from checkpoint `be5aa46` remain applicable; live provider behavior and physical-phone ergonomics remain unverified.

## Reproduce instrumentation

Run the test backend from `backend/` with `..\.venv\Scripts\python.exe -m uvicorn companion_runtime_fixture:app --app-dir tests --host 127.0.0.1 --port 8000`. Install the debug APK and instrumentation APK, run `adb reverse tcp:8000 tcp:8000`, grant microphone permission on the test emulator, then run `adb shell am instrument -w -r -e mode companion org.eldercompanion.app.test/org.eldercompanion.app.TransportSmoke`. Allow 60 seconds (or restart the fixture server) before running `-e mode arrival` so the 10-request/minute per-user speech rate limit resets.
