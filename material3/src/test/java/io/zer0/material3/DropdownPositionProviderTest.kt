package io.zer0.material3

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Test

class DropdownPositionProviderTest {
    private var pivot = Offset.Zero
    private val provider = DropdownPositionProvider(gap = 6, margin = 48) { pivot = it }

    @Test
    fun opensBelowTheAnchorAtTheStartEdge() {
        val position = provider.calculatePosition(
            anchorBounds = IntRect(30, 100, 130, 148),
            windowSize = IntSize(360, 640),
            layoutDirection = LayoutDirection.Ltr,
            popupContentSize = IntSize(184, 280),
        )

        assertEquals(IntOffset(30, 154), position)
        assertEquals(Offset(50f, 0f), pivot)
    }

    @Test
    fun opensAboveAndAlignsToTheAnchorInRtl() {
        val position = provider.calculatePosition(
            anchorBounds = IntRect(132, 580, 266, 620),
            windowSize = IntSize(360, 640),
            layoutDirection = LayoutDirection.Rtl,
            popupContentSize = IntSize(184, 280),
        )

        assertEquals(IntOffset(82, 294), position)
        assertEquals(Offset(117f, 280f), pivot)
    }

    @Test
    fun fitsASmallWindowAndClampsThePivotToTheMenuWhenTheAnchorIsClipped() {
        val position = provider.calculatePosition(
            anchorBounds = IntRect(-60, 30, 20, 78),
            windowSize = IntSize(160, 250),
            layoutDirection = LayoutDirection.Ltr,
            popupContentSize = IntSize(160, 250),
        )

        assertEquals(IntOffset.Zero, position)
        assertEquals(Offset(0f, 54f), pivot)
    }
}
