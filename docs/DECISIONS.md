# Decisions

| Decision | Reason |
| --- | --- |
| Kotlin, Compose and Material 3 app with one FastAPI process | Matches the governing stack and Phase 1 scope. |
| Supabase password sign-in with an existing confirmed test user | Establishes a real Auth identity without adding account creation and recovery flows. Password, token, and history stay in Android memory. Local sign-out clears that state. Expiry requires sign-in again. |
| Verify access tokens through Supabase Auth `GET /auth/v1/user` | Delegates signature verification to Supabase and works with project signing-key rotation. The API checks issuer, audience, role, expiry and subject and compares the subject to the verified user ID. No privileged Supabase key is required. |
| Server-side Gemini REST structured output | Keeps the credential server-side. The model is explicitly configured after model discovery. Output validation allows only reply text. |
| In-memory context keyed by user and UUID | Six completed turn pairs and a 30-minute idle expiry, enforced when turns arrive. No database history, device cache or migration is needed for the typed slice. Restart clears history. |
| HTTPS for Supabase and release API connections | Debug permits only localhost cleartext for USB-reversed loopback. Release has no default API URL. |
| Compose-drawn companion with motion toggle | Original placeholder with idle/thinking behavior. Listening and speaking are deferred with voice. |
| Azure Speech, ML Kit Digital Ink, Supabase PostgreSQL, and FCM readiness only | Phase 1 prepares verification procedures. Care workflows and persistence remain outside this implementation. No alternative provider is enabled. |
| Faster-Whisper and native Android TTS after Azure subscription activation failed | The team lead authorized the speech-only change on 3 December 2026. Audio stays between the handset and the local backend by default. Android prefers exact-locale offline voices and uses the existing PCM player. Meta MMS is an opt-in non-commercial fallback. Gemini and Supabase retain their roles. |
