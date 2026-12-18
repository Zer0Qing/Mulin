package io.zer0.muse.ui.chat

import io.zer0.ai.core.ProviderError

internal class ChatRateLimitRetryBudget {
    sealed interface Decision {
        data class Retry(val delayMillis: Long, val attempt: Int) : Decision
        enum class Stop : Decision { ATTEMPTS_EXHAUSTED, WAIT_BUDGET_EXCEEDED }
    }

    private var attempts = 0
    private var waitedMillis = 0L

    fun next(error: ProviderError.RateLimit?): Decision {
        if (attempts >= FALLBACK_WAITS.size) return Decision.Stop.ATTEMPTS_EXHAUSTED
        val fallback = FALLBACK_WAITS[attempts]
        val delay = if (error == null) fallback else error.interactiveDelayMillis(fallback)
        if (delay == null || waitedMillis + delay > MAX_WAIT_MILLIS) return Decision.Stop.WAIT_BUDGET_EXCEEDED
        waitedMillis += delay
        return Decision.Retry(delay, ++attempts)
    }

    private companion object {
        val FALLBACK_WAITS = longArrayOf(3_000L, 10_000L)
        const val MAX_WAIT_MILLIS = ProviderError.RateLimit.MAX_INTERACTIVE_RETRY_AFTER_SECONDS * 1_000L
    }
}
