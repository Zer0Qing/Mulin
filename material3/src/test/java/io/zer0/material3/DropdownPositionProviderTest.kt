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

    private fun position(
        anchor: IntRect,
        pressX: Float?,
        direction: LayoutDirection = LayoutDirection.Ltr,
        window: IntSize = IntSize(400, 640),
        menu: IntSize = IntSize(184, 160),
    ): IntOffset {
        val placement = DropdownPositionProvider(gap = 6, margin = 48, sideMargin = 8, pressX = pressX) { pivot = it }
        return placement.calculatePosition(anchor, window, direction, menu)
    }

    @Test
    fun tapsOnOneWideRowUsePhysicalEdgesAndScaleFromTheDownPoint() {
        val anchor = IntRect(16, 100, 384, 148)
        for (direction in listOf(LayoutDirection.Ltr, LayoutDirection.Rtl)) {
            assertEquals(IntOffset(16, 154), position(anchor, 40.5f, direction))
            assertEquals(Offset(24.5f, 0f), pivot)
            assertEquals(IntOffset(200, 154), position(anchor, 359f, direction))
            assertEquals(Offset(159f, 0f), pivot)
            assertEquals(IntOffset(200, 154), position(anchor, 200f, direction))
            assertEquals(Offset.Zero, pivot)
        }
    }

    @Test
    fun narrowLandscapeTriggersUseTheWindowHalfEvenWhenTappedOnTheirInnerEnd() {
        val window = IntSize(900, 400)
        val right = IntRect(600, 320, 690, 368)
        assertEquals(IntOffset(506, 154), position(right, 605f, window = window))
        assertEquals(Offset(99f, 160f), pivot)
        val left = IntRect(210, 60, 300, 108)
        assertEquals(IntOffset(210, 114), position(left, 295f, LayoutDirection.Rtl, window))
        assertEquals(Offset(85f, 0f), pivot)
    }

    @Test
    fun noPointerUsesTheAnchorCenterAndLayoutStartForACenteredAnchor() {
        val centered = IntRect(16, 100, 384, 148)
        assertEquals(IntOffset(16, 154), position(centered, null))
        assertEquals(IntOffset(200, 154), position(centered, null, LayoutDirection.Rtl))
        assertEquals(IntOffset(176, 154), position(IntRect(310, 100, 360, 148), null))
        assertEquals(Offset(159f, 0f), pivot)
        assertEquals(IntOffset(40, 154), position(IntRect(40, 100, 90, 148), null, LayoutDirection.Rtl))
    }

    @Test
    fun edgeInsetsShrinkForWideMenusAndKeepTheOriginInsideThePopup() {
        val fullWidth = IntRect(0, 100, 400, 148)
        assertEquals(IntOffset(8, 154), position(fullWidth, 1f))
        assertEquals(Offset.Zero, pivot)
        assertEquals(IntOffset(208, 154), position(fullWidth, 399f))
        assertEquals(Offset(184f, 0f), pivot)
        assertEquals(IntOffset(3, 154), position(fullWidth, 399f, menu = IntSize(394, 160)))
        assertEquals(Offset(394f, 0f), pivot)
    }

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
