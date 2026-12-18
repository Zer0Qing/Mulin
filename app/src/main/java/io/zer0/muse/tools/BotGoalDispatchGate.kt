package io.zer0.muse.tools

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal class BotGoalDispatchGate(
    private val awaitPermit: suspend () -> Boolean,
    private val mayDispatch: suspend () -> Boolean,
) {
    private val active = MutableStateFlow(0)
    private val pauseBoundary = Mutex()

    suspend fun <T : Any> run(limiter: AgentConcurrencyLimiter, block: suspend () -> T?): T? {
        while (awaitOpen()) {
            val admission = Admission()
            try {
                val result = limiter.runWithGoalAdmission(::admit) {
                    try {
                        Completed(withContext(admission) { block() })
                    } finally {
                        active.update { it - 1 }
                    }
                }
                if (result != null) return result.value
            } catch (paused: PauseBeforeDispatch) {
                // No provider request or evidence fetch began on this admission.
                continue
            }
        }
        return null
    }

    suspend fun checkBeforeDispatch() {
        val admission = checkNotNull(currentCoroutineContext()[Admission]) { "Missing goal dispatch admission" }
        if (!mayDispatch()) {
            if (!admission.started) throw PauseBeforeDispatch()
            error("Goal dispatch is no longer permitted")
        }
        admission.started = true
    }

    suspend fun checkBeforeWrite() {
        check(mayDispatch()) { "Goal dispatch is no longer permitted" }
    }

    private suspend fun awaitOpen(): Boolean {
        if (mayDispatch()) return true
        return pauseBoundary.withLock {
            active.first { it == 0 }
            awaitPermit()
        }
    }

    private suspend fun admit(): Boolean {
        if (!mayDispatch()) return false
        active.update { it + 1 }
        return true
    }

    private class Admission : AbstractCoroutineContextElement(Key) {
        var started = false

        companion object Key : CoroutineContext.Key<Admission>
    }

    private class PauseBeforeDispatch : CancellationException()
    private data class Completed<T>(val value: T?)
}
