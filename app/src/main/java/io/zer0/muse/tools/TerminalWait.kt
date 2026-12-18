package io.zer0.muse.tools

import io.zer0.common.ProcessWriteGate
import io.zer0.muse.terminal.TerminalJobOutcome
import io.zer0.muse.terminal.TerminalJobRegistry
import io.zer0.muse.terminal.classifyTerminalJobOutcome
import kotlinx.serialization.Serializable

/** Only process evidence belongs in the journal. The command, output and user label stay with the live handle. */
@Serializable
data class TerminalWait(
    val jobId: String,
    val spaceId: String,
    val generation: Long,
    val state: TerminalJobRegistry.State = TerminalJobRegistry.State.RUNNING,
    val exitCode: Int? = null,
) {
    val taskId get() = "terminal:$jobId"
    val outcome get() = classifyTerminalJobOutcome(state, exitCode)
    val confirmedZero get() = outcome == TerminalJobOutcome.EXITED_OK

    internal fun pending() = copy(state = TerminalJobRegistry.State.RUNNING, exitCode = null)
    internal fun lost() = copy(state = TerminalJobRegistry.State.LOST, exitCode = null)

    internal fun owns(
        task: DeferredResultStore.DeferredTask,
        session: String,
        assistant: String?,
        space: String,
    ): Boolean {
        val origin = task.origin ?: return false
        return task.taskId == taskId && task.terminal == this && task.parentSessionId == session &&
            origin.surface == DelegationOrigin.Surface.CHAT && origin.sessionId == session &&
            !assistant.isNullOrBlank() && origin.assistantId == assistant && spaceId == space &&
            !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation
    }
}

internal fun observeTerminalWait(
    registry: TerminalJobRegistry,
    store: DeferredResultStore,
    job: TerminalJobRegistry.StartedJob,
    origin: DelegationOrigin,
): Boolean {
    val session = origin.sessionId
    if (origin.surface != DelegationOrigin.Surface.CHAT || origin.assistantId.isNullOrBlank() ||
        job.taskId != null || job.spaceId.isBlank() || origin.turnId.isBlank() || origin.runId.isBlank() ||
        origin.anchorMessageId.isBlank() || origin.branchId.isBlank() || !registry.ownsStartedJob(job, session) ||
        !registry.matchesOwner(job.jobId, session, origin.assistantId, job.spaceId)
    ) return false
    val wait = TerminalWait(job.jobId, job.spaceId, job.generation)
    if (!store.awaitTerminal(origin, wait)) return false
    // The registry also replays an exit that raced the durable wait registration.
    val handle = registry.observeCompletion(job.jobId, session) { state, exit ->
        if (!ProcessWriteGate.restoring && ProcessWriteGate.generation == job.generation) {
            store.settleTerminal(wait.copy(state = state, exitCode = exit))
        }
    }
    if (handle == null) store.settleTerminal(wait.lost())
    return true
}
