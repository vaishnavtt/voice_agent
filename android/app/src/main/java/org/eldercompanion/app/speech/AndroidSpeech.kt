package org.eldercompanion.app.speech

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Uses downloaded, exact-locale voices and leaves playback to the companion's AudioTrack. */
internal class AndroidSpeech(context: Context) {
    private val app = context.applicationContext
    private val queue = Mutex()
    private var engine: TextToSpeech? = null
    private var ready: CompletableDeferred<Int>? = null

    suspend fun synthesize(text: String, locale: String): SpeechAudio? = queue.withLock {
        val requested = Locale.forLanguageTag(locale)
        val service = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
        val engine = engine ?: run {
            val packages = app.packageManager.queryIntentServices(service, 0).map { it.serviceInfo.packageName }
            if (packages.isEmpty()) return null
            val initialized = CompletableDeferred<Int>()
            ready = initialized
            val google = "com.google.android.tts".takeIf { it in packages }
            TextToSpeech(app, { initialized.complete(it) }, google).also { this.engine = it }
        }
        if (withTimeoutOrNull(2500) { ready?.await() } != TextToSpeech.SUCCESS) return null
        val voices = engine.voices.orEmpty().filter { voice ->
            voice.locale.language == requested.language && voice.locale.country == requested.country &&
                !voice.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in voice.features.orEmpty()
        }
        val voice = voices.firstOrNull { it == engine.voice }
            ?: voices.maxWithOrNull(compareBy({ it.quality }, { -it.latency })) ?: return null
        if (engine.setVoice(voice) != TextToSpeech.SUCCESS) return null

        val utterance = UUID.randomUUID().toString()
        val output = try {
            File.createTempFile("companion-voice-", ".wav", app.cacheDir)
        } catch (_: IOException) {
            return null
        }
        val done = CompletableDeferred<Boolean>()
        var complete = false
        try {
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) { if (utteranceId == utterance) done.complete(true) }
                @Deprecated("Required by Android's listener API")
                override fun onError(utteranceId: String?) { if (utteranceId == utterance) done.complete(false) }
                override fun onStop(utteranceId: String?, interrupted: Boolean) { if (utteranceId == utterance) done.complete(false) }
            })
            if (engine.synthesizeToFile(text, Bundle(), output, utterance) != TextToSpeech.SUCCESS) return null
            complete = withTimeoutOrNull(8000) { done.await() } == true
            if (!complete) return null
            withContext(Dispatchers.IO) {
                if (output.length() !in 46L..12_800_000L) null
                else SpeechAudio(WaveAudio.decodeNative(output.readBytes()), emptyList(), emptyList())
            }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } finally {
            if (!complete) engine.stop()
            output.delete()
        }
    }

    fun close() {
        engine?.shutdown()
        engine = null
    }
}
