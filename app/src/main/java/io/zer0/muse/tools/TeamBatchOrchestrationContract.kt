package io.zer0.muse.tools

import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.max

/**
 * Single-turn tool access mode used by the batch scheduler to separate
 * parallelizable read-only operations from strictly serialized mutations.
 */
enum class ToolCallAccessMode {
    READ_ONLY,
    WRITE,
}

/**
 * Approval state attached to a scheduled tool call before batch execution.
 * Composition and batch scheduling must never bypass unapproved writes.
 */
enum class ToolCallApprovalGate {
    NOT_REQUIRED,
    APPROVED,
    REQUIRED_UNAPPROVED,
}

/**
 * Execution mode of a single scheduled wave within one assistant turn.
 */
enum class ToolWaveMode {
    PARALLEL_READ,
    SERIAL,
}

/**
 * Descriptor of one tool invocation scheduled within a single assistant turn.
 */
data class ScheduledToolCall(
    val callId: String,
    val toolName: String,
    val accessMode: ToolCallAccessMode,
    val resourceKey: String,
    val approvalGate: ToolCallApprovalGate = ToolCallApprovalGate.NOT_REQUIRED,
)

/**
 * A batch wave produced by [partitionToolBatch].
 *
 * Waves execute sequentially in [waveIndex] order. Within a [ToolWaveMode.PARALLEL_READ]
 * wave, all calls are read-only and bounded by the configured concurrency cap.
 */
data class ToolBatchWave(
    val waveIndex: Int,
    val calls: List<ScheduledToolCall>,
    val mode: ToolWaveMode,
) {
    val parallelizable: Boolean
        get() = mode == ToolWaveMode.PARALLEL_READ && calls.size > 1
}

/**
 * Deterministic per-call outcome returned by [executeToolBatch].
 */
sealed interface ToolCallExecutionOutcome {
    val callId: String
    val toolName: String

    data class Succeeded(
        override val callId: String,
        override val toolName: String,
        val output: String,
    ) : ToolCallExecutionOutcome

    data class Failed(
        override val callId: String,
        override val toolName: String,
        val reason: String,
    ) : ToolCallExecutionOutcome

    data class ApprovalBlocked(
        override val callId: String,
        override val toolName: String,
        val reason: String,
    ) : ToolCallExecutionOutcome
}

private const val TAG_TEAM_BATCH = "TeamBatchOrchestration"
private const val GLOBAL_EXCLUSIVE_RESOURCE = "__global__"

/**
 * Normalizes a file or directory resource key into canonical slash-separated form.
 * Blank keys collapse to a global exclusive key so untargeted writes never race.
 */
fun normalizeToolResourceKey(raw: String): String {
    val cleaned = raw.trim()
        .replace('\\', '/')
        .replace(Regex("/+"), "/")
        .trimEnd('/')
    return cleaned.ifEmpty { GLOBAL_EXCLUSIVE_RESOURCE }
}

private fun parentDirectoryKey(normalizedKey: String): String {
    if (normalizedKey == GLOBAL_EXCLUSIVE_RESOURCE) return GLOBAL_EXCLUSIVE_RESOURCE
    val lastSlash = normalizedKey.lastIndexOf('/')
    return if (lastSlash <= 0) normalizedKey else normalizedKey.substring(0, lastSlash)
}

/**
 * Checks whether two resource keys conflict on the same file, same parent directory,
 * or an ancestor/descendant directory relationship.
 */
fun hasDirectoryOrResourceConflict(
    firstResourceKey: String,
    secondResourceKey: String,
): Boolean {
    val first = normalizeToolResourceKey(firstResourceKey)
    val second = normalizeToolResourceKey(secondResourceKey)
    if (first == GLOBAL_EXCLUSIVE_RESOURCE || second == GLOBAL_EXCLUSIVE_RESOURCE) return true
    if (first == second) return true
    if (first.startsWith("$second/") || second.startsWith("$first/")) return true
    return parentDirectoryKey(first) == parentDirectoryKey(second)
}

/**
 * Partitions single-turn tool calls into ordered execution waves.
 *
 * Invariants:
 * - Consecutive read-only calls are grouped into [ToolWaveMode.PARALLEL_READ] waves,
 *   each capped at [maxParallelReads].
 * - Every write call is isolated in its own [ToolWaveMode.SERIAL] wave so mutations
 *   targeting the same resource or directory execute strictly in submission order.
 * - Flattening all waves always matches the original [calls] order.
 */
