# AGENTS.md — Elder Companion implementation instructions for Codex

Place this file at the project repository root, beside `CLAUDE.md`. Codex should read it before changing the project. If the repository already has an AGENTS.md, merge these requirements carefully instead of overwriting existing instructions. This standalone file contains the complete shared specification; no other downloaded document is required.

Use the user's current request to determine whether to plan, review or implement. These instructions do not authorize paid purchases, publication or a switch away from the primary stack. The matching CLAUDE.md contains the same shared specification with a tool-specific introduction.

---

## 1. Purpose, authority and current status

Specification version: 1.0. Prepared: 2026-12-02.

This is the implementation brief for an Android-first elderly-care companion for the TECHNOVA 26 / IDEATEK 24-hour ideathon, whose theme is **Age with Dignity**. The product name is not decided; use `Elder Companion` only as a temporary internal label. Do not invent an approved brand, logo, partnership or clinical certification.

This document describes requested work and proposed implementation choices. It does NOT certify that a repository, app, integration, account, security control or test already exists. Inspect the actual repository before claiming implementation progress. User instructions given later override these project defaults.

**Critical user decision: keep the primary technology stack. Do not replace it with free/local alternatives now.** Prepare clean provider boundaries and document alternatives. Activate an alternative only when needed and explicitly selected by the user, or when the user has already authorized that exact fallback. Do not treat a transient provider error as permission to change architecture, billing or data destination.

The target is a demonstrable 24-hour prototype with careful security boundaries. It is not a clinically validated nurse, guaranteed emergency service or production-ready care system. Preserve the complete vision while clearly marking unfinished capabilities.

## 2. Product vision and user requirements

Build a friendly assistant for older adults, particularly those living alone or with limited immediate family support. People should be able to use the same assistant through:

1. **Voice:** speak in Malayalam or English and hear responses.
2. **Typing/keypad:** type when speaking is difficult or undesirable.
3. **Handwriting pad:** draw letters with a finger or stylus when keyboard typing is difficult.

Working assumption: keypad and writing pad are on-screen parts of the Android app, not separate physical accessories. If hardware is later requested, treat it as new scope. Do not build a system-wide keyboard that can capture typing in other apps.

Required experiences:

- One conversation retains context when the user switches input methods.
- A visible animated companion has idle, listening, thinking and speaking states.
- Friendly casual conversation in Malayalam and English, without pretending to be human.
- Medicine reminders based only on an explicitly entered and confirmed schedule.
- Doctor appointment reminders based on user/caregiver-entered appointments.
- A quick way to request help and notify trusted contacts.
- Accessible text, large controls, readable confirmations and a simple home screen.
- Security and privacy designed into the data flow.

Longer-term aspiration: respond to a wake phrase without manually opening the app, including supported locked-screen scenarios, and open the app when requested. This is a separate native Android investigation, not a guaranteed MVP capability. Never bypass device authentication to meet it.

### Suggested signature innovation

Demonstrate one task completed across multiple input methods: speak a reminder request, handwrite a misunderstood medicine name, see/hear the interpreted details, then tap Confirm. The emergency flow should connect a request to a human acknowledgement. Individual components already exist; do not claim a worldwide first or patent novelty.

## 3. Fit with the supplied ideathon PDF

Source reviewed: `Scanned Document 2.pdf`, three scanned pages. The following is a summary of that brief, not a complete event rulebook.

| PDF problem area | Relationship to this project |
| --- | --- |
| Healthcare Access | Primary fit: medication and appointment support; consultations and actual booking are not included initially. |
| Emergency Support | Primary fit when an alert reaches a registered human and acknowledgement is tracked. |
| Personal Safety | Supports manual help requests; does not prove fall detection or detection of unconsciousness. |
| Mental Health | Companionship and engagement support; no treatment or measured health-outcome claim. |
| Social Connectivity | Stronger when connected to family/neighbours; AI conversation alone is not human social connection. |
| Digital Literacy | Accessible interaction reduces barriers; structured digital-skills teaching is separate scope. |
| Essential Services | Future scope for pharmacies, transport and local directories. |
| Financial Safety | Future scam education; app security alone is not fraud prevention. |

The brief expressly suggests a Digital Companion for Senior Citizens, Smart Medication and Healthcare Support, and an Elderly Emergency Assistance System. It permits apps, voice/AI solutions and prototypes combining technology with community participation. At least one clearly identified practical problem should be addressed.

