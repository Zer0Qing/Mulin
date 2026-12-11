package io.zer0.muse.ui.common.form

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MuseJumpRailTest {
    @Test
    fun `hold preserves the starting position and both physical endpoints stay reachable`() {
        fun fraction(y: Float, reversed: Boolean = false) =
            jumpRailFraction(y, startY = 155f, top = 20f, bottom = 200f, startFraction = 0.3f, reverseLayout = reversed)

        assertEquals(0.3f, fraction(155f), 0.0001f)
        assertEquals(0.3f, fraction(155f, reversed = true), 0.0001f)
        assertEquals(0f, fraction(-10f), 0f)
        assertEquals(1f, fraction(240f), 0f)
        assertEquals(1f, fraction(20f, reversed = true), 0f)
        assertEquals(0f, fraction(200f, reversed = true), 0f)
    }

    @Test
    fun `a prepended page preserves the same split row by key`() {
        val held = JumpRailAnchor(4, "answer:chunk", "answer")
        val previousRow = JumpRailAnchor(21, "answer:header", "answer")
        val moved = held.copy(index = 22)
        assertEquals(moved, JumpRailAnchors(listOf(previousRow, moved)).resolve(held))
    }

    @Test
    fun `a removed chunk or reply version resolves to the surviving message owner`() {
        val ordinary = JumpRailAnchor(4, "old:chunk", "group")
        val selected = JumpRailAnchor(11, "new:message", "group")
        val agent = JumpRailAnchor(5, "old-reply", "prompt")
        val prompt = JumpRailAnchor(9, "prompt")
        val replacement = JumpRailAnchor(10, "new-reply", "prompt")
        val current = JumpRailAnchors(listOf(prompt, replacement, selected))

        assertEquals(selected, current.resolve(ordinary))
        assertEquals(prompt, current.resolve(agent))
        assertNull(current.resolve(JumpRailAnchor(10, "deleted")))
    }

    @Test
    fun `gesture model locates exact boundaries and positions within a tall item`() {
        val snapshot = LinearScrollSnapshot(
            visibleItems = listOf(LinearScrollItem(0, 50), LinearScrollItem(1, 500), LinearScrollItem(2, 80)),
            totalItemsCount = 3,
            viewportSizePx = 200,
            viewportEndOffsetPx = 200,
            firstVisibleItemIndex = 1,
            firstVisibleItemScrollOffset = 250,
        )
        val model = LinearScrollModel().apply { update(snapshot) }
        assertEquals(630f, model.totalPx(snapshot), 0f)
        assertEquals(300f, model.scrolledPx(snapshot), 0f)
        assertEquals(0, model.indexAtOffset(49f))
        assertEquals(1, model.indexAtOffset(50f))
        assertEquals(1, model.indexAtOffset(500f))
        assertEquals(2, model.indexAtOffset(550f))
    }
}
