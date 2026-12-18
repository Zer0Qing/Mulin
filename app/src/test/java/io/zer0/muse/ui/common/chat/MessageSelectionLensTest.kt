package io.zer0.muse.ui.common.chat

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

class MessageSelectionLensTest {
    private val window = IntSize(360, 640)
    private val lens = IntSize(112, 72)

    @Test fun tracksFingerAboveTheSelectedLine() {
        assertEquals(IntOffset(124, 150), selectionLensPosition(IntOffset(180, 250), window, lens, 28))
        assertEquals(IntOffset(154, 165), selectionLensPosition(IntOffset(210, 265), window, lens, 28))
    }

    @Test fun firstLineMovesBelowAndLastLineStaysAbove() {
        assertEquals(IntOffset(0, 44), selectionLensPosition(IntOffset(1, 16), window, lens, 28))
        assertEquals(IntOffset(248, 539), selectionLensPosition(IntOffset(359, 639), window, lens, 28))
    }

    @Test fun shortWindowKeepsTheLensInsideItsEdges() {
        assertEquals(IntOffset(8, 8), selectionLensPosition(IntOffset(118, 22), IntSize(120, 80), lens, 28))
    }
}
