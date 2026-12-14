package io.zer0.muse.automation.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualDisplayTapMappingTest {
    @Test
    fun downsampledImageMapsToLogicalDisplayCoordinates() {
        assertEquals(
            1_500 to 250,
            mapTapToDisplay(
                Offset(750f, 375f),
                Size(1_000f, 1_000f),
                displaySize = Size(2_000f, 1_000f),
                encodedSize = Size(400f, 200f),
            ),
        )
    }

    @Test
    fun tapsOutsideTheRenderedImageAreRejected() {
        val view = Size(1000f, 1000f)
        assertNull(mapTapToDisplay(Offset(500f, 249f), view, Size(2_000f, 1_000f)))
        assertNull(mapTapToDisplay(Offset(500f, 750f), view, Size(2_000f, 1_000f)))
        assertNull(mapTapToDisplay(Offset(249f, 500f), view, Size(1_000f, 2_000f)))
        assertNull(mapTapToDisplay(Offset(750f, 500f), view, Size(1_000f, 2_000f)))
        assertNull(mapTapToDisplay(Offset(10f, 10f), Size.Zero, Size(100f, 100f)))
        assertNull(mapTapToDisplay(Offset(10f, 10f), Size(100f, 100f), Size.Zero))
    }

    @Test
    fun pollingAnIdenticalCachedTimestampDoesNotExtendInputTime() {
        val capturedAt = 2_000_000_000L
        assertTrue(isPreviewFrameFresh(capturedAt, capturedAt + 1_499_000_000))
        assertFalse(isPreviewFrameFresh(capturedAt, capturedAt + 1_500_000_000))
        assertFalse(isPreviewFrameFresh(capturedAt, capturedAt - 1))
    }
}
