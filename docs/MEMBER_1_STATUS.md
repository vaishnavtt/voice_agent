# Member 1 status

**PARTIAL.** The full-body companion, Android voice/speech pipeline, structured Gemini reminder proposals, Android typed action decoding, and healthcare reminder draft handoff boundary are implemented and verified against controlled fixtures. Live provider verification and physical-phone acceptance remain blocked by missing credentials, and Member 2's healthcare confirmation endpoint, Room persistence, and AlarmManager scheduling are pending joint integration.

## Implemented features

- Talk requests foreground microphone permission. `AudioRecord` captures mono PCM at 16 kHz and 16 bits for up to 30 seconds, then wraps it in WAV. Cancel, backgrounding, empty audio and repeated taps are handled without persisting recordings.
- The Azure transcription endpoint supplies an editable Malayalam or English draft. Send uses the Gemini conversation endpoint. Typed, voice and confirmed handwriting input retain the same authenticated conversation ID and multi-turn history.
- The actual reply remains readable as a caption while the Android app requests synthesized WAV audio from Azure. Playback uses `AudioTrack` in memory with audio focus, pause, resume, stop, mute and replay. The mic is unavailable while an operation or playback is active.
- The 3.7-second entrance advances from a distant walk into a greeting wave, then yields to idle, listening, thinking, speaking and error. Opposite arm swing, alternating swing/stance legs and a floor shadow supplement perspective scaling. The entrance is consumed once per ViewModel session. Skip, reduced motion, leaving Home and backgrounding settle it immediately.
- Mouth position follows the `AudioTrack` sample position. Valid Azure viseme timestamps drive mouth shapes with short transitions. The fallback uses 20 ms RMS windows from the WAV with a silence gate. Amplitude-driven movement approximates openness. It does not identify phonemes.
- **Structured Gemini reminder proposals (`backend/app/schemas.py`, `providers.py`, `conversation.py`, `main.py`):**
  - `GeminiProvider` enables `allowed_actions=("create_reminder",)` with an updated `responseSchema` supporting nullable `proposed_action`.
  - Distinguishes ordinary conversation (`proposed_action: null`) from medicine reminder creation/revision in both `en-IN` and `ml-IN`.
  - Enforces strict typed Pydantic decoding (`extra="forbid"`, `ActionType = Literal["create_reminder"]`, `Recurrence = Literal["daily", "once", "weekly"]`, 24-hour `HH:MM` `local_time`, IANA `timezone` defaulting to `Asia/Kolkata`, optional `scheduled_date` `YYYY-MM-DD`, optional `instruction`, rejection of generic placeholder medicine names such as `"medicine"` or `"മരുന്ന്"`).
  - Prompts Gemini to clarify missing medicine names, ambiguous AM/PM times, or unconfirmed recurrence rather than guessing or inventing doses/instructions.
  - Rejects malformed JSON, invalid fields, and unsupported action types with HTTP `502 PROVIDER_ERROR` without mutating conversation history.
  - `ActionDraftStore` issues server-generated `draft_id` UUIDs, tracks monotonic `version` (reusing `draft_id` and incrementing `version` when revising an unconfirmed draft in the same conversation), enforces 15-minute expiry (`expires_at`), isolates drafts per `(owner_id, conversation_id)`, and exposes `verify_confirmable` / `mark_confirmed` (`403 FORBIDDEN`, `409 STALE_DRAFT`) for Member 2's future confirmation route.
