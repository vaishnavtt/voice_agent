# Member 2 Status — Healthcare & Accessibility

**Branch:** `feature/healthcare`  
**Starting baseline commit:** `c4e3f8014de6f489a57bcd9bcbd9cc8aeacbb9e5`  
**Latest published Member 2 commit (prior):** `9f8f3405c8a4ceb318931e72395efb35a097ea0a`  
**Member 1 reference checkpoints inspected:** `8423b876923e6da379ccd43a756a68f923bf46cd` and `ce33928c663ef4deb4a87e3c219143bd6536cd5f` (`origin/feature/ai-companion`, read-only)  
**Overall Verdict:** **PARTIAL** — Backend (`39/39`), live Supabase 2-account RLS/CRUD/confirmation verification, and Android build/unit-tests/lint all **PASSED**. Security Advisor `rls_auto_enable()` permission tightening and CLI `migration repair` are documented below (blocked in this shell due to absent `supabase` CLI / `SUPABASE_ACCESS_TOKEN` / `SUPABASE_DB_URL` and pending explicit admin approval for `rls_auto_enable()`), and Leaked Password Protection requires a paid Supabase plan (not enabled on Free plan). Final joint integration & physical-device acceptance with Member 1's combined APK remain pending.

---

## 1. Member 1 Contract Alignment (`8423b876` / `ce33928c`)

- Inspected `8423b876923e6da379ccd43a756a68f923bf46cd` (`conversation.py`, `main.py`, `API_CONTRACT.md`); confirmed zero breaking changes (explicit recurrence grounding for `once | daily | weekly`, `GET /v1/readiness`, and `reportReminderSchedulingResult` callback).
- Inspected `docs/API_CONTRACT.md`, `docs/MEMBER_1_STATUS.md`, `docs/TEAM_WORK_ALLOCATION.md`, and `ReminderHandoff.kt` from `ce33928c`.
- `ConversationDraftStoreAdapter` bridges Member 1's `ActionDraftStore` (`verify_confirmable` / `mark_confirmed`) to `DraftStoreProtocol` without modifying Member 1's code. `mark_confirmed` is called **only after** `SupabaseCareStore.confirm_draft` succeeds, so a failed DB write never consumes the draft, while a response interrupted after DB commit remains idempotent via `record_confirmed_ai_reminder` (`already_confirmed` for same `(owner_id, draft_id, version)`).
- Controlled integration (`backend/app/main.py` lifespan): `app.state.draft_store = draft_store if draft_store is not None else ConversationDraftStoreAdapter(app.state.conversations.drafts)`.
- Aligned `ReminderProposalContract.kt` and `backend/app/care/` with Member 1's `create_reminder` shape (`reminder`, `local_time`, `scheduled_date`, `instruction`, `expires_at`, and `recurrence` in `once | daily | weekly`).
- Added `POST /v1/action-drafts/{draft_id}/confirm` alongside `POST /v1/care/reminders/confirm`, enforcing `expires_at` (`409 DRAFT_EXPIRED`), `(owner_id, draft_id, version)` idempotency (`already_confirmed`), and stale version rejection (`409 STALE_DRAFT`).
- Updated `ReminderScheduler.kt`, `ReminderAlarmReceiver.kt`, `HealthcareScreens.kt`, and `supabase/migrations/202612020001_healthcare_core.sql` to support `weekly` recurrence and explicit least-privilege grants (`revoke all ... from anon, public`).

---

## 2. Exact Test Commands & Results

