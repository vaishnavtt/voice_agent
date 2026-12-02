# Phase 1 API contract

`GET /health` returns 200 and `{"status":"ok"}` after a valid startup. It does not contact providers.

`POST /v1/conversations/{id}/messages` accepts a client-generated UUID and a Supabase access token in `Authorization: Bearer ...`. Body example:

```json
{"text":"Hello","locale":"en-IN","source":"typed"}
```

Locales are `en-IN` and `ml-IN`. Text is trimmed, 1–2,000 characters, and the wire body is limited to 16 KiB. Unknown fields are rejected. `source` is `typed`, `voice`, or `handwriting`. The latter two contain editable text that the user has explicitly sent. All three share the same conversation UUID and authenticated account. Error example:

```json
{"error":{"code":"UNAUTHORIZED","message":"Sign in to continue.","retryable":false},"request_id":"uuid"}
```

Success is 200 with `request_id`, `conversation_id`, `reply_text`, `locale` and `action: null`. The server generates a UUID request ID and returns it in `X-Request-ID`. Statuses include 401 invalid credentials, 408 request body timeout, 409 overlapping turn, 413 body too large, 415 unsupported media, 422 invalid input, 429 user limit, 502 invalid provider response, 503 provider unavailable and 504 provider timeout.

The conversation key combines the verified user and conversation UUID. The backend retains up to six completed turns per conversation in memory, expiring idle history after 30 minutes. Successful turns are saved as a user/reply pair. Failed turns do not change history. Restarts clear history. Run one backend worker in Phase 1. Keep the same UUID for successive sends and generate a new UUID on sign-in. Cancelling the Android wait does not guarantee an already accepted server request was cancelled.

## Azure Speech

Both endpoints require a Supabase bearer token and use the same request IDs, error envelope, and `Cache-Control: no-store`. Use `ml-IN` or `en-IN`. Speech payloads go to Azure and are handled in memory by the backend.

- `POST /v1/speech/transcriptions?locale=ml-IN` accepts a raw `audio/wav` body. Supply mono 16-bit PCM at 16 kHz, up to 30 seconds and 1,000,000 bytes. Returns `request_id`, `locale`, `text`, and `timing` with `offset_ms` and `duration_ms` when supplied by Azure, otherwise `null`. Silence or no match returns `422 NO_SPEECH`.
- `POST /v1/speech/synthesis` accepts JSON such as `{"locale":"en-IN","text":"Good morning."}`. Text is trimmed and limited to 1,000 characters. Returns `request_id`, `locale`, `voice`, `content_type` (`audio/wav`), `audio_base64` (mono 16-bit PCM at 16 kHz), `duration_ms`, `word_timings` (`offset_ms`, `duration_ms`), and `visemes` (`offset_ms`, `viseme_id`). Offsets are relative to the start of the audio. Timing lists can be empty depending on the voice and Azure response.

The endpoints share a limit of ten requests per user per minute. Missing Azure configuration returns `503 PROVIDER_CONFIGURATION_ERROR`. Provider errors are sanitized and deadlines return `504 TIMEOUT`. The backend does not retry Speech calls automatically.

The Android handwriting adapter can call `CompanionModel.prepareConfirmedInput(text, InputSource.HANDWRITING, locale)` with an accepted candidate to open the shared editable preview. Only Send submits it. The method returns false if the account is signed out, a request is active, an existing draft would be replaced, or the input is invalid. The app shell owns navigation and the conversation model owns the account token and UUID. Feature controllers can use `withAuthenticatedSession { bearer -> request(bearer) }` for a scoped request. A session change discards the old request result. Keep the bearer inside the request and launch from a lifecycle-bound scope.

The currently shipped conversation response still has `action: null`. A future reminder proposal must use the agreed server-created draft ID and version and be handed to the healthcare confirmation screen. Generating a reply, submitting handwriting or playing audio does not confirm a draft or save a reminder.
