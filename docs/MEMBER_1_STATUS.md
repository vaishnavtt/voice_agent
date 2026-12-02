# Member 1 status

**PARTIAL.** Member 1 finalization on `feature/ai-companion` is complete with GPU-accelerated Faster-Whisper (`adalat-ai/whisper-medium-ml-rmft` default for Malayalam, `small` for English), automatic CPU fallback, conditioned Meta MMS fallback, Android sign-out session revocation, and verified cross-branch backend draft compatibility against Member 2's `feature/healthcare` (`4fa5eca`). Remaining acceptance gates are combined-branch integration and physical-phone testing with Member 2 (live Android Supabase sign-in/account isolation, hardware microphone-to-playback verification in English and Malayalam, and native device TTS voice availability).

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

The backend and emulator probes used controlled provider fixtures unless explicitly marked live. The local HTTP exchange, APK installation and emulator rendering/playback were real.

- **Backend** — `..\.venv\Scripts\python.exe -m pytest -v` from `backend/` passed **86 tests** (including CUDA-to-CPU fallback, model path selection, quiet PCM normalization, and MMS pre-TTS number/time/chillu normalization in `tests/test_local_speech.py`).
- **Member 1 ↔ Member 2 contract check** — Verified in isolation (`feature/ai-companion` `ActionDraftStore` wired into `origin/feature/healthcare` `4fa5eca` `ConversationDraftStoreAdapter` and `CreateReminderProposal` / `validate_proposal_against_authoritative`): owner scoping (`403 FORBIDDEN`), draft payload/version/expiry alignment, `mark_confirmed`, and replay rejection (`409 STALE_DRAFT`) all passed.
- **Android** — `gradlew.bat --no-daemon testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest` passed (`EntranceMotionTest`: 3, `ReminderHandoffTest`: 5, `WaveAudioTest`: 4 — **12 JVM tests passed**). Lint reported no errors. `apksigner verify` passed (`Signer #1 SHA-256: eabefade65815d7ebbd4c189fa44ec6efb70ebb60c37046deb2bb3c52e21e639`). Debug APK (`android/app/build/outputs/apk/debug/app-debug.apk`) SHA-256 is `41492b0b31639bcce57d77e8318d887f4a27a5bdc79f46e646947e291c737c60`.
- **Android 14 / API 34 emulator instrumentation (`elder-phase1-api34`, `companion_runtime_fixture:app` over `adb reverse tcp:8000 tcp:8000`):**
  - Default `TransportSmoke`: **PASS** (`Android reached FastAPI and invalid access was rejected.`).
  - `-e mode companion`: **PASS** (`HTTP speech/auth; cross-mode context; reminder handoff and result fixtures (en/ml); session clearing and fresh conversation; playback/viseme and amplitude; silence/pause/cancel; offline/retry; AudioRecord opened and released.`).
  - `-e mode portrait`: **PASS** (`Captured the companion view.`).
  - `-e mode arrival`: **PASS** when run against a fresh rate-limit window (`Captured entrance, greeting, activity states and AudioTrack-driven speaking frames. Idle and reduced motion passed.`). Note: running `arrival` immediately after `companion` hits the 10 req/min per-user `/v1/speech/*` rate limit (`HTTP 429`).
- **Updated Android auth & disclosure controls (`Api.kt`, `CompanionModel.kt`, `strings.xml`, `values-ml/strings.xml`):**
  - `CompanionModel.signOut()` captures the active token, clears all local session/draft/conversation state synchronously, and fires best-effort Supabase `/auth/v1/logout?scope=local` revocation (handling HTTP 204 empty responses cleanly in `Api.kt`).
  - `speech_disclosure` in English and Malayalam now accurately describes the configured local/backend speech server and on-device Android speech rather than Azure Speech.

## Malayalam ASR, GPU acceleration, MMS, and latency benchmarks

### 1. Malayalam ASR model selection (30-clip held-out independent human corpus, 274 words)

Evaluated on 30 held-out real human recordings (`ai4bharat/IndicVoices_ml` spontaneous n=10, `openslr63_ml` read n=10 including numbers/measures/time, `common_voice_17_0_ml` n=4, `google/fleurs` n=4, `ai4bharat/Kathbath` n=2) using CUDA `int8_float16`, `vad_filter=True`, `max_length=888`, `max_new_tokens=884`, `condition_on_previous_text=False`, and quiet PCM peak normalization (`0.01 <= peak < 0.7`, max `4x` gain):

