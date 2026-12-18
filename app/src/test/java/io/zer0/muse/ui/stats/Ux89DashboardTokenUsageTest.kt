package io.zer0.muse.ui.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Ux89DashboardTokenUsageTest {
    @Test
    fun providerRecordsAndSavedRepliesRemainSeparate() {
        val usage = SettingsDashboardTokenUsage.fromRecords(2, 3_000_000_000L, 25, 40)
        assertEquals(3_000_000_025L, usage.reported)
        assertEquals(20L, usage.estimatedReply)
    }

    @Test
    fun oldChatsWithNoProviderRecordsShowOnlyTheEstimate() {
        val usage = SettingsDashboardTokenUsage.fromRecords(0, 0, 0, 13)
        assertNull(usage.reported)
        assertEquals(6L, usage.estimatedReply)
    }

    @Test
    fun providerRecordsCanExistWithoutSavedReplies() {
        val usage = SettingsDashboardTokenUsage.fromRecords(1, 0, 30, 0)
        assertEquals(30L, usage.reported)
        assertNull(usage.estimatedReply)
    }

    @Test
    fun absenceIsDifferentFromAnEstimateRoundedToZero() {
        val empty = SettingsDashboardTokenUsage.fromRecords(0, 0, 0, 0)
        val oneCharacter = SettingsDashboardTokenUsage.fromRecords(0, 0, 0, 1)
        assertNull(empty.reported)
        assertNull(empty.estimatedReply)
        assertEquals(0L, oneCharacter.estimatedReply)
    }
}
