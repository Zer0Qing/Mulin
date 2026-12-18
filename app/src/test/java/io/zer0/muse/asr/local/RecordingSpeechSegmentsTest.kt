package io.zer0.muse.asr.local

import io.zer0.common.AppJson
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingSpeechSegmentsTest {
    @Test
    fun packetsWithUnevenSizesKeepOriginalTimesAroundSilence() = runTest {
        val events = mutableListOf<RecordingPcmSegment>()
        val segmenter = RecordingSpeechSegments(RATE, 1_260_000)
        val spoken = ShortArray(9_600) { 500 }
        val data = ShortArray(24_000) + spoken + ShortArray(12_800) + spoken
        var cursor = 0
        while (cursor < data.size) {
            val end = (cursor + 711).coerceAtMost(data.size)
            segmenter.push(data.copyOfRange(cursor, end)) { events.add(it) }
            cursor = end
        }
        segmenter.finish { events.add(it) }

        assertEquals(listOf(2_660_000L, 4_060_000L), events.map { it.startUs })
        assertEquals(listOf(3_520_000L, 4_760_000L), events.map { it.endUs })
        assertEquals(4_760_000L, segmenter.nextSampleUs)
    }

    @Test
    fun shortNoiseIsDroppedAndContinuousSpeechUsesBoundedSegments() = runTest {
        val segments = mutableListOf<RecordingPcmSegment>()
        val segmenter = RecordingSpeechSegments(RATE, 0)
        segmenter.push(ShortArray(960) { 1000 } + ShortArray(RATE)) { segments.add(it) }
        segmenter.finish { segments.add(it) }
        assertTrue(segments.isEmpty())

        segmenter.push(ShortArray(25 * RATE) { 1000 }) { segments.add(it) }
        segmenter.finish { segments.add(it) }
        assertEquals(listOf(20 * RATE, 5 * RATE), segments.map { it.samples.size })
        assertEquals(segments[0].endUs, segments[1].startUs)
    }

    @Test
    fun convertsToModelRateWithoutChangingDuration() {
        val segment = RecordingPcmSegment(3_000_000, 4_000_000, ShortArray(44_100) { 1000 }, 44_100)
        val result = segment.resample(RATE)
        assertEquals(RATE, result.size)
        assertTrue(result.all { it == 1000.toShort() })
    }

    @Test
    fun speakerLabelsRoundTripWithoutChangingTimes() {
        val line = RecordingTranscriptLine(800L, 1300L, "Bring the check-in list")
        val saved = RecordingTranscript(listOf(line)).withSpeaker(0, "  Speaker A  ")
        val encoded = AppJson.encodeToString(RecordingTranscript.serializer(), saved)
        val read = AppJson.decodeFromString(RecordingTranscript.serializer(), encoded).lines.single()

        assertEquals(line.copy(speaker = "Speaker A"), read)
        assertNull(saved.withSpeaker(0, "").lines.single().speaker)
    }

    @Test
    fun oldTranscriptsAndManualCorrectionsRemainReadable() {
        val oldJson = """{"lines":[{"startMs":800,"endMs":1300,"text":"Hello","speaker":"Jane"}]}"""
        val oldTranscript = AppJson.decodeFromString(RecordingTranscript.serializer(), oldJson)
        assertEquals("Jane", oldTranscript.lines.single().speaker)
        assertNull(oldTranscript.lines.single().speakerGroup)

        val audioLine = oldTranscript.lines.single().copy(speaker = null, speakerGroup = 2)
        val automatic = RecordingTranscript(listOf(audioLine))
        val restored = AppJson.decodeFromString(
            RecordingTranscript.serializer(),
            AppJson.encodeToString(RecordingTranscript.serializer(), automatic),
        )
        assertEquals(2, restored.lines.single().speakerGroup)
        assertEquals(audioLine.copy(speaker = "Jane", speakerGroup = null), restored.withSpeaker(0, "Jane").lines.single())
        assertEquals(audioLine.copy(speakerGroup = null), restored.withSpeaker(0, "").lines.single())
    }

    private companion object {
        const val RATE = 16_000
    }
}
