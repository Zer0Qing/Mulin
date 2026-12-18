package io.zer0.muse.ui.common

import io.zer0.muse.data.DailyBriefingRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DailyBriefingModeEntriesTest {
    private val newest = DailyBriefingRecord("2026-12-14", "First recap", feedKey = "newest")
    private val included = DailyBriefingRecord("2026-12-14", "Second recap", feedKey = "included")
    private val feedOnly = DailyBriefingRecord("2026-12-14", "Additional recap", feedKey = "feed-only")
    private val older = DailyBriefingRecord("2026-12-12", "Older recap", feedKey = "older")
    private val modes = BriefingModeEntries(listOf(newest, included, feedOnly, older), listOf(newest, included, older))

    @Test
    fun exactStoriesAndDateHeadingsMapToTheSameEdition() {
        assertEquals(included.id, modes.paperForFeedKey(included.id))
        assertEquals(newest.id, modes.paperForFeedKey(briefingFeedDateKey(newest.date)))
        assertEquals(older.id, modes.paperForFeedKey(briefingFeedDateKey(older.date)))
    }

    @Test
    fun anUnlistedStoryMapsToItsDateWhileNonStoryRowsKeepTheExistingSelection() {
        assertEquals(newest.id, modes.paperForFeedKey(feedOnly.id))
        assertEquals(older.id, modes.paperForFeedKey(briefingFeedDateKey("2026-12-13")))
        assertNull(modes.paperForFeedKey("public-updates"))
        assertNull(BriefingModeEntries(emptyList(), emptyList()).paperForFeedKey(feedOnly.id))
    }

    @Test
    fun feedPositionsAccountForHeadersAndKeepTheHeadingOfTheFirstStory() {
        assertEquals(0, modes.feedIndexForPaper(newest.id))
        assertEquals(2, modes.feedIndexForPaper(included.id))
        assertEquals(4, modes.feedIndexForPaper(older.id))
        assertNull(modes.feedIndexForPaper(feedOnly.id))
    }
}
