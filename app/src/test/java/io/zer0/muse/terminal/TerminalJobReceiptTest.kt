package io.zer0.muse.terminal

import io.zer0.muse.data.computenode.ExecutionPlace
import io.zer0.muse.tools.DeferredResultStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class TerminalJobReceiptTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var registry: TerminalJobRegistry
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private class ControlledHandle(private val exit: Int?) : TerminalJobRegistry.Handle {
        val gate = CountDownLatch(1)
        @Volatile
        var killed = false

        override fun waitFor(): Int? {
            gate.await(3, TimeUnit.SECONDS)
            return if (killed) null else exit
        }

        override fun kill() {
            killed = true
            gate.countDown()
        }
    }

    private class ControlledLauncher(private val exit: Int?) : TerminalJobRegistry.Launcher {
        val handles = mutableListOf<ControlledHandle>()

        override fun launch(command: String, onOutput: (String) -> Unit): TerminalJobRegistry.Handle {
            val handle = ControlledHandle(exit)
            handles += handle
            return handle
        }
    }

    @Before
    fun setUp() {
        registry = TerminalJobRegistry(maxConcurrent = 4, maxRetained = 8, tailChars = 256, scope = scope)
    }

    @After
    fun tearDown() {
        registry.resetForTests()
    }

    @Test
    fun executionPlacePropagatesFromBindingToStartedJobAndSnapshot() {
        val phoneBinding = TerminalJobRegistry.Binding(
            ownerSessionId = "session-1",
            spaceId = "space-1",
            assistantId = "bot-1",
            taskId = "task-1",
            requestUserMessageId = "msg-1",
            toolCallId = "call-1",
            executionPlace = ExecutionPlace.Phone,
            selectedTarget = "auto",
            taskRunId = "run-1",
            operationId = "operation-1",
        )
        val computerPlace = ExecutionPlace.PairedComputer("mac-studio-1")
        val computerBinding = phoneBinding.copy(taskId = "task-2", executionPlace = computerPlace)
        val defaultBinding = TerminalJobRegistry.Binding(
            ownerSessionId = "session-1",
            spaceId = "space-1",
            assistantId = "bot-1",
            taskId = "task-3",
            requestUserMessageId = "msg-3",
            toolCallId = "call-3",
        )

        val phoneResult = registry.submitBound("phone", "echo phone", ControlledLauncher(0), phoneBinding)
        val computerResult = registry.submitBound("pc", "echo pc", ControlledLauncher(0), computerBinding)
        val defaultResult = registry.submitBound("default", "echo default", ControlledLauncher(0), defaultBinding)

        check(phoneResult is TerminalJobRegistry.SubmitResult.Accepted)
        check(computerResult is TerminalJobRegistry.SubmitResult.Accepted)
        check(defaultResult is TerminalJobRegistry.SubmitResult.Accepted)

        assertEquals(ExecutionPlace.Phone, phoneResult.job.executionPlace)
        assertEquals("auto", phoneResult.startedJob?.selectedTarget)
        assertEquals("run-1", phoneResult.job.taskRunId)
        assertEquals("operation-1", registry.get(phoneResult.job.id, "session-1")?.operationId)
        assertEquals(ExecutionPlace.Phone, phoneResult.startedJob?.executionPlace)
        assertEquals(computerPlace, computerResult.job.executionPlace)
        assertEquals(computerPlace, computerResult.startedJob?.executionPlace)
        assertNull(defaultResult.job.executionPlace)
        assertNull(defaultResult.startedJob?.executionPlace)

        assertEquals(computerPlace, registry.get(computerResult.job.id, "session-1")?.executionPlace)
    }

    @Test
    fun classifyTerminalJobOutcomeDistinguishesProcessExitFailureStopAndUnknownLost() {
        assertNull(classifyTerminalJobOutcome(TerminalJobRegistry.State.RUNNING, null))

        val exitedOk = classifyTerminalJobOutcome(TerminalJobRegistry.State.FINISHED, 0)
        assertEquals(TerminalJobOutcome.EXITED_OK, exitedOk)
        assertTrue(exitedOk?.isProcessExitConfirmedZero == true)
        assertFalse(exitedOk?.requiresVerification == true)

        assertEquals(
            TerminalJobOutcome.EXITED_NONZERO,
            classifyTerminalJobOutcome(TerminalJobRegistry.State.FAILED, 127),
        )
        assertEquals(
            TerminalJobOutcome.STOPPED_BY_USER,
            classifyTerminalJobOutcome(TerminalJobRegistry.State.KILLED, null),
        )
        assertEquals(
            TerminalJobOutcome.RESULT_UNKNOWN_LOST,
            classifyTerminalJobOutcome(TerminalJobRegistry.State.LOST, null),
        )
        assertEquals(
            TerminalJobOutcome.RESULT_UNKNOWN_LOST,
            classifyTerminalJobOutcome(TerminalJobRegistry.State.FINISHED, null),
        )
        assertEquals(
            TerminalJobOutcome.RESULT_UNKNOWN_LOST,
            classifyTerminalJobOutcome(TerminalJobRegistry.State.FAILED, 0),
        )
    }

    @Test
    fun registrySnapshotsExposeExplicitOutcomesAcrossExitZeroNonZeroKilledAndLost() {
        val okLauncher = ControlledLauncher(0)
        val failLauncher = ControlledLauncher(2)
        val lostLauncher = ControlledLauncher(null)
        val killLauncher = ControlledLauncher(0)

        val okJob = submitAndRequireAccepted("ok", okLauncher, ExecutionPlace.Phone)
        val failJob = submitAndRequireAccepted("fail", failLauncher, ExecutionPlace.PairedComputer("node-a"))
        val lostJob = submitAndRequireAccepted("lost", lostLauncher, ExecutionPlace.PairedComputer("node-b"))
        val killJob = submitAndRequireAccepted("kill", killLauncher, ExecutionPlace.Phone)

        assertNull(registry.get(okJob.id, "session-1")?.outcome)

        okLauncher.handles.single().gate.countDown()
        failLauncher.handles.single().gate.countDown()
        lostLauncher.handles.single().gate.countDown()
        assertTrue(registry.kill(killJob.id, "session-1"))
        killLauncher.handles.single().gate.countDown()

        assertEquals(TerminalJobOutcome.EXITED_OK, awaitOutcome(okJob.id, TerminalJobOutcome.EXITED_OK))
        assertEquals(TerminalJobOutcome.EXITED_NONZERO, awaitOutcome(failJob.id, TerminalJobOutcome.EXITED_NONZERO))
        assertEquals(
            TerminalJobOutcome.RESULT_UNKNOWN_LOST,
            awaitOutcome(lostJob.id, TerminalJobOutcome.RESULT_UNKNOWN_LOST),
        )
        assertEquals(TerminalJobOutcome.STOPPED_BY_USER, awaitOutcome(killJob.id, TerminalJobOutcome.STOPPED_BY_USER))
    }

    @Test
    fun deferredStoreWaitRegistrationIsIdempotentAndCancelWaiterPreservesResult() {
        val store = DeferredResultStore(temporaryFolder.root.resolve("waiters-basic.json"))
        store.defer("t1", "s1", null, "build", "运行构建")

        val firstReg = store.registerWaiter("t1", "s1", "waiter-1")
        check(firstReg is DeferredResultStore.WaiterRegistrationResult.Registered)
        assertFalse(firstReg.alreadyRegistered)
        assertFalse(firstReg.taskAlreadyTerminal)

        val dupReg = store.registerWaiter("t1", "s1", "waiter-1")
        check(dupReg is DeferredResultStore.WaiterRegistrationResult.Registered)
        assertTrue(dupReg.alreadyRegistered)

        assertEquals(
            DeferredResultStore.WaiterRegistrationResult.SessionMismatch,
            store.registerWaiter("t1", "s-other", "waiter-other"),
        )

        val cancel = store.cancelWaiter("t1", "waiter-1")
        check(cancel is DeferredResultStore.WaiterCancelResult.Cancelled)
        assertFalse(cancel.alreadyCancelled)
        assertTrue(cancel.taskPreserved)
        assertEquals(DeferredResultStore.TaskStatus.PENDING, store.getTask("t1")?.status)

        // 取消等待后任务正常完成，结果必须保留，但自动唤醒被抑制。
        store.resolve("t1", "构建产物已生成")
        assertEquals("构建产物已生成", store.getTask("t1")?.result)
        assertEquals(1, store.pendingCompletions("s1").size)
        assertFalse(store.shouldWakeSession("t1"))
        assertTrue(store.consumeCompleted("s1").isEmpty())

        val autoWakeClaim = store.markDeliveredOnce("t1", "s1", requireActiveWaiter = true)
        check(autoWakeClaim is DeferredResultStore.DeliveryClaimResult.WaiterCancelled)
        assertEquals("构建产物已生成", autoWakeClaim.task.result)
        assertEquals("构建产物已生成", store.getTask("t1")?.result)
    }

    @Test
    fun deferredStoreMarkDeliveredOncePreventsDuplicateWakeupAcrossRepeatedEventsAndRestart() {
        val journal = temporaryFolder.root.resolve("waiters-restart.json")
        val store = DeferredResultStore(journal)
        store.defer("t-delivered", "s1", null, "job1", "已送达任务")
        store.defer("t-pending-delivery", "s1", null, "job2", "重启前未送达任务")
        store.registerWaiter("t-delivered", "s1", "w1")
        store.registerWaiter("t-pending-delivery", "s1", "w2")

        store.resolve("t-delivered", "ok-1")
        store.resolve("t-delivered", "ok-1-duplicate")
        store.resolve("t-pending-delivery", "ok-2")

        assertTrue(store.shouldWakeSession("t-delivered"))
        val firstClaim = store.markDeliveredOnce("t-delivered", "s1", requireActiveWaiter = true)
        check(firstClaim is DeferredResultStore.DeliveryClaimResult.Claimed)
        assertEquals("ok-1", firstClaim.task.result)

        val secondClaim = store.markDeliveredOnce("t-delivered", "s1", requireActiveWaiter = true)
        check(secondClaim is DeferredResultStore.DeliveryClaimResult.AlreadyDelivered)
        assertFalse(store.shouldWakeSession("t-delivered"))

        // 模拟应用重启：已送达任务不会再次唤醒，未送达任务仅能唤醒一次。
        val restarted = DeferredResultStore(journal)
        assertTrue(restarted.isDelivered("t-delivered"))
        assertFalse(restarted.shouldWakeSession("t-delivered"))
        assertTrue(
            restarted.markDeliveredOnce("t-delivered", "s1") is DeferredResultStore.DeliveryClaimResult.AlreadyDelivered,
        )
        assertTrue(
            restarted.registerWaiter("t-delivered", "s1", "w1") is DeferredResultStore.WaiterRegistrationResult.AlreadyDelivered,
        )

        assertTrue(restarted.shouldWakeSession("t-pending-delivery"))
        assertNotNull(restarted.getWaiter("t-pending-delivery"))
        val claimAfterRestart = restarted.markDeliveredOnce("t-pending-delivery", "s1", requireActiveWaiter = true)
        check(claimAfterRestart is DeferredResultStore.DeliveryClaimResult.Claimed)
        assertEquals("ok-2", claimAfterRestart.task.result)
        assertTrue(
            restarted.markDeliveredOnce("t-pending-delivery", "s1") is DeferredResultStore.DeliveryClaimResult.AlreadyDelivered,
        )
    }

    private fun submitAndRequireAccepted(
        label: String,
        launcher: TerminalJobRegistry.Launcher,
        place: ExecutionPlace,
    ): TerminalJobRegistry.Snapshot {
        val result = registry.submit(label, "echo $label", launcher, "session-1", place)
        check(result is TerminalJobRegistry.SubmitResult.Accepted)
        return result.job
    }

    private fun awaitOutcome(id: String, expected: TerminalJobOutcome): TerminalJobOutcome? {
        val deadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < deadline) {
            val current = registry.get(id, "session-1")?.outcome
            if (current == expected) return current
            Thread.sleep(10)
        }
        return registry.get(id, "session-1")?.outcome
    }
}