Suggested judging weights: understanding elderly needs 15%; innovation/originality 20%; community feasibility 20%; prototype/proof of concept 20%; social impact/inclusiveness 15%; presentation 10%.

Verify organiser rules for AI coding tools, previously written code and submission requirements before the event. The PDF does not establish those permissions. Do not silently import code from VAANI, SENTINAL or other projects; inspect licences, secrets, compatibility and event rules first.

## 4. Scope and priority

### P0: end-to-end demo

- Installable Android build on at least one real test device.
- Malayalam/English language selection and bilingual core screens.
- Push-to-talk speech input, text input and handwriting input.
- Shared conversation state across all inputs.
- Text responses plus spoken responses where configured and supported.
- Simple animated character; captions remain available.
- Confirmed medicine and appointment reminders, locally scheduled.
- Elder and caregiver modes in the same app; separately authenticated identities.
- Invite/accept/revoke caregiver connection with limited access.
- SOS creation, alert notification on a second device and caregiver acknowledgement.
- Explicit loading, permission-denied, offline, provider-error and unsupported-language states.
- Basic authorization, secret handling, sensitive-data controls and essential tests.

### P1: after P0 works

- Picture-based quick requests, saved phrases and input-recovery suggestions.
- Cancelable accidental-SOS flow, and escalation to a second enrolled caregiver.
- Daily check-ins and an easy user-initiated family-call action.
- Caregiver-requested reminder changes with elder confirmation.
- Usage/cost visibility, permitted retry handling and approved fallback adapters.

### P2: separate investigation

- Default-assistant integration, wake-word support and locked-screen invocation.
- Reliable background conversational audio across device vendors.
- Additional languages, wearables, physical keypad/pad, fall sensors and service directories.

### Out of the 24-hour scope

- Diagnosis, prescribing, changing doses or interpreting emergencies as a clinical professional.
- Automatic hospital/ambulance dispatch without a real integration and agreement.
- Arbitrary phone automation, reading OTPs, banking access or accessibility-service abuse.
- A custom trained LLM, handwriting model, 3D avatar or speech synthesis model.
- Production deployment guarantees, uptime guarantees, security certifications or native iOS delivery.
- RAG/vector databases, multi-agent orchestration or microservices unless a concrete need emerges and is approved.

## 5. Primary stack: preserve these choices

| Responsibility | Primary choice | Boundary |
| --- | --- | --- |
| Mobile | Kotlin + Jetpack Compose + Material 3 | Android-first, built in Android Studio/Gradle. |
| API | Python 3.12 + FastAPI + Pydantic | Typed contracts, authentication, action validation and provider calls. |
| Conversation | Gemini API | Server-side; select a currently available suitable model after smoke testing. |
| Speech recognition | Azure AI Speech | Malayalam `ml-IN` and English `en-IN`; verify actual resource/region support. |
| Speech output | Azure AI Speech TTS | Malayalam/English voices; verify voice availability in the selected region. |
| Handwriting | ML Kit Digital Ink Recognition | On-device stroke recognition; download Malayalam and English models explicitly. |
| Typing | Standard Android input + Compose fields | Support installed language keyboards; no custom global input method. |
| Character | Lottie Android, or simple Compose animation | Use original or appropriately licensed artwork. |
| Cloud data/accounts | Supabase Auth + PostgreSQL | Explicit caregiver relationships and row-level access rules. |
| On-device state | Room | Confirmed reminders and minimum cached records; Room itself is not encryption. |
| Scheduling | AlarmManager + Android notifications | WorkManager for deferrable sync/retry, not exact reminder timing. |
| Caregiver push | Firebase Cloud Messaging | Push only; no implication of free SMS or guaranteed delivery. |
| Local key protection | Android Keystore | Protect encryption keys; use reviewed encryption for stored sensitive values. |

Use stable, mutually compatible dependency versions and commit lock/version catalog files. Verify current SDK/API requirements instead of blindly using the latest major version. Pin the tested configuration. Do not choose a cloud host, purchase a domain or upgrade subscriptions automatically.

Azure Malayalam voice candidates discussed: `ml-IN-SobhanaNeural` and `ml-IN-MidhunNeural`; confirm availability and pronunciation. Use a compatible English voice. Start with explicit language selection; mixed Malayalam-English recognition is a test case, not an assumed guarantee.

## 6. Architecture and data flow

Use a modular monolith backend and a native Android app. All three inputs produce a common text-message representation. Suggested boundaries:

