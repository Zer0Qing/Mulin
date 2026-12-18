package io.zer0.muse.data.agentbot

import io.zer0.muse.computenode.ComputeNodeSnapshot
import io.zer0.muse.computenode.ComputeTargetRouter
import io.zer0.muse.computenode.ExecutionReadiness
import io.zer0.muse.computenode.ExecutionTargetResolution
import io.zer0.muse.computenode.ExecutionTargetResolver
import io.zer0.muse.computenode.NodeHealth
import io.zer0.muse.computenode.TaskExecutionTargetBinding
import io.zer0.muse.data.computenode.ComputeNodeStatus
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskDeviceTraceTest {
    private val node = RemoteComputeNodeEntity(
        nodeId = "work",
        name = "Editing station",
        createdAt = 1L,
        encryptedNodeToken = "synthetic",
        status = ComputeNodeStatus.ONLINE.wireValue,
    )
    private val snapshot = ComputeNodeSnapshot("work", ComputeNodeStatus.ONLINE, health = NodeHealth(packs = listOf("core")))
    private val paired = TaskDeviceChoice.computer(node)
    private val records = mutableListOf<TaskDeviceReceipt>()

    private fun CoroutineScope.trace(
        selected: TaskDeviceChoice = paired,
        nodes: List<RemoteComputeNodeEntity> = listOf(node),
        status: ComputeNodeSnapshot = snapshot,
    ) = TaskDeviceRun(
        selected,
        this,
        "task",
        "run",
        1,
        resolve = { ExecutionTargetResolver.resolve(it, nodes, mapOf("work" to status)) },
        record = { receipt ->
            if (records.any { it.operationId == receipt.operationId && it.phase == receipt.phase }) {
                false
            } else {
                records.add(receipt)
            }
        },
    )

    @Test
    fun offlineMissingRevokedAndPhoneTerminalCannotRunTheSelectedComputerScriptOnThePhone() = runBlocking {
        val offline = snapshot.copy(status = ComputeNodeStatus.OFFLINE)
        val cases = listOf(
            trace(status = offline),
            trace(nodes = emptyList()),
            trace(nodes = listOf(node.copy(encryptedNodeToken = ""))),
            trace(nodes = listOf(node.copy(nodeId = "other", isDefault = true))),
            trace(),
        )
        var effects = 0
        cases.forEachIndexed { index, trace ->
            val tool = if (index == cases.lastIndex) "terminal_job_start" else "execute_python_script"
            trace.invoke("task", tool, "step-$index", "call-$index", { true }) {
                effects++
                "unexpected"
            }
        }
        assertEquals(0, effects)
        val blocked = records.filter { it.phase == DeviceReceiptPhase.BLOCKED }
        assertEquals(cases.size, blocked.size)
        assertTrue(blocked.all { it.selected == paired && it.actual == null })
        assertEquals(ExecutionReadiness.OFFLINE.name, blocked.first().readiness)
    }

    @Test
    fun proofRequiresARealFrameAndDuplicateDispatchCannotRepeatEffects() = runBlocking {
        val trace = trace()
        var calls = 0
        repeat(2) {
            trace.invoke("task", "execute_shell", "step-$it", "call", { true }) {
                val attempt = checkNotNull(currentCoroutineContext()[TaskDeviceAttempt])
                attempt.prepareRemote(node, "remote-run")
                assertNull(records.last().actual)
                calls++
                attempt.observed(paired)
                attempt.ended()
                "output"
            }
        }
        assertEquals(1, calls)
        val reopened = TaskDeviceReceipt.read(records.last().encoded())
        assertEquals(DeviceReceiptPhase.ENDED, reopened?.phase)
        assertEquals("remote-run", reopened?.executionId)
        assertEquals("Editing station", reopened?.actual?.name)
        assertFalse(records.last().encoded().contains(node.encryptedNodeToken))
    }

    @Test
    fun interruptedAfterSubmissionRecordsUnknownLocationUntilObserved() = runBlocking {
        for (observed in listOf(false, true)) {
            val thrown = runCatching {
                trace().invoke("task", "execute_node_script", "step-$observed", "call-$observed", { true }) {
                    val attempt = checkNotNull(currentCoroutineContext()[TaskDeviceAttempt])
                    attempt.prepareRemote(node, "attempt")
                    if (observed) attempt.observed(paired)
                    throw CancellationException("interrupted")
                }
            }.exceptionOrNull()
            assertTrue(thrown is CancellationException)
            assertEquals(DeviceReceiptPhase.INTERRUPTED, records.last().phase)
            assertEquals(if (observed) paired else null, records.last().actual)
        }
    }

    @Test
    fun pairingAndAuthorizationAreRecheckedImmediatelyBeforeSending() = runBlocking {
        val changed = node.copy(encryptedNodeToken = "other")
        assertFalse(paired.allows(changed))
        assertFalse(paired.allows(node.copy(createdAt = 2)))
        assertFalse(paired.allows(node.copy(nodeId = "elsewhere")))
        assertTrue(paired.allows(node.copy(name = "renamed")))
        val runtime = ComputeTargetRouter({ listOf(changed) }, { mapOf("work" to snapshot) })
        assertTrue(runCatching { runtime.requireCurrent(node) }.isFailure)
        var current = true
        var effects = 0
        val failure = runCatching {
            trace().invoke("task", "execute_shell", "s", "call", { current }) {
                current = false
                checkNotNull(currentCoroutineContext()[TaskDeviceAttempt]).prepareRemote(node, "attempt")
                effects++
                "unexpected"
            }
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(0, effects)
        assertEquals(DeviceReceiptPhase.BLOCKED, records.last().phase)
    }

    @Test
    fun automaticSelectionAndObservedPhoneSurviveReopeningWithoutUsingCurrentPreference() = runBlocking {
        trace(TaskDeviceChoice.auto).invoke("task", "execute_python_script", "step", "call", { true }) {
            val attempt = checkNotNull(currentCoroutineContext()[TaskDeviceAttempt])
            attempt.prepareLocal()
            attempt.observed(TaskDeviceChoice.phone)
            attempt.ended()
            "result"
        }
        val task = BotTaskEntity(taskId = "task", botId = "bot", originSessionId = "original")
        val run = TaskRunEntity(runId = "run", taskId = task.taskId, attempt = 3)
        val events = records.mapIndexed { index, receipt ->
            BotEventEntity(
                eventId = "event-$index", botId = task.botId, originSessionId = task.originSessionId, taskId = task.taskId,
                runId = run.runId, sequence = index.toLong(), kind = BotEventKind.TASK_DEVICE_RECEIPT,
                payloadRef = receipt.encoded(), createdAt = index + 1L,
            )
        }
        val merged = events + events.last().copy(originSessionId = "elsewhere") + events.last().copy(runId = "other")
        val history = buildTaskHistory(task, listOf(run), emptyList(), emptyList(), merged)
        val row = history.entries.map { it.event }.filterIsInstance<TaskHistoryEvent.Device>().single()
        assertEquals(3, row.attempt)
        assertEquals(TaskDeviceChoice.auto, row.receipt.selected)
        assertEquals(TaskDeviceChoice.phone, row.receipt.actual)
        val lost = records.first().copy(process = "previous-process")
        assertEquals(DeviceReceiptPhase.INTERRUPTED, lost.forHistory(run).phase)
        assertEquals(DeviceReceiptPhase.ENDED, row.receipt.copy(process = "previous-process").forHistory(run).phase)
    }

    @Test
    fun wrongResolverOrUnsupportedBindingNeverProducesLocalAdmission() {
        val local = ExecutionTargetResolution.Ready(io.zer0.muse.data.computenode.ExecutionPlace.Phone, "local")
        assertFalse(matchesDeviceSelection(paired, DeviceOperation.SHELL, local))
        assertFalse(matchesDeviceSelection(paired, DeviceOperation.NODE, ExecutionTargetResolution.Auto))
        val old = TaskDeviceChoice.capture(TaskExecutionTargetBinding.decode("node:work"), null)
        val resolution = ExecutionTargetResolver.resolve("node:work", listOf(node), mapOf("work" to snapshot))
        assertFalse(matchesDeviceSelection(old, DeviceOperation.PYTHON, resolution))
    }

    @Test
    fun localProcessAndForeignTaskCannotBypassPinnedPairing() = runBlocking {
        var calls = 0
        val trace = trace()
        trace.invoke("other", "execute_shell", "s", "c", { true }) { calls++; "wrong" }
        val refusal = runCatching {
            trace.invoke("task", "execute_shell", "s", "c", { true }) {
                checkNotNull(currentCoroutineContext()[TaskDeviceAttempt]).prepareLocal()
                calls++
                "wrong"
            }
        }.exceptionOrNull()
        assertTrue(refusal is IllegalStateException)
        assertEquals(0, calls)
        assertEquals(DeviceReceiptPhase.BLOCKED, records.last().phase)
        assertNull(records.last().actual)
        val forged = records.last().copy(phase = DeviceReceiptPhase.ENDED, actual = TaskDeviceChoice.phone)
        assertNull(TaskDeviceReceipt.read(forged.encoded()))
    }

    @Test
    fun revokedBeforeSubmitDoesNotClaimAnActualDevice() = runBlocking {
        val changed = node.copy(encryptedNodeToken = "revoked-and-replaced")
        var calls = 0
        val result = runCatching {
            trace().invoke("task", "execute_python_script", "s", "c", { true }) {
                checkNotNull(currentCoroutineContext()[TaskDeviceAttempt]).prepareRemote(changed, "remote")
                calls++
                "unexpected"
            }
        }
        assertTrue(result.isFailure)
        assertEquals(0, calls)
        assertEquals(DeviceReceiptPhase.BLOCKED, records.last().phase)
        assertNull(records.last().actual)
    }
}
