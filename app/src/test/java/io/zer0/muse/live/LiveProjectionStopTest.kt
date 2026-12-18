package io.zer0.muse.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveProjectionStopTest {
    @Test
    fun screenChangeDiscardsPendingFrameForTheSameRequestOnly() {
        var time = 100L
        val frames = LiveScreenFrames { time }
        frames.start("a", LiveShareMode.CONTINUOUS)
        frames.offer("a", "first")
        frames.discardPending("a")
        assertNull(frames.take("a"))
        assertTrue(frames.canCollect("a"))

        frames.offer("a", "second")
        frames.discardPending("b")
        assertEquals("second", frames.take("a"))
    }

    @Test
    fun staleRequestCannotDiscardNewerPendingFrame() {
        val frames = LiveScreenFrames { 100L }
        val old = frames.start("call", LiveShareMode.ONCE)
        val current = frames.start("call", LiveShareMode.ONCE)
        frames.offer("call", "fresh", current)
        frames.discardPending("call", old)
        assertEquals("fresh", frames.take("call"))
    }

    @Test
    fun userStopClearsPendingFrameAndBlocksFurtherCollection() {
        val frames = LiveScreenFrames { 100L }
        frames.start("call", LiveShareMode.CONTINUOUS)
        frames.offer("call", "pending")
        frames.clear("call")
        assertNull(frames.take("call"))
        assertFalse(frames.canCollect("call"))
    }
}