```text
android/         Native Android project, UI, input adapters, Room, scheduling, push
backend/app/     FastAPI routes, auth, domain services, provider adapters, repositories
backend/tests/   Contract, provider, authorization and workflow tests
supabase/        Versioned migrations and RLS policies
docs/            Setup, architecture, API contract, decisions, test evidence, demo guide
```

Adapt this layout to an existing repository; do not create duplicate apps or rewrite working code merely to match it.

Request flow:

1. User provides voice, typed text or handwriting.
2. Voice is recorded only during an explicit listening session and transcribed by the selected STT adapter. Handwriting is recognized locally.
3. Display editable recognized text; retain source mode and locale with the message.
4. Send the message to the authenticated backend with a conversation ID and request ID.
5. The conversation service returns a reply and, where appropriate, a typed proposed action.
6. Application code validates ownership, fields, permissions and confirmation requirements.
7. Display and optionally read back the proposal. Explicit confirmation creates the reminder or other permitted change.
8. Return actual action status. Render text and audio through independent response components.

AI replies never directly execute database writes or phone commands. The SOS button and existing reminders must not depend on LLM availability.

For the first build, short recorded utterances routed through FastAPI are acceptable; optimize streaming only after the complete flow works. Set audio duration/size limits and correct encoding metadata. Do not embed permanent Azure/Gemini credentials in the APK. If later using a speech SDK directly, use narrowly scoped short-lived credentials obtained through an authenticated backend where supported.

### Provider interfaces

Implement small interfaces, not a generic agent framework:

- `ConversationProvider.reply(messages, locale, allowed_actions) -> ConversationResult`
- `SpeechRecognizer.transcribe(audio, locale) -> TranscriptResult`
- `SpeechSynthesizer.synthesize(text, locale, voice) -> AudioResult`
- `NotificationSender.send(alert_ref, recipient_device) -> DispatchResult`

Use a separate Android TTS adapter if native speech output is selected later. It is a client-side implementation, not a server audio endpoint. Local model adapters should preserve the public app/API contracts. Only the primary adapters must be complete for P0; document unimplemented fallback adapters honestly.

## 7. Interaction, accessibility and character behaviour

- Home screen: companion, Talk, Type, Write, Reminders and a clearly labelled Help action.
- Large touch targets: at least Android's 48 dp guidance, preferably larger for core actions; support system font scaling.
- High contrast, readable Malayalam font shaping, screen-reader labels and no colour-only status signals.
- Accessible mode labels, undo/clear handwriting controls, recognition candidates and edit-before-send.
- Offer picture buttons and common phrases because handwriting still requires literacy and motor control.
- Keep one conversation ID when modes change. Cancel an unfinished recording safely before switching input mode.
- During listening, show a clear microphone indicator and Stop button. Do not retain ambient recordings.
- During thinking, provide a cancel action and timeout message; do not leave an endless spinner.
- During speech playback, keep captions and a Stop speaking button. Pause capture to prevent the assistant transcribing itself.
- Provide reduced-motion and muted modes. Character animation must never block controls or obscure status.
- Do not claim precise lip synchronization if using a simple looping speaking animation.
- Be warm and respectful without infantilizing users. Clearly identify the character as AI.
- Do not create dependency through guilt, exclusivity or claims of being a real nurse/family member.
- Store English and Malayalam UI strings in resources; have a Malayalam speaker review important instructions, times and error messages.

## 8. Reminder behaviour

Store medicine display name, optional prescription-entered instruction, local wall-clock time, IANA timezone, recurrence, owner and confirmation metadata. Do not infer a dose. Distinguish a reminder being scheduled from medicine being taken.

- Ask about ambiguous dates/times, including AM/PM; default timezone can be `Asia/Kolkata` but remain explicit and editable.
- A confirmation must bind to the exact validated draft version. A stale confirmation cannot save a changed reminder.
- Schedule locally only after successful confirmation and persistence. Track local scheduling failure separately from cloud record creation.
- Request notification permission and exact-alarm access only when required. Explain when precise delivery cannot be enabled; do not silently promise it.
- Use an appropriate PendingIntent/BroadcastReceiver alarm flow; verify survival after the UI process closes.
- Reschedule from persisted data after reboot and relevant clock/timezone changes, respecting Android restrictions.
- Editing or disabling a reminder must cancel its old alarm. Use stable IDs to avoid duplicates.
- Support user-confirmed Taken, Snooze and Skip records. No automatic claim that a dose was taken based on speech playback or notification dismissal.
- Keep saved reminders usable without LLM/network availability. Test Doze, permission denial and battery restrictions on the actual device.
- An appointment reminder is not an actual appointment booking.

