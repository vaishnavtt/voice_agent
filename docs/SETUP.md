# Setup

Clone the private team repository once the shared branches are published. Accept the collaborator invitation and use the GitHub account that received it. Read [the team work allocation](TEAM_WORK_ALLOCATION.md) before switching to your feature branch.

```powershell
git clone https://github.com/vaishnavtt/voice_agent.git
Set-Location voice_agent
git switch --track origin/feature/healthcare
```

Use `origin/feature/ai-companion` for the AI and companion workstream. Git for Windows can open a browser sign-in through Git Credential Manager when the clone requires authentication.

## Backend on Windows

Install Python 3.12 or use an existing Python 3.12 executable. If the Python Launcher does not see it, replace `py -3.12` with the path to your executable. Run the following from the repository root. The test command uses fixture credentials and local loopback.

```powershell
py -3.12 -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r backend\requirements.txt
.\.venv\Scripts\python.exe -m pip check
Set-Location backend
if (!(Test-Path .env)) { Copy-Item .env.example .env }
```

To run the full test suite, install `requirements-dev.txt` from `backend/` and run `..\.venv\Scripts\python.exe -m pytest -q`. This includes tests for the optional Azure adapter.

Privately populate `backend/.env` with `GEMINI_API_KEY`, `GEMINI_MODEL`, `SUPABASE_URL`, and `SUPABASE_PUBLISHABLE_KEY`. Enable email/password sign-in in the Supabase project and create a confirmed fictional test user. Use the same project in Android and FastAPI. No privileged Supabase key is needed. From `backend` run:

```powershell
..\.venv\Scripts\python.exe -m uvicorn app.main:app --host 127.0.0.1 --port 8000 --workers 1 --no-access-log
```

In another terminal from `backend`:

```powershell
Invoke-RestMethod http://127.0.0.1:8000/health
..\.venv\Scripts\python.exe -m scripts.smoke_conversation
```

The smoke prompts for the test user credentials and checks live sign-in, an English turn, and a Malayalam follow-up recalling a random fictional code. It prints status and request IDs. Check fluency with a Malayalam speaker.

The extended smoke checks authenticated readiness and structured reminders or speech separately. Run from `backend/` with a confirmed test account and consented 16 kHz, mono, 16-bit PCM WAVs.

```powershell
..\.venv\Scripts\python.exe -m scripts.smoke_companion_providers models
..\.venv\Scripts\python.exe -m scripts.smoke_companion_providers conversation
..\.venv\Scripts\python.exe -m scripts.smoke_companion_providers speech ..\provider-fixtures\en-IN.wav ..\provider-fixtures\ml-IN.wav
..\.venv\Scripts\python.exe -m scripts.smoke_companion_providers pipeline ..\provider-fixtures\en-IN.wav ..\provider-fixtures\ml-IN.wav
```

The `models` command reads the key locally without a model selection or a running backend. Select an available text generation model with structured-output support and verify its free-tier entitlement in your project. The tested configuration used `gemini-3.5-flash-lite`. The other commands require the normal server on loopback and prompt privately for the confirmed account. With backend synthesis enabled, `pipeline` transcribes each recording, sends the transcript to Gemini and synthesizes the actual reply. Use the [physical-device guide](MEMBER_2_VOICE_TEST_GUIDE.md) for the real microphone and handwriting input paths.

## Android on Windows

Install JDK 17 and either Android Studio or the SDK command-line tools. Open `android/` in Android Studio and install Android SDK Platform 35, Build-Tools 35.0.0 and Platform-Tools from SDK Manager. With CLI tools, run `sdkmanager --licenses` interactively and then `sdkmanager "platforms;android-35" "build-tools;35.0.0" "platform-tools"`. Set `JAVA_HOME` and `ANDROID_HOME` to your installation directories in the current shell. In Android Studio, set the Gradle JDK to a JDK 17 installation. If Studio creates `android/local.properties`, keep it local.

From the repository root, verify the baseline build before adding provider credentials. The first run needs access to the Gradle distribution and Maven repositories. The checked-in wrapper supplies Gradle and verifies the distribution checksum.

```powershell
Push-Location android
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
Pop-Location
```

Set only public build values. Connect a phone over USB, enable USB debugging and approve the authorization prompt. Keep the backend running on localhost. Then run from the repository root:

