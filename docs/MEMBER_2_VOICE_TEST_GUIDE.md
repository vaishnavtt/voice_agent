# Member 2 combined Android acceptance

**Pending physical-device acceptance.** Use fictional medicine names, consented voices and confirmed test accounts. The debug APK includes the companion and healthcare screens. The backend uses Gemini, Supabase and Faster-Whisper. Android uses an installed offline voice or the explicitly enabled local MMS fallback.

## APK and account

- Clone the private repository as a collaborator, then use the signed combined APK shared by Member 1 or build on `integration/hackathon` with JDK 17 and Android SDK 35. The supplied APK was built from `55473cdd3791850b8bf9a5935396c3f455b0be8f`. Record `git rev-parse HEAD` if you build locally. Follow [SETUP.md](SETUP.md) for the public project settings and retain the debug origin `http://localhost:8000`.
- Artifact: `android/app/build/outputs/apk/debug/app-debug.apk`.
- Use the SHA-256 recorded for the combined artifact in [the completion status](PROJECT_COMPLETION_STATUS.md).
- Confirm the digest with `Get-FileHash -Algorithm SHA256 <apk>` and check the signature with `apksigner verify --verbose <apk>`. A different local build or signing key will produce a different digest. Android requires a matching signing key to update an existing install. Ask before clearing an existing test installation because removal deletes its data.
- Use two dedicated confirmed Supabase email/password test accounts in the same project as FastAPI. Enter credentials directly on the device. Only the public Supabase URL, publishable key and backend origin belong in the mobile build.

```powershell
git clone --branch integration/hackathon https://github.com/vaishnavtt/voice_agent.git
Set-Location voice_agent
# If building locally, set the public Gradle settings in SETUP.md first.
Set-Location android
.\gradlew.bat :app:assembleDebug
Set-Location ..
```

## Backend connectivity

**USB with ADB reverse is the default.** Connect the phone by USB to the computer running FastAPI. Enable developer options and USB debugging. Accept that computer's debugging authorization. If running FastAPI on your computer, clone the branch and use [SETUP.md](SETUP.md) to prepare the Faster-Whisper and optional MMS models. Arrange Gemini access through an approved secret-sharing channel, or use the computer that already has access. Keep the Gemini key in ignored `backend/.env`.

In ignored `backend/.env`, configure `GEMINI_API_KEY`, `GEMINI_MODEL`, `SUPABASE_URL`, `SUPABASE_PUBLISHABLE_KEY` and `SUPABASE_SECRET_KEY`. Use the server-only secret from the shared Supabase project's API Keys settings for the confirmation RPC. Keep it local to FastAPI. Use `SPEECH_STT_PROVIDER=faster_whisper`, `WHISPER_MODEL=small`, `WHISPER_MALAYALAM_MODEL=medium-ml-rmft` and `WHISPER_DEVICE=auto`. `SPEECH_PREWARM=true` loads existing models before the first request. Start one worker. Use the already migrated database.

From the checkout root on the backend computer:

```powershell
Set-Location backend
$env:HF_HUB_OFFLINE = '1'
$env:TRANSFORMERS_OFFLINE = '1'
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
| Handwriting | Sign in first. Open Write, select English and recognize a short sample using the installed language model. Review the candidates and choose one. Verify it opens the editable conversation composer and waits for Send. Repeat in Malayalam. Record the available model and recognition evidence independently for each language. |
| AI reminder and repeat confirmation | Ask by voice for a daily fictional medicine reminder a few minutes ahead in the displayed time zone. Verify that the companion asks for the missing name. Provide a fresh fictional name through Write, review the candidate and tap Send. Open Reminders and verify the exact name, time, time zone and recurrence. Check that no matching reminder exists before confirmation. Grant notification and exact alarm permissions and confirm once. Verify one cloud record and one device reminder under the correct account. Record the scheduling result shown by the companion, then wait for the notification. |
| Cancellation and failure recovery | Cancel an unconfirmed draft and verify no reminder is created. Change a second draft's time and confirm only the latest version. For another fictional draft, deny exact alarms and confirm. Expect an explicit scheduling failure. Grant permission and use Retry alarm on the saved reminder. Confirm that the retry preserves the same local reminder and cloud ID. |
| Manual reminder and notification | Add a fictional one-time reminder for two minutes ahead, edit it, then lock the phone. Wait for the generic notification at the edited time. Repeat with throwaway local reminders for Taken, Snooze and Skip. Verify owner-scoped activity, the ten-minute snooze, rescheduling of an enabled recurrence after reboot, and no alarm for a removed local reminder. Notification actions require the matching signed-in session. After reboot, sign in and use the app for these actions. Device edits and actions are local to this phone. |
| Trusted contact and Help | Add a consenting test contact in Trusted contacts and mark it primary. Open Help, select the trusted contact and verify that the native dialer displays the correct number. Back out before calling. Do the same for the emergency dialer entry and back out before calling. |
| Logout and account isolation | Sign out of Account A. Verify the empty sign-in form returns. Force-stop and reopen the app and verify it requests sign-in again. Sign in with Account B and verify you cannot see Account A's conversation, drafts, reminders or trusted contacts. Sign back in as Account A and verify its saved device reminder is still present. |
| Accessibility | Try the main actions, handwriting review, reminder confirmation and Help with 150% system font size, TalkBack and reduced motion. Mark any clipped controls or missing focus labels. |

## Evidence and troubleshooting

Record APK digest and commit, phone model and Android version, locale and voice, connection type, number of trials, expected and observed transcript quality, and approximate recording-to-transcript and reply-to-audio times. Capture only fictional content. Record failure status and request ID where shown. Include whether the mouth test used live visemes or WAV amplitude. Return the evidence privately to the team lead for the acceptance report.

For the reminder run, record the fictional name, whether the cloud and device each showed one record, the due time, the first notification time, and the companion's scheduling result. Record each Taken, Snooze and Skip result separately. Record whether Account B could see Account A's records. Use the emulator evidence only for checks actually run there and keep physical-phone results in a separate column.

- **Sign-in fails:** check email confirmation, Internet, and the APK's public Supabase project match. Supabase sign-in is independent of the USB FastAPI route.
- **Sign-in works but Send fails:** check `/health`, `adb reverse --list`, the Gradle API origin and the terminal running FastAPI. Health is liveness. Run the authenticated conversation smoke for provider readiness.
- **No transcript/audio:** check microphone permission, media volume, locale and offline voice installation. Confirm the selected Whisper model files are present. For MMS, check its model files and that the selector is `mms`. Keep recordings at 16 kHz, mono, 16-bit PCM. Thirty seconds is the maximum.
- **Transcription takes too long:** warm the model with a short sentence first. Test with a quiet 3–8 second utterance and record CPU/GPU selection and latency. If CUDA libraries are unavailable, the backend uses CPU automatically.
- **429 or timeout:** record the status, reduce repeated requests, wait and retry once. Use [SETUP.md](SETUP.md) for provider configuration checks.
