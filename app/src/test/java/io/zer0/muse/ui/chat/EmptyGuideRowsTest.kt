package io.zer0.muse.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class EmptyGuideRowsTest {
    @Test
    fun reversingKeyboardUsesCurrentSpaceIncludingExactBoundaries() {
        val heights = listOf(300, 212, 211, 124, 123, 48, 47, 0, 48, 124, 211, 212, 123, 300)
        assertEquals(
            listOf(3, 3, 2, 2, 1, 1, 0, 0, 1, 2, 2, 3, 1, 3),
            heights.map { emptyGuideRows(it, avatar = 72, opening = 60, memory = 48, gap = 16) },
        )
    }

    @Test
    fun largerTextReservesTheActualSwitchHeightFirst() {
        assertEquals(1, emptyGuideRows(200, avatar = 72, opening = 136, memory = 72, gap = 16))
    }
}
