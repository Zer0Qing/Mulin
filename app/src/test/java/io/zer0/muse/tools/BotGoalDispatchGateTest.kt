package io.zer0.muse.tools

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class BotGoalDispatchGateTest {
    @Test
    fun queuedMemberReleasesQuotaWhenPauseWinsAdmission() = runTest {
        val limiter = AgentConcurrencyLimiter(maxConcurrent = 1)
        val firstSent = CompletableDeferred<Unit>()
        val freeFirst = CompletableDeferred<Unit>()
        val paused = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        var open = true
        val gate = BotGoalDispatchGate(
            awaitPermit = {
                paused.complete(Unit)
                resume.await()
                open
            },
            mayDispatch = { open },
        )

        val first = async {
            gate.run(limiter) {
                gate.checkBeforeDispatch()
                firstSent.complete(Unit)
                freeFirst.await()
                "first"
            }
        }
        firstSent.await()
        val next = async { gate.run(limiter) { gate.checkBeforeDispatch(); "next" } }
        runCurrent()
        open = false
        freeFirst.complete(Unit)
        advanceTimeBy(101)
        paused.await()

        assertEquals("first", first.await())
        assertFalse(next.isCompleted)
        assertEquals(0, limiter.activeCount)
        assertEquals("unrelated", limiter.run { "unrelated" })
        open = true
        resume.complete(Unit)
        assertEquals("next", next.await())
        assertEquals(0, limiter.activeCount)
    }

    @Test
    fun providerQueueCannotSendAfterPauseAndRetriesOnlyBeforeFirstDispatch() = runTest {
        val limiter = AgentConcurrencyLimiter(maxConcurrent = 1)
        val atProvider = CompletableDeferred<Unit>()
        val providerReady = CompletableDeferred<Unit>()
        val paused = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        var open = true
        var sent = 0
        val gate = BotGoalDispatchGate(
            awaitPermit = {
                paused.complete(Unit)
                resume.await()
                open
            },
            mayDispatch = { open },
        )
        val result = async {
            gate.run(limiter) {
                atProvider.complete(Unit)
                providerReady.await()
                gate.checkBeforeDispatch()
                sent++
                "response"
            }
        }
        atProvider.await()
        open = false
        providerReady.complete(Unit)
        paused.await()
        assertEquals(0, sent)
        assertEquals(0, limiter.activeCount)
        open = true
        resume.complete(Unit)
        assertEquals("response", result.await())
        assertEquals(1, sent)
    }
}
