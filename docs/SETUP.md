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
.\.venv\Scripts\python.exe -m pip install -r backend\requirements-dev.txt
.\.venv\Scripts\python.exe -m pip check
Set-Location backend
..\.venv\Scripts\python.exe -m pytest -q
if (!(Test-Path .env)) { Copy-Item .env.example .env }
```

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
```

The `models` command reads the key locally without a model selection or a running backend. Select an available text generation model with structured-output support and verify its free-tier entitlement in your project. The `conversation` and `speech` commands require the normal server on loopback and prompt privately for the confirmed account. They print status and timing counts. Handwriting/voice labels in the conversation probe exercise shared backend context. Use the [physical-device guide](MEMBER_2_VOICE_TEST_GUIDE.md) for the real microphone and handwriting input paths.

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

### Azure Speech recognition and synthesis

To enable the backend endpoints, install the updated dependencies from the repository root with `.\.venv\Scripts\python.exe -m pip install -r backend\requirements-dev.txt`. Use your existing [Azure Speech resource](https://portal.azure.com/#create/Microsoft.CognitiveServicesSpeechServices) or choose the Free F0 tier when available. Stop if only paid tiers are offered. Open **Keys and Endpoint**. Put one resource key in `AZURE_SPEECH_KEY` and its location identifier (for example, `centralindia`) in `AZURE_SPEECH_REGION` in the ignored `backend/.env`. Restart the backend with the usual Gemini and Supabase configuration. Both Azure fields can stay empty for a typed-only backend. The default voices are `ml-IN-SobhanaNeural` and `en-IN-NeerjaNeural`. Override them with `AZURE_TTS_VOICE_ML` and `AZURE_TTS_VOICE_EN` if needed.

With the backend running, use a current Supabase test-user access token and the existing synthetic WAV fixtures to smoke-test both locales from the repository root in PowerShell 7:

```powershell
$accessToken = Read-Host 'Supabase test-user access token' -MaskInput
$auth = @{ Authorization = "Bearer $accessToken" }
foreach ($locale in 'ml-IN','en-IN') {
    $text = if ($locale -eq 'ml-IN') { 'നമസ്കാരം. സുഖമാണോ?' } else { 'Good morning. How are you?' }
    Invoke-RestMethod "http://127.0.0.1:8000/v1/speech/transcriptions?locale=$locale" -Method Post -Headers $auth -ContentType 'audio/wav' -InFile "provider-fixtures/$locale.wav"
    $body = @{locale=$locale;text=$text} | ConvertTo-Json
    $audio = Invoke-RestMethod 'http://127.0.0.1:8000/v1/speech/synthesis' -Method Post -Headers $auth -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($body))
    [IO.File]::WriteAllBytes((Join-Path (Get-Location) "provider-fixtures/$locale-backend.wav"), [Convert]::FromBase64String($audio.audio_base64))
    $audio | Select-Object locale,voice,duration_ms,@{n='Words';e={$_.word_timings.Count}},@{n='Visemes';e={$_.visemes.Count}}
}
Remove-Variable accessToken,auth
```

For direct diagnostics against Azure, use the following checks.

Use an existing authorized Speech resource. Set `AZURE_SPEECH_KEY` and `AZURE_SPEECH_REGION` privately in the PowerShell process. The commands use Azure public-cloud regional endpoints. For private or custom endpoints use the resource's documented paths and network access. Put synthetic, consented WAV fixtures in ignored `provider-fixtures/` at the repository root. Use mono PCM, 16-bit, 16 kHz. Record an English and a Malayalam utterance under 30 seconds.

```powershell
$region = $env:AZURE_SPEECH_REGION
$headers = @{'Ocp-Apim-Subscription-Key'=$env:AZURE_SPEECH_KEY}
foreach ($locale in 'ml-IN','en-IN') {
    $url = "https://$region.stt.speech.microsoft.com/speech/recognition/conversation/cognitiveservices/v1?language=$locale"
    $result = Invoke-RestMethod $url -Method Post -Headers $headers -ContentType 'audio/wav; codecs=audio/pcm; samplerate=16000' -InFile "provider-fixtures/$locale.wav"
    if ($result.RecognitionStatus -ne 'Success') { throw "$locale recognition failed" }
    $result.DisplayText
}
$voices = Invoke-RestMethod "https://$region.tts.speech.microsoft.com/cognitiveservices/voices/list" -Headers $headers
$voices | Where-Object Locale -In 'ml-IN','en-IN' | Select-Object Locale,ShortName
$headers['X-Microsoft-OutputFormat'] = 'riff-16khz-16bit-mono-pcm'
$voice = 'ml-IN-SobhanaNeural'
if ($voice -notin $voices.ShortName) { throw 'Choose an available Malayalam voice from the list' }
$ssml = "<speak version='1.0' xml:lang='ml-IN'><voice name='$voice'>നമസ്കാരം. സുഖമാണോ?</voice></speak>"
Invoke-WebRequest "https://$region.tts.speech.microsoft.com/cognitiveservices/v1" -Method Post -Headers $headers -ContentType 'application/ssml+xml; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($ssml)) -OutFile 'provider-fixtures/ml-tts.wav'
```

Repeat synthesis with an actual listed `en-IN` voice and English fixture text. Listen to both outputs and compare both STT transcriptions with the expected text. Microsoft's catalog lists Malayalam recognition and candidate Malayalam neural voices. Resource availability and quality require live testing. [Language catalog](https://learn.microsoft.com/en-us/azure/ai-services/speech-service/language-support) · [Short audio REST](https://learn.microsoft.com/en-us/azure/ai-services/speech-service/rest-speech-to-text-short) · [TTS REST](https://learn.microsoft.com/en-us/azure/ai-services/speech-service/rest-text-to-speech)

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
