package io.zer0.muse.workspace

import io.zer0.common.AppJson
import org.junit.Assert.assertEquals
import org.junit.Test

class WorkspaceAudioReadingTest {
    @Test
    fun resumesAtTheSavedPositionUnlessATimestampWasExplicitlyOpened() {
        val reading = WorkspaceAudioReading().savePosition(80_000, 120_000, completed = false)
        assertEquals(80_000L, reading.startAt(120_000))
        assertEquals(16_000L, reading.startAt(120_000, explicitTimeMs = 16_000L))
        assertEquals(0L, reading.startAt(120_000, explicitTimeMs = 0L))
        assertEquals(0L, reading.startAt(70_000))
        assertEquals(0L, reading.savePosition(120_000, 120_000, completed = true).startAt(120_000))
    }

    @Test
    fun editsChaptersInTimeOrderWithoutResettingPlaybackProgress() {
        val state = WorkspaceAudioReading(positionMs = 81_000L)
            .changeChapter(60_000, "Leaving")
            .changeChapter(10_000, "Introduction")
            .changeChapter(60_000, "Preparation")
        assertEquals(listOf(AudioChapter(10_000, "Introduction"), AudioChapter(60_000, "Preparation")), state.chapters)

        val afterRemoval = state.changeChapter(10_000, null)
        assertEquals(listOf(AudioChapter(60_000, "Preparation")), afterRemoval.chapters)
        assertEquals(81_000L, afterRemoval.positionMs)
        val encoded = AppJson.encodeToString(WorkspaceAudioReading.serializer(), afterRemoval)
        assertEquals(afterRemoval, AppJson.decodeFromString(WorkspaceAudioReading.serializer(), encoded))
    }
}
