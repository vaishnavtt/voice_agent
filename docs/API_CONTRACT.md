# Phase 1 API contract

`GET /health` returns 200 and `{"status":"ok"}` after a valid startup. It does not contact providers.

`POST /v1/conversations/{id}/messages` accepts a client-generated UUID and a Supabase access token in `Authorization: Bearer ...`. Body example:

```json
{"text":"Hello","locale":"en-IN","source":"typed"}
```

Locales are `en-IN` and `ml-IN`. Text is trimmed, 1–2,000 characters, and the wire body is limited to 16 KiB. Unknown fields are rejected. Only typed input is accepted. Error example:

```json
{"error":{"code":"UNAUTHORIZED","message":"Sign in to continue.","retryable":false},"request_id":"uuid"}
```

Success is 200 with `request_id`, `conversation_id`, `reply_text`, `locale` and `action: null`. The server generates a UUID request ID and returns it in `X-Request-ID`. Statuses include 401 invalid credentials, 408 request body timeout, 409 overlapping turn, 413 body too large, 415 unsupported media, 422 invalid input, 429 user limit, 502 invalid provider response, 503 provider unavailable and 504 provider timeout.

The conversation key combines the verified user and conversation UUID. The backend retains up to six completed turns per conversation in memory, expiring idle history after 30 minutes. Successful turns are saved as a user/reply pair. Failed turns do not change history. Restarts clear history. Run one backend worker in Phase 1. Keep the same UUID for successive sends and generate a new UUID on sign-in. Cancelling the Android wait does not guarantee an already accepted server request was cancelled.
