package io.zer0.muse.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PinnedPlacementTest {
    private val ids = listOf("a", "b", "c")
    private val measured = mapOf(0 to 40, 1 to 100, 2 to 70)

    @Test fun holdsSlowSaveUntilSourceCatchesUpAndRejectsOnce() {
        val pins = PinnedPlacement {}
        pins.begin("a", ids, measured)
        pins.drag("a", 86f)
        val saves = mutableListOf<List<String>>()
        pins.finish("a", false) { saves += it }
        pins.finish("a", false) { saves += it }
        assertEquals(listOf(listOf("b", "a", "c")), saves)
        assertEquals(-14f, pins.offset("a"), 0f)
        pins.observe(ids)
        assertEquals(saves.single(), pins.preview)
        pins.reject(saves.single())
        assertNull(pins.preview)
    }

    @Test fun reversalAndCancelDoNotWriteOrSnap() {
        val pins = PinnedPlacement {}
        pins.begin("c", ids, measured)
        pins.drag("c", -139f)
        pins.drag("c", 60f)
        assertEquals(listOf("a", "c", "b"), pins.preview)
        pins.finish("c", true) { error("cancelled") }
        assertNull(pins.preview)
        assertEquals(-79f, pins.offset("c"), 0f)
    }

    @Test fun sourceLossInvalidatesGestureAndSuccessKeepsResidual() {
        val pins = PinnedPlacement {}
        pins.begin("a", ids, measured)
        pins.drag("a", 92f)
        pins.observe(ids.drop(1))
        pins.finish("a", false) { error("stale") }
        assertNull(pins.dragged)
        pins.begin("a", ids, measured)
        pins.drag("a", 92f)
        pins.finish("a", false, pins::observe)
        assertNull(pins.preview)
        assertEquals(-8f, pins.offset("a"), 0f)
    }

    @Test fun accessiblePreviewAndRejectionUseTheSamePendingOrder() {
        val pins = PinnedPlacement {}
        val writes = mutableListOf<List<String>>()
        assertEquals(true, pins.move(ids, 1, 2) { writes += it })
        assertEquals(listOf("a", "c", "b"), pins.preview)
        assertEquals(false, pins.move(ids, 2, 1) { writes += it })
        pins.reject(writes.single())
        assertNull(pins.preview)
    }

    @Test fun aResizedNeighbourUsesItsNewMidpoint() {
        val pins = PinnedPlacement {}
        pins.begin("a", ids, measured)
        pins.resize("b", 180)
        pins.drag("a", 70f)
        assertNull(pins.preview)
        pins.drag("a", 21f)
        assertEquals(listOf("b", "a", "c"), pins.preview)
    }
}
