package io.zer0.muse.tools

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Audit03PeerAskBudgetTest {

    @Test
    fun `mutual ask budget stops the round at its limit and a new round gets a fresh budget`() {
        val budget = PeerAskBudget(limit = 2)
        assertTrue(budget.tryAcquire())
        assertTrue(budget.tryAcquire())
        assertFalse(budget.tryAcquire())
        assertFalse(budget.tryAcquire())
        val nextRound = PeerAskBudget(limit = 2)
        assertTrue(nextRound.tryAcquire())
    }

    @Test
    fun `default root budget is shared and bounded`() {
        val budget = PeerAskBudget()
        repeat(PeerDelegation.MAX_ASKS_PER_ROOT) { assertTrue(budget.tryAcquire()) }
        assertFalse(budget.tryAcquire())
    }
}
