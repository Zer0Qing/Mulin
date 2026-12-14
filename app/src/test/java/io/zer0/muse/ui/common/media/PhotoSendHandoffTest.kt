package io.zer0.muse.ui.common.media

import io.zer0.muse.ui.theme.MuseAnimation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoSendHandoffTest {
    @Test
    fun slotsStartInSelectionOrderAndSettleWithinOneBoundedFlight() {
        fun fraction(millis: Int, index: Int): Float = photoHandoffFraction(millis.toFloat() / PHOTO_HANDOFF_DURATION_MS, index)

        assertEquals(3, PHOTO_HANDOFF_LIMIT)
        assertEquals(320, PHOTO_HANDOFF_DURATION_MS)
        listOf(0, 30, 60).forEachIndexed { index, start ->
            val end = start + MuseAnimation.CONTENT_ENTER_MS
            assertEquals(0f, fraction(start, index), 0.0001f)
            assertTrue(fraction(start + 1, index) > 0f)
            assertTrue(fraction(end - 20, index) < 1f)
            assertEquals(1f, fraction(end, index), 0.0001f)
        }
    }
}