| Check | Command | Result | Status |
| --- | --- | --- | --- |
| Backend Tests | `.\.venv\Scripts\python.exe -m pytest -q` (in `backend/`) | **39/37+ passed (39/39 in 2.95s)** (29 baseline + 10 `test_care.py` tests covering `SupabaseCareStore`, `SUPABASE_SECRET_KEY` fail-closed, `ConversationDraftStoreAdapter`, authoritative draft validation, concurrent/replay/cross-account checks) | **PASSED** (mocked HTTP transport) |
| Backend Syntax | `.\.venv\Scripts\python.exe -m compileall -q app scripts tests` | **Passed** (exit 0) | **PASSED** |
| Android Configured Build | `.\gradlew.bat --no-daemon :app:assembleDebug` (with `ORG_GRADLE_PROJECT_SUPABASE_*`) | **BUILD SUCCESSFUL** (`app-debug.apk`) | **PASSED** |
| Android Unit Tests | `.\gradlew.bat --no-daemon :app:testDebugUnitTest` | **6/6 passed** (`HealthcareContractTest`: 0 failures, 0 errors, 0 skipped) | **PASSED** |
| Android Lint | `.\gradlew.bat --no-daemon :app:lintDebug` | **Passed** (`lint-results-debug.html`, exit 0) | **PASSED** |
| Supabase Auth Health | `GET https://qelmpbgbxrxzguriqeme.supabase.co/auth/v1/health` (with publishable key) | `{"version":"v2.199.0","name":"GoTrue",...}` | **PASSED** |
| Git Hygiene | `git diff --check` & `git status --short --branch` | Clean; `.env`, `local.properties`, `.venv/` excluded | **PASSED** |
| Remote DB Migration | `supabase/migrations/202612020001_healthcare_core.sql` (manual SQL Editor on PG 17.12) | All 4 tables + 2 RPCs verified present (`qelmpbgbxrxzguriqeme`) | **PASSED** (manual apply; CLI migration history reconciliation pending) |
| Live 2-Account RLS & Auth | Synthetic Account A & B against `qelmpbgbxrxzguriqeme` | Distinct confirmed UUIDs, `AUTH_INVALID_PASSWORD` (400), `DIRECT_DATA_API_DENIAL` (`ins/upd/del/rpc=403`), `FASTAPI_CROSS_ACCOUNT_ISOLATION` (404), `DIRECT_DATA_API_RLS_AND_COMPOSITE_FK` (`reassign=403`, `cross_fk=409`) | **PASSED** (live Supabase) |
| Live FastAPI CRUD & Restart | Two sequential `uvicorn` processes against `qelmpbgbxrxzguriqeme` | `LIVE_CONTACTS_AND_ATOMIC_PRIMARY`, `LIVE_REMINDERS_AND_EVENTS_CRUD` (`once`/`daily`/`weekly`, `taken`/`snoozed`/`skipped`), `BACKEND_RESTART_PERSISTENCE`, `LIVE_AI_CONFIRMATION_CONCURRENCY` (1 reminder), `LIVE_REPLAY_AFTER_DELETE` (`409 STALE_DRAFT`), synthetic cleanup | **PASSED** (live Supabase; fixture-assisted `InMemoryDraftStore`) |
| Physical Device (Configured APK) | `adb devices -l` on Samsung `SM_A546E` (Android 16, SDK 36) | Initial unconfigured UI/EN-ML/Write-EN-model passed; currently disconnected (`List of devices attached` empty) | **PARTIAL / BLOCKED** |

---

## 3. Supabase Setup & Security Summary

