package io.zer0.muse.ui.chat

import io.zer0.ai.core.ProviderError
import io.zer0.muse.ui.chat.ChatRateLimitRetryBudget.Decision
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatRateLimitRetryBudgetTest {
    @Test
    fun fallbackScheduleStopsAfterTwoRetriesAcrossRounds() {
        val budget = ChatRateLimitRetryBudget()
        assertEquals(Decision.Retry(3_000, 1), budget.next(null))
        assertEquals(Decision.Retry(10_000, 2), budget.next(limited()))
        assertEquals(Decision.Stop.ATTEMPTS_EXHAUSTED, budget.next(limited(1)))
    }

    @Test
    fun cumulativeBudgetStopsWithoutShorteningTheServerWait() {
        val budget = ChatRateLimitRetryBudget()
        assertEquals(Decision.Retry(18_000, 1), budget.next(limited(18)))
        assertEquals(Decision.Stop.WAIT_BUDGET_EXCEEDED, budget.next(limited(13)))
        assertEquals(Decision.Stop.WAIT_BUDGET_EXCEEDED, ChatRateLimitRetryBudget().next(limited(31)))
        assertEquals(Decision.Retry(30_000, 1), ChatRateLimitRetryBudget().next(limited(30)))
    }

    private fun limited(seconds: Int? = null) = ProviderError.RateLimit(
        retryAfterSec = seconds,
        displayMessage = "fixture",
    )
}
