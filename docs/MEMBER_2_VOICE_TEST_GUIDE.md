# Member 2 physical Android voice test

**Pending physical-device acceptance.** Use fictional medicine names and consented voices. The debug APK is a test artifact. The backend uses Gemini, Supabase and Faster-Whisper. Android uses a downloaded voice or the explicitly enabled local MMS fallback.

## APK and account

- Build from `feature/ai-companion` using JDK 17 and Android SDK 35. Follow [SETUP.md](SETUP.md) for the Gradle wrapper and public project settings. For this workspace run `. ./.tooling/configure-android-supabase.ps1` before Gradle. Other clones can set the documented `ORG_GRADLE_PROJECT_*` variables.
- Artifact: `android/app/build/outputs/apk/debug/app-debug.apk`.
- SHA-256 for the finalized `feature/ai-companion` build: `41492b0b31639bcce57d77e8318d887f4a27a5bdc79f46e646947e291c737c60` (signer SHA-256: `eabefade65815d7ebbd4c189fa44ec6efb70ebb60c37046deb2bb3c52e21e639`). Note: Member 2 will rebuild a combined APK after merging `feature/ai-companion` + `feature/healthcare` (`4fa5eca`).
- Confirm the digest with `Get-FileHash -Algorithm SHA256 <apk>` and check the signature with `apksigner verify --verbose <apk>`. A different local build or signing key will produce a different digest. Android requires a matching signing key to update an existing install. Ask before clearing an existing test installation because removal deletes its data.
- Use a dedicated confirmed Supabase email/password account in the same project as FastAPI. Type the credentials on the device. Keep project configuration, passwords and all tokens out of recordings and logs. Only the public Supabase URL, publishable key and backend origin belong in the mobile build.

## Backend connectivity

**USB with ADB reverse is the default.** Connect the phone by USB to the computer running FastAPI. Enable developer options and USB debugging. Accept that computer's debugging authorization. If running FastAPI on your computer, clone the branch and use [SETUP.md](SETUP.md) to prepare the Faster-Whisper and optional MMS models. Arrange Gemini access through an approved secret-sharing channel, or use the computer that already has access. Keep the Gemini key in ignored `backend/.env`.

From the checkout root on the backend computer:

```powershell
Set-Location backend
..\.venv\Scripts\python.exe -m uvicorn app.main:app --host 127.0.0.1 --port 8000 --workers 1 --no-access-log
```

In a separate terminal at the checkout root:

```powershell
Invoke-RestMethod http://127.0.0.1:8000/health
$adb = Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
& $adb devices -l
& $adb -s YOUR_DEVICE_SERIAL reverse tcp:8000 tcp:8000
& $adb -s YOUR_DEVICE_SERIAL install -r android/app/build/outputs/apk/debug/app-debug.apk
& $adb -s YOUR_DEVICE_SERIAL shell am start -n org.eldercompanion.app/.MainActivity
```

Use the APK built with the default debug backend origin `http://localhost:8000`. ADB reverse connects the phone's localhost to the selected laptop's port. The phone also needs Internet for HTTPS sign-in to Supabase, and FastAPI needs Internet for its providers. Remove forwarding after the test with `adb -s YOUR_DEVICE_SERIAL reverse --remove tcp:8000`.

**Approved trusted network.** Use this only if the team already provisions a private, certificate-backed HTTPS endpoint for FastAPI. Verify the actual hostname, that the phone trusts its certificate and resolves the hostname, and that `https://YOUR_PRIVATE_HOST/health` returns HTTP 200 from a client on the same network. Set `ORG_GRADLE_PROJECT_API_BASE_URL=https://YOUR_PRIVATE_HOST` and rebuild the APK. The existing build permits localhost HTTP for debug and a trusted HTTPS origin on the network. Keep the backend bound to loopback behind the TLS proxy, restrict the firewall to the approved private network, and keep bearer authentication enabled. Tests using a different computer can also run FastAPI on that computer and use USB reverse there.

## Physical-device checklist