| Model / Variant | License | Raw WER | Chillu-Eq WER (Edits) | Chillu-Eq CER | ML Script Correctness | Warm Median Latency | Delta VRAM | Peak RAM |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `small-malayalam-v2` (baseline) | Apache-2.0 | 92.3% | 91.6% (`251/274`) | 31.5% | 100.0% | 4.09 s | +443 MB | ~717 MB |
| `large-v3-turbo` (`deepdml` CT2) | MIT | 308.4% | 308.4% (`845/274`) | 108.4% | 22.0% (Devanagari/loop drift) | 0.62 s | +1179 MB | — |
| `vegam-medium-ml` (`kurianbenoy`) | MIT | 33.9% | 32.5% (`89/274`) | 8.3% | 100.0% | 2.83 s | +1083 MB | ~916 MB |
| **`medium-ml-rmft` (`adalat-ai`, default)** | **Apache-2.0** | **34.7%** | **33.2% (`91/274`)** | **7.4%** | **100.0%** | **2.96 s** | **+1083 MB** | **~914 MB** |

- **Per-category findings:** On `IndicVoices` spontaneous conversational Malayalam (`n=10`, closest to elder speech), `medium-ml-rmft` achieved **36.0% chillu-eq WER / 9.5% CER** vs. `vegam-medium-ml` **52.0% WER / 14.6% CER** and baseline `small-malayalam-v2` **92.0% WER / 42.8% CER**. `medium-ml-rmft` also preserved English loanwords (`കോവിഡ്`, `ഓർണമെന്റ്സ്`) better; its slightly higher word-edit count on `openslr63_ml` read sentences was primarily benign compound spacing (`രാത്രികൊണ്ട്` vs `രാത്രി കൊണ്ട്`) with lower overall CER (`7.4%`). Both `medium-ml-rmft` (`4/16` word edits, `4.1%` CER) and `vegam-medium-ml` (`3/16`, `4.8%` CER) dramatically improved over the `13/16` (`81.25%`) baseline on `fleurs-ml_in-{0,1}`. `vegam-medium-ml` remains selectable via `WHISPER_MALAYALAM_MODEL=vegam-medium-ml`.
- **Root causes fixed:** (a) CTranslate2 halves `Whisper.max_length` internally (`448 -> 224`), truncating Malayalam byte-BPE utterances unless `max_length = 888` and `max_new_tokens = 884` are set; (b) cached `vegam-medium-int8` lacked `tokenizer.json` and `preprocessor_config.json`, risking offline failure or tiny-tokenizer fallback; (c) disabling `vad_filter` caused silence hallucinations (`'സമയം'`); (d) gated candidates (`ai4bharat/indic-conformer-600m-multilingual`, `bodhan-ai/indic-transcribe-core`, `sajilck/whisper-small-malayalam-v2`) returned HTTP 401 and were skipped cleanly.
- **Quantization check:** Comparing `rmft` in `float16` (+2075 MB VRAM, 1632 MB RAM) vs `int8_float16` (+1083 MB VRAM, 914 MB RAM) across 6 paired clips showed identical output on 5/6 clips and near-identical wording on 1 clip; `int8_float16` fits both `whisper-small` (+443 MB) and `medium-ml-rmft` (+1083 MB) comfortably inside the RTX 4050's 6 GB VRAM.
- **Safety boundary:** Editable transcript confirmation remains mandatory; Gemini never silently guesses or alters unclear medicine names, quantities, or times (synthetic MMS domain probes confirmed `"ഏഴ്"` vs `"ഏഴര"` and `"ഡെമോ മെഡ്"` errors require user review before sending).

### 2. GPU acceleration & paired CPU vs GPU benchmark

- **Root cause fixed:** `ctranslate2==4.9.1` saw the RTX 4050 (`int8_float16` supported) but failed on Windows with `RuntimeError: Library cublas64_12.dll is not found or cannot be loaded`. Installing `nvidia-cublas-cu12==12.9.2.10`, `nvidia-cuda-nvrtc-cu12==12.9.86`, and `nvidia-cudnn-cu12==9.28.1.4` (`backend/requirements-cuda.txt`) and registering `.venv/Lib/site-packages/nvidia/*/bin` via `os.add_dll_directory` + `PATH` in `local_speech.py` enabled CUDA inference while retaining automatic GPU → CPU fallback under `WHISPER_DEVICE=auto`.
- **Paired CPU vs GPU (6 stratified ML clips; 2 EN baseline clips):**
  - `medium-ml-rmft` ML: **CUDA `int8_float16`** cold load `1.91s`, cold first clip `2.66s`, **warm median `1.83s`**, `+1083 MB` VRAM, `~914 MB` RAM vs **CPU `int8`** cold load `1.95s`, cold first `10.00s`, **warm median `10.49s`**, `~1540 MB` RAM (`~5.7x` speedup, identical `27.7%` raw / `25.5%` eq WER, `5.8%` CER).
  - `whisper-small` EN (`fleurs-en_us-{0,1}`): **CUDA `int8_float16`** warm median **`0.29s`** vs **CPU `int8`** **`2.12s`** (`~7.3x` speedup, `10.0%` WER / `4/40` edits).

