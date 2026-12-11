package io.zer0.muse.ui.common.media

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

class ImagePreviewPanLimitsTest {
    private val portraitViewport = IntSize(360, 640)

    @Test
    fun aWideImageCanOnlyPanAlongItsOverflowingAxis() {
        val limits = imagePreviewPanLimits(portraitViewport, IntSize(1600, 400), 2.5f)
        assertEquals(270f, limits.x, 0.01f)
        assertEquals(0f, limits.y, 0.01f)
    }

    @Test
    fun aTallImageStaysCenteredHorizontallyUntilItFillsTheViewport() {
        val limits = imagePreviewPanLimits(portraitViewport, IntSize(400, 1600), 2.0f)
        assertEquals(0f, limits.x, 0.01f)
        assertEquals(320f, limits.y, 0.01f)
    }

    @Test
    fun unmeasuredOrUnzoomedImagesCannotPan() {
        assertEquals(Offset.Zero, imagePreviewPanLimits(IntSize.Zero, IntSize(400, 1600), 3f))
        assertEquals(Offset.Zero, imagePreviewPanLimits(portraitViewport, IntSize(400, 1600), 1f))
        assertEquals(Offset(180f, 320f), imagePreviewPanLimits(portraitViewport, IntSize.Zero, 2f))
    }
}
