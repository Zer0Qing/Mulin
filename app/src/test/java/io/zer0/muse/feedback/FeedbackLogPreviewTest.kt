package io.zer0.muse.feedback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedbackLogPreviewTest {
    @Test
    fun almostOneMiBRemainsAvailableThroughTheFinalChunk() {
        val line = "2026-12-15T00:00:00Z WARN [other] error=unknown stack=no\n"
        val ending = "END-OF-FIXTURE"
        val log = line.repeat((1_048_576 - ending.length) / line.length) + ending
        val chunks = feedbackLogPreviewChunks(log)
        assertTrue(log.encodeToByteArray().size > 1_048_000)
        assertTrue(chunks.all { it.length <= FEEDBACK_LOG_CHUNK_CHARS })
        assertTrue(chunks.last().endsWith(ending))
        assertEquals(log, chunks.joinToString(""))
    }

    @Test
    fun veryLongLinesAreBoundedWithoutBreakingUnicode() {
        val log = "a".repeat(FEEDBACK_LOG_CHUNK_CHARS - 1) + "🧪" + "b".repeat(5000) + "\n"
        val chunks = feedbackLogPreviewChunks(log)
        assertTrue(chunks.all { it.length <= FEEDBACK_LOG_CHUNK_CHARS })
        assertEquals(FEEDBACK_LOG_CHUNK_CHARS - 1, chunks.first().length)
        assertTrue(chunks[1].startsWith("🧪"))
        assertEquals(log, chunks.joinToString(""))
    }
}
