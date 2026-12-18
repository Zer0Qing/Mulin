package io.zer0.muse.ui.chat

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ChatHistoryPagingDemandTest {
    @Test
    fun latePageCannotRestoreOverNewerUserScroll() = runTest {
        val demand = ChatHistoryPagingDemand()
        demand.userScroll(towardsEarlier = true)
        assertTrue(demand.claimEarlier())
        val request = demand.capture()
        val page = CompletableDeferred<Unit>()
        var viewport = "before request"
        val pending = launch {
            page.await()
            if (demand.mayRestore(request)) viewport = "old anchor"
        }
        runCurrent()
        demand.userScroll(towardsEarlier = false)
        viewport = "newer message"
        page.complete(Unit)
        pending.join()

        assertEquals("newer message", viewport)
    }

    @Test
    fun oneGestureCannotClaimAnotherPageAfterLayout() {
        val demand = ChatHistoryPagingDemand()
        assertFalse(demand.claimEarlier())
        demand.userScroll(towardsEarlier = true)
        assertTrue(demand.claimEarlier())
        demand.userScroll(towardsEarlier = true)
        assertFalse(demand.claimEarlier())
        demand.finishScroll(atEarlierEdge = true)
        assertFalse(demand.claimEarlier())
        demand.userScroll(towardsEarlier = true)
        assertTrue(demand.claimEarlier())
    }

    @Test
    fun finishingAwayFromTheEarlierEdgeDoesNotArmFutureLayout() {
        val demand = ChatHistoryPagingDemand()
        demand.userScroll(towardsEarlier = true)
        demand.finishScroll(atEarlierEdge = false)
        assertFalse(demand.claimEarlier())
    }

    @Test
    fun aManualRequestCanRestoreUntilAnotherNavigation() {
        val demand = ChatHistoryPagingDemand()
        val manual = demand.capture()
        assertTrue(demand.mayRestore(manual))
        demand.navigate()
        assertFalse(demand.mayRestore(manual))
        assertFalse(demand.claimEarlier())
        assertTrue(demand.mayRestore(demand.capture()))
    }
}
