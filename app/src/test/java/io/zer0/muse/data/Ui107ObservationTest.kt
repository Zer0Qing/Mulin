package io.zer0.muse.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Ui107ObservationTest {
    @Test
    fun observationRequiresBothViewsOfOneXPost() {
        assertTrue(matchesUi107Observation("同一条 X 帖子在搜索和主页是否可见？"))
        assertTrue(matchesUi107Observation("Check search results and the profile for https://x.com/example/status/1234567890123456789"))
        assertFalse(matchesUi107Observation("Check search results and the profile for this post"))
        assertFalse(matchesUi107Observation("Check X search results for this post"))
        assertFalse(matchesUi107Observation("Check X search and profile for https://x.com/a/status/1 and https://x.com/b/status/2"))
    }

    @Test
    fun readingSurvivesPlacementChangesAndSeparatesSourceScopes() {
        val source = BriefingSource("session", "message", "space", "digest")
        val entry = DailyBriefingRecord("2026-12-14", "", assistantId = "assistant", source = source, topicId = "topic")
        val key = entry.ui107ObservationKey()
        assertEquals(key, entry.copy(slotKey = "daily", read = true, placement = BriefingPlacement.ARCHIVED).ui107ObservationKey())
        assertNotEquals(key, entry.copy(topicId = "other-topic").ui107ObservationKey())
        assertNotEquals(key, entry.copy(assistantId = "other-assistant").ui107ObservationKey())
        assertNotEquals(key, entry.copy(source = source.copy(sessionId = "other-session")).ui107ObservationKey())
        assertNotEquals(key, entry.copy(source = source.copy(spaceId = "other-space")).ui107ObservationKey())
        assertNotEquals(key, entry.copy(source = source.copy(contentDigest = "changed")).ui107ObservationKey())
    }
}