fun partitionToolBatch(
    calls: List<ScheduledToolCall>,
    maxParallelReads: Int = 4,
): List<ToolBatchWave> {
    require(maxParallelReads >= 1) { "maxParallelReads must be >= 1, got $maxParallelReads" }
    if (calls.isEmpty()) return emptyList()

    val waves = mutableListOf<ToolBatchWave>()
    val pendingReads = mutableListOf<ScheduledToolCall>()

    fun flushPendingReads() {
        if (pendingReads.isEmpty()) return
        pendingReads.chunked(maxParallelReads).forEach { chunk ->
            waves += ToolBatchWave(
                waveIndex = waves.size,
                calls = chunk,
                mode = ToolWaveMode.PARALLEL_READ,
            )
        }
        pendingReads.clear()
    }

    for (call in calls) {
        when (call.accessMode) {
            ToolCallAccessMode.READ_ONLY -> pendingReads += call
            ToolCallAccessMode.WRITE -> {
                flushPendingReads()
                waves += ToolBatchWave(
                    waveIndex = waves.size,
                    calls = listOf(call),
                    mode = ToolWaveMode.SERIAL,
                )
            }
        }
    }
    flushPendingReads()
    return waves
}

/**
 * Executes a single-turn tool batch according to [partitionToolBatch] while enforcing
 * per-call approval gates and preserving deterministic result ordering matching [calls].
 */
