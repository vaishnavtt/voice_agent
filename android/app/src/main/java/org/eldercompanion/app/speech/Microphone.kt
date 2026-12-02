package org.eldercompanion.app.speech

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal fun interface Recorder {
    suspend fun record(stop: AtomicBoolean, onSeconds: (Int) -> Unit): ByteArray
}

internal class Microphone : Recorder {
    @SuppressLint("MissingPermission") // The activity requests permission before starting; revocation is handled here.
    override suspend fun record(stop: AtomicBoolean, onSeconds: (Int) -> Unit): ByteArray =
        withContext(Dispatchers.IO) {
            val minimum = AudioRecord.getMinBufferSize(
                SPEECH_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            )
            check(minimum > 0)
            val recorder = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(SPEECH_RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                .setBufferSizeInBytes(maxOf(minimum, SPEECH_RATE / 2))
                .build()
            val audio = ShortArray(SPEECH_RATE * MAX_RECORDING_SECONDS)
            var count = 0
            var reported = 0
            try {
                check(recorder.state == AudioRecord.STATE_INITIALIZED)
                recorder.startRecording()
                check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                val deadline = android.os.SystemClock.elapsedRealtime() + MAX_RECORDING_SECONDS * 1000L
                while (!stop.get() && count < audio.size && android.os.SystemClock.elapsedRealtime() < deadline) {
                    coroutineContext.ensureActive()
                    val read = recorder.read(audio, count, minOf(1600, audio.size - count), AudioRecord.READ_NON_BLOCKING)
                    check(read >= 0)
                    count += read
                    val seconds = count / SPEECH_RATE
                    if (seconds != reported) {
                        reported = seconds
                        withContext(Dispatchers.Main) { onSeconds(seconds) }
                    }
                    delay(if (read == 0) 20 else 8)
                }
            } finally {
                try {
                    if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
                } finally {
                    recorder.release()
                }
            }
            if (count < SPEECH_RATE / 5 || (0 until count).none { audio[it] > 100 || audio[it] < -100 }) {
                ByteArray(0)
            } else {
                WaveAudio.encode(audio, count)
            }
        }
}
