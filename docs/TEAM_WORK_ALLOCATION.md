# Team work allocation

Phase 1 is the shared baseline. Start feature work after approval. Both workstreams use the approved Kotlin, Jetpack Compose, Material 3, FastAPI, Gemini, Azure Speech, Supabase, Room, ML Kit and Firebase stack.

## Member 1 — AI and talking companion

Branch `feature/ai-companion`.

- Own Gemini conversation integration, history and provider failures. Own Azure Speech recognition and synthesis for `en-IN` and `ml-IN`.
- Own the friendly older-adult virtual character, clearly identified as AI. Implement idle, listening, thinking and speaking states. Drive mouth animation from playback timing or audio amplitude. Keep captions, a stop control and reduced-motion support.
- Keep one conversation across typed, voice and handwriting input. Implement explicit recording, transcript correction, cancellation and voice playback.
- Own `backend/app/providers.py`, `backend/app/conversation.py`, new speech adapters under `backend/app/speech/`, and Android feature code under `org/eldercompanion/app/companion/` and `speech/`. Add provider and speech tests in separate test files.

## Member 2 — Healthcare and accessibility

Branch `feature/healthcare`.

- Own Supabase project and test-user setup, Android session behavior, and backend identity verification.
- Own medicine reminder entry and explicit confirmation, Room persistence, and Android scheduling and notifications. Keep the reminder usable offline.
- Own ML Kit Digital Ink model downloads, the handwriting pad and editable recognition results. Own healthcare screens and accessibility checks for labels, font scaling and touch targets across flows.
- Own emergency help and user-initiated calling to a trusted contact. If time permits, add caregiver pairing, FCM notification and an authenticated acknowledgement. Display provider acceptance and human acknowledgement as distinct states.
- Own `backend/app/auth.py`, future `supabase/` migrations and RLS, backend care routes in `backend/app/care/`, and Android feature code under `org/eldercompanion/app/healthcare/`, `handwriting/`, and `auth/`. Add care and authorization tests in separate test files.

## Shared files and contract

| Boundary | Agreement |
| --- | --- |
| App shell and wiring | Member 1 integrates agreed changes to `MainActivity.kt` and `CompanionModel.kt`. Member 2 coordinates edits to `Api.kt`, Android manifests, resource strings, and Gradle files. |
| Backend wiring | Coordinate changes to `backend/app/main.py`, `schemas.py`, `config.py`, dependency pins, `.env.example`, and shared tests. Assign one editor for each integration change. |
| Conversation | `POST /v1/conversations/{id}/messages` keeps the same authenticated session and conversation UUID. Phase 1 accepts typed input and returns `action: null`. Agree any new source values, transcription and synthesis contracts, and error payloads in [API_CONTRACT.md](API_CONTRACT.md) before either side implements them. The input modules hand editable text, source and locale to the same conversation flow. |
| Healthcare | Model output may propose a reminder. The care module owns validation, identity and ownership checks, exact draft confirmation, persistence and scheduling. Calling, reminders and SOS run independently of Gemini. |
| Data and credentials | Use separate confirmed test users and fictional records. Keep service credentials server-side and local. The Android build uses public project configuration only. |

Start each branch at the published Phase 1 commit. Work in feature-owned files, review shared changes together, and run backend tests plus Android build and lint before merging through `main`. Record real device and provider results in [STATUS.md](STATUS.md). Follow [SETUP.md](SETUP.md) for clone and configuration.
