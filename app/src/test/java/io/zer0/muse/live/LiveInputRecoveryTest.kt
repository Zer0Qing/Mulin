package io.zer0.muse.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveInputRecoveryTest {
    @Test
    fun retryKeepsMuteAndManualModeButRequiresANewGesture() {
        val previous = LiveState(
            phase = LivePhase.FAILED,
            muted = true,
            handsFree = false,
            recording = true,
            failure = LiveFailure.CONNECTION,
            userCaption = "fixture",
            receipt = "old-receipt",
        )
        val next = previous.connecting("test")
        assertEquals(LivePhase.CONNECTING, next.phase)
        assertTrue(next.muted)
        assertFalse(next.handsFree)
        assertFalse(next.recording)
        assertFalse(next.allowsMicrophone())
        assertFalse(next.copy(muted = false).allowsMicrophone())
        assertTrue(next.copy(muted = false, recording = true).allowsMicrophone())
        assertEquals("", next.userCaption)
        assertNull(next.receipt)
        assertNull(next.failure)
    }

    @Test
    fun muteBlocksHandsFreeRetryAndNewCallsUseDefaults() {
        val failed = LiveState(phase = LivePhase.FAILED, muted = true)
        assertFalse(failed.connecting("test").allowsMicrophone())
        assertTrue(failed.copy(muted = false).connecting("test").allowsMicrophone())
        assertTrue(failed.copy(phase = LivePhase.IDLE, handsFree = false).connecting("test").allowsMicrophone())
    }
}
