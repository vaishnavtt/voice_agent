package org.eldercompanion.app

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.eldercompanion.app.speech.Microphone
import org.eldercompanion.app.speech.Mouth
import org.eldercompanion.app.speech.Recorder
import org.eldercompanion.app.speech.SPEECH_RATE
import org.eldercompanion.app.speech.WaveAudio
import org.json.JSONObject

internal fun fixtureToken(): String {
    val payload = JSONObject()
        .put("iss", "https://test.supabase.co/auth/v1")
        .put("aud", "authenticated").put("role", "authenticated")
        .put("sub", "f932441f-317c-4769-9155-0dfaf35bda11")
        .put("exp", System.currentTimeMillis() / 1000L + 300).toString()
    val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(payload.toByteArray())
    return "e30.$encoded.fixtureSignature"
}

private suspend fun waitUntil(description: String, condition: () -> Boolean) {
    val deadline = android.os.SystemClock.elapsedRealtime() + 10_000L
    while (!condition()) {
        check(android.os.SystemClock.elapsedRealtime() < deadline) { description }
        delay(16)
    }
}

internal suspend fun verifyCompanion(context: Context): String = withContext(Dispatchers.Main) {
    val api = Api()
    val testToken = fixtureToken()
    val samples = ShortArray(SPEECH_RATE / 3) { if (it % 32 < 16) -5500 else 5500 }
    val wav = WaveAudio.encode(samples, samples.size)
    val unauthorized = runCatching { api.transcribe("invalid", wav, "en-IN") }.exceptionOrNull()
    check((unauthorized as? ApiFailure)?.reason == Failure.SESSION) { "Speech authentication" }
    check(api.transcribe(testToken, wav, "en-IN") == "Good morning") { "English transcription fixture" }
    val sent = mutableListOf<Pair<UUID, InputSource>>()
    var offline = false
    val backend = object : CompanionBackend by api {
        override suspend fun signIn(email: String, password: String) = testToken
        override suspend fun send(token: String, id: UUID, text: String, locale: String, source: InputSource): String {
            if (offline) throw ApiFailure(Failure.OFFLINE)
            sent.add(id to source)
            return api.send(token, id, text, locale, source)
        }
    }
    val model = CompanionModel(context.applicationContext as Application, backend, Recorder { stop, elapsed ->
        elapsed(1)
        while (!stop.get()) delay(15)
        wav
    })
    try {
        model.signIn("fixture", "fixture")
        waitUntil("fixture sign-in did not complete") { model.signedIn && !model.busy }
        model.microphoneDenied()
        check(model.activity == ActivityState.ERROR && model.failure == Failure.MICROPHONE_PERMISSION)
        model.locale = "ml-IN"
        model.record()
        model.record()
        check(model.activity == ActivityState.LISTENING && model.elapsedSeconds == 1)
        model.stopRecording()
        waitUntil("editable Malayalam transcript was missing") { !model.busy && model.draft == "നമസ്കാരം" }
        check(model.draftSource == InputSource.VOICE && model.history.isEmpty())
        model.editDraft("നമസ്കാരം!")
        model.send()
        check(model.activity == ActivityState.THINKING)
        waitUntil("first playback did not start") { model.activity == ActivityState.SPEAKING }
        check(model.mouth == Mouth.Closed) { "Mouth opened before audio and through initial silence" }
        waitUntil("Malayalam amplitude did not open the mouth") { model.mouth.opening > .1f }
        model.togglePause()
        delay(150)
        check(model.paused && model.mouth == Mouth.Closed) { "Paused mouth should close" }
        model.togglePause()
        waitUntil("mouth did not resume with playback") { model.mouth.opening > .1f }
        model.cancel()
        check(model.activity == ActivityState.IDLE && model.mouth == Mouth.Closed)
        delay(180)
        check(model.history.first().text == "നമസ്കാരം!")

        model.locale = "en-IN"
        model.editDraft("Good morning")
        model.send()
        waitUntil("English playback did not start") { model.activity == ActivityState.SPEAKING }
        waitUntil("English viseme did not drive playback") { model.mouth.opening > .1f }
        waitUntil("mouth did not close during playback silence") {
            model.activity == ActivityState.SPEAKING && model.mouth == Mouth.Closed
        }
        waitUntil("playback did not finish") { model.activity == ActivityState.IDLE }
        check(model.mouth == Mouth.Closed)
        check(model.history.last().text == "Fixture context entries: 3")
        check(sent.map { it.second } == listOf(InputSource.VOICE, InputSource.TYPED))
        check(sent.map { it.first }.distinct().size == 1)

        model.replay()
        waitUntil("replay did not start") { model.activity == ActivityState.SPEAKING }
        model.cancel()
        check(sent.size == 2 && model.mouth == Mouth.Closed)
        delay(180)

        model.record()
        check(model.activity == ActivityState.LISTENING)
        model.onBackground()
        delay(50)
        check(model.activity == ActivityState.IDLE && model.mouth == Mouth.Closed)
        check(model.prepareConfirmedInput("Typed from a handwriting fixture", InputSource.HANDWRITING, "en-IN"))
        offline = true
        model.send()
        waitUntil("offline state was not shown") { model.activity == ActivityState.ERROR }
        check(model.failure == Failure.OFFLINE && model.draftSource == InputSource.HANDWRITING)
        check(model.draft.isNotBlank() && model.canRetry)
        model.toggleMute()
        offline = false
        model.retry()
        waitUntil("confirmed handwriting did not join the conversation") { model.activity == ActivityState.IDLE }
        check(sent.map { it.first }.distinct().size == 1 && sent.last().second == InputSource.HANDWRITING)
        check(model.history.last().text == "Fixture context entries: 5")
    } finally {
        model.cancel()
    }

    val microphone = if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED) {
        withTimeout(5000) {
            coroutineScope {
                val stop = AtomicBoolean()
                launch { delay(550); stop.set(true) }
                val captured = Microphone().record(stop) {}
                if (captured.isNotEmpty()) check(WaveAudio.decode(captured).isNotEmpty())
            }
        }
        "AudioRecord opened and released"
    } else "AudioRecord permission unavailable"
    "HTTP speech/auth; cross-mode context; playback/viseme and amplitude; silence/pause/cancel; offline/retry; $microphone."
}