- **Android action decoding & healthcare handoff (`Api.kt`, `CompanionModel.kt`, `MainActivity.kt`, `companion/ReminderHandoff.kt`):**
  - `Api.send` returns `ConversationReply(replyText, action)` and strictly validates every field of `action` (`type == "create_reminder"`, `draft_id` UUID, exact int `version >= 1`, `requires_confirmation == true`, ISO-8601 `expires_at`, and `reminder` payload), throwing `ApiFailure(Failure.SERVICE)` on malformed or unsupported payloads.
  - `ReminderHandoffCoordinator` extracts the authenticated user UUID (`sub`) from the session JWT, binds drafts to `(ownerUserId, conversationId)`, prevents duplicate handoffs of the same `(draftId, version)`, rejects stale/older versions and expired drafts, and preserves mandatory explicit confirmation (`requiresConfirmation == true`).
  - `ConversationScreen` displays a read-only `ReminderDraftBanner` when `pendingReminderDraft != null` (clearly labeled as unscheduled until confirmed in Member 2's Reminders module).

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
    - `scheduled_date`: `"YYYY-MM-DD"` or `null` (cleared to `null` for `"daily"`)
    - `instruction`: `1..200` chars or `null` (only user-provided instruction, never inferred)

### Example valid reminder proposal

```json
{
  "request_id": "2c8c9c70-0d1c-4a6b-9f5c-8a53a5458d4b",
  "conversation_id": "8e3b7a1e-4b3b-4d4a-8c3e-6c0b2b53c2f1",
  "reply_text": "I prepared a daily reminder for Demo Medicine A at 8:00 PM. Please review and confirm it.",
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

1. **Android UI & confirmation wiring:** Observe `model.pendingReminderDraft` or register `model.setReminderDraftReceiver { draft -> ... }` in `MainActivity` / your healthcare coordinator to open your explicit reminder confirmation screen with `draft.reminder` details, `draft.draftId`, and `draft.version`. Before calling your confirmation API, invoke `model.validateReminderDraftForConfirmation(draft)` and ensure it returns `HandoffOutcome.Accepted`. Submit `{ "version": draft.version }` inside `model.withAuthenticatedSession { bearer -> ... }` to `POST /v1/action-drafts/{draft.draftId}/confirm`, persist to Room and schedule with `AlarmManager` only after server confirmation succeeds, then call `model.consumeReminderDraft(draft.draftId, draft.version)`.
2. **Handwriting wiring:** After ML Kit recognizes a candidate, call `model.prepareConfirmedInput(text, InputSource.HANDWRITING, model.locale)` to place the editable text into the shared conversation composer; the user explicitly taps Send.
3. **Backend confirmation route (`backend/app/care/`):** Read `app.state.action_drafts` (`ActionDraftStore`) and call `verify_confirmable(user_id, draft_id, version)` / `mark_confirmed(user_id, draft_id, version)` (or swap `ActionDraftStore` for Supabase/PostgreSQL-backed draft storage preserving the same ownership, version, expiry, and `409 STALE_DRAFT` semantics).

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

All automated tests below ran using **controlled mocks/fixtures** (not live Gemini, Azure Speech, or Supabase services):

- **Backend pytest suite (`backend/`):** `..\.venv\Scripts\python.exe -m pytest -q -p no:cacheprovider` -> **67 passed** (52 existing API/socket/speech tests + 15 new reminder proposal, validation, multimodal context, versioning, ownership, and expiry tests in `backend/tests/test_reminder_proposals.py`). `python -m compileall -q app scripts tests` and `python -m pip check` passed with no broken requirements.
- **Android build, JVM unit tests & lint (`android/`):** `gradlew.bat --offline --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug` (run using local Gradle 8.11.1 + Microsoft OpenJDK 17.0.21.1 + SDK 35) -> **BUILD SUCCESSFUL**; **10 JVM unit tests passed** (3 `EntranceMotionTest`, 4 `ReminderHandoffTest`, 3 `WaveAudioTest`; 0 skipped/failed/errors); Android lint reported `No issues found.`. Debug APK at `android/app/build/outputs/apk/debug/app-debug.apk` (SHA-256 `697C39F376DFD51E91900896DCC9660876A47FC5E2F588467FFC2D2C78D1EDA3`).
- **Android 14 / API 34 emulator instrumentation (`elder-phase1-api34`, `companion_runtime_fixture.py` over `adb reverse tcp:8000 tcp:8000`):**
  - Default `TransportSmoke`: **PASS** (`Android reached FastAPI and invalid access was rejected.`).
  - `-e mode companion`: **PASS** (`HTTP speech/auth; cross-mode context; reminder proposal handoff (en/ml); playback/viseme and amplitude; silence/pause/cancel; offline/retry; AudioRecord opened and released.`) — verified invalid JSON action rejection, English and Malayalam voice -> handwriting -> reminder proposal handoff, `v2` revision + stale `v1` rejection, speech playback, mouth animation, pause/cancel, offline retry, and `AudioRecord`.
  - `-e mode arrival`: **PASS** (`Captured entrance, greeting, activity states and AudioTrack-driven speaking frames. Idle and reduced motion passed.`).
  - `MainActivity` cold launch + `uiautomator dump`: launched cleanly in 3146 ms with Home screen rendered.

## Live provider status

- Checked process, User, and Machine environment variables and `backend/.env` presence without printing values:
  - `GEMINI_API_KEY`: not set
  - `GEMINI_MODEL`: not set
  - `AZURE_SPEECH_KEY`: not set
  - `AZURE_SPEECH_REGION`: not set
  - `SUPABASE_URL`: not set
  - `SUPABASE_PUBLISHABLE_KEY`: not set
  - `backend/.env`: does not exist
- Live Gemini structured-output prompt adherence, live Malayalam/English fluency, live Azure STT/TTS/viseme responses, live Supabase Auth token issuance/verification, and physical-device / TalkBack acceptance remain **BLOCKED** pending credentials and a confirmed test account.

## Known limitations

- `ActionDraftStore` and `ConversationService` history are memory-only (`max_drafts=1024`, 15-minute draft TTL, single backend worker); server restarts clear pending drafts and conversation turns until Member 2 adds database persistence.
- `ReminderDraftBanner` is a read-only preview of the pending proposal; confirmation, editing on screen, Room storage, and `AlarmManager` scheduling are not implemented here because Member 2 owns them.
- `companion` instrumentation exercises 10 speech fixture requests (matching the 10 req/min per-user speech rate limit), so running `-e mode arrival` immediately afterward within 60 seconds hits HTTP `429 RATE_LIMITED` unless the fixture server is restarted or 60 seconds elapse.
- On Windows without `tzdata` installed in `.venv`, Python `zoneinfo.available_timezones()` is empty, so IANA time zones are validated via strict IANA syntax checks on Windows and full `zoneinfo` membership when `tzdata`/OS zoneinfo is present.
- Existing `companion` character arrival, visual captures, and `ml-IN` eSpeak fixture notes from checkpoint `be5aa46` remain applicable; live provider behavior and physical-phone ergonomics remain unverified.

## Reproduce instrumentation

Run the test backend from `backend/` with `..\.venv\Scripts\python.exe -m uvicorn companion_runtime_fixture:app --app-dir tests --host 127.0.0.1 --port 8000`. Install the debug APK and instrumentation APK, run `adb reverse tcp:8000 tcp:8000`, grant microphone permission on the test emulator, then run `adb shell am instrument -w -r -e mode companion org.eldercompanion.app.test/org.eldercompanion.app.TransportSmoke`. Allow 60 seconds (or restart the fixture server) before running `-e mode arrival` so the 10-request/minute per-user speech rate limit resets.
