package io.zer0.muse.data.agentbot

import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.computenode.BotLiveNodeControl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Uses the scheduler's tick lock for command application and attempt cleanup. */
internal class BotLiveSchedulerQueue(
    private val repository: AgentBotRepository,
    private val ledger: BotLiveLedger,
    private val scope: CoroutineScope,
    private val wake: () -> Unit,
    private val pauseNode: suspend (String, Boolean) -> Boolean = BotLiveNodeControl::pause,
    private val invalidateWeb: suspend (String) -> Unit = BotLiveWeb::invalidate,
    private val prepareWeb: suspend (BotLiveLedger, BotLiveCommandClaim) -> Boolean? = BotLiveWeb::prepareControl,
    continueReceipt: suspend (BotLiveReceipt, BotLiveWakeWork, suspend () -> Boolean, () -> Unit) -> BotLiveWakeNext? =
        { _, _, _, _ -> null },
) {
    private val attempts = ConcurrentHashMap<String, BotLiveSchedulerAttempt>()
    private val claims = mutableMapOf<String, BotLiveCommandClaim>()
    private val nodeStops = mutableMapOf<String, NodeStop>()
    private var recoveredGeneration: Long? = null
    private val receipts = BotLiveWakeQueue(ledger, scope, wake, continueReceipt)

    val explainingReceipt: Boolean get() = receipts.isRunning

    private data class NodeStop(val claim: BotLiveCommandClaim, val cancel: Boolean, val reply: Deferred<Boolean>)

    fun track(run: TaskRunEntity, generation: Long, job: Job) {
        attempts[run.taskId] = BotLiveSchedulerAttempt(run, generation, job)
    }

    fun markStopped(run: TaskRunEntity, reason: String) {
        attempts[run.taskId]?.takeIf { it.run.runId == run.runId }?.markForSettlement(reason)
    }

    fun executorIsActive(binding: BotLiveBinding): Boolean = attempts[binding.taskId]?.let {
        it.run.runId == binding.runId && it.generation == binding.generation &&
            it.stopReason == null && it.job.isActive
    } == true

    fun stop(run: TaskRunEntity, reason: String): Boolean = attempts[run.taskId]?.takeIf { it.run.runId == run.runId }?.stop(reason) == true

    fun stopAll(reason: String) {
        attempts.values.filterNot { it.job.isCompleted }.forEach { it.stop(reason) }
    }

    suspend fun drive(generation: Long, mayExplain: () -> Boolean = { false }, onExplanationStarted: () -> Unit = {}) {
        if (ProcessWriteGate.restoring || generation != ProcessWriteGate.generation) return
        val recovered = ledger.recoverInterrupted(generation)
        if (recoveredGeneration != generation || recovered > 0) {
            recoverUntracked(generation)
            recoveredGeneration = generation
        }
        val taskIds = ledger.pendingControlTaskIds(generation).toSet() + attempts.keys + claims.keys
        for (taskId in taskIds) {
            val state = ledger.get(taskId)
            val attempt = attempts[taskId]
            if (attempt != null && !settleAttempt(attempt, state, generation)) continue
            if (state?.hasPendingControl == true) {
                applyNext(state, generation)
            } else {
                claims.remove(taskId)
                nodeStops.remove(taskId)?.reply?.cancel()
            }
        }
        receipts.drive(generation, mayExplain, onExplanationStarted)
    }

    private suspend fun recoverUntracked(generation: Long) {
        for (run in repository.runningRuns()) {
            if (run.taskId !in attempts.keys && repository.getTask(run.taskId)?.nativeLive == true &&
                ledger.get(run.taskId)?.hasPendingControl != true
            ) {
                repository.parkStoppedLiveRun(run, generation, "recovery")
            }
        }
        for (task in repository.reviewingTasks()) {
            if (task.nativeLive && task.taskId !in attempts.keys && ledger.get(task.taskId)?.hasPendingControl != true) {
                repository.interruptedReviewReceipt(task)?.let { (run, _) ->
                    repository.parkStoppedLiveRun(run, generation, "review_needs_verification")
                }
            }
        }
    }

    private suspend fun settleAttempt(attempt: BotLiveSchedulerAttempt, state: BotLiveState?, generation: Long): Boolean {
        val run = attempt.run
        val stop = when {
            attempt.generation != generation || state == null || state.binding.runId != run.runId ||
                !BotLiveFeatures.enabled(state.binding.botId) -> "authorization_changed"
            state.hasPendingControl -> "control_pending"
            state.phase !in setOf(BotLivePhase.RUNNING, BotLivePhase.WAITING_RESULT) && !state.phase.terminal ->
                "execution_unavailable"
            else -> attempt.stopReason
        }
        if (!attempt.job.isCompleted) {
            if (stop != null) attempt.stop(stop)
            return false
        }
        if (stop != null && attempt.generation == generation && state?.hasPendingControl != true) {
            val parked = repository.parkStoppedLiveRun(run, generation, stop)
            if (!parked && repository.getTask(run.taskId)?.status in EXECUTOR_STATUSES) return false
        }
        attempts.remove(run.taskId, attempt)
        return true
    }

    private suspend fun applyNext(state: BotLiveState, generation: Long) {
        val binding = state.binding
        val taskId = binding.taskId
        val claim = claims[taskId]?.takeIf {
            it.binding == binding && it.command.sequence == state.appliedSequence + 1
        } ?: ledger.claimCommand(binding) ?: return
        claims[taskId] = claim
        val sourceValid = claim.command.sourceMessageId == null || ledger.commandSource(claim)?.let {
            claim.command.kind != BotLiveCommandKind.AMEND || it.content.isNotBlank()
        } == true
        if (ProcessWriteGate.restoring || generation != ProcessWriteGate.generation) return
        val cancel = sourceValid && claim.command.kind in STOP_COMMANDS
        if (!nodeStopped(claim, cancel)) return

        val afterAck = ledger.get(taskId) ?: return
        if (afterAck.binding != claim.binding || afterAck.appliedSequence + 1 != claim.command.sequence) return
        val webControl = claim.command.kind in WEB_COMMANDS
        val webReady = !webControl || (sourceValid && prepareWeb(ledger, claim) == true)
        if (sourceValid && (cancel || claim.command.kind == BotLiveCommandKind.AMEND)) {
            invalidateWeb(taskId)
        }
        val task = repository.getTask(taskId) ?: return
        if (task.status in EXECUTOR_STATUSES) {
            val run = repository.listRuns(taskId).firstOrNull()?.takeIf { it.runId == binding.runId } ?: return
            if (!repository.parkStoppedLiveRun(run, generation, "control_pending")) return
        }
        val settled = when {
            !sourceValid || !webReady -> ledger.acknowledgeCommand(claim, BotLiveCommandOutcome.NEEDS_CONFIRMATION) != null
            cancel -> {
                repository.requestTaskCancellation(task, generation, claim) &&
                    repository.settleTaskCancellation(task, generation, claim)
            }
            else -> ledger.acknowledgeCommand(claim, BotLiveCommandOutcome.APPLIED) != null
        }
        if (settled) {
            claims.remove(taskId)
            nodeStops.remove(taskId)
            if (ledger.get(taskId)?.hasPendingControl == true) wake()
        }
    }

    private suspend fun nodeStopped(claim: BotLiveCommandClaim, cancel: Boolean): Boolean {
        val taskId = claim.binding.taskId
        val existing = nodeStops[taskId]
        val stop = if (existing?.claim == claim && existing.cancel == cancel) {
            existing
        } else {
            existing?.reply?.cancel()
            val acknowledged = AtomicBoolean(false)
            val reply = scope.async(start = CoroutineStart.UNDISPATCHED) {
                try {
                    pauseNode(taskId, cancel).also(acknowledged::set)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w("BotLiveSchedulerQueue", "Node stop is awaiting verification: ${e.javaClass.simpleName}")
                    false
                }
            }
            reply.invokeOnCompletion { if (acknowledged.get()) wake() }
            NodeStop(claim, cancel, reply).also { nodeStops[taskId] = it }
        }
        if (!stop.reply.isCompleted) return false
        if (stop.reply.isCancelled) {
            nodeStops.remove(taskId)
            return false
        }
        val stopped = stop.reply.await()
        if (!stopped) nodeStops.remove(taskId)
        return stopped
    }

    private companion object {
        val STOP_COMMANDS = setOf(BotLiveCommandKind.CANCEL, BotLiveCommandKind.REVOKE)
        val WEB_COMMANDS = setOf(BotLiveCommandKind.TAKEOVER, BotLiveCommandKind.RETURN)
        val EXECUTOR_STATUSES = setOf(BotTaskStatus.RUNNING, BotTaskStatus.WAITING_APPROVAL, BotTaskStatus.REVIEWING)
    }
}
