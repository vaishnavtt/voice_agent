# Phase 1 API contract

`GET /health` returns 200 and `{"status":"ok"}` after a valid startup. It does not contact providers.

`GET /v1/readiness` requires a valid Supabase bearer token. It reports `gemini_configured`, `speech_stt_provider`, `speech_tts_provider`, `speech_stt_configured`, and `speech_backend_tts_configured`. The legacy `azure_speech_configured` flag indicates whether either server adapter selects Azure. Run the provider smoke tests to verify usable responses.

`POST /v1/conversations/{id}/messages` accepts a client-generated UUID and a Supabase access token in `Authorization: Bearer ...`. Body example:

```json
{"text":"Hello","locale":"en-IN","source":"typed"}
```

Locales are `en-IN` and `ml-IN`. Text is trimmed, 1–2,000 characters, and the wire body is limited to 16 KiB. Unknown fields are rejected. `source` is `typed`, `voice`, or `handwriting`. The latter two contain editable text that the user has explicitly sent. All three share the same conversation UUID and authenticated account. Error example:

```json
{"error":{"code":"UNAUTHORIZED","message":"Sign in to continue.","retryable":false},"request_id":"uuid"}
```

Success is 200 with `request_id`, `conversation_id`, `reply_text`, `locale` and `action` (`null` for ordinary conversation or clarification turns, or a validated `create_reminder` draft object when sufficient reminder details are available). The server generates a UUID request ID and returns it in `X-Request-ID`. Statuses include 401 invalid credentials, 408 request body timeout, 409 overlapping turn, 413 body too large, 415 unsupported media, 422 invalid input, 429 user limit, 502 invalid provider response, 503 provider unavailable and 504 provider timeout.

The conversation key combines the verified user and conversation UUID. The backend retains up to six completed turns per conversation in memory, expiring idle history after 30 minutes. Successful turns are saved as a user/reply pair. Failed turns do not change history. Restarts clear history. Run one backend worker in Phase 1. Keep the same UUID for successive sends and generate a new UUID on sign-in. Cancelling the Android wait does not guarantee an already accepted server request was cancelled.

## Speech

Both endpoints require a Supabase bearer token and use the same request IDs, error envelope, and `Cache-Control: no-store`. Use `ml-IN` or `en-IN`. Faster-Whisper receives WAV audio on the FastAPI host and runs without external speech API calls. Android prefers a downloaded native voice and normalizes its output for the existing player. The optional backend MMS adapter runs locally and provides no visemes or word timing.

- `POST /v1/speech/transcriptions?locale=ml-IN` accepts a raw `audio/wav` body. Supply mono 16-bit PCM at 16 kHz, up to 30 seconds and 1,000,000 bytes. Returns `request_id`, `locale`, `text`, and `timing` with `offset_ms` and `duration_ms` when available, otherwise `null`. Silence or no match returns `422 NO_SPEECH`.
- `POST /v1/speech/synthesis` accepts JSON such as `{"locale":"en-IN","text":"Good morning."}`. Text is trimmed and limited to 1,000 characters. Returns `request_id`, `locale`, `voice`, `content_type` (`audio/wav`), `audio_base64` (mono 16-bit PCM at 16 kHz), `duration_ms`, `word_timings` (`offset_ms`, `duration_ms`), and `visemes` (`offset_ms`, `viseme_id`). Offsets are relative to the start of the audio. Timing lists can be empty depending on the voice and Azure response.

The endpoints share a limit of ten requests per user per minute. A disabled backend route or missing local model returns `503 PROVIDER_CONFIGURATION_ERROR`. Local inference admits one native job per provider. A new request during a busy inference returns `503 PROVIDER_UNAVAILABLE`. Deadline expiry returns `504 TIMEOUT`, and the slot remains occupied until the native job exits. Client cancellation stops waiting and playback. The backend performs no automatic speech request retry.

