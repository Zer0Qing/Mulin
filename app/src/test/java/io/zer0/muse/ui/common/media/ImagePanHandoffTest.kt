package io.zer0.muse.ui.common.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImagePanHandoffTest {
    @Test fun edgeReversalAndVerticalPanningStayWithImage() {
        assertTrue(passPanToPager(10f, 2f, 40f, 40f))
        assertTrue(passPanToPager(-10f, 2f, -40f, -40f))
        assertTrue(passPanToPager(10f, 2f, 0f, 0f))
        assertFalse(passPanToPager(-10f, 2f, 40f, 30f))
        assertFalse(passPanToPager(2f, -10f, 40f, 40f))
    }
}
