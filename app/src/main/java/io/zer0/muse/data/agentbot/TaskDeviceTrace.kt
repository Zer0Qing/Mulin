package io.zer0.muse.data.agentbot

import io.zer0.common.Logger
import io.zer0.muse.computenode.ExecutionReadiness
import io.zer0.muse.computenode.ExecutionTargetResolution
import io.zer0.muse.computenode.TaskExecutionTargetBinding
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import io.zer0.muse.terminal.TerminalJobRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** 只跟随当前任务的工具调用，避免嵌套执行者使用另一会话的设备。 */
internal class TaskDeviceRun(
    val selection: TaskDeviceChoice,
    private val scope: CoroutineScope,
    private val taskId: String,
    val runId: String,
    private val revision: Int,
    private val resolve: suspend (TaskExecutionTargetBinding) -> ExecutionTargetResolution,
    private val record: suspend (TaskDeviceReceipt) -> Boolean,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<TaskDeviceRun>

    suspend fun invoke(
        ownerTaskId: String?,
        name: String,
        stepId: String,
        callId: String,
        authorized: suspend () -> Boolean,
        execute: suspend () -> String,
    ): String {
        val operation = DeviceOperation.tool(name) ?: return execute()
        if (ownerTaskId != taskId || (stepId.isBlank() && callId.isBlank())) return REFUSED
        val receipt = TaskDeviceReceipt(
            operationId = goalLedgerKey(taskId, runId, callId.ifBlank { stepId }),
            revision = revision,
            kind = operation,
            selected = selection,
            phase = DeviceReceiptPhase.PREPARED,
            process = TaskDeviceReceipt.processIdentity,
        )
        if (!record(receipt)) return REFUSED
        val attempt = TaskDeviceAttempt(receipt, scope, authorized, record)
        try {
            val binding = TaskExecutionTargetBinding.decode(selection.key)
            val resolution = resolve(binding)
            if (!matchesDeviceSelection(selection, operation, resolution) || !authorized()) {
                attempt.block((resolution as? ExecutionTargetResolution.Blocked)?.readiness)
                return REFUSED
            }
            return withContext(attempt) { execute() }
        } finally {
            attempt.closeCall()
        }
    }
}

internal fun matchesDeviceSelection(choice: TaskDeviceChoice, operation: DeviceOperation, resolution: ExecutionTargetResolution): Boolean =
    when (resolution) {
        ExecutionTargetResolution.Auto -> choice.key == "auto"
        is ExecutionTargetResolution.Blocked -> false
        is ExecutionTargetResolution.Ready ->
            resolution.route == choice.key && resolution.place.stableKey == choice.key &&
                (!choice.remote || (choice.pairing.isNotBlank() && operation != DeviceOperation.TERMINAL))
    }

private const val REFUSED = "Error: Execution device unavailable or authorization changed. No fallback was attempted."

/** 先保存提交意图。只在进程已创建、终端已受理或远端已返回帧后登记实际位置。 */
internal class TaskDeviceAttempt(
    @Volatile private var state: TaskDeviceReceipt,
    private val scope: CoroutineScope,
    private val authorized: suspend () -> Boolean,
    private val record: suspend (TaskDeviceReceipt) -> Boolean,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<TaskDeviceAttempt>

    val operationId: String get() = state.operationId

    suspend fun prepareLocal() {
        currentCoroutineContext().ensureActive()
        check(state.selected.key in setOf("auto", "local") && authorized()) { REFUSED }
        submit("")
    }

    suspend fun prepareRemote(node: RemoteComputeNodeEntity, executionId: String) {
        currentCoroutineContext().ensureActive()
        check(executionId.isNotBlank() && state.selected.allows(node) && authorized()) { REFUSED }
        submit(executionId)
    }

    private suspend fun submit(executionId: String) {
        check(state.phase == DeviceReceiptPhase.PREPARED)
        val next = state.copy(phase = DeviceReceiptPhase.SUBMITTING, executionId = executionId)
        check(record(next)) { REFUSED }
        state = next
        if (!authorized()) {
            block(ExecutionReadiness.AUTHORIZATION_REQUIRED)
            error(REFUSED)
        }
        currentCoroutineContext().ensureActive()
    }

    suspend fun observed(place: TaskDeviceChoice, executionId: String = state.executionId) {
        if (state.phase == DeviceReceiptPhase.OBSERVED) return
        check(state.phase == DeviceReceiptPhase.SUBMITTING && place.key != "auto")
        check(state.selected.key == "auto" || state.selected.key == place.key)
        update(state.copy(phase = DeviceReceiptPhase.OBSERVED, actual = place, executionId = executionId))
    }

    suspend fun ended(interrupted: Boolean = false) {
        val phase = if (interrupted) DeviceReceiptPhase.INTERRUPTED else DeviceReceiptPhase.ENDED
        update(state.copy(phase = phase))
    }

    suspend fun block(reason: ExecutionReadiness? = null) {
        update(state.copy(phase = DeviceReceiptPhase.BLOCKED, readiness = reason?.name))
    }

    suspend fun terminal(job: TerminalJobRegistry.StartedJob, registry: TerminalJobRegistry) {
        observed(TaskDeviceChoice.phone, job.jobId)
        registry.observeCompletion(job.jobId, job.ownerSessionId) { result, _ ->
            scope.launch {
                ended(result == TerminalJobRegistry.State.LOST || result == TerminalJobRegistry.State.KILLED)
            }
        }
    }

    suspend fun closeCall() {
        when (state.phase) {
            DeviceReceiptPhase.PREPARED -> block()
            DeviceReceiptPhase.SUBMITTING -> ended(interrupted = true)
            DeviceReceiptPhase.OBSERVED -> if (state.kind != DeviceOperation.TERMINAL) ended(interrupted = true)
            DeviceReceiptPhase.BLOCKED, DeviceReceiptPhase.INTERRUPTED, DeviceReceiptPhase.ENDED -> Unit
        }
    }

    private suspend fun update(next: TaskDeviceReceipt) = withContext(NonCancellable) {
        state = next
        try {
            record(next)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w("TaskDevice", "Device evidence unavailable after dispatch; retain the prior attempt", error)
        }
    }
}
