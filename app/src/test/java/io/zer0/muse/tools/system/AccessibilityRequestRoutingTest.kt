package io.zer0.muse.tools.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class AccessibilityRequestRoutingTest {
    @Test
    fun localTimeoutAfterDispatchIsNotClassifiedAsFailure() {
        val cause = io.zer0.muse.accessibility.GestureUnconfirmed()
        val error = assertThrows(AccessibilityClient.OperationUnconfirmed::class.java) {
            localAccessibilityResult(false) { throw cause }
        }
        assertEquals(cause, error.cause)
        assertEquals(false, localAccessibilityResult(false) { false })
    }

    @Test
    fun lostReplyDoesNotReplayTheMutationLocally() {
        var dispatched = 0
        var localCalls = 0
        val failure = IOException("Reply lost")
        val result = assertThrows(AccessibilityClient.OperationUnconfirmed::class.java) {
            routeAccessibilityRequest<Boolean>(
                mutation = true,
                remote = {
                    dispatched++
                    throw failure
                },
                onRemoteFailure = { assertEquals(failure, it) },
                local = {
                    localCalls++
                    true
                },
            )
        }
        assertEquals(failure, result.cause)
        assertEquals(1, dispatched)
        assertEquals(0, localCalls)
    }

    @Test
    fun readOnlyRequestCanRecoverAfterRemoteFailure() {
        assertEquals(
            "tree",
            routeAccessibilityRequest(
                mutation = false,
                remote = { throw IOException("Reply lost") },
                onRemoteFailure = { assertEquals("Reply lost", it.message) },
                local = { "tree" },
            ),
        )
    }
}
