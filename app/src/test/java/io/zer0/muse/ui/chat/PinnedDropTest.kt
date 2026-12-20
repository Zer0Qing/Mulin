package io.zer0.muse.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class PinnedDropTest {
    private val heights = mapOf(0 to 42, 1 to 128, 2 to 65, 3 to 51)

    @Test fun downwardUsesEachMidpointAndReversesFromTheFinger() {
        assertEquals(PinnedDrop(0, 0), pinnedDrop(0, 63f, heights))
        assertEquals(PinnedDrop(1, 128), pinnedDrop(0, 64f, heights))
        assertEquals(PinnedDrop(2, 193), pinnedDrop(0, 161f, heights))
        assertEquals(PinnedDrop(1, 128), pinnedDrop(0, 160f, heights))
        assertEquals(PinnedDrop(0, 0), pinnedDrop(0, 0f, heights))
    }

    @Test fun upwardStopsAtLastMeasuredBoundary() {
        assertEquals(PinnedDrop(2, -65), pinnedDrop(3, -35f, heights))
        assertEquals(PinnedDrop(1, -193), pinnedDrop(3, -900f, heights - 0))
        assertEquals(PinnedDrop(3, 0), pinnedDrop(3, 900f, heights))
    }

    @Test fun orderIsAPreviewAndLeavesTheSourceUntouched() {
        val ids = listOf("a", "b", "c")
        assertEquals(listOf("c", "a", "b"), ids.movingPin(2, 0))
        assertEquals(listOf("a", "b", "c"), ids)
        assertEquals(ids, ids.movingPin(0, -1))
    }
}
