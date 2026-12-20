package io.zer0.muse.ui.agentbot

import org.junit.Assert.assertEquals
import org.junit.Test

class ForegroundApprovalTimeTest {
    @Test
    fun returningDoesNotRestartTheCountdownAndExpiryHasNoGracePeriod() {
        val deadline = 50_000L
        assertEquals(30L, foregroundSecondsLeft(deadline, 20_000L))
        assertEquals(2L, foregroundSecondsLeft(deadline, 48_999L))
        assertEquals(1L, foregroundSecondsLeft(deadline, 49_000L))
        assertEquals(1L, foregroundSecondsLeft(deadline, 49_999L))
        assertEquals(0L, foregroundSecondsLeft(deadline, deadline))
        assertEquals(0L, foregroundSecondsLeft(deadline, 85_000L))
    }
}