## 9. SOS and human response

Initial contacts are explicitly enrolled caregivers. Do not describe them as licensed emergency responders unless that is true. An SOS may contain a user-selected need and optional permissioned location with timestamp/accuracy; it must work without location permission.

Suggested durable state model:

```text
created -> dispatch_pending -> awaiting_ack -> acknowledged -> resolved
                              -> escalated -> awaiting_ack
created/dispatch_pending/awaiting_ack -> cancelled
dispatch_pending -> dispatch_failed
```

Keep per-recipient delivery attempts separately. Do not conflate provider acceptance, device receipt and human acknowledgement. A caregiver acknowledgement means the caregiver responded, not that assistance arrived.

- Persist the alert before dispatch and assign an idempotency key.
- Repeated taps/retries must not produce duplicate active alerts or duplicate escalation actions.
- Show Queued, Notification requested, Acknowledged by [name], Failed or Cancelled accurately.
- If demonstrating escalation, use a configurable timeout, durable pending jobs and a restart-safe worker. Default proposal: 60 seconds; label this as a demo setting, not a clinical response standard.
- Recheck alert state before retry/escalation to avoid dispatch after cancellation or acknowledgement.
- Show an accessible cancellation option for accidental activation, without hiding or disabling direct help access.
- FCM is best-effort; offline phones and OS restrictions can delay notifications. Provide a visible user-initiated calling option and transparent failure state.
- Never expose a complete medical profile in a push payload or locked-screen notification.
- Explicitly agreed emergency-contact rules can authorize alerting without a fresh login at the moment of distress; changing contacts, exporting records and other sensitive actions require authentication.
- Testing uses consenting team members and fictional data only. Never test by contacting public emergency services.

## 10. Proposed data model and API contract

These are implementation defaults, not claims about an existing schema. Record refinements in `docs/API_CONTRACT.md` before divergent client/server implementation.

Core records:

| Record | Minimum responsibility |
| --- | --- |
| profiles | Auth user ID, display name, locale, timezone, preferences; not a client-trusted role flag. |
| care_links | Elder ID, caregiver ID, permission scope, invited/accepted/revoked status and timestamps. |
| conversations/messages | Owner, source mode, locale, content and retention settings; optional persistence. |
| action_drafts | Owner, action type, validated payload, version, expiry, confirmation state. |
| reminders | Owner, type, confirmed schedule, timezone, enabled flag and version. |
| reminder_events | Taken/snoozed/skipped events explicitly submitted by authorized people. |
| appointments | Owner, entered details and related reminder; optional separate table if useful. |
| emergency_alerts | Owner, need, state, idempotency key, acknowledgement and cancellation metadata. |
| alert_dispatches | Recipient, attempt, provider result, next retry and failure category. |
| device_tokens | User/device ownership, token, update time, invalidation state. |
| audit_events | Minimal action metadata; no audio, secrets or full conversation bodies. |

Use UUIDs, foreign keys, timestamps, unique constraints for idempotency and explicit migrations. Index ownership and pending-job queries. Store UTC instants alongside timezone/recurrence information; never rely on server local time.

Proposed endpoint families, all versioned under `/v1`:

- `/me`: own profile/preferences.
- `/speech/transcriptions`: limited audio input and locale; text response.
- `/speech/synthesis`: limited text/locale; audio for approved cloud TTS mode.
- `/conversations/{id}/messages`: common input across all modes.
- `/action-drafts/{id}/confirm`: confirm exact version; idempotent execution.
- `/reminders`: own/authorized scoped CRUD and event reporting.
- `/care-links`: invite, accept, list and revoke without exposing arbitrary profiles.
- `/alerts`: create, read, acknowledge, cancel and resolve with appropriate authorization.
- `/devices`: register/unregister the authenticated user's notification token.
- `/health`: liveness only, no secrets; private readiness diagnostics separately.

Example conversation response shape:

```json
{
  "request_id": "uuid",
  "conversation_id": "uuid",
  "reply_text": "Please confirm the medicine name and time.",
  "locale": "en-IN",
  "action": {
    "type": "create_reminder",
    "draft_id": "uuid",
    "version": 1,
    "requires_confirmation": true
  }
}
```

