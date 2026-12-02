package org.eldercompanion.app.speech

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

internal const val SPEECH_RATE = 16_000
internal const val MAX_RECORDING_SECONDS = 30

internal object WaveAudio {
    fun encode(samples: ShortArray, count: Int): ByteArray =
        ByteBuffer.allocate(44 + count * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + count * 2)
            put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(SPEECH_RATE)
            putInt(SPEECH_RATE * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(count * 2)
            for (index in 0 until count) putShort(samples[index])
        }.array()

    fun decode(bytes: ByteArray): ShortArray = decodePcm(bytes, native = false)

    fun decodeNative(bytes: ByteArray): ShortArray = decodePcm(bytes, native = true)

    private fun decodePcm(bytes: ByteArray, native: Boolean): ShortArray {
        require(bytes.size in 46..(if (native) 12_800_000 else 3_200_000))
        val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(tag(bytes, 0) == "RIFF" && tag(bytes, 8) == "WAVE")
        val riffEnd = input.getInt(4).toLong() + 8
        require(riffEnd in 44..bytes.size.toLong())
        var position = 12
        var rate = 0
        var channels = 0
        while (position + 8 <= riffEnd) {
            val size = input.getInt(position + 4)
            val data = position + 8
            require(size >= 0 && data.toLong() + size <= riffEnd)
            when (tag(bytes, position)) {
                "fmt " -> {
                    require(size >= 16 && input.getShort(data).toInt() == 1 &&
                        input.getShort(data + 14).toInt() == 16)
                    channels = input.getShort(data + 2).toInt()
                    rate = input.getInt(data + 4)
                    require(input.getShort(data + 12).toInt() == channels * 2)
                    require(if (native) channels in 1..2 && rate in 8000..48000 else channels == 1 && rate == SPEECH_RATE)
                }
                "data" -> {
                    require(rate > 0 && channels > 0 && size > 0 && size % (2 * channels) == 0)
                    input.position(data)
                    val pcm = input.asShortBuffer()
                    val frames = size / (2 * channels)
                    val count = frames * SPEECH_RATE.toLong() / rate
                    require(count in 1..1_599_978)
                    if (channels == 1 && rate == SPEECH_RATE) return ShortArray(frames).also { pcm.get(it) }
                    fun sample(frame: Int): Int {
                        val offset = frame * channels
                        return if (channels == 1) pcm[offset].toInt() else (pcm[offset].toInt() + pcm[offset + 1]) / 2
                    }
                    return ShortArray(count.toInt()) { index ->
                        val position = index * rate.toLong()
                        val left = (position / SPEECH_RATE).toInt()
                        val right = minOf(left + 1, frames - 1)
                        val mix = (position % SPEECH_RATE).toInt()
                        ((sample(left) * (SPEECH_RATE - mix) + sample(right) * mix) / SPEECH_RATE).toShort()
                    }
                }
            }
            position = data + size + size % 2
        }
        throw IllegalArgumentException("WAV audio data is missing")
    }

    private fun tag(bytes: ByteArray, offset: Int) = String(bytes, offset, 4, Charsets.US_ASCII)
}

internal data class VisemeCue(val offsetMs: Long, val id: Int)
internal data class WordCue(val offsetMs: Long, val durationMs: Long)
internal data class SpeechAudio(val pcm: ShortArray, val visemes: List<VisemeCue>, val words: List<WordCue>)

internal data class Mouth(val opening: Float, val roundness: Float = 0f) {
    companion object { val Closed = Mouth(0f) }
}

internal class MouthTimeline(audio: SpeechAudio) {
    private val frameCount = audio.pcm.size
    private val window = SPEECH_RATE / 50  // 20 ms
    private val envelope = FloatArray((frameCount + window - 1) / window) { index ->
        val start = index * window
        val end = minOf(start + window, frameCount)
        var energy = 0.0
        for (frame in start until end) {
            val value = audio.pcm[frame] / 32768.0
            energy += value * value
        }
        sqrt(energy / (end - start)).toFloat()
    }
    private val peak = (envelope.maxOrNull() ?: 0f).coerceAtLeast(.035f)
    private val cues = audio.visemes.filter { it.id in 0..21 && it.offsetMs in 0..(frameCount * 1000L / SPEECH_RATE) }
        .sortedBy { it.offsetMs }.takeIf { events -> events.any { it.id != 0 } }.orEmpty()

    fun atFrame(frame: Int): Mouth {
        if (frame !in 0 until frameCount) return Mouth.Closed
        val index = frame / window
        val rms = envelope[index]
        if (rms < .008f) return Mouth.Closed
        if (cues.isEmpty()) {
            val prior = if (index > 0) envelope[index - 1] else rms
            val level = ((.72f * rms + .28f * prior) / peak).coerceIn(0f, 1f)
            return Mouth(if (level < .25f) .22f else if (level < .53f) .46f else .83f)
        }

        val position = frame * 1000L / SPEECH_RATE
        val search = cues.binarySearchBy(position) { it.offsetMs }
        val cueIndex = if (search >= 0) search else -search - 2
        if (cueIndex < 0) return Mouth.Closed
        val cue = cues[cueIndex]
        val current = shape(cue.id)
        if (cue.id == 0 || cueIndex == 0) return current
        val previous = shape(cues[cueIndex - 1].id)
        val fraction = ((position - cue.offsetMs) / 28f).coerceIn(0f, 1f)
        return Mouth(
            previous.opening + (current.opening - previous.opening) * fraction,
            previous.roundness + (current.roundness - previous.roundness) * fraction,
        )
    }

    private fun shape(id: Int): Mouth = when (id) {
        0, 21 -> Mouth.Closed
        2, 4 -> Mouth(.86f, .15f)
        3, 7, 8 -> Mouth(.66f, 1f)
        1, 5, 6, 9, 10, 11 -> Mouth(.56f, .18f)
        17, 18 -> Mouth(.27f, .35f)
        else -> Mouth(.38f, .05f)
    }
}
