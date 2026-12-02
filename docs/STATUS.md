# Phase 1 status

This page records the Phase 1 baseline. See [Project completion status](PROJECT_COMPLETION_STATUS.md) for the latest Member 1 and healthcare branch audit.

Verified on 2 December 2026 on Windows. Primary stack remains Gemini, Azure Speech, Supabase, ML Kit and Firebase. No remote writes, alternative providers or paid services were used.

**Verdict: PARTIAL.** The backend and Android foundation are implemented and local transport is verified. The signed-in Gemini round trip and provider account checks require credentials.

## Implemented

- FastAPI startup configuration, health endpoint, bounded typed input, structured errors, request IDs, metadata-only logs, Supabase access-token verification and Gemini structured replies.
- Memory-only account-scoped context, single active turn per conversation, bounded retries, timeouts and rate limits.
- Native Android Type flow with Supabase sign-in, English/Malayalam resources, accessible controls, a Compose companion, loading, cancellation and error states.
- Provider readiness procedures and an opt-in live conversation smoke. Talk, Write, Reminders, SOS and caregiver workflows remain outside this Phase 1 slice.

## Environment and tests

| Check | Result |
| --- | --- |
| Repository | Existing local repository preserved. GitHub reported the proposed remote was public and advertised no refs during pre-push review. Publication was held. Git 2.47.1.windows.2. |
| Python | Bundled Python 3.12.16 located off PATH. Isolated workspace virtual environment created. |
| Java and Android | Workspace Microsoft OpenJDK 17.0.21.1, Gradle 8.11.1, SDK command-line tools 19.0, platform 35, build-tools 35.0.0, ADB 37.0.3. No pre-existing Android Studio installation found in accessible locations. |
| Backend setup | `python -m pip install -r backend/requirements-dev.txt` and `python -m pip check` succeeded. |
| Automated backend | From `backend/`, `python -m pytest -q` passed 29 tests. `python -m compileall -q app scripts tests` passed. |
| Real local API | Uvicorn started over a real loopback socket. Health returned 200 and a protected route rejected unauthenticated input with 401. Other provider responses in tests came from mocked HTTP upstreams. |
| Android build | `gradlew.bat --offline --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest :app:lintReportDebug --rerun :app:lintDebug :app:processReleaseMainManifest` passed. Lint reported no issues. Both APK signatures verified with `apksigner verify`. The merged release manifest blocks cleartext and omits the debug network configuration. |
| Device | Booted a workspace AOSP ATD x86_64 Android 14 emulator, API 34, using WHPX. `adb install -r` succeeded for both APKs. No physical phone connected. |
| Android UI | ADB launcher and UI Automator confirmed English Home, the unavailable feature label, Malayalam language switching, and navigation to the Malayalam sign-in screen. At 150% font size, the heading was visible and the sign-in button reachable by scrolling. TalkBack and human translation review remain pending. |
| Android over real HTTP | `adb reverse tcp:8000 tcp:8000` and `adb shell am instrument -w -r org.eldercompanion.app.test/org.eldercompanion.app.TransportSmoke` passed. The app's OkHttp client reached the actual localhost Uvicorn process, which logged HTTP 401 for the synthetic invalid token. No provider was called in this test. |
| ML Kit on the API 34 emulator | An isolated probe using Digital Ink SDK 19.0.0 downloaded the real `ml` and `en` models and ran inference on synthetic strokes. With airplane mode on, Wi-Fi off and no default network, the cached models produced the same candidate counts. Four of 10 Malayalam-model candidates contained Malayalam script. The top candidate for that stroke was outside the Malayalam Unicode block. The English model returned six Latin-script candidates. A representative handwriting test and language-quality review remain pending. |
| Credentialed provider connections | Gemini, Supabase, Azure Speech and FCM credentials were absent from the environment checked. The Azure catalog lists Malayalam recognition and candidate Malayalam voices. Regional speech quality, live Auth and Gemini, PostgreSQL access and FCM remain unverified. |

Debug APK at `android/app/build/outputs/apk/debug/app-debug.apk`. SHA-256 `ED496B48740B030D5339C28D75F9B1AE3E5821535E9821543E62B1AF76350D5F`.

## Team baseline recheck

- `python -m pytest -q` passed 29 tests in the workspace and in a clean staged checkout. `pip check` and `compileall` passed in the workspace.
- `gradlew.bat --offline --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug :app:processReleaseMainManifest` completed from the clean checkout, with no lint issues. The build used the installed SDK and existing dependency cache.
- The staged-file review found no credential-pattern or machine-path matches. The credential fields in `.env.example` were blank. Gradle's published SHA-256 values matched the wrapper JAR and distribution pin.
- Live Gemini and Supabase Auth still require project configuration and a confirmed test account. Ownership and merge boundaries are recorded in [TEAM_WORK_ALLOCATION.md](TEAM_WORK_ALLOCATION.md).

## Remaining Phase 1 verification

- Configure privately with the four core values in SETUP.md and a confirmed synthetic Supabase test account.
- Run the real two-turn Gemini/Supabase smoke and the Android end-to-end flow on a test device. Review Malayalam UI copy, Gemini fluency, large text and TalkBack.
- Verify Azure recognition/synthesis using consented fixtures in the intended region. Verify the PostgreSQL and FCM readiness procedures on authorized projects. Evaluate ML Kit recognition of actual Malayalam and English handwriting on the target phone.