suspend fun executeToolBatch(
    calls: List<ScheduledToolCall>,
    maxParallelReads: Int = 4,
    executor: suspend (ScheduledToolCall) -> String,
): List<ToolCallExecutionOutcome> {
    val waves = partitionToolBatch(calls, maxParallelReads)
    val outcomesByCallId = LinkedHashMap<String, ToolCallExecutionOutcome>(calls.size)

    suspend fun runSingle(call: ScheduledToolCall): ToolCallExecutionOutcome {
        if (call.approvalGate == ToolCallApprovalGate.REQUIRED_UNAPPROVED) {
            return ToolCallExecutionOutcome.ApprovalBlocked(
                callId = call.callId,
                toolName = call.toolName,
                reason = "Approval is required before executing ${call.toolName}",
            )
        }
        return try {
            ToolCallExecutionOutcome.Succeeded(
                callId = call.callId,
                toolName = call.toolName,
                output = executor(call),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (error: Exception) {
            Logger.w(TAG_TEAM_BATCH, "Tool call ${call.callId} (${call.toolName}) failed during batch execution", error)
            ToolCallExecutionOutcome.Failed(
                callId = call.callId,
                toolName = call.toolName,
                reason = error.message?.takeIf { it.isNotBlank() } ?: error::class.simpleName.orEmpty(),
            )
        }
    }

    for (wave in waves) {
        when (wave.mode) {
            ToolWaveMode.PARALLEL_READ -> {
                val waveOutcomes = coroutineScope {
                    wave.calls.map { call ->
                        async { runSingle(call) }
                    }.awaitAll()
                }
                waveOutcomes.forEach { outcomesByCallId[it.callId] = it }
            }
            ToolWaveMode.SERIAL -> {
                for (call in wave.calls) {
                    val outcome = runSingle(call)
                    outcomesByCallId[outcome.callId] = outcome
                }
            }
        }
    }

    return calls.map { call ->
        outcomesByCallId[call.callId] ?: ToolCallExecutionOutcome.Failed(
            callId = call.callId,
            toolName = call.toolName,
            reason = "Missing execution outcome for scheduled call ${call.callId}",
        )
    }
}

/**
 * Lifecycle states observable for every task submitted to [SubagentConcurrencyLimiter].
 */
enum class SubagentTaskState {
    QUEUED,
    RUNNING,
    COMPLETED,
    CANCELLED,
    FAILED,
}

/**
 * Point-in-time status snapshot for a single subagent task.
 */
data class SubagentTaskSnapshot(
    val taskId: String,
    val label: String,
    val state: SubagentTaskState,
    val queuePosition: Int?,
    val failureReason: String? = null,
)

/**
 * Point-in-time queue summary exposing active, waiting, and terminal tasks.
 */
data class SubagentQueueSnapshot(
    val maxConcurrent: Int,
    val runningIds: List<String>,
    val queuedIds: List<String>,
    val tasks: Map<String, SubagentTaskSnapshot>,
)

/**
 * Typed outcome for a task submitted to [SubagentConcurrencyLimiter].
 */
sealed interface SubagentExecutionResult<out T> {
    val taskId: String

    data class Completed<T>(
        override val taskId: String,
        val value: T,
    ) : SubagentExecutionResult<T>

    data class Cancelled(
        override val taskId: String,
    ) : SubagentExecutionResult<Nothing>

    data class Failed(
        override val taskId: String,
        val reason: String,
    ) : SubagentExecutionResult<Nothing>

    data class RejectedLimitExceeded(
        override val taskId: String,
        val maxTotalDispatches: Int,
    ) : SubagentExecutionResult<Nothing>
}

/**
 * Bounded FIFO concurrency queue for subagent tasks with explicit observable states
 * ([SubagentTaskState.RUNNING], [SubagentTaskState.QUEUED], [SubagentTaskState.CANCELLED],
 * [SubagentTaskState.COMPLETED], [SubagentTaskState.FAILED]).
 *
 * Uses event-driven [CompletableDeferred] gates instead of busy polling so queued tasks
 * wake immediately on slot release or explicit cancellation.
 */
class SubagentConcurrencyLimiter(
    val maxConcurrent: Int,
    val maxTotalDispatches: Int = DEFAULT_MAX_TOTAL_DISPATCHES,
) {
    init {
        require(maxConcurrent >= 1) { "maxConcurrent must be >= 1, got $maxConcurrent" }
        require(maxTotalDispatches >= 1) { "maxTotalDispatches must be >= 1, got $maxTotalDispatches" }
    }

    companion object {
        const val DEFAULT_MAX_TOTAL_DISPATCHES = 200
    }

    private data class QueuedEntry(
        val taskId: String,
        val gate: CompletableDeferred<Boolean>,
    )

    private val lock = ReentrantLock()
    private val runningIds = LinkedHashSet<String>()
    private val waitQueue = ArrayDeque<QueuedEntry>()
    private val taskStates = LinkedHashMap<String, SubagentTaskSnapshot>()
    private val runningJobs = HashMap<String, Job>()
    private val apiCancelledIds = HashSet<String>()
    private var totalDispatches: Int = 0

    fun snapshot(): SubagentQueueSnapshot = lock.withLock {
        SubagentQueueSnapshot(
            maxConcurrent = maxConcurrent,
            runningIds = runningIds.toList(),
            queuedIds = waitQueue.map { it.taskId },
            tasks = LinkedHashMap(taskStates),
        )
    }

    fun stateOf(taskId: String): SubagentTaskState? = lock.withLock {
        taskStates[taskId]?.state
    }

    /**
     * Cancels a [SubagentTaskState.QUEUED] or [SubagentTaskState.RUNNING] task by ID.
     *
     * Returns true if the task was active or queued and transitioned to cancellation.
     */
    fun cancel(taskId: String): Boolean {
        var gateToReject: CompletableDeferred<Boolean>? = null
        var jobToCancel: Job? = null
        val cancelled = lock.withLock {
            val queuedIndex = waitQueue.indexOfFirst { it.taskId == taskId }
            if (queuedIndex >= 0) {
                val entry = waitQueue.removeAt(queuedIndex)
                gateToReject = entry.gate
                apiCancelledIds += taskId
                val previous = taskStates[taskId]
                taskStates[taskId] = SubagentTaskSnapshot(
                    taskId = taskId,
                    label = previous?.label ?: taskId,
                    state = SubagentTaskState.CANCELLED,
                    queuePosition = null,
                )
                refreshQueuePositionsLocked()
                true
            } else if (taskId in runningIds) {
                apiCancelledIds += taskId
                jobToCancel = runningJobs[taskId]
                val previous = taskStates[taskId]
                taskStates[taskId] = SubagentTaskSnapshot(
                    taskId = taskId,
                    label = previous?.label ?: taskId,
                    state = SubagentTaskState.CANCELLED,
                    queuePosition = null,
                )
                true
            } else {
                false
            }
        }
        gateToReject?.complete(false)
        jobToCancel?.cancel(CancellationException("Subagent task $taskId cancelled"))
        return cancelled
    }

    /**
     * Submits a task under the concurrency cap. If slots are full, the task enters
     * [SubagentTaskState.QUEUED] until promoted in FIFO order or cancelled.
     */
    suspend fun <T> submit(
        taskId: String,
        label: String = taskId,
        block: suspend () -> T,
    ): SubagentExecutionResult<T> {
        var waitGate: CompletableDeferred<Boolean>? = null
        var rejectedLimit = false

        lock.withLock {
            require(taskId.isNotBlank()) { "taskId must not be blank" }
            require(taskId !in runningIds && waitQueue.none { it.taskId == taskId }) {
                "Task $taskId is already running or queued"
            }
            if (totalDispatches >= maxTotalDispatches) {
                rejectedLimit = true
            } else {
                totalDispatches += 1
                apiCancelledIds.remove(taskId)
                if (runningIds.size < maxConcurrent) {
                    runningIds += taskId
                    taskStates[taskId] = SubagentTaskSnapshot(
                        taskId = taskId,
                        label = label,
                        state = SubagentTaskState.RUNNING,
                        queuePosition = null,
                    )
                } else {
                    val gate = CompletableDeferred<Boolean>()
                    waitQueue.addLast(QueuedEntry(taskId = taskId, gate = gate))
                    taskStates[taskId] = SubagentTaskSnapshot(
                        taskId = taskId,
                        label = label,
                        state = SubagentTaskState.QUEUED,
                        queuePosition = waitQueue.size,
                    )
                    waitGate = gate
                }
            }
        }

        if (rejectedLimit) {
            return SubagentExecutionResult.RejectedLimitExceeded(
                taskId = taskId,
                maxTotalDispatches = maxTotalDispatches,
            )
        }

        val gate = waitGate
        if (gate != null) {
            val admitted = try {
                gate.await()
            } catch (ce: CancellationException) {
                var promotedGate: CompletableDeferred<Boolean>? = null
                lock.withLock {
                    val queuedIndex = waitQueue.indexOfFirst { it.taskId == taskId }
                    if (queuedIndex >= 0) {
                        waitQueue.removeAt(queuedIndex)
                        refreshQueuePositionsLocked()
                    } else if (runningIds.remove(taskId)) {
                        promotedGate = promoteNextWaiterLocked()
                    }
                    taskStates[taskId] = SubagentTaskSnapshot(
                        taskId = taskId,
                        label = label,
                        state = SubagentTaskState.CANCELLED,
                        queuePosition = null,
                    )
                }
                promotedGate?.complete(true)
                throw ce
            }
            if (!admitted) {
                return SubagentExecutionResult.Cancelled(taskId = taskId)
            }
        }

        return try {
            val value = coroutineScope {
                val deferred: Deferred<T> = async(start = CoroutineStart.LAZY) { block() }
                val alreadyCancelled = lock.withLock {
                    if (taskId in apiCancelledIds) {
                        true
                    } else {
                        runningJobs[taskId] = deferred
                        false
                    }
                }
                if (alreadyCancelled) {
                    deferred.cancel(CancellationException("Subagent task $taskId cancelled before start"))
                } else {
                    deferred.start()
                }
                deferred.await()
            }
            completeAndPromote(taskId = taskId, label = label, state = SubagentTaskState.COMPLETED, failureReason = null)
            SubagentExecutionResult.Completed(taskId = taskId, value = value)
        } catch (ce: CancellationException) {
            val cancelledViaApi = lock.withLock { taskId in apiCancelledIds }
            completeAndPromote(taskId = taskId, label = label, state = SubagentTaskState.CANCELLED, failureReason = null)
            if (cancelledViaApi) {
                SubagentExecutionResult.Cancelled(taskId = taskId)
            } else {
                throw ce
            }
        } catch (error: Exception) {
            val reason = error.message?.takeIf { it.isNotBlank() } ?: error::class.simpleName.orEmpty()
            Logger.w(TAG_TEAM_BATCH, "Subagent task $taskId failed", error)
            completeAndPromote(taskId = taskId, label = label, state = SubagentTaskState.FAILED, failureReason = reason)
            SubagentExecutionResult.Failed(taskId = taskId, reason = reason)
        }
    }

    private fun completeAndPromote(
        taskId: String,
        label: String,
        state: SubagentTaskState,
        failureReason: String?,
    ) {
        var nextGateToPromote: CompletableDeferred<Boolean>? = null
        lock.withLock {
            runningJobs.remove(taskId)
            val removed = runningIds.remove(taskId)
            taskStates[taskId] = SubagentTaskSnapshot(
                taskId = taskId,
                label = label,
                state = state,
                queuePosition = null,
                failureReason = failureReason,
            )
            if (removed) {
                nextGateToPromote = promoteNextWaiterLocked()
            }
        }
        nextGateToPromote?.complete(true)
    }

    private fun promoteNextWaiterLocked(): CompletableDeferred<Boolean>? {
        while (runningIds.size < maxConcurrent && waitQueue.isNotEmpty()) {
            val next = waitQueue.removeFirst()
            if (next.taskId in apiCancelledIds) {
                continue
            }
            runningIds += next.taskId
            val previous = taskStates[next.taskId]
            taskStates[next.taskId] = SubagentTaskSnapshot(
                taskId = next.taskId,
                label = previous?.label ?: next.taskId,
                state = SubagentTaskState.RUNNING,
                queuePosition = null,
            )
            refreshQueuePositionsLocked()
            return next.gate
        }
        refreshQueuePositionsLocked()
        // No eligible queued waiter remains to take the released slot.
        return null
    }

    private fun refreshQueuePositionsLocked() {
        waitQueue.forEachIndexed { index, entry ->
            val previous = taskStates[entry.taskId]
            taskStates[entry.taskId] = SubagentTaskSnapshot(
                taskId = entry.taskId,
                label = previous?.label ?: entry.taskId,
                state = SubagentTaskState.QUEUED,
                queuePosition = index + 1,
            )
        }
    }
}

/**
 * Resource budget bound to a single step inside a team batch workflow.
 */
data class TeamStepBudget(
    val maxTokens: Int,
    val timeoutMs: Long,
)

/**
 * Persisted completion status of a step recorded in a team batch journal.
 */
enum class TeamStepStatus {
    PENDING,
    COMPLETED,
    FAILED,
    CANCELLED,
    UNVERIFIED,
}

/**
 * Planned step specification inside a resumable team batch.
 */
data class TeamStepSpec(
    val stepId: String,
    val memberId: String,
    val inputDigest: String,
    val scope: String,
    val budget: TeamStepBudget,
    val accessMode: ToolCallAccessMode,
    val resourceKey: String,
    val dependsOn: List<String> = emptyList(),
)

/**
 * Journal entry capturing the exact inputs, scope, budget, artifacts, and review state
 * needed to decide whether a previous step output can be safely reused.
 */
data class TeamStepJournalRecord(
    val stepId: String,
    val inputDigest: String,
    val scope: String,
    val budget: TeamStepBudget,
    val artifactRefs: List<String>,
    val verifiedByReviewer: Boolean,
    val status: TeamStepStatus,
    val receiptId: String? = null,
    val outputSummary: String = "",
)

/**
 * Persisted journal state for a team batch run.
 */
data class TeamBatchJournal(
    val batchId: String,
    val records: Map<String, TeamStepJournalRecord>,
    val corruptedReason: String? = null,
)

/**
 * Resume action determined for one step.
 */
enum class StepResumeAction {
    REUSE,
    RERUN,
}

/**
 * Explicit reason explaining why a step was reused or scheduled for rerun.
 */
enum class StepResumeReason {
    VERIFIED_READ_ONLY_REUSE,
    VERIFIED_RECEIPT_REUSE,
    MISSING_RECORD,
    PREVIOUS_NOT_COMPLETED,
    INPUT_DIGEST_CHANGED,
    SCOPE_CHANGED,
    BUDGET_CHANGED,
    UNVERIFIED_BY_REVIEWER,
    MISSING_WRITE_RECEIPT,
    UPSTREAM_RERUN,
}

/**
 * Per-step decision inside a [TeamBatchResumePlan.Ready].
 */
data class StepResumeDecision(
    val stepId: String,
    val action: StepResumeAction,
    val reason: StepResumeReason,
    val reusedArtifactRefs: List<String> = emptyList(),
)

/**
 * Result of planning resume execution for a team batch.
 */
sealed interface TeamBatchResumePlan {
    val batchId: String

    data class Ready(
        override val batchId: String,
        val decisions: List<StepResumeDecision>,
        val stepsToReuse: List<String>,
        val stepsToRerun: List<String>,
        val executionWaves: List<List<String>>,
    ) : TeamBatchResumePlan

    data class CorruptedJournal(
        override val batchId: String,
        val reason: String,
        val actionableHint: String,
    ) : TeamBatchResumePlan

    data class InvalidGraph(
        override val batchId: String,
        val reason: String,
    ) : TeamBatchResumePlan
}

/**
 * Plans minimal safe recovery for partially failed or modified team batches.
 *
 * Only reviewer-verified steps whose `(inputDigest, scope, budget)` match the journal
 * (and, for write steps, carry a confirmed receipt) are reused; any failed step, changed
 * input, or downstream dependent is rerun in dependency-safe waves.
 */
object TeamBatchResumePlanner {

    fun planResume(
        batchId: String,
        specs: List<TeamStepSpec>,
        journal: TeamBatchJournal?,
        maxParallelReads: Int = 4,
    ): TeamBatchResumePlan {
        require(maxParallelReads >= 1) { "maxParallelReads must be >= 1, got $maxParallelReads" }
        val corruptedReason = journal?.corruptedReason?.takeIf { it.isNotBlank() }
        if (corruptedReason != null) {
            return TeamBatchResumePlan.CorruptedJournal(
                batchId = batchId,
                reason = corruptedReason,
                actionableHint = "Batch journal is corrupted ($corruptedReason). Inspect saved artifacts and start a clean rerun from step 1.",
            )
        }

        val specById = LinkedHashMap<String, TeamStepSpec>(specs.size)
        for (spec in specs) {
            if (specById.put(spec.stepId, spec) != null) {
                return TeamBatchResumePlan.InvalidGraph(
                    batchId = batchId,
                    reason = "Duplicate stepId detected: ${spec.stepId}",
                )
            }
        }
        for (spec in specs) {
            val missingDep = spec.dependsOn.firstOrNull { it !in specById }
            if (missingDep != null) {
                return TeamBatchResumePlan.InvalidGraph(
                    batchId = batchId,
                    reason = "Step ${spec.stepId} depends on unknown step $missingDep",
                )
            }
        }

        val orderedIds = topologicalOrder(specs)
            ?: return TeamBatchResumePlan.InvalidGraph(
                batchId = batchId,
                reason = "Cyclic dependency detected in team batch $batchId",
            )

        val records = journal?.records.orEmpty()
        val decisionsById = LinkedHashMap<String, StepResumeDecision>(orderedIds.size)
        val rerunSet = LinkedHashSet<String>()
        val reuseList = mutableListOf<String>()
        val rerunList = mutableListOf<String>()

        for (stepId in orderedIds) {
            val spec = specById[stepId] ?: continue
            val decision = evaluateStep(
                spec = spec,
                record = records[stepId],
                hasUpstreamRerun = spec.dependsOn.any { it in rerunSet },
            )
            decisionsById[stepId] = decision
            when (decision.action) {
                StepResumeAction.REUSE -> reuseList += stepId
                StepResumeAction.RERUN -> {
                    rerunSet += stepId
                    rerunList += stepId
                }
            }
        }

        val waves = buildRerunWaves(
            orderedRerunIds = rerunList,
            specById = specById,
            maxParallelReads = maxParallelReads,
        )

        val orderedDecisions = orderedIds.mapNotNull { decisionsById[it] }
        return TeamBatchResumePlan.Ready(
            batchId = batchId,
            decisions = orderedDecisions,
            stepsToReuse = reuseList,
            stepsToRerun = rerunList,
            executionWaves = waves,
        )
    }

    private fun evaluateStep(
        spec: TeamStepSpec,
        record: TeamStepJournalRecord?,
        hasUpstreamRerun: Boolean,
    ): StepResumeDecision {
        if (hasUpstreamRerun) {
            return StepResumeDecision(
                stepId = spec.stepId,
                action = StepResumeAction.RERUN,
                reason = StepResumeReason.UPSTREAM_RERUN,
            )
        }
        if (record == null) {
            return StepResumeDecision(
                stepId = spec.stepId,
                action = StepResumeAction.RERUN,
                reason = StepResumeReason.MISSING_RECORD,
            )
        }
        if (record.status != TeamStepStatus.COMPLETED) {
            return StepResumeDecision(
                stepId = spec.stepId,
                action = StepResumeAction.RERUN,
                reason = StepResumeReason.PREVIOUS_NOT_COMPLETED,
            )
        }
        if (record.inputDigest != spec.inputDigest) {
            return StepResumeDecision(
                stepId = spec.stepId,
                action = StepResumeAction.RERUN,
                reason = StepResumeReason.INPUT_DIGEST_CHANGED,
            )
        }
        if (record.scope != spec.scope) {
            return StepResumeDecision(
                stepId = spec.stepId,
                action = StepResumeAction.RERUN,
                reason = StepResumeReason.SCOPE_CHANGED,
            )
        }
        if (record.budget != spec.budget) {
            return StepResumeDecision(
                stepId = spec.stepId,
                action = StepResumeAction.RERUN,
                reason = StepResumeReason.BUDGET_CHANGED,
            )
        }
        if (!record.verifiedByReviewer) {
            return StepResumeDecision(
                stepId = spec.stepId,
                action = StepResumeAction.RERUN,
                reason = StepResumeReason.UNVERIFIED_BY_REVIEWER,
            )
        }
        return when (spec.accessMode) {
            ToolCallAccessMode.READ_ONLY -> StepResumeDecision(
                stepId = spec.stepId,
                action = StepResumeAction.REUSE,
                reason = StepResumeReason.VERIFIED_READ_ONLY_REUSE,
                reusedArtifactRefs = record.artifactRefs,
            )
            ToolCallAccessMode.WRITE -> {
                if (record.receiptId.isNullOrBlank()) {
                    StepResumeDecision(
                        stepId = spec.stepId,
                        action = StepResumeAction.RERUN,
                        reason = StepResumeReason.MISSING_WRITE_RECEIPT,
                    )
                } else {
                    StepResumeDecision(
                        stepId = spec.stepId,
                        action = StepResumeAction.REUSE,
                        reason = StepResumeReason.VERIFIED_RECEIPT_REUSE,
                        reusedArtifactRefs = record.artifactRefs,
                    )
                }
            }
        }
    }

    private fun topologicalOrder(specs: List<TeamStepSpec>): List<String>? {
        val inDegree = LinkedHashMap<String, Int>(specs.size)
        val dependents = LinkedHashMap<String, MutableList<String>>(specs.size)
        for (spec in specs) {
            inDegree[spec.stepId] = spec.dependsOn.size
            dependents.getOrPut(spec.stepId) { mutableListOf() }
        }
        for (spec in specs) {
            for (dep in spec.dependsOn) {
                dependents.getOrPut(dep) { mutableListOf() }.add(spec.stepId)
            }
        }
        val ready = ArrayDeque<String>()
        for ((stepId, degree) in inDegree) {
            if (degree == 0) ready.addLast(stepId)
        }
        val result = ArrayList<String>(specs.size)
        while (ready.isNotEmpty()) {
            val current = ready.removeFirst()
            result += current
            for (next in dependents[current].orEmpty()) {
                val updated = (inDegree[next] ?: 0) - 1
                inDegree[next] = updated
                if (updated == 0) ready.addLast(next)
            }
        }
        // Returning null signals a cycle when fewer nodes than specs were emitted.
        return if (result.size == specs.size) result else null
    }

    private fun buildRerunWaves(
        orderedRerunIds: List<String>,
        specById: Map<String, TeamStepSpec>,
        maxParallelReads: Int,
    ): List<List<String>> {
        if (orderedRerunIds.isEmpty()) return emptyList()
        val rerunSet = orderedRerunIds.toSet()
        val depthById = HashMap<String, Int>(orderedRerunIds.size)
        for (stepId in orderedRerunIds) {
            val spec = specById[stepId] ?: continue
            var depth = 0
            for (dep in spec.dependsOn) {
                if (dep in rerunSet) {
                    depth = max(depth, (depthById[dep] ?: 0) + 1)
                }
            }
            depthById[stepId] = depth
        }

        val maxDepth = depthById.values.maxOrNull() ?: 0
        val waves = mutableListOf<List<String>>()
        for (level in 0..maxDepth) {
            val levelIds = orderedRerunIds.filter { depthById[it] == level }
            val readIds = levelIds.filter { specById[it]?.accessMode == ToolCallAccessMode.READ_ONLY }
            val writeIds = levelIds.filter { specById[it]?.accessMode == ToolCallAccessMode.WRITE }

            readIds.chunked(maxParallelReads).forEach { chunk ->
                waves += chunk
            }
            // Writes at the same dependency level are checked for directory conflicts;
            // conflicting writes are placed in separate waves while disjoint writes still stay deterministic.
            val writeBuckets = mutableListOf<MutableList<String>>()
            for (writeId in writeIds) {
                val spec = specById[writeId] ?: continue
                val compatibleBucket = writeBuckets.firstOrNull { bucket ->
                    bucket.none { existingId ->
                        val existingSpec = specById[existingId] ?: return@none true
                        hasDirectoryOrResourceConflict(existingSpec.resourceKey, spec.resourceKey)
                    }
                }
                if (compatibleBucket != null) {
                    compatibleBucket += writeId
                } else {
                    writeBuckets += mutableListOf(writeId)
                }
            }
            writeBuckets.forEach { bucket ->
                waves += bucket.toList()
            }
        }
        return waves
    }
}

/**
 * Internal team message scoped to a specific team and monotonic sequence number.
 */
data class TeamInternalMessage(
    val messageId: String,
    val teamId: String,
    val sequence: Long,
    val senderId: String,
    val body: String,
)

/**
 * Reasons why an internal team message or external bridge action was denied.
 */
enum class TeamChannelDenyReason {
    WRONG_TEAM,
    NOT_A_MEMBER,
    MEMBER_REMOVED,
    BRIDGE_PERMISSION_REVOKED,
}

/**
 * Decision produced by [TeamInternalChannelGuard].
 */
sealed interface TeamChannelAccessDecision {
    data object Allowed : TeamChannelAccessDecision

    data class Denied(
        val reason: TeamChannelDenyReason,
        val detail: String,
    ) : TeamChannelAccessDecision
}

/**
 * Access guard for a team's internal channel.
 *
 * Removed members are immediately blocked from reading or posting internal team messages,
 * while external bridge permissions are tracked independently so membership removal and
 * bridge revocation never silently conflate permissions.
 */
class TeamInternalChannelGuard(
    val teamId: String,
) {
    private val lock = ReentrantLock()
    private val activeMembers = HashMap<String, Long>()
    private val removedMembers = HashMap<String, Long>()
    private val externalBridgeGrants = HashMap<String, Boolean>()

    fun addMember(memberId: String, joinedAtSequence: Long = 0L) {
        lock.withLock {
            removedMembers.remove(memberId)
            activeMembers[memberId] = joinedAtSequence
        }
    }

    fun removeMember(memberId: String, removedAtSequence: Long) {
        lock.withLock {
            activeMembers.remove(memberId)
            removedMembers[memberId] = removedAtSequence
        }
    }

    fun isActiveMember(memberId: String): Boolean = lock.withLock {
        memberId in activeMembers
    }

    fun removedAtSequence(memberId: String): Long? = lock.withLock {
        removedMembers[memberId]
    }

    fun canAccessInternalMessage(
        memberId: String,
        message: TeamInternalMessage,
    ): TeamChannelAccessDecision = lock.withLock {
        if (message.teamId != teamId) {
            return@withLock TeamChannelAccessDecision.Denied(
                reason = TeamChannelDenyReason.WRONG_TEAM,
                detail = "Message belongs to team ${message.teamId}, not $teamId",
            )
        }
        if (memberId in removedMembers) {
            return@withLock TeamChannelAccessDecision.Denied(
                reason = TeamChannelDenyReason.MEMBER_REMOVED,
                detail = "Removed member $memberId cannot access internal messages of team $teamId",
            )
        }
        val joinedAt = activeMembers[memberId]
            ?: return@withLock TeamChannelAccessDecision.Denied(
                reason = TeamChannelDenyReason.NOT_A_MEMBER,
                detail = "Member $memberId is not part of team $teamId",
            )
        if (message.sequence < joinedAt) {
            return@withLock TeamChannelAccessDecision.Denied(
                reason = TeamChannelDenyReason.NOT_A_MEMBER,
                detail = "Member $memberId joined at sequence $joinedAt after message ${message.sequence}",
            )
        }
        TeamChannelAccessDecision.Allowed
    }

    fun canPostInternalMessage(memberId: String): TeamChannelAccessDecision = lock.withLock {
        if (memberId in removedMembers) {
            return@withLock TeamChannelAccessDecision.Denied(
                reason = TeamChannelDenyReason.MEMBER_REMOVED,
                detail = "Removed member $memberId cannot post to team $teamId",
            )
        }
        if (memberId !in activeMembers) {
            return@withLock TeamChannelAccessDecision.Denied(
                reason = TeamChannelDenyReason.NOT_A_MEMBER,
                detail = "Member $memberId is not part of team $teamId",
            )
        }
        TeamChannelAccessDecision.Allowed
    }

    fun setExternalBridgePermission(memberId: String, granted: Boolean) {
        lock.withLock {
            externalBridgeGrants[memberId] = granted
        }
    }

    fun canUseExternalBridge(memberId: String): TeamChannelAccessDecision = lock.withLock {
        if (externalBridgeGrants[memberId] == true) {
            TeamChannelAccessDecision.Allowed
        } else {
            TeamChannelAccessDecision.Denied(
                reason = TeamChannelDenyReason.BRIDGE_PERMISSION_REVOKED,
                detail = "External bridge permission is not granted for $memberId",
            )
        }
    }
}
