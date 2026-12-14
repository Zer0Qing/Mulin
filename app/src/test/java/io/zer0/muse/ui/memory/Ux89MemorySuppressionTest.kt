package io.zer0.muse.ui.memory

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ux89MemorySuppressionTest {
    private val memory = MemoryItem(id = "7", title = "Coffee", content = "Likes coffee", source = "Fact")

    @Test
    fun lowScoreMarkerStillAppliesAtNormalAndImportantLevels() {
        assertTrue(memory.copy(suppressed = true).status.suppressed)
        assertTrue(memory.copy(suppressed = true, importance = 1).status.suppressed)
    }

    @Test
    fun missingOrClearedMarkerHasNoSuppressionStatus() {
        assertFalse(memory.status.suppressed)
        assertFalse(memory.copy(suppressed = true).copy(suppressed = false).status.suppressed)
    }

    @Test
    fun pinnedMemoryCanBeRecalledBeforeMarkerIsCleared() {
        val pinned = memory.copy(suppressed = true, pinnedAt = "2026-12-03T00:00:00Z")

        assertFalse(pinned.status.suppressed)
        assertFalse(pinned.status.isInactive)
        assertTrue(pinned.copy(pinnedAt = null).status.suppressed)
    }

    @Test
    fun criticalMemoryCanBeRecalledBeforeMarkerIsCleared() {
        val critical = memory.copy(suppressed = true, importance = 2)

        assertFalse(critical.status.suppressed)
        assertTrue(critical.copy(importance = 1).status.suppressed)
    }

    @Test
    fun recallExemptionDoesNotClearOtherInactiveStates() {
        val status = memory.copy(suppressed = true, importance = 2, superseded = true, mergedIntoId = 42L).status

        assertFalse(status.suppressed)
        assertTrue(status.superseded)
        assertTrue(status.merged)
        assertTrue(status.isInactive)
    }
}
