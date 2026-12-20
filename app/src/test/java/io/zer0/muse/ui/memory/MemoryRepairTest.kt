package io.zer0.muse.ui.memory

import io.zer0.memory.ai.MemoryEdgeBuilder.Trigger
import io.zer0.memory.fact.FactStore
import io.zer0.muse.data.EdgeBuildFrequency
import io.zer0.muse.data.backfillComplete
import io.zer0.muse.data.milestone.MilestoneEntity
import io.zer0.muse.shouldBuildSessionEdges
import io.zer0.muse.ui.screen.MemoryResetResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [33])
class MemoryRepairTest {
    @Test
    fun switchingScopeKeepsQueryButDropsActionableRows() {
        val old = MemoryItem("1", "old", "stale", source = "Fact", scope = "a", spaceId = "work")
        val previous = MemoryUiState(
            isLoading = false,
            query = "same",
            factItems = listOf(old),
            searchResults = listOf(old),
            summaryItems = listOf(old.copy(source = "Summary")),
            compiledMarkdown = "old",
        )
        val next = previous.withoutPreviousSelection()
        assertEquals("same", next.query)
        assertTrue(next.searchResults.isEmpty() && next.factItems.isEmpty())
        assertTrue(next.summaryItems.isEmpty() && next.compiledMarkdown.isBlank())
        assertTrue(next.isLoading)
        assertFalse(previous.copy(searchFailed = true).withoutPreviousSelection().searchFailed)
    }

    @Test
    fun duplicatePinsAreLimitedToOneOwnerAndSpace() {
        val old = FactStore.Fact(id = 1, fact = "same", pinnedAt = "2026-01-01")
        val rows = listOf(
            old,
            old.copy(id = 2, pinnedAt = "2026-02-01"),
            old.copy(scope = "other"),
            old.copy(spaceId = "personal"),
            old.copy(id = 3, pinnedAt = null),
        )
        assertEquals(listOf(old), duplicateFactPins(rows))
    }

    @Test
    fun onlySessionEndFrequencyMayScheduleBackgroundEdges() {
        for (trigger in Trigger.entries) {
            assertFalse(shouldBuildSessionEdges(EdgeBuildFrequency.MANUAL, trigger))
            assertFalse(shouldBuildSessionEdges(EdgeBuildFrequency.ON_OPEN, trigger))
            assertEquals(
                trigger == Trigger.CHAT_SESSION_END || trigger == Trigger.BOT_SESSION_END,
                shouldBuildSessionEdges(EdgeBuildFrequency.SESSION_END, trigger),
            )
        }
    }

    @Test
    fun timelineCanContainOnlyVisibleMilestones() {
        val row = MilestoneEntity(id = 3, type = "manual", conditionType = "custom", title = "Day", message = "One", assistantId = "a")
        val rows = listOf(row, row.copy(id = 4, dismissedAt = 1L), row.copy(id = 5, assistantId = "b"))
        val items = timelineMilestones(rows, "a", "default")
        assertEquals("Milestone", items.single().source)
        assertEquals("3", items.single().id)
        assertTrue(timelineMilestones(rows, "a", "other").isEmpty())
    }

    @Test
    fun partialResetContinuesWithoutReportingSuccess() = runBlocking {
        val result = MemoryResetResult()
        var ran = false
        result.attempt { error("disk") }
        result.attempt { ran = true }
        assertTrue(ran)
        assertFalse(result.complete)
        val cancelled = runCatching { result.attempt { throw kotlinx.coroutines.CancellationException() } }
        assertTrue(cancelled.exceptionOrNull() is kotlinx.coroutines.CancellationException)
    }

    @Test
    fun failedInterruptedOrRevokedMigrationStaysRetryable() {
        assertFalse(backfillComplete(2, 2, 1, true))
        assertFalse(backfillComplete(1, 2, 0, true))
        assertFalse(backfillComplete(2, 2, 0, false))
        assertTrue(backfillComplete(2, 2, 0, true))
    }
}
