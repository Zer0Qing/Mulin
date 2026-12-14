package io.zer0.muse.terminal

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class TerminalJobObservationTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val registry = TerminalJobRegistry(scope = scope)
    private val binding = TerminalJobRegistry.Binding("session-a", "space-a", "bot-a", "task-a", "request-a", "call-a")

    @After
    fun cleanUp() {
        registry.resetForTests()
        scope.cancel()
    }

    @Test
    fun fastExitIsReplayedToTheExactSession() {
        val shortJobs = TerminalJobRegistry(scope = CoroutineScope(Dispatchers.Unconfined))
        val result = shortJobs.submitBound(
            "job",
            "command",
            TerminalJobRegistry.Launcher { _, _ -> GateHandle(0, alreadyFinished = true) },
            binding,
        )
        check(result is TerminalJobRegistry.SubmitResult.Accepted)
        val receipt = requireNotNull(result.startedJob)
        assertEquals("space-a", receipt.spaceId)
        assertEquals("bot-a", receipt.assistantId)
        assertEquals("task-a", receipt.taskId)
        assertEquals("request-a", receipt.requestUserMessageId)
        assertEquals("call-a", receipt.toolCallId)
        assertTrue(shortJobs.ownsStartedJob(receipt, binding.ownerSessionId))
        assertFalse(shortJobs.ownsStartedJob(receipt, "other"))
        assertNull(shortJobs.observeCompletion(receipt.jobId, "other") { _, _ -> error("foreign delivery") })
        assertNull(shortJobs.observeCompletion(receipt.jobId, "") { _, _ -> error("blank owner delivery") })

        val events = mutableListOf<Pair<TerminalJobRegistry.State, Int?>>()
        val subscription = requireNotNull(
            shortJobs.observeCompletion(receipt.jobId, binding.ownerSessionId) { state, exit ->
                assertFalse(Thread.holdsLock(shortJobs))
                events.add(state to exit)
            },
        )
        subscription.close()
        assertFalse(shortJobs.kill(receipt.jobId, binding.ownerSessionId))
        assertEquals(listOf(TerminalJobRegistry.State.FINISHED to 0), events)
    }

    @Test
    fun nonzeroLostAndUserStopHaveDistinctTerminalFacts() {
        assertExit(GateHandle(7), TerminalJobRegistry.State.FAILED, 7)
        assertExit(GateHandle(null), TerminalJobRegistry.State.LOST, null)

        val handle = GateHandle(0)
        val id = submit(handle)
        val observer = observe(id)
        assertFalse(registry.kill(id, "other"))
        assertTrue(registry.kill(id, binding.ownerSessionId))
        assertEquals(TerminalJobRegistry.State.KILLED to null, observer.await())
        assertEquals(TerminalJobRegistry.State.KILLED to null, observe(id).await())
        assertFalse(registry.kill(id, binding.ownerSessionId))
    }

    @Test
    fun naturalExitWinsWhenTheHandleIsNoLongerRunning() {
        val handle = GateHandle(8, allowStop = false)
        val id = submit(handle)
        val observer = observe(id)
        assertFalse(registry.kill(id, binding.ownerSessionId))
        handle.finished.countDown()
        assertEquals(TerminalJobRegistry.State.FAILED to 8, observer.await())
    }

    @Test
    fun closingAnObserverAlsoSuppressesAlreadyQueuedDelivery() {
        val handle = GateHandle(0)
        val id = submit(handle)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val callbacks = AtomicInteger()
        requireNotNull(
            registry.observeCompletion(id, binding.ownerSessionId) { _, _ ->
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            },
        )
        val removed = requireNotNull(
            registry.observeCompletion(id, binding.ownerSessionId) { _, _ ->
                callbacks.incrementAndGet()
            },
        )
        val delivered = observe(id)

        try {
            handle.finished.countDown()
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            removed.close()
            removed.close()
        } finally {
            release.countDown()
        }
        assertEquals(TerminalJobRegistry.State.FINISHED to 0, delivered.await())
        assertEquals(0, callbacks.get())
    }

    @Test
    fun processCancellationReportsLossAndStopsTheOutstandingHandle() {
        val handle = GateHandle(0)
        val id = submit(handle)
        val observer = observe(id)
        scope.cancel()
        assertEquals(TerminalJobRegistry.State.LOST to null, observer.await())
        assertEquals(1, handle.stops.get())
    }

    @Test
    fun oldIdsCannotBindToAnotherProcessRegistry() {
        val anotherRegistry = TerminalJobRegistry(scope = scope)
        val oldId = submit(GateHandle(0))
        val next = anotherRegistry.submitBound(
            "job",
            "command",
            TerminalJobRegistry.Launcher { _, _ -> GateHandle(0, alreadyFinished = true) },
            binding,
        )
        check(next is TerminalJobRegistry.SubmitResult.Accepted)
        assertNotEquals(UUID.fromString(oldId.removePrefix("job-")), UUID.fromString(next.job.id.removePrefix("job-")))
        assertNull(anotherRegistry.observeCompletion(oldId, binding.ownerSessionId) { _, _ -> error("old process delivery") })
        anotherRegistry.resetForTests()
    }

    @Test
    fun readinessIsScopedAndIndependentOfStdoutAndExit() {
        val plainJob = registry.submitBound(
            "plain",
            "command",
            TerminalJobRegistry.Launcher { _, output ->
                output("SERVICE_READY\n")
                GateHandle(0, alreadyFinished = true)
            },
            binding,
        )
        check(plainJob is TerminalJobRegistry.SubmitResult.Accepted)
        assertNull(registry.observeReadiness(plainJob.job.id, binding.ownerSessionId) { error("plain output signalled readiness") })

        val handle = GateHandle(0)
        val signal = AtomicReference<() -> Unit>()
        val output = AtomicReference<(String) -> Unit>()
        val job = registry.submitWithReadiness("job", "command", binding) { _, append, report ->
            signal.set(report)
            output.set(append)
            handle
        }
        check(job is TerminalJobRegistry.SubmitResult.Accepted)
        val id = job.job.id
        val events = mutableListOf<TerminalJobRegistry.ReadinessSignal>()
        assertNull(registry.observeReadiness(id, "other") { error("foreign readiness") })
        requireNotNull(registry.observeReadiness(id, binding.ownerSessionId) { error("closed readiness subscription") }).close()
        requireNotNull(registry.observeReadiness(id, binding.ownerSessionId) { events.add(it) })
        requireNotNull(output.get()).invoke("SERVICE_READY\n")
        assertTrue(events.isEmpty())

        repeat(2) { requireNotNull(signal.get()).invoke() }
        assertEquals(listOf(TerminalJobRegistry.ReadinessSignal.SERVICE_READY), events)
        assertEquals(TerminalJobRegistry.State.RUNNING, registry.get(id, binding.ownerSessionId)?.state)
        val replayed = mutableListOf<TerminalJobRegistry.ReadinessSignal>()
        requireNotNull(registry.observeReadiness(id, binding.ownerSessionId) { replayed.add(it) })
        assertEquals(events, replayed)

        val completion = observe(id)
        handle.finished.countDown()
        assertEquals(TerminalJobRegistry.State.FINISHED to 0, completion.await())
        requireNotNull(signal.get()).invoke()
        assertNull(registry.observeReadiness(id, binding.ownerSessionId) { error("readiness after exit") })
        assertEquals(1, events.size)
    }

    private fun assertExit(handle: GateHandle, state: TerminalJobRegistry.State, exitCode: Int?) {
        val id = submit(handle)
        val observer = observe(id)
        handle.finished.countDown()
        assertEquals(state to exitCode, observer.await())
    }

    private fun submit(handle: GateHandle): String {
        val result = registry.submitBound("job", "command", TerminalJobRegistry.Launcher { _, _ -> handle }, binding)
        check(result is TerminalJobRegistry.SubmitResult.Accepted)
        return result.job.id
    }

    private fun observe(id: String): ObservedCompletion {
        val observer = ObservedCompletion()
        requireNotNull(registry.observeCompletion(id, binding.ownerSessionId, observer::receive))
        return observer
    }

    private class ObservedCompletion {
        private val received = CountDownLatch(1)
        private val terminal = AtomicReference<Pair<TerminalJobRegistry.State, Int?>>()

        fun receive(state: TerminalJobRegistry.State, exitCode: Int?) {
            check(terminal.compareAndSet(null, state to exitCode))
            received.countDown()
        }

        fun await(): Pair<TerminalJobRegistry.State, Int?> {
            assertTrue(received.await(5, TimeUnit.SECONDS))
            return requireNotNull(terminal.get())
        }
    }

    private class GateHandle(
        private val exitCode: Int?,
        alreadyFinished: Boolean = false,
        private val allowStop: Boolean = true,
    ) : TerminalJobRegistry.Handle {
        val finished = CountDownLatch(if (alreadyFinished) 0 else 1)
        val stops = AtomicInteger()

        override fun waitFor(): Int? {
            check(finished.await(10, TimeUnit.SECONDS))
            return exitCode
        }

        override fun kill() {
            stops.incrementAndGet()
            finished.countDown()
        }

        override fun requestKill(): Boolean {
            if (!allowStop) return false
            kill()
            return true
        }
    }
}
