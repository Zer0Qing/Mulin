package io.zer0.muse.tools

import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.agentbot.BotLiveReceiptFact
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.StepExecutionStatus
import io.zer0.muse.data.agentbot.terminalReceiptFact
import io.zer0.muse.data.agentbot.terminalStepStatus
import io.zer0.muse.terminal.TerminalJobOutcome
import io.zer0.muse.terminal.TerminalJobRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class TerminalWaitTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val journal by lazy { folder.root.resolve("synthetic.json") }
    private val store by lazy { DeferredResultStore(journal) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val registry = TerminalJobRegistry(scope = scope)
    private val origin = DelegationOrigin(DelegationOrigin.Surface.CHAT, "s", "bot", "turn", "anchor", "run")
    private val owner = TerminalJobRegistry.Binding("s", "room", "bot", null, "question", "call")
    private val release = CountDownLatch(1)
    private var launches = 0

    @After
    fun cleanup() {
        registry.resetForTests()
        release.countDown()
        scope.cancel()
    }

    private fun start(exit: Int?, binding: TerminalJobRegistry.Binding = owner): TerminalJobRegistry.StartedJob {
        val launch = TerminalJobRegistry.Launcher { _, output ->
            launches++
            output("synthetic-private-output")
            object : TerminalJobRegistry.Handle {
                override fun waitFor(): Int? {
                    check(release.await(10, TimeUnit.SECONDS))
                    return exit
                }

                override fun kill() = release.countDown()
            }
        }
        val result = registry.submitBound("synthetic-private-label", "synthetic-private-command", launch, binding)
        check(result is TerminalJobRegistry.SubmitResult.Accepted)
        return checkNotNull(result.startedJob)
    }

    private fun finish(job: TerminalJobRegistry.StartedJob): DeferredResultStore.DeferredTask {
        val completed = CountDownLatch(1)
        checkNotNull(registry.observeCompletion(job.jobId, "s") { _, _ -> completed.countDown() })
        release.countDown()
        check(completed.await(5, TimeUnit.SECONDS))
        return checkNotNull(store.getTask("terminal:${job.jobId}"))
    }

    @Test
    fun zeroOnlyConfirmsTheExitAndNoCommandOrOutputIsJournaled() {
        val job = start(0)
        assertTrue(observeTerminalWait(registry, store, job, origin))
        val task = finish(job)
        assertEquals(TerminalJobOutcome.EXITED_OK, task.terminal?.outcome)
        assertEquals(0, task.terminal?.exitCode)
        assertNull(task.result)
        assertTrue(task.terminal?.owns(task, "s", "bot", "room") == true)
        assertFalse(journal.readText().contains("synthetic-private"))
        assertEquals(origin, task.origin)
    }

    @Test
    fun nonzeroExitReturnsExactlyOnceAcrossRestart() {
        val job = start(17)
        assertTrue(observeTerminalWait(registry, store, job, origin))
        val task = finish(job)
        assertEquals(TerminalJobOutcome.EXITED_NONZERO, task.terminal?.outcome)
        assertEquals(DeferredResultStore.TaskStatus.FAILED, task.status)
        val reopened = DeferredResultStore(journal)
        assertEquals(17, reopened.getTask(task.taskId)?.terminal?.exitCode)
        assertTrue(reopened.prepareDelivery(task.taskId, "s"))
        assertFalse(reopened.prepareDelivery(task.taskId, "other"))
        assertEquals(task.receiptMessageId, reopened.pendingCompletions("s").single().receiptMessageId)
        assertTrue(reopened.markDeliveredOnce(task.taskId, "s", true) is DeferredResultStore.DeliveryClaimResult.Claimed)
        assertTrue(DeferredResultStore(journal).pendingCompletions("s").isEmpty())
        assertEquals(1, launches)
    }

    @Test
    fun coldReadConvertsRunningWaitToUnknownWithoutRelaunch() {
        val job = start(0)
        assertTrue(observeTerminalWait(registry, store, job, origin))
        val copy = folder.root.resolve("snapshot")
        check(copy.mkdirs())
        folder.root.listFiles().orEmpty().filter { it.isFile }.forEach { it.copyTo(copy.resolve(it.name)) }
        val reopened = DeferredResultStore(copy.resolve(journal.name))
        val task = reopened.pendingCompletions("s").single()
        assertEquals(TerminalJobOutcome.RESULT_UNKNOWN_LOST, task.terminal?.outcome)
        assertNull(task.terminal?.exitCode)
        assertTrue(reopened.prepareDelivery(task.taskId, "s"))
        assertEquals(1, launches)
    }

    @Test
    fun explicitStopCannotBecomeNaturalExit() {
        val job = start(0)
        assertTrue(observeTerminalWait(registry, store, job, origin))
        assertTrue(registry.kill(job.jobId, "s"))
        val task = finish(job)
        assertEquals(TerminalJobOutcome.STOPPED_BY_USER, task.terminal?.outcome)
        assertNull(task.terminal?.exitCode)
        assertFalse(registry.kill(job.jobId, "s"))
    }

    @Test
    fun missingExitIsUnverifiedAndNeverZero() {
        val job = start(null)
        assertTrue(observeTerminalWait(registry, store, job, origin))
        val result = checkNotNull(finish(job).terminal)
        assertFalse(result.confirmedZero)
        assertEquals(TerminalJobOutcome.RESULT_UNKNOWN_LOST, result.outcome)
    }

    @Test
    fun cancelWaitPreservesTheJobAndResultAcrossRestart() {
        val job = start(9)
        assertTrue(observeTerminalWait(registry, store, job, origin))
        val key = "terminal:${job.jobId}"
        assertTrue(store.cancelWaiter(key, "run") is DeferredResultStore.WaiterCancelResult.Cancelled)
        assertTrue(store.getTask(key)?.waitCancelled == true)
        assertEquals(TerminalJobRegistry.State.RUNNING, registry.get(job.jobId, "s")?.state)
        finish(job)
        val restarted = DeferredResultStore(journal)
        assertFalse(restarted.prepareDelivery(key, "s"))
        assertEquals(9, restarted.getTask(key)?.terminal?.exitCode)
        assertTrue(restarted.completedTasks.value.isEmpty())
        assertEquals(1, launches)
    }

    @Test
    fun repeatedObservationAndStatusChecksDoNotCreateExtraReceipts() {
        val job = start(0)
        assertTrue(observeTerminalWait(registry, store, job, origin))
        assertFalse(observeTerminalWait(registry, store, job, origin))
        val result = finish(job)
        repeat(5) {
            assertEquals(0, registry.get(job.jobId, "s")?.exitCode)
            store.settleTerminal(checkNotNull(result.terminal))
        }
        assertEquals(1, store.pendingCompletions("s").size)
        assertEquals(1, launches)
    }

    @Test
    fun alreadyFinishedJobIsObservedImmediately() {
        val job = start(8)
        val latch = CountDownLatch(1)
        checkNotNull(registry.observeCompletion(job.jobId, "s") { _, _ -> latch.countDown() })
        release.countDown()
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertTrue(observeTerminalWait(registry, store, job, origin))
        assertEquals(8, store.pendingCompletions("s").single().terminal?.exitCode)
    }

    @Test
    fun assistantSessionSpaceAndNativeJobAreIsolated() {
        val job = start(0)
        assertFalse(observeTerminalWait(registry, store, job, origin.copy(assistantId = "b")))
        assertFalse(observeTerminalWait(registry, store, job, origin.copy(sessionId = "t")))
        assertFalse(observeTerminalWait(registry, store, job, origin.copy(assistantId = null)))
        assertFalse(registry.matchesOwner(job.jobId, "s", "bot", "elsewhere"))
        val native = start(0, owner.copy(taskId = "native"))
        assertFalse(observeTerminalWait(registry, store, native, origin))
        assertTrue(registry.matchesOwner(native.jobId, "s", "bot", "room", "native"))
        assertFalse(registry.matchesOwner(native.jobId, "s", "bot", "room", "other-task"))
        assertFalse(registry.matchesOwner(job.jobId, "s", "bot", "room", "native"))
        assertTrue(store.tasks.value.isEmpty())
        assertTrue(observeTerminalWait(registry, store, job, origin))
        val task = finish(job)
        val evidence = checkNotNull(task.terminal)
        assertFalse(evidence.owns(task, "t", "bot", "room"))
        assertFalse(evidence.owns(task, "s", "b", "room"))
        assertFalse(evidence.owns(task, "s", "bot", "elsewhere"))
        assertTrue(store.pendingCompletions("t").isEmpty())
    }

    @Test
    fun restoreFencesStaleObservationsAndDisclosure() {
        val job = start(0)
        assertTrue(observeTerminalWait(registry, store, job, origin))
        val pending = store.tasks.value.values.single()
        assertTrue(ProcessWriteGate.begin())
        try {
            assertFalse(registry.matchesOwner(job.jobId, "s", "bot", "room"))
        } finally {
            ProcessWriteGate.end()
        }
        assertFalse(checkNotNull(pending.terminal).owns(pending, "s", "bot", "room"))
        finish(job)
        assertTrue(store.pendingCompletions("s").isEmpty())
    }

    @Test
    fun unobservedExitNeverBecomesSuccessOrUserCancellationInHistory() {
        assertEquals(BotTaskStatus.UNKNOWN, terminalStepStatus(null, null))
        assertEquals(BotTaskStatus.UNKNOWN, terminalStepStatus(BotLiveReceiptFact.UNVERIFIED, null))
        assertEquals(BotTaskStatus.UNKNOWN, terminalStepStatus(BotLiveReceiptFact.EXITED, null))
        assertEquals(BotTaskStatus.UNKNOWN, terminalStepStatus(BotLiveReceiptFact.NONZERO_EXIT, 0))
        assertEquals(StepExecutionStatus.CANCELLED, terminalStepStatus(BotLiveReceiptFact.INTERRUPTED, null))
        assertEquals(StepExecutionStatus.FAILED, terminalStepStatus(BotLiveReceiptFact.NONZERO_EXIT, 2))
        assertEquals(StepExecutionStatus.SUCCEEDED, terminalStepStatus(BotLiveReceiptFact.EXITED, 0))
    }

    @Test
    fun nativeReceiptAndChatAgreeOnExitEvidence() {
        assertNull(terminalReceiptFact(TerminalJobRegistry.State.RUNNING, null))
        assertEquals(BotLiveReceiptFact.EXITED, terminalReceiptFact(TerminalJobRegistry.State.FINISHED, 0))
        assertEquals(BotLiveReceiptFact.UNVERIFIED, terminalReceiptFact(TerminalJobRegistry.State.FINISHED, null))
        assertEquals(BotLiveReceiptFact.NONZERO_EXIT, terminalReceiptFact(TerminalJobRegistry.State.FINISHED, 3))
        assertEquals(BotLiveReceiptFact.NONZERO_EXIT, terminalReceiptFact(TerminalJobRegistry.State.FAILED, 7))
        assertEquals(BotLiveReceiptFact.INTERRUPTED, terminalReceiptFact(TerminalJobRegistry.State.KILLED, null))
        assertEquals(BotLiveReceiptFact.UNVERIFIED, terminalReceiptFact(TerminalJobRegistry.State.LOST, null))
    }
}