Common error envelope: `{ "error": { "code": "...", "message": "...", "retryable": false }, "request_id": "..." }`. Define codes such as `INVALID_INPUT`, `UNAUTHORIZED`, `FORBIDDEN`, `UNSUPPORTED_LANGUAGE`, `RATE_LIMITED`, `PROVIDER_UNAVAILABLE`, `PROVIDER_CONFIGURATION_ERROR`, `TIMEOUT`, `STALE_DRAFT` and `CONFLICT`. Do not expose provider raw errors or stack traces to users.

## 11. Security and privacy requirements

1. **No secret credentials in mobile builds:** keep AI keys, Azure keys, FCM server credentials and Supabase privileged keys on the backend. `.env` files and service credentials never enter git. Provide only blank/example placeholders.
2. **Verify identity server-side:** verify token signature, issuer, audience and expiry as appropriate for the configured Supabase project. Never trust a supplied owner ID or caregiver role.
3. **Authorize every record:** access requires ownership or an active scoped care link. Revocation must stop subsequent reads/actions, including alert acknowledgement and downloads.
4. **Use RLS deliberately:** enforce policies on exposed tables. If using the caller's JWT for database access, preserve RLS. A service/secret key can bypass RLS, so privileged code must independently enforce authorization. Never fix a permission error by disabling RLS or adding unrestricted policies.
5. **Protect stored sensitive data:** Room is not encryption. Use reviewed encryption with Keystore-managed keys where sensitive local persistence is needed. Clear account caches/alarms appropriately at logout, unpairing and deletion; review Android backup rules.
6. **Secure transport:** HTTPS for network API traffic. Never disable certificate validation. For local demos, prefer a trusted development TLS setup or a documented USB-restricted test connection; never ship a release build allowing arbitrary cleartext traffic.
7. **Minimum permissions:** no SMS inbox, OTP, contacts bulk import, camera, storage-wide or accessibility permissions for unrelated convenience. Ask location only for a feature that needs it.
8. **Limited AI authority:** model text, handwriting and retrieved content are untrusted data. Enforce typed allowed actions, ownership and confirmation outside the prompt. No arbitrary URLs, shell commands, database queries or phone intents from model output.
9. **Data minimization:** raw audio is transient by default; bound temporary files and clean them on success/error. Conversation persistence is opt-in or narrowly scoped. Redact logs; set retention/deletion behaviour explicitly.
10. **Cloud disclosure:** explain when audio/text leaves the device. Use synthetic data in demos, especially with free API terms that permit product improvement. Do not assume paid means zero retention or automatically suitable for health data.
11. **Request protection:** audio/text size limits, allowed formats, timeouts, per-user rate limits and bounded retries. Bind confirmations to user, draft version and expiry. Avoid replayed sensitive actions.
12. **Contact safety:** invitation tokens are unguessable, limited-use and expire. No sharing passwords between elder and caregiver accounts.
13. **Operational checks:** scan for committed secrets, review third-party permissions/licences, and document actual checks rather than claiming the app is unhackable.

Do not claim that a chat instruction disables training, prevents plagiarism, creates legal protection or changes an account privacy setting. Keep project repositories private unless the user directs otherwise. Do not publish the full concept, code or patient data to external services unnecessarily.

## 12. Cost policy and paid-to-free fallback plan

### 12.1 Default policy

The primary providers remain **Gemini + Azure Speech + Supabase**. They may be used on available free plans; choosing a primary provider is not permission to start paid billing. No new subscription, top-up, paid resource, SMS gateway or hosting purchase without user authorization. Respect any previously agreed spending ceiling.

Price/plan snapshot discussed on 2026-12-02 (verify before account setup): Azure F0 advertises 5 monthly hours of real-time transcription and 500,000 monthly neural-TTS characters; Supabase Free advertises 500 MB database and Pro starts at US$25/month; FCM and ML Kit on-device APIs are offered at no cost. Gemini free access depends on model/quota and may allow submitted content to improve products. Pricing, availability and terms can change. Do not promise unlimited free usage or automatic seamless overflow from free to paid.

Keep usage counters for calls/audio duration/characters where feasible. Provider billing dashboards remain authoritative. Cache only suitable non-sensitive static content and limit conversation history; never sacrifice access controls to reduce cost.

### 12.2 Trigger versus permission

Possible reasons to propose a switch: exhausted quota, inaccessible account setup, sustained outage, unacceptable cost, user-requested privacy/offline mode, or measured latency/quality problems.

When a primary provider fails:

