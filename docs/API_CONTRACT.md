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

---

## Care & AI Reminder Contract (Member 2)

When Member 1's conversation engine proposes a medicine reminder, it returns a validated `action` object on `POST /v1/conversations/{id}/messages`:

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
    "instruction": "Optional user-entered note"
  }
}
```

- `local_time` must be unambiguous 24-hour `HH:MM`.
- `recurrence` is `"once"`, `"daily"`, or `"weekly"`. `scheduled_date` (`YYYY-MM-DD`) is required for `"once"` and `"weekly"`, and `null` for `"daily"`.
- `requires_confirmation` must be `true`; the Android care module never schedules a reminder without explicit user confirmation.
- `POST /v1/action-drafts/{draft_id}/confirm` (`{"version": int, "confirmed": true}`) and `POST /v1/care/reminders/confirm`, both authenticated, validate against the authoritative server-side `ActionDraftStore` (never trusting client-supplied expiry, owner, or medication details), reject expired drafts with HTTP 409 `DRAFT_EXPIRED`, prevent duplicate execution, and reject stale drafts with HTTP 409 `STALE_DRAFT`.
- In Supabase PostgreSQL, `reminder_draft_confirmations` is `SELECT`-only for `authenticated` (`INSERT`/`UPDATE`/`DELETE` revoked). Atomic confirmation + reminder persistence runs via `public.record_confirmed_ai_reminder(...)` (`SECURITY DEFINER`, `search_path = ''`, `EXECUTE` granted **only** to `service_role`, revoked from `PUBLIC`, `anon`, and `authenticated`), invoked exclusively by FastAPI (`SUPABASE_SECRET_KEY`, server-only) after `SupabaseAuthenticator` and `ActionDraftStore` validate the user and draft. `ON DELETE SET NULL (reminder_id)` prevents replay after reminder deletion.
- Ordinary care endpoints under `/v1/care/reminders`, `/v1/care/contacts`, and `/v1/care/reminders/*/events` use `SupabaseCareStore` with `SUPABASE_PUBLISHABLE_KEY` and the caller's `Authorization: Bearer <supabase_access_token>` (RLS enforced; no silent in-memory fallback).
