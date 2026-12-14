package io.zer0.muse.ui.screen

import androidx.compose.runtime.mutableFloatStateOf
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawerResumeMotionTest {
    @Test
    fun reverseDragCanUndoCloseFromPartlyOpenDrawer() {
        val openness = mutableFloatStateOf(0.7f)
        val motion = DrawerResumeMotion(mockk(), openness)

        motion.beginGesture()
        motion.dragBy(-0.4f)
        assertTrue(motion.shouldClose(0.2f))
        motion.dragBy(0.35f)
        assertFalse(motion.shouldClose(0.2f))

        motion.endGesture()
        assertFalse(motion.isTracking)
    }

    @Test
    fun predictiveProgressCanReverseFromTheCurrentOpenFraction() {
        assertEquals(0.8f, drawerBackOpenness(start = 0.6f, progress = 0.5f, opening = true), 0.001f)
        assertEquals(0.7f, drawerBackOpenness(start = 0.6f, progress = 0.25f, opening = true), 0.001f)
        assertEquals(0.3f, drawerBackOpenness(start = 0.6f, progress = 0.5f, opening = false), 0.001f)
        assertEquals(0.6f, drawerBackOpenness(start = 0.6f, progress = 0f, opening = false), 0.001f)
    }
}