1. Classify the failure and show a useful nontechnical status.
2. Retry only transient failures within a small bounded budget; honour `Retry-After`.
3. Preserve typed input, reminders and manual SOS wherever still available.
4. If no exact fallback has been authorized, report the concrete option and its tradeoff; do not silently send data elsewhere or install large models.
5. After authorization, validate the alternative, update configuration, smoke-test and retain rollback settings.

### 12.3 Alternatives matrix

| Component | Alternative only if needed | Tradeoff and activation test |
| --- | --- | --- |
| Gemini | Local Ollama + candidate `gemma3:4b` | No per-request cloud inference fee on owned hardware; model licence applies. Check RAM/GPU, Malayalam quality, structured action correctness and latency. Do not assume an existing coding model is suitable for companionship. |
| Azure STT | Local faster-whisper using a multilingual Whisper model | Supports Malayalam/English, but accuracy and latency depend on model/hardware. Do not select an English-only `.en` model. Benchmark simultaneous STT and LLM load. |
| Azure TTS | Android TextToSpeech | Check `isLanguageAvailable`, installed voices and `isNetworkConnectionRequired`; offline Malayalam is not guaranteed. If unavailable, disclose text-only mode rather than silently substituting a different language. |
| Supabase paid resources | Stay on or move to an eligible Supabase Free plan | Quotas/pausing apply. Do not downgrade or migrate production data automatically. |
| Supabase unavailable | Local PostgreSQL or SQLite only after explicit redesign approval | A database replacement does not replace Auth, RLS or caregiver sync. Prefer retaining Supabase Free for the prototype. |
| Paid backend hosting | FastAPI on the developer laptop | Laptop must remain on/reachable; protect access and transport. Not an always-available service. |
| Premium animation | Original Compose animation or properly licensed free Lottie | Check licence and attribution; paid marketplace assets are separate from the free player library. |

Ollama/faster-whisper run on the laptop/server in this fallback design, not automatically on the phone. The app still depends on a network path to that computer. FCM and Supabase still depend on internet. Do not label the whole product offline simply because one model is local. Hardware, electricity, downloads and maintenance still have costs.

### 12.4 Switching procedure

- Record the failing component and baseline behaviour in `docs/PROVIDER_SWITCHING.md`.
- Confirm exact fallback and hardware availability with the user unless already authorized.
- Keep the public API/data schema unchanged where possible.
- Test with synthetic Malayalam and English utterances, medicine names, dates and ambiguous input.
- Verify timeout/cancellation, concurrency, prompt/action validation and no duplicate side effects.
- Verify any revised data-destination disclosure and whether the fallback is truly local.
- Change only the chosen provider selector; do not swap unrelated services.
- Restart affected components, run an end-to-end smoke test, record results and preserve rollback.
- For Android TTS, change app runtime capabilities as well as backend settings; a server setting alone cannot install a phone voice.
- If the fallback fails, revert the selector and report the remaining limitation. Never fabricate a successful response or delivery.

## 13. Configuration contract

These are proposed names to implement, not existing tool-supported settings. Keep `.env.example` aligned with code. Separate server secrets from non-secret Android build configuration.

```dotenv
# Server: primary choices stay active
APP_ENV=development
DEMO_MODE=true
DEFAULT_TIMEZONE=Asia/Kolkata
SUPPORTED_LOCALES=ml-IN,en-IN
LLM_PROVIDER=gemini
STT_PROVIDER=azure
TTS_PROVIDER=azure
ALLOW_AUTOMATIC_PROVIDER_FALLBACK=false

# Server secrets: set privately, never in the APK or git
GEMINI_API_KEY=
GEMINI_MODEL=
AZURE_SPEECH_KEY=
AZURE_SPEECH_REGION=
AZURE_SPEECH_ENDPOINT=
AZURE_TTS_VOICE_ML=ml-IN-SobhanaNeural
AZURE_TTS_VOICE_EN=
SUPABASE_URL=
SUPABASE_PUBLISHABLE_KEY=
SUPABASE_SECRET_KEY=
FIREBASE_PROJECT_ID=
GOOGLE_APPLICATION_CREDENTIALS=

# Limits are conservative starting proposals; tune after device testing
MAX_AUDIO_SECONDS=30
MAX_AUDIO_BYTES=5000000
PROVIDER_TIMEOUT_SECONDS=30
MAX_TRANSIENT_RETRIES=1
SOS_ACK_TIMEOUT_SECONDS=60
PERSIST_RAW_AUDIO=false
PERSIST_CONVERSATIONS=false

# Dormant alternatives; do not activate or download merely because listed
OLLAMA_BASE_URL=http://127.0.0.1:11434
OLLAMA_MODEL=gemma3:4b
WHISPER_MODEL=small
WHISPER_DEVICE=cpu
WHISPER_COMPUTE_TYPE=int8
```

