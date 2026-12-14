package io.zer0.muse.schedule

import io.zer0.muse.data.BriefingFilter
import io.zer0.muse.data.BriefingImageRef
import io.zer0.muse.data.BriefingPlacement
import io.zer0.muse.data.BriefingSource
import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.data.briefingDayOrder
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

    @Test
    fun sourcesAndPicturesLeadContentAndFollowUpsStayTogether() {
        val first = DailyBriefingRecord("2026-12-10", "", "2026-12-10#0900")
        val sourced = first.copy(slotKey = "2026-12-10#1200", source = BriefingSource("s", "m", "default", "body"))
        val pictured = sourced.copy(slotKey = "2026-12-10#1500", image = BriefingImageRef(0, "image"))
        val todo = sourced.copy(slotKey = "2026-12-10#2100", followUpId = "follow-up")
        assertEquals(listOf(pictured, sourced, first, todo), listOf(todo, first, sourced, pictured).briefingDayOrder())
    }

    @Test
    fun newlyViewedItemStaysInTheOpenUnreadListUntilTheFilterChanges() {
        val entry = DailyBriefingRecord("2026-12-10", "content", read = true)
        val archived = entry.copy(placement = BriefingPlacement.ARCHIVED)
        val hidden = entry.copy(placement = BriefingPlacement.HIDDEN)
        assertTrue(BriefingFilter.UNREAD.includes(entry, setOf(entry.id)))
        assertTrue(!BriefingFilter.UNREAD.includes(entry, emptySet()))
        assertTrue(!BriefingFilter.UNREAD.includes(archived, setOf(entry.id)))
        assertTrue(BriefingFilter.ARCHIVE.includes(archived, emptySet()))
        assertTrue(BriefingFilter.HIDDEN.includes(hidden, emptySet()))
    }
}
