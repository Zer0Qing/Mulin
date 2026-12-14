package io.zer0.muse.ui.navigation

import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Test

class MusePageMotionTest {
    @Test
    fun motionUsesTheSameEdgesOnEnterAndReturn() {
        assertEquals(400, pageOffset(400, LayoutDirection.Ltr, foreground = true))
        assertEquals(-100, pageOffset(400, LayoutDirection.Ltr, foreground = false))
        assertEquals(-400, pageOffset(400, LayoutDirection.Rtl, foreground = true))
        assertEquals(100, pageOffset(400, LayoutDirection.Rtl, foreground = false))
    }

    @Test
    fun motionWithAnUnmeasuredPageHasNoOffset() {
        assertEquals(0, pageOffset(0, LayoutDirection.Ltr, foreground = true))
        assertEquals(0, pageOffset(0, LayoutDirection.Rtl, foreground = false))
    }
}