### 3. TTS reliability & warm end-to-end latency

- **Meta MMS findings & fixes:** Inspected `facebook-mms-eng` and `facebook-mms-mal` `vocab.json` and found digits `'7'`, `'8'`, `'9'` and uppercase/several Latin characters were absent, causing `"8:00 PM"` → `"00 pm"` and `"8 മണിക്ക്"` → `"മണിക്ക്"`. Added deterministic `prepare_tts_text` (time/number/unit expansion, old ZWJ chillu → atomic chillu normalization, Latin letter mapping in `ml-IN`) and `_condition_tts_waveform` (DC removal, 80 ms silence pad trim, safe peak normalization to `0.75`, PyAV `22050 → 16000 Hz` resampling, `clip=0`).
- **Voice availability:** `facebook/mms-tts-eng` and `facebook/mms-tts-mal` are single-speaker models (`CC BY-NC 4.0`) with no separate male/female voice selector; MMS English exhibits mild VITS phonetic quirks (e.g., `"scheduled"` pronounced slightly like `"ski-dulled"` on round-trip check). The headless `aosp_atd` Android 34 emulator image contains no local TTS engine, so `AndroidSpeech` cleanly falls back to backend MMS. Android's `Voice` API does not standardize a `.gender` field; physical-device voice preview and male voice availability with `com.google.android.tts` require testing on real hardware (`AndroidSpeech` respects the user's configured default offline exact-locale voice first).
- **Warm backend pipeline latency (CUDA Whisper + live `gemini-3.5-flash-lite` + conditioned MMS):**
  - English conversation / reminder draft: STT `0.31–0.90s` + Gemini `1.14–1.28s` + MMS TTS `1.55–3.05s` = **`3.14–5.09s` warm total** (`clip=0`, lead `79–81 ms`, trail `80–111 ms`).
  - Malayalam conversation / reminder draft: STT `1.63–1.73s` + Gemini `0.82–0.93s` + MMS TTS `2.34–2.59s` = **`4.89–5.14s` warm total** (`clip=0`, lead `80 ms`, trail `80 ms`).
  - Optional `SPEECH_PREWARM=true` warms both Whisper models + both MMS models at server startup in `22.65s`.

## Live provider status (verified & deferred scope)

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

## Remaining blockers and integration notes

- **Deferred interactive / physical-device checks (assigned to combined integration & Member 2 device acceptance):** live Supabase Android sign-in/re-sign-in/account isolation with real test accounts, physical-phone microphone → CUDA Faster-Whisper → Gemini → Android native TTS / MMS fallback → AudioTrack mouth-sync verification, and `com.google.android.tts` male/female offline voice review.
- **Cross-branch integration notes for Member 2 (`origin/feature/healthcare` `4fa5eca`):**
  1. Wire `draft_store=care_adapters.ConversationDraftStoreAdapter(app.state.action_drafts)` when mounting Member 2's healthcare router alongside `create_app`. Cross-branch Python testing confirmed exact attribute/schema compatibility (`ActionDraftStore` ↔ `ConversationDraftStoreAdapter` ↔ `CreateReminderProposal`). Note minor error-code semantics: `ActionDraftStore.verify_confirmable` raises `409 STALE_DRAFT` both after `mark_confirmed` and on expiry, whereas `SupabaseCareStore`/`InMemoryDraftStore` distinguish `already_confirmed` and `DRAFT_EXPIRED`.
  2. Bridge `CompanionModel.pendingReminderDraft` (`ValidatedReminderDraft`) / `setReminderDraftReceiver` / `reportReminderSchedulingResult(draft, ReminderSchedulingResult)` into Member 2's `ValidatedReminderProposal` UI flow (`HealthcareScreens.kt`) when resolving shared navigation (`Write`, `Reminders`, `Help` slots in `MainActivity.kt`).
- `ActionDraftStore` and `ConversationService` history remain memory-only (`max_drafts=1024`, 15-minute draft TTL, single backend worker); server restarts clear pending in-memory conversation state while confirmed reminders persist in Member 2's Room + Supabase PostgreSQL store after branch merge.
- `ReminderDraftBanner` remains a read-only preview of the pending proposal until combined with Member 2's confirmation screen, Room storage, and `AlarmManager` scheduling.

## Reproduce instrumentation

Run the test backend from `backend/` with `..\.venv\Scripts\python.exe -m uvicorn companion_runtime_fixture:app --app-dir tests --host 127.0.0.1 --port 8000`. Install the debug APK and instrumentation APK, run `adb reverse tcp:8000 tcp:8000`, grant microphone permission on the test emulator, then run `adb shell am instrument -w -r -e mode companion org.eldercompanion.app.test/org.eldercompanion.app.TransportSmoke`. Allow 60 seconds (or restart the fixture server) before running `-e mode arrival` so the 10-request/minute per-user speech rate limit resets.