`WHISPER_MODEL=small` is a starting benchmark candidate, not a Malayalam-quality promise. Keep Ollama bound privately; do not expose its unauthenticated endpoint to the internet. `GOOGLE_APPLICATION_CREDENTIALS` should point to a protected server credential file or use the hosting platform's supported managed identity. Configure only the secrets actually required by the implemented path.

Android receives only non-secret values such as API base URL, public project configuration and allowed locales. Supabase publishable identifiers are not privileged keys; security still requires RLS and authenticated access. Validate required settings at startup and report missing configuration without printing values.

## 14. Build plan for 24 hours

This is a planning estimate, not a delivery guarantee. If the team is unfamiliar with Kotlin or provider setup is blocked, report the impact early rather than hide it.

| Time window | Deliverable / exit condition |
| --- | --- |
| 0–3 hours | Inspect repo, agree API shapes, build/install Android skeleton, test real Malayalam STT/TTS and handwriting. Verify accounts and event rules. |
| 3–9 hours | Complete one conversation across all input modes, backend provider adapter, text/audio reply and simple character. |
| 9–14 hours | Implement confirmed reminders, local persistence, scheduling and permission/error paths. |
| 14–18 hours | Caregiver pairing, second-device push, acknowledgement and durable alert records. |
| 18–22 hours | Authorization and privacy checks, real-device background/reminder tests, provider-failure handling and critical fixes. |
| 22–24 hours | Freeze features, rehearse, package APK/docs, record known limitations and demo evidence. |

When behind schedule: reduce animation polish and defer wake-word work first. Do not remove authorization, fabricate delivery status, silently drop Malayalam or claim incomplete work as complete. If an input mode is not working, disclose it and obtain a scope decision.

## 15. Codex and Claude collaboration rules

- This file provides context to either coding assistant. It does not automatically authorize launching additional agents or external services.
- Start each session by inspecting repository status, local instructions, existing architecture and `docs/STATUS.md` if present.
- Avoid concurrent edits to the same files. Default arrangement: one assistant implements a bounded task; the other reviews the resulting diff and tests. Roles may be reversed by the user.
- Agree API contracts before separate mobile/backend edits. Use separate branches/worktrees only when appropriate and preserve the user's existing work.
- Do not push to a remote, merge, deploy publicly or create a paid resource without applicable authorization. Do not import another project's branch name or team assignments into this new project.
- Work in small verifiable increments. Use actual repository commands; do not invent successful command output.
- Keep `AGENTS.md` and `CLAUDE.md` shared specifications synchronized. If they disagree, use the latest explicit user decision, resolve the difference and update both.
- Maintain `docs/STATUS.md` with implemented/partial/blocked items, test commands/results, device/API level, active providers and next task.
- Maintain `docs/DECISIONS.md` for scope/provider changes, including who authorized a switch and what was tested.
- Continue independent work when credentials or a device are missing, but clearly label provider/device checks as blocked.
- Do not repeatedly ask approval for ordinary edits/tests already within scope. Ask only for material missing decisions, provider changes, costs or sensitive external actions that are not already authorized.

## 16. Test and acceptance requirements

Use pytest for backend logic/contracts and Compose/JUnit tests where useful. Test real integrations separately from mocks. Do not inflate coverage with tests that merely repeat implementation; prioritize failure and authorization boundaries.

Minimum acceptance checklist:

- [ ] Debug APK builds and installs on a real target phone; document device/API level.
- [ ] Malayalam and English speech input/output tested with actual services; transcript can be corrected.
- [ ] Handwriting works for both languages on the target phone after model download.
- [ ] Input-mode changes preserve conversation context and do not double-submit messages.
- [ ] Main tasks work with large text, screen-reader labels, muted audio and reduced motion.
- [ ] LLM output cannot execute an unapproved action; missing/ambiguous fields trigger clarification.
- [ ] Confirmation binds to exact reminder draft, owner and version; retries do not duplicate it.
- [ ] Reminder fires with the app backgrounded/phone locked under tested conditions; denial, reboot and edit/cancel paths tested.
- [ ] A different user's records cannot be read/changed by guessing identifiers.
- [ ] Unaccepted/revoked caregiver links cannot access records or acknowledge alerts.
- [ ] Second physical device receives a test SOS and sends an authenticated acknowledgement.
- [ ] Push provider acceptance is not displayed as human acknowledgement.
- [ ] Duplicate SOS/retries and cancel-versus-escalate races are handled.
- [ ] Provider timeout/quota errors do not cause an unapproved provider switch.
- [ ] Offline saved reminders remain available; unavailable remote functions fail honestly.
- [ ] Raw audio/secrets/medical details do not appear in logs, git or notification previews.
- [ ] Local files/caches are scoped and cleared appropriately on logout/deletion.
- [ ] Any activated fallback has documented language/latency tests and rollback results.