- **Shared Project URL:** `https://qelmpbgbxrxzguriqeme.supabase.co` (Publishable key configured in local `backend/.env` and Gradle `ORG_GRADLE_PROJECT_*`; never committed).
- **Hardened SQL Migration (`supabase/migrations/202612020001_healthcare_core.sql`):**
  - **Composite Owner FKs:** `medicine_reminders` has `unique (owner_id, id)`; `reminder_events` and `reminder_draft_confirmations` reference `(owner_id, reminder_id)` so cross-owner FK references are impossible even via direct Data API calls.
  - **Authoritative Draft Confirmation & Trust Boundary:** FastAPI validates drafts against `DraftStoreProtocol` (`ConversationDraftStoreAdapter(app.state.conversations.drafts)` when integrated with Member 1's `ActionDraftStore`), rejecting nonexistent, expired, cross-account, or forged proposals (and failing closed with 503 if no draft store or `SUPABASE_SECRET_KEY` is configured). In PostgreSQL, `reminder_draft_confirmations` is `SELECT`-only for `authenticated` (`INSERT`/`UPDATE`/`DELETE` revoked), and `public.record_confirmed_ai_reminder(...)` (`SECURITY DEFINER`, `search_path = ''`, `pg_advisory_xact_lock`, `ON DELETE SET NULL (reminder_id)`) has `EXECUTE` granted **only** to `service_role` (revoked from `PUBLIC`, `anon`, and `authenticated`). Ordinary care operations use `SUPABASE_PUBLISHABLE_KEY` + user's `Bearer` JWT (RLS enforced; zero silent fallback to `InMemoryCareStore`).
  - **Least-Privilege & Integrity:** `anon`/`public` privileges revoked on all 4 tables; RLS enabled on all 4 tables; `healthcare_set_updated_at()` and `healthcare_validate_timezone()` (`pg_timezone_names`) triggers; `set_primary_trusted_contact(uuid)` (`SECURITY INVOKER`) for atomic primary contact switching.
  - **Local PostgreSQL Verification:** `psql` / local PostgreSQL is not installed in this environment; live PostgreSQL constraint & RLS verification remains pending remote execution after approval.

---

## 4. Security Advisor Review & Migration-History Reconciliation

- **Supabase Security Advisor (Dashboard snapshot):** 0 errors, 3 warnings, 0 info:
  1. `Public Can Execute SECURITY DEFINER Function` — `public.rls_auto_enable()` (event trigger `ensure_rls`, `ddl_command_end`, enabled `O`). **Preserved** (do not delete or disable). Proposed narrowly scoped fix (pending explicit approval + admin DB connection):
     ```sql
     revoke execute on function public.rls_auto_enable() from public, anon, authenticated;
     ```
     Verify afterward inside a rolled-back transaction (`begin; create table public._tmp_rls_check (id int); select relrowsecurity from pg_class where relname = '_tmp_rls_check'; rollback;`) that `ensure_rls` still enables RLS automatically and `anon`/`authenticated` cannot execute `rls_auto_enable()`.
  2. `Signed-In Users Can Execute SECURITY DEFINER Function` — same `public.rls_auto_enable()` event trigger.
  3. `Leaked Password Protection Disabled` — Auth: **Free-plan limitation** (Supabase HaveIBeenPwned leaked-password protection requires Pro plan or higher; no paid upgrade performed).
- **Migration-History Reconciliation:** `202612020001_healthcare_core.sql` was manually applied via SQL Editor and **must not be reapplied**. `supabase` CLI, `SUPABASE_ACCESS_TOKEN`, and `SUPABASE_DB_URL` are not configured in this shell. From an authorized machine linked to `qelmpbgbxrxzguriqeme`, verify and repair history metadata (without re-running SQL):
  ```powershell
  supabase migration list --linked
  supabase migration repair --status applied 202612020001
  ```

## 5. Remaining Integration & Device Acceptance

1. **Controlled Member 1 Integration:** Merge `feature/ai-companion` + `feature/healthcare` on Member 1's integration branch, wire `app.state.draft_store = ConversationDraftStoreAdapter(app.state.conversations.drafts)` in `backend/app/main.py` lifespan, and integrate `reportReminderSchedulingResult` on Android.
2. **Physical-Device Acceptance (with Member 1's combined APK):** Live auth/logout, reminder CRUD (`once`/`daily`/`weekly`), background & locked-screen notifications (`Taken`/`Snooze`/`Skip`), EN/ML handwriting + offline recognition, Trusted Contacts + `ACTION_DIAL`, account-switch isolation, Malayalam voice, and joint AI confirmation.
