package org.eldercompanion.app.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal class Playback(context: Context) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private var track: AudioTrack? = null

    fun pause(paused: Boolean) {
        val active = track ?: return
        if (paused) active.pause() else active.play()
    }

    suspend fun play(audio: SpeechAudio, onMouth: (Mouth) -> Unit, onFocusLost: () -> Unit) {
        val timeline = withContext(Dispatchers.Default) { MouthTimeline(audio) }
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        var focusedTrack: AudioTrack? = null
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener({ change ->
                if (change < 0 && focusedTrack != null && track === focusedTrack) onFocusLost()
            }, Handler(Looper.getMainLooper()))
            .build()
        check(manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        try {
            val active = AudioTrack.Builder().setAudioAttributes(attributes)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(SPEECH_RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(audio.pcm.size * 2)
                .build()
            track = active
            focusedTrack = active
            check(active.write(audio.pcm, 0, audio.pcm.size) == audio.pcm.size)
            active.play()
            var lastFrame = 0
            var lastProgress = SystemClock.elapsedRealtime()
            while (true) {
                val frame = active.playbackHeadPosition
                if (frame >= audio.pcm.size) break
                val playing = active.playState == AudioTrack.PLAYSTATE_PLAYING
                if (frame != lastFrame || !playing) lastProgress = SystemClock.elapsedRealtime()
                check(SystemClock.elapsedRealtime() - lastProgress < 4000)
                lastFrame = frame
                onMouth(if (playing) timeline.atFrame(frame) else Mouth.Closed)
                delay(16)
            }
        } finally {
            val active = track
            track = null
            try {
                active?.release()
            } finally {
                manager.abandonAudioFocusRequest(focus)
                onMouth(Mouth.Closed)
            }
        }
    }
}