Open phone Settings → Text-to-speech output. Select the Google speech engine if installed, install **Malayalam (India)** and **English (India)** offline voice data, and preview the voices before selecting a suitable voice (note: Android's `Voice` API does not expose a standardized gender field, so inspect actual installed offline voices on hardware; `AndroidSpeech` honors the system default offline exact-locale voice first). If an offline locale is missing, set `SPEECH_TTS_PROVIDER=mms` on the backend (`SPEECH_PREWARM=true` optional to preload models before the first turn). Meta MMS fallback provides single-speaker voices (`CC BY-NC 4.0`). Record which TTS path was used.

Mark each row PASS or FAIL, or record BLOCKED with the reason. Record English and Malayalam separately.

| Check | Procedure and pass evidence |
| --- | --- |
| Startup and motion | Cold-launch the app. Watch the walk and wave, then idle. Enable reduced motion and verify movement is suppressed while controls remain usable. |
| Account and permissions | Open Type and sign in. Deny microphone permission once, check the message, then grant permission. Verify the recording indicator and Stop control. |
| English voice | Select English, tap Talk and say “Please remember the fictional code BLUE SEVEN.” Stop recording. Confirm the editable transcript carries the phrase. Tap Send and verify a readable and spoken reply generated by the current request. |
| Malayalam voice | Select Malayalam and say “ഇന്ന് സുഖമാണോ? ഒരു ചെറു കഥ പറയാമോ?” Check that the editable transcript contains suitable Malayalam script and conveys the phrase. Send and compare the audible Malayalam reply to the caption. Have a Malayalam speaker review it. |
| Multi-turn context | After the English code, switch to Malayalam and ask “ഞാൻ പറഞ്ഞ സാങ്കൽപ്പിക കോഡ് എന്താണ്?” The reply should retain the code in the same session. Repeat with a different fictional code to verify a new trial. |
| Mouth movement | Watch the mouth as the current reply plays, pauses and ends. It should move with audible speech and close in silence, on stop and at completion. Android and MMS use playback-aligned WAV amplitude to estimate mouth openness. |
| Playback controls | Pause and resume mid-sentence. Stop speaking, replay once, and test mute/unmute. Verify captions remain visible, playback does not overlap, and Talk is unavailable during playback. |
| Capture limits | Start a fresh recording and leave it running. Verify it stops after at most 30 seconds. Cancel another recording and verify no transcript is sent. |
| Failure and recovery | With a fictional draft visible, remove ADB reverse or disconnect the private network and try Send. Expect a readable failure and preserved input. Restore the connection and retry once, then verify idle. A disconnected USB route can still leave the phone's Internet working for Supabase. |
| Reminder handoff | Ask for a daily fictional medicine reminder by voice. Edit the transcript if necessary. When the integrated healthcare build is available, supply the fake medicine name through handwriting. Verify the draft is still unscheduled before explicit confirmation and confirm only in the healthcare UI. Compare the reported result with actual alarm and notification behavior. |
| Logout and restart | Sign out. Verify the empty sign-in form returns. Force-stop and reopen the app, and verify it asks for sign-in again. Where a second approved test account is available, check that it starts with a clean conversation and cannot see the first account's draft. |

## Evidence and troubleshooting

Record APK digest and commit, phone model and Android version, locale and voice, connection type, number of trials, expected and observed transcript quality, and approximate recording-to-transcript and reply-to-audio times. Capture only fictional content. Record failure status and request ID where shown. Include whether the mouth test used live visemes or WAV amplitude. Return the evidence privately to the team lead for the acceptance report.

- **Sign-in fails:** check email confirmation, Internet, and the APK's public Supabase project match. Supabase sign-in is independent of the USB FastAPI route.
- **Sign-in works but Send fails:** check `/health`, `adb reverse --list`, the Gradle API origin and the terminal running FastAPI. Health is liveness. Run the authenticated conversation smoke for provider readiness.
- **No transcript/audio:** check microphone permission, media volume, locale and offline voice installation. Confirm the selected Whisper model files are present. For MMS, check its model files and that the selector is `mms`. Keep recordings at 16 kHz, mono, 16-bit PCM. Thirty seconds is the maximum.
- **Transcription takes too long:** warm the model with a short sentence first. Test with a quiet 3–8 second utterance and record CPU/GPU selection and latency. If CUDA libraries are unavailable, the backend uses CPU automatically.
- **429 or timeout:** record the status, reduce repeated requests, wait and retry once. Use [SETUP.md](SETUP.md) for provider configuration checks.
