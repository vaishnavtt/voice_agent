package org.eldercompanion.app.speech

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveAudioTest {
    @Test fun nativeStereoVoiceIsResampledAndDownmixed() {
        val stereo = shortArrayOf(2000, 0, 4000, 2000, 6000, 4000, 8000, 6000)
        val wav = WaveAudio.encode(stereo, stereo.size)
        ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(22, 2)
            putInt(24, 32000)
            putInt(28, 128000)
            putShort(32, 4)
        }
        assertThrows(IllegalArgumentException::class.java) { WaveAudio.decode(wav) }
        assertArrayEquals(shortArrayOf(1000, 5000), WaveAudio.decodeNative(wav))
    }

    @Test fun pcmRoundTripAndTruncation() {
        val samples = shortArrayOf(0, -840, 32767, -32768, 42)
        val wav = WaveAudio.encode(samples, samples.size)
        assertEquals(54, wav.size)
        assertArrayEquals(samples, WaveAudio.decode(wav))
        assertThrows(IllegalArgumentException::class.java) { WaveAudio.decode(wav.copyOf(wav.size - 1)) }
        wav[24] = 0
        assertThrows(IllegalArgumentException::class.java) { WaveAudio.decode(wav) }
    }

    @Test fun actualAmplitudeOpensAndSilenceCloses() {
        val pcm = ShortArray(SPEECH_RATE) { if (it in 3200..7999) 12000 else 0 }
        val timeline = MouthTimeline(SpeechAudio(pcm, listOf(VisemeCue(-1, 2), VisemeCue(100, 99)), emptyList()))
        assertEquals(Mouth.Closed, timeline.atFrame(0))
        assertTrue(timeline.atFrame(4800).opening > .4f)
        assertEquals(Mouth.Closed, timeline.atFrame(8000))
        assertEquals(Mouth.Closed, timeline.atFrame(SPEECH_RATE))
    }

    @Test fun visemesUsePlaybackOffsetsAndSmoothTransitions() {
        val pcm = ShortArray(SPEECH_RATE) { 8192 }
        val timeline = MouthTimeline(SpeechAudio(pcm,
            listOf(VisemeCue(120, 2), VisemeCue(250, 7), VisemeCue(600, 0)), emptyList()))
        assertEquals(Mouth.Closed, timeline.atFrame(SPEECH_RATE / 10))
        assertTrue(timeline.atFrame(SPEECH_RATE / 5).opening > .75f)
        assertTrue(timeline.atFrame(SPEECH_RATE * 26 / 100).roundness in .2f..0.85f)
        assertTrue(timeline.atFrame(SPEECH_RATE * 3 / 10).roundness > .9f)
        assertEquals(Mouth.Closed, timeline.atFrame(SPEECH_RATE * 7 / 10))
    }
}