```powershell
$env:ORG_GRADLE_PROJECT_SUPABASE_URL = 'https://YOUR_PROJECT.supabase.co'
$env:ORG_GRADLE_PROJECT_SUPABASE_PUBLISHABLE_KEY = 'YOUR_PUBLISHABLE_KEY'
$env:ORG_GRADLE_PROJECT_API_BASE_URL = 'http://localhost:8000'
Set-Location android
.\gradlew.bat :app:assembleDebug :app:lintDebug
$adb = Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
& $adb devices -l
& $adb reverse tcp:8000 tcp:8000
& $adb install -r .\app\build\outputs\apk\debug\app-debug.apk
& $adb shell am start -n org.eldercompanion.app/.MainActivity
```

Open Type, sign in with the test account, and send two linked messages. Switch UI language from Home and verify the same conversation continues. Test with TalkBack and increased font size. Stop the backend and verify that a failed send preserves the draft. Remove forwarding with `& $adb reverse --remove tcp:8000` afterward. If a device is unavailable, create and start an API 35 Android Virtual Device in Android Studio Device Manager. Use a physical phone for acceptance. Release API URLs must use HTTPS with a trusted certificate.

### Debug transport probe

With the default localhost API configured, the debug test APK runs the Android API client over the USB-reversed connection. It sends a deliberately invalid bearer token and expects the real backend to reject it. Start the backend and enter these commands in the Android project directory after installing the debug app:

```powershell
.\gradlew.bat :app:assembleDebugAndroidTest
& $adb install -r .\app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk
& $adb shell am instrument -w -r org.eldercompanion.app.test/org.eldercompanion.app.TransportSmoke
```

Look for the explicit PASS line. A backend process with synthetic configuration is sufficient for this negative test because the invalid bearer token is rejected before any provider call. Real sign-in and Gemini reply verification require working credentials.

## Provider readiness

### Gemini

