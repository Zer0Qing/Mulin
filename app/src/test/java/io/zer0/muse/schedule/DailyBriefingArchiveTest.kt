package io.zer0.muse.schedule

import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.data.briefingOrder
import io.zer0.muse.data.legacyBriefing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime

class DailyBriefingArchiveTest {
    @Test
    fun midnightSortsByItsActualSlotWithinPreviousDay() {
        val date = "2026-12-10"
        val evening = DailyBriefingRecord(date, "Evening recap", "2026-12-10#2100")
        val midnight = DailyBriefingRecord(date, "Midnight recap", "2026-12-11#0000")
        val morning = DailyBriefingRecord("2026-12-11", "Morning recap", "2026-12-11#0900")
        val legacy = requireNotNull(legacyBriefing(date, "Old entry"))
        assertEquals(listOf(morning, midnight, evening, legacy), listOf(legacy, evening, morning, midnight).sortedWith(briefingOrder))
        assertEquals(LocalTime.MIDNIGHT, midnight.time())
        assertNull(legacy.time())
        assertTrue(legacy.read)
        assertNull(legacyBriefing(date, ""))
    }

    @Test
    fun continuationIdentityKeepsRecapAndAssistantSeparate() {
        val entry = DailyBriefingRecord("2026-12-10", "Original", "2026-12-10#2100")
        val sessionId = entry.continuationId("bot-a")
        assertEquals(sessionId, entry.copy(read = true).continuationId("bot-a"))
        assertNotEquals(sessionId, entry.continuationId("bot-b"))
        assertNotEquals(sessionId, entry.copy(slotKey = "2026-12-10#0900").continuationId("bot-a"))
    }
}