Measure, do not invent, speech accuracy examples, end-to-end response latency, reminder timing and notification-to-acknowledgement time. Report number of trials and network/device conditions. Security checks are evidence of tested controls, not a security guarantee.

## 17. Deliverables and demo script

Required implementation handoff: source code, `.env.example`, pinned dependencies, migration/RLS files, setup instructions, installable test APK, API contract, privacy/data-flow notes, provider-switch guide, real test evidence and known limitations. Add deployment steps only for an actual chosen host. Do not claim a release or store listing exists.

Recommended five-minute demo:

1. Select Malayalam and ask the companion a simple question.
2. Start a reminder with voice, correct a name by handwriting and confirm the displayed schedule.
3. Switch to typed communication without restarting the conversation.
4. Show a scheduled test reminder and an explicit Taken/Snooze action using fictional data.
5. Trigger a test SOS, show the second device receiving it and acknowledging it.
6. Briefly show provider failure or offline behaviour, privacy settings and which features are still future work.

Use short demo times intentionally and label them as demo settings. Do not present a canned recording as live model output or a simulated alert as actual delivery.

## 18. First-session instruction for the coding assistant

Read this entire file. Inspect the actual repository and available Android/Python tooling. Summarize the existing state and identify only genuine blockers. Keep Gemini, Azure and Supabase as the configured primary stack. Create or update a short implementation checklist, then build the smallest real vertical slice: Android input -> authenticated FastAPI request -> primary provider response -> readable app output. Add voice/handwriting and care workflows incrementally. Verify each completed slice and update handoff notes. Do not replace providers, purchase services, expose secrets or promise Siri-like background behaviour without evidence.

If the current user request is only to review or plan, do not begin implementation merely because this section exists.

## 19. Official reference links

These references were checked during planning. Verify current versions, availability, pricing and terms before implementation; links are documentation, not authorization to upload project data.

- Android Compose: https://developer.android.com/develop/ui/compose
- Room: https://developer.android.com/training/data-storage/room
- Alarms: https://developer.android.com/develop/background-work/services/alarms
- Background service restrictions: https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start
- VoiceInteractionService: https://developer.android.com/reference/android/service/voice/VoiceInteractionService
- Android Keystore: https://developer.android.com/privacy-and-security/keystore
- Android TextToSpeech: https://developer.android.com/reference/android/speech/tts/TextToSpeech
- Azure languages/voices: https://learn.microsoft.com/en-us/azure/ai-services/speech-service/language-support
- Azure pricing: https://azure.microsoft.com/en-us/pricing/details/speech/
- ML Kit digital ink: https://developers.google.com/ml-kit/vision/digital-ink-recognition
- ML Kit language models: https://developers.google.com/ml-kit/vision/digital-ink-recognition/base-models
- Gemini structured outputs: https://ai.google.dev/gemini-api/docs/structured-output
- Gemini pricing: https://ai.google.dev/gemini-api/docs/pricing
- Gemini terms: https://ai.google.dev/gemini-api/terms
- Supabase RLS: https://supabase.com/docs/guides/database/postgres/row-level-security
- Supabase pricing: https://supabase.com/pricing
- FCM priorities: https://firebase.google.com/docs/cloud-messaging/android-message-priority
- Firebase pricing: https://firebase.google.com/pricing
- Lottie Android: https://github.com/airbnb/lottie-android
- Ollama Gemma 3: https://ollama.com/library/gemma3
- Whisper: https://github.com/openai/whisper
- faster-whisper: https://github.com/SYSTRAN/faster-whisper

## 20. Decisions still to verify at implementation time

Final product name; team size and ownership; laptop RAM/GPU; Android device/API level; access to a second test phone; actual provider credentials, model and region; acceptable spend cap; reliable demo connectivity; selected character asset/licence; organiser AI/reuse rules. Do not invent answers. Use the existing primary-stack and on-screen-input decisions while progressing work that does not depend on these unknowns.