Create the key on the [Google AI Studio API Keys page](https://aistudio.google.com/apikey) and put it privately in ignored `backend/.env` as `GEMINI_API_KEY`. Keep billing disabled. List models with the command above or load the key into the current PowerShell environment privately for the following check. Never paste it into a command, log or issue. Check your project's free entitlement for the chosen model before calling it.

```powershell
$r = Invoke-RestMethod 'https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000' -Headers @{'x-goog-api-key'=$env:GEMINI_API_KEY}
$r.models | Where-Object { $_.name -like 'models/gemini-*' -and $_.supportedGenerationMethods -contains 'generateContent' } | Select-Object name
```

Use the bare model identifier in `GEMINI_MODEL` after confirming structured output support. Run the two-turn smoke above. Absent credentials, Malayalam reply quality remains unverified. [Gemini Models API](https://ai.google.dev/api/models) · [Structured outputs](https://ai.google.dev/gemini-api/docs/structured-output)

### Local speech recognition and Android synthesis

Install backend dependencies and prepare the local Whisper files. Run these commands in `backend/` after creating the virtual environment as described above:

```powershell
..\.venv\Scripts\python.exe -m pip install 'torch==2.8.0+cpu' --index-url https://download.pytorch.org/whl/cpu
..\.venv\Scripts\python.exe -m pip install -r requirements-local-models.txt
# Optional for NVIDIA RTX CUDA 12 GPU acceleration on Windows:
..\.venv\Scripts\python.exe -m pip install -r requirements-cuda.txt
..\.venv\Scripts\python.exe -m scripts.prepare_local_speech
```

The default selects Faster-Whisper with multilingual `small` for English and `adalat-ai/whisper-medium-ml-rmft` (`WHISPER_MALAYALAM_MODEL=medium-ml-rmft`, Apache-2.0) converted to CTranslate2 `int8` for Malayalam. Preparation downloads/converts the pinned checkpoint (`473dbcfe05ab7f8eeafad3e9d8c72b1b56d453b4`) into ignored `.tooling/speech-models/` and keeps inference offline. You can also select `WHISPER_MALAYALAM_MODEL=vegam-medium-ml` (MIT, `--malayalam-model vegam-medium-ml`), `small-malayalam-v2` (legacy), or `shared`. Set `SPEECH_PREWARM=true` in `backend/.env` to preload configured models during server startup instead of on the first voice request. Use one Uvicorn worker (`LocalInference` admits one native job at a time; timeout or client cancellation does not free its slot until inference ends). [Adalat Malayalam R-MFT checkpoint](https://huggingface.co/adalat-ai/whisper-medium-ml-rmft/tree/473dbcfe05ab7f8eeafad3e9d8c72b1b56d453b4) · [Vegam Malayalam CTranslate2 conversion](https://huggingface.co/kurianbenoy/vegam-whisper-medium-ml)

`WHISPER_DEVICE=auto` registers any installed pip NVIDIA CUDA 12 DLL directories (`nvidia/*/bin` from `requirements-cuda.txt`), runs CTranslate2 CUDA `int8_float16` when supported, and falls back automatically to CPU `int8` if CUDA load or inference fails. Use `WHISPER_DEVICE=cpu` for repeatable CPU-only runs, or `WHISPER_DEVICE=cuda` to require CUDA without fallback. [Faster-Whisper GPU setup](https://github.com/SYSTRAN/faster-whisper#gpu)

On Android, choose **Speech Recognition & Synthesis from Google** in system Text-to-speech settings and install offline **Malayalam (India)** and **English (India)** voice data if the phone offers them. Select a suitable voice and listen to the system preview. Android's Voice API exposes locale, quality and network requirements, with voice gender determined by listening to the installed voice. The app uses an installed offline, exact-locale voice and passes rendered audio through its existing player. It never automatically selects a network-only native voice. [Android TextToSpeech](https://developer.android.com/reference/android/speech/tts/TextToSpeech)

For a non-commercial demo on a device without a supported offline voice, opt into the local Meta MMS fallback. After installing the local model dependencies above, run from `backend/`:

```powershell
..\.venv\Scripts\python.exe -m scripts.prepare_local_speech --mms
```

Set `SPEECH_TTS_PROVIDER=mms` in `backend/.env` and restart the backend. Android still tries offline device synthesis first. Backend MMS (`prepare_tts_text` + `_condition_tts_waveform` via PyAV) expands English and Malayalam numbers/times (`8:00 PM`, `20:00`), units, ZWJ chillus, and Latin letters before `VitsTokenizer`, trims dead silence beyond 80 ms, normalizes peak amplitude, and avoids clipping (`clip=0`); its English model still has occasional VITS phonetic quirks and no separate male/female voice selector, and Meta MMS is `CC BY-NC 4.0` for non-commercial demos. Review future licensing if the app's use changes. [Malayalam MMS model](https://huggingface.co/facebook/mms-tts-mal) · [English MMS model](https://huggingface.co/facebook/mms-tts-eng)

The Android-only default is `SPEECH_TTS_PROVIDER=android`. The authenticated backend synthesis route returns a configuration error in that mode. The optional legacy Azure adapter remains available. Install `requirements-azure.txt` and explicitly set the STT and/or TTS selector to `azure` with both Azure settings only if authorized. Use [the phone guide](MEMBER_2_VOICE_TEST_GUIDE.md) for device acceptance and [provider switching notes](PROVIDER_SWITCHING.md) for rollback.
### Supabase Auth and PostgreSQL

Use the authenticated smoke to exercise password sign-in and remote identity verification. Open the project's SQL editor under an authorized account and run `select current_database(), current_setting('server_version');` to verify PostgreSQL connectivity. The Phase 1 slice owns no application tables. Future persisted records will require versioned migrations and owner-scoped RLS with cross-account tests. [Supabase Auth JWTs](https://supabase.com/docs/guides/auth/jwts) · [RLS guide](https://supabase.com/docs/guides/database/postgres/row-level-security)

### Firebase Cloud Messaging

Provide an existing Firebase project ID with FCM HTTP v1 enabled, server ADC with permission to send messages, and a current registration token from a consenting test Firebase app in that project. Keep service-account credentials outside the repository and app. With Google Cloud CLI configured for that authorized identity, use a validation-only request:

```powershell
$access = gcloud auth application-default print-access-token
$headers = @{Authorization="Bearer $access"}
$body = @{validate_only=$true;message=@{token=$env:FCM_TEST_DEVICE_TOKEN;data=@{kind='test'}}} | ConvertTo-Json -Depth 5
Invoke-RestMethod "https://fcm.googleapis.com/v1/projects/$env:FIREBASE_PROJECT_ID/messages:send" -Method Post -ContentType 'application/json' -Headers $headers -Body $body | Select-Object name
```

A validation response exercises the route and authorization. Actual receipt and human acknowledgement need a receiving app and a separate device test. [FCM HTTP v1 send API](https://firebase.google.com/docs/reference/fcm/rest/v1/projects.messages/send)

### ML Kit Digital Ink Recognition

Install Google's Digital Ink Android quickstart on a test device. Use `DigitalInkRecognitionModelIdentifier.fromLanguageTag("ml")` and `"en"` to select each model. Confirm `RemoteModelManager.download` succeeds and the model is reported downloaded. Draw a known phrase in each script, check the candidate text, then repeat offline after the model downloads. No project credential is required for this test. The catalog lists Malayalam as `ml`. In-app handwriting is deferred. [Android guide](https://developers.google.com/ml-kit/vision/digital-ink-recognition/android) · [Language models](https://developers.google.com/ml-kit/vision/digital-ink-recognition/base-models) · [Official quickstart](https://developers.google.com/ml-kit/samples)
