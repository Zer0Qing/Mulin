package io.zer0.muse.asr.local

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

internal data class RecordingPcmSegment(
    val startUs: Long,
    val endUs: Long,
    val samples: ShortArray,
    val sampleRate: Int,
)

internal class RecordingSpeechSegments(
    private val sampleRate: Int,
    private val originUs: Long,
) {
    private val frameLength = sampleRate / 50
    private val buffer = ShortArray(frameLength * MAX_FRAMES)
    private var written = 0
    private var processed = 0
    private var consumed = 0L
    private var speechStart = -1
    private var speechEnd = 0
    private var speechFrames = 0

    val nextSampleUs: Long get() = originUs + (consumed + written) * 1_000_000L / sampleRate

    suspend fun push(samples: ShortArray, emit: suspend (RecordingPcmSegment) -> Unit) {
        var offset = 0
        while (offset < samples.size) {
            val length = minOf(samples.size - offset, processed + frameLength - written)
            samples.copyInto(buffer, written, offset, offset + length)
            offset += length
            written += length
            if (written < processed + frameLength) continue

            detectFrame(written)
            if (written == buffer.size || (speechStart >= 0 && written - speechEnd >= frameLength * SILENCE_FRAMES)) {
                finish(emit)
            } else if (speechStart < 0 && written >= frameLength * SILENCE_FRAMES) {
                discardLeadingSilence()
            }
        }
    }

    suspend fun finish(emit: suspend (RecordingPcmSegment) -> Unit) {
        if (processed < written) detectFrame(written)
        if (speechStart >= 0 && speechFrames >= MIN_SPEECH_FRAMES) {
            val start = (speechStart - frameLength * PRE_ROLL_FRAMES).coerceAtLeast(0)
            val end = (speechEnd + frameLength * POST_ROLL_FRAMES).coerceAtMost(written)
            emit(
                RecordingPcmSegment(
                    originUs + (consumed + start) * 1_000_000L / sampleRate,
                    originUs + (consumed + end) * 1_000_000L / sampleRate,
                    buffer.copyOfRange(start, end),
                    sampleRate,
                ),
            )
        }
        consumed += written
        written = 0
        processed = 0
        speechStart = -1
        speechEnd = 0
        speechFrames = 0
    }

    private fun detectFrame(end: Int) {
        var power = 0L
        for (index in processed until end) {
            val sample = buffer[index].toLong()
            power += sample * sample
        }
        if (power >= (end - processed) * MIN_VOICE_POWER) {
            if (speechStart < 0) speechStart = processed
            speechEnd = end
            speechFrames++
        }
        processed = end
    }

    private fun discardLeadingSilence() {
        val keepFrom = written - frameLength * PRE_ROLL_FRAMES
        buffer.copyInto(buffer, 0, keepFrom, written)
        consumed += keepFrom
        written -= keepFrom
        processed = written
    }

    companion object {
        private const val MAX_FRAMES = 1000
        private const val SILENCE_FRAMES = 25
        private const val PRE_ROLL_FRAMES = 5
        private const val POST_ROLL_FRAMES = 8
        private const val MIN_SPEECH_FRAMES = 8
        private const val MIN_VOICE_POWER = 180L * 180
    }
}

internal fun RecordingPcmSegment.resample(targetRate: Int): ShortArray {
    if (sampleRate == targetRate || samples.isEmpty()) return samples
    val scale = sampleRate.toDouble() / targetRate
    val length = ceil(samples.size / scale).toInt()
    return ShortArray(length) { index ->
        val position = (index * scale).coerceAtMost(samples.lastIndex.toDouble())
        val first = floor(position).toInt()
        if (scale > 1.0) {
            val end = (position + scale).toInt().coerceIn(first + 1, samples.size)
            var sum = 0
            for (sample in first until end) sum += samples[sample]
            (sum / (end - first)).toShort()
        } else {
            val second = minOf(first + 1, samples.lastIndex)
            (samples[first] + (samples[second] - samples[first]) * (position - first)).roundToInt().toShort()
        }
    }
}