Write passes the selected Digital Ink candidate to `CompanionModel.prepareConfirmedInput(text, InputSource.HANDWRITING, locale)` and opens the shared editable preview. Only Send submits it. The method returns false if the account is signed out, a request is active, an existing draft would be replaced, or the input is invalid. The app shell owns navigation and the conversation model owns the account token and UUID. `withAuthenticatedSession { bearer -> request(bearer) }` scopes the HTTP call to the active session. A session change discards the old request result.

The backend decodes structured reminder proposals from Gemini and validates them outside the prompt before issuing a server-generated `draft_id`, `version`, and `expires_at` bound to the authenticated user and conversation UUID in `ActionDraftStore`. When sufficient details are present (`medicine_name`, unambiguous 24-hour `local_time`, `timezone`, and `recurrence` in `daily|once|weekly`), `MessageResponse.action` returns:

```json
{
  "type": "create_reminder",
  "draft_id": "uuid",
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
```

The wire fields are unchanged. A daily draft uses `scheduled_date: null`. A one-off or weekly draft requires the user's first occurrence date in `YYYY-MM-DD`. For weekly reminders, that date determines the weekday. The proposal guard checks the user turns for the medicine name, exact time and explicit recurrence, and for the date and instruction when applicable. A localized clarification returns `action: null` when these checks fail. Time zones use Python's IANA database, with pinned `tzdata` available on Windows.

Revising an active unconfirmed reminder draft in the same conversation preserves `draft_id`, increments `version` and starts a fresh 15-minute expiry. Repeating the same payload preserves the existing version and expiry. A proposal reply says the draft is ready for review and scheduling is pending. Conversation turns and speech playback have zero scheduling side effects.

On Android, `CompanionModel` exposes `pendingReminderDraft`, `setReminderDraftReceiver(...)`, `validateReminderDraftForConfirmation(...)` and `consumeReminderDraft(...)`. Confirmation validation requires the exact currently displayed draft, including payload, owner, conversation, version and expiry. A callback observes new versions and `pendingReminderDraft` supplies the current state for late subscribers. Register the callback from the UI lifecycle and use state for clearing pending work on expiry or sign-out. `withAuthenticatedSession` scopes HTTP calls to the account session that started them, including a sign-out and sign-in with the same token.

### Confirm or cancel a reminder draft

- `POST /v1/action-drafts/{id}/confirm` accepts `{"version": 1, "confirmed": true, "conversation_id": "<uuid>"}` with the Supabase bearer. Android always includes the conversation ID. The compatibility endpoint `POST /v1/care/reminders/confirm` additionally compares its submitted proposal against the authoritative draft.
- Confirmation returns `request_id`, `status` (`confirmed` or `already_confirmed`), `reminder` (the persisted record, including its UUID), and `scheduled_locally: false`. The backend reserves the exact version in the shared draft store before calling the privileged RPC. The RPC serializes concurrent writes and uses the immutable owner/draft/version ledger. The read of the persisted record uses the user's bearer and RLS.
- `POST /v1/action-drafts/{id}/cancel` takes `version` and `conversation_id` with the same bearer and returns `{"status":"cancelled"}`. It applies to a pending draft before confirmation starts. A reserved confirmation can be retried with the same version if its response was lost.
- Errors include 401 for invalid authentication, 403 for a draft owned by another account, 404 for an unknown draft or record, 409 `STALE_DRAFT` for version/conversation mismatches and cancelled drafts, 409 `DRAFT_EXPIRED` for an expired pending draft, 422 for invalid requests, and 503 when privileged confirmation is unavailable. The backend retains drafts in one worker's memory. A restart loses pending drafts and their replay window. If a confirmation was interrupted across a restart, check the authenticated reminder list before creating a replacement.

Android verifies the receipt against the reviewed draft, then writes the Room reminder and its receipt marker in a transaction. It reports `Scheduled(receiptId)` through `reportReminderSchedulingResult` after AlarmManager accepts the exact alarm. Failure retains the draft for retry. A saved reminder also offers a device-only alarm retry after permissions are granted. Removing a local copy leaves a receipt marker so replay cannot recreate that local alarm. Manual reminder edits, actions, deletion and trusted contact changes in the app are device-local. The backend care API's cloud CRUD uses the authenticated account separately.
