package io.zer0.muse.data.agentbot

import androidx.room.withTransaction
import io.zer0.ai.core.MessageRole
import io.zer0.common.Hashing
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.UUID

internal class BotLiveLedger(
    private val db: MuseDb,
    private val now: () -> Long,
    private val currentSpaceId: suspend () -> String,
    private val processId: String = UUID.randomUUID().toString(),
) {
    private val dao = db.botLiveLedgerDao()
    internal val claimProcessId: String get() = processId

    internal suspend fun recordNativeInput(
        botId: String,
        sessionId: String,
        spaceId: String,
        messageId: String,
        requestRevision: Long,
        generation: Long,
    ): Boolean = guarded(generation) {
        if (requestRevision < 1 || !ownsConversation(botId, sessionId, spaceId)) return@guarded false
        val message = visibleUserMessage(sessionId, messageId) ?: return@guarded false
        val input = BotLiveInput(
            messageId, botId, sessionId, spaceId, requestRevision, message.commitSeq.takeIf { it > 0 } ?: message.seq,
            generation, processId,
        )
        dao.insertInput(input) >= 0 || dao.input(messageId) == input
    } == true

    internal suspend fun nativeInputForCreation(input: TaskCreationInput): BotLiveInput? {
        val identity = input.identity
        if (!generationCurrent(input.storageGeneration) || input.targetBotId != identity.assistantId ||
            !ownsConversation(identity.assistantId, identity.sessionId, input.spaceId) ||
            (dao.sourceHasCommand("message:${identity.requestId}") || dao.sourceHasCommand("freeze:${identity.requestId}"))
        ) {
            return null
        }
        return dao.input(identity.requestId)?.takeIf {
            it.botId == identity.assistantId && it.originSessionId == identity.sessionId &&
                it.spaceId == input.spaceId && it.requestRevision == identity.requestRevision &&
                it.generation == input.storageGeneration && it.processId == processId && inputStillVisible(it)
        }
    }

    internal suspend fun taskForNativeInput(source: BotLiveInput): BotTaskEntity? = dao.stateForInput(source.messageId)?.let { state ->
        val binding = state.binding
        db.botTaskDao().getById(binding.taskId)?.takeIf {
            binding.botId == source.botId && binding.originSessionId == source.originSessionId &&
                binding.spaceId == source.spaceId && binding.generation == source.generation && matchesTask(binding, it)
        }
    }

    internal suspend fun registerTask(
        task: BotTaskEntity,
        source: BotLiveInput,
        receipt: BotLiveTaskReceipt? = null,
    ) {
        check(
            task.nativeLive && task.botId == source.botId && task.originSessionId == source.originSessionId &&
                task.requestMessageId == source.messageId && task.executionSpaceId() == source.spaceId,
        )
        val state = BotLiveState(
            binding = BotLiveBinding(
                task.taskId,
                task.botId,
                task.originSessionId,
                task.requestMessageId,
                "",
                task.revision,
                source.spaceId,
                source.generation,
            ),
            requestRevision = source.requestRevision,
            processId = processId,
            phase = BotLivePhase.QUEUED,
            stateVersion = 1L,
            controlSequence = 0L,
            appliedSequence = 0L,
            lastInputSequence = source.requestRevision,
            confirmedSteps = 0,
            lastConfirmedStepId = null,
            unresolvedActions = 0,
            revoked = false,
            eventSequence = 0L,
            lastProgressSequence = 0L,
            reviewStateVersion = null,
            updatedAt = now(),
        )
        dao.insertState(state)
        val published = receipt?.let { db.messageDao().getById(source.originSessionId, it.messageId) }
        val receiptVisible = published != null && published.role == MessageRole.ASSISTANT.name && published.deletedAt == null &&
            published.parentMessageId == source.messageId && published.content.isNotBlank()
        // Consume the fallback only when the source already has a durable acknowledgement.
        putProgress(
            state,
            BotLiveProgressKind.ACCEPTED,
            "accepted",
            deliveredAt = if (receiptVisible) now() else null,
        )
    }

    suspend fun get(taskId: String): BotLiveState? = guarded(ProcessWriteGate.generation) {
        val state = dao.state(taskId) ?: return@guarded null
        authorizedOrigin(state.binding)?.let { state }
    }

    fun observeTasks(
        botId: String,
        originSessionId: String,
        spaceId: String,
        generation: Long = ProcessWriteGate.generation,
    ): Flow<List<BotLiveState>> = dao.observeStates(botId, originSessionId, spaceId, generation).map {
        if (generationCurrent(generation) && currentSpaceId() == spaceId) it else emptyList()
    }.distinctUntilChanged()

    suspend fun listTasks(
        botId: String,
        originSessionId: String,
        spaceId: String,
        generation: Long = ProcessWriteGate.generation,
    ): List<BotLiveState> = guarded(generation) {
        if (currentSpaceId() != spaceId) return@guarded emptyList()
        dao.listStates(botId, originSessionId, spaceId, generation).filter { authorizedOrigin(it.binding) != null }
    }.orEmpty()

    suspend fun pendingControlTaskIds(generation: Long): List<String> = guarded(generation) {
        dao.pendingControlStates(currentSpaceId(), generation, processId)
            .filter { authorizedOrigin(it.binding) != null }
            .map { it.binding.taskId }
    }.orEmpty()

    internal suspend fun canClaim(task: BotTaskEntity): Boolean {
        val state = dao.state(task.taskId) ?: return false
        return state.processId == processId && !state.hasPendingControl && !state.revoked &&
            state.unresolvedActions == 0 && state.phase in setOf(BotLivePhase.QUEUED, BotLivePhase.RUNNING) &&
            dao.terminalReceipt(task.taskId) == null &&
            authorizedOrigin(state.binding)?.let { matchesTask(state.binding, task) } == true
    }

    internal suspend fun bindClaimedRun(task: BotTaskEntity, run: TaskRunEntity) {
        val state = checkNotNull(dao.state(task.taskId))
        check(run.taskId == task.taskId && run.taskRevision == state.binding.revision && run.parentTaskId.isBlank())
        dao.invalidateUnsent(task.taskId, now())
        dao.updateState(
            state.copy(
                binding = state.binding.copy(runId = run.runId),
                phase = BotLivePhase.RUNNING,
                stateVersion = state.stateVersion + 1,
                lastProgressSequence = 0,
                reviewStateVersion = null,
                updatedAt = now(),
            ),
        )
    }

    /**
     * 直接按原请求消息入队一条控制命令。
     *
     * [beforeWrite] 在同一事务内执行：调用方用来复核当前页面范围、所选任务绑定和
     * 原请求仍是可见用户消息。放在事务内是为了消除"检查通过、写库前状态又变了"的窗口。
     */
    suspend fun enqueueCommand(
        binding: BotLiveBinding,
        kind: BotLiveCommandKind,
        sourceMessageId: String,
        beforeWrite: suspend () -> Boolean = { true },
    ): BotLiveCommand? =
        guarded(binding.generation) {
            if (!beforeWrite()) return@guarded null
            val state = bound(binding) ?: return@guarded null
            val source = commandInput(binding, sourceMessageId) ?: return@guarded null
            val sourceId = if (kind == BotLiveCommandKind.FREEZE) "freeze:$sourceMessageId" else "message:$sourceMessageId"
            enqueue(state, kind, sourceId, source)
        }

    suspend fun resolveClarification(
        binding: BotLiveBinding,
        kind: BotLiveCommandKind,
        sourceMessageId: String,
        beforeWrite: suspend () -> Boolean = { true },
    ): BotLiveCommand? =
        guarded(binding.generation) {
            if (kind !in CLARIFICATION_KINDS || !beforeWrite()) return@guarded null
            val state = bound(binding) ?: return@guarded null
            val source = commandInput(binding, sourceMessageId) ?: return@guarded null
            val sourceId = "message:$sourceMessageId"
            dao.commandBySource(binding.taskId, sourceId)?.let { return@guarded it.takeIf { it.kind == kind } }
            val freeze = dao.commandBySource(binding.taskId, "freeze:$sourceMessageId") ?: return@guarded null
            if (freeze.sequence != state.controlSequence || freeze.inputRevision != state.lastInputSequence ||
                freeze.status !in setOf(BotLiveCommandStatus.RECEIVED, BotLiveCommandStatus.CLAIMED, BotLiveCommandStatus.APPLIED)
            ) {
                return@guarded null
            }
            if (kind == BotLiveCommandKind.RESUME && (state.unresolvedActions != 0 || !appliedInputsVisible(state))) {
                return@guarded null
            }
            enqueue(state, kind, sourceId, source, resolvingFreeze = true)
        }

    private suspend fun commandInput(binding: BotLiveBinding, messageId: String): BotLiveInput? = dao.input(messageId)?.takeIf {
        it.botId == binding.botId && it.originSessionId == binding.originSessionId && it.spaceId == binding.spaceId &&
            it.generation == binding.generation && it.processId == processId && inputStillVisible(it)
    }

    suspend fun enqueueUiCommand(
        binding: BotLiveBinding,
        kind: BotLiveCommandKind,
        actionId: String,
        expectedVersion: Long,
    ): BotLiveCommand? = guarded(binding.generation) {
        if (!isOpaqueId(actionId) || kind == BotLiveCommandKind.AMEND) return@guarded null
        val state = bound(binding) ?: return@guarded null
        val sourceId = "ui:$actionId"
        dao.commandBySource(binding.taskId, sourceId)?.let { return@guarded it.takeIf { it.kind == kind } }
        if (expectedVersion != state.stateVersion) return@guarded null
        enqueue(state, kind, sourceId, source = null)
    }

    private suspend fun enqueue(
        state: BotLiveState,
        kind: BotLiveCommandKind,
        sourceId: String,
        source: BotLiveInput?,
        resolvingFreeze: Boolean = false,
    ): BotLiveCommand? {
        val taskId = state.binding.taskId
        dao.commandBySource(taskId, sourceId)?.let { return it.takeIf { it.kind == kind } }
        if (state.phase.terminal || state.revoked || (!resolvingFreeze && !acceptsCommand(state, kind)) ||
            (
                source != null && (
                    (!resolvingFreeze && source.requestRevision <= state.lastInputSequence) ||
                        kind != BotLiveCommandKind.FREEZE && dao.sourceUsedForControl(sourceId)
                    )
                )
        ) {
            return null
        }
        val sequence = state.controlSequence + 1
        val stopsTask = kind.stopsTask
        if (state.hasPendingControl && !stopsTask &&
            dao.command(taskId, state.controlSequence)?.kind?.stopsTask == true
        ) {
            return null
        }
        val timestamp = now()
        if (stopsTask) dao.supersedeCommands(taskId, sequence, timestamp)
        val command = BotLiveCommand(
            taskId, sequence, kind, sourceId, source?.messageId, source?.requestRevision,
            BotLiveCommandStatus.RECEIVED, null, timestamp, null,
        )
        dao.insertCommand(command)
        dao.invalidateUnsent(taskId, timestamp)
        dao.supersedeOrdinaryProgress(taskId)
        db.approvalRequestDao().invalidateLiveAttempt(taskId, state.binding.runId, timestamp, "live_control_changed")
        dao.updateState(
            state.copy(
                controlSequence = sequence,
                appliedSequence = if (stopsTask) sequence - 1 else state.appliedSequence,
                lastInputSequence = source?.requestRevision ?: state.lastInputSequence,
                stateVersion = state.stateVersion + 1,
                lastProgressSequence = 0L,
                revoked = stopsTask && kind == BotLiveCommandKind.REVOKE,
                updatedAt = timestamp,
            ),
        )
        return command
    }

    private suspend fun acceptsCommand(state: BotLiveState, kind: BotLiveCommandKind): Boolean = when (kind) {
        BotLiveCommandKind.PAUSE, BotLiveCommandKind.CANCEL, BotLiveCommandKind.AMEND,
        BotLiveCommandKind.REVOKE, BotLiveCommandKind.FREEZE,
        -> true
        BotLiveCommandKind.TAKEOVER -> state.phase == BotLivePhase.RUNNING && !state.hasPendingControl
        BotLiveCommandKind.RETURN -> state.phase == BotLivePhase.USER_CONTROL && !state.hasPendingControl
        BotLiveCommandKind.RESUME ->
            !state.hasPendingControl && state.unresolvedActions == 0 &&
                state.phase in setOf(BotLivePhase.PAUSED, BotLivePhase.RECOVERY, BotLivePhase.NEEDS_CONFIRMATION) &&
                dao.terminalReceipt(state.binding.taskId)?.let {
                    receiptAccess(it, state) && (it.stage == BotLiveReceiptStage.READY || it.canHandOff())
                } != false &&
                appliedInputsVisible(state)
    }

    suspend fun claimCommand(binding: BotLiveBinding): BotLiveCommandClaim? = guarded(binding.generation) {
        val state = bound(binding) ?: return@guarded null
        if (!state.hasPendingControl || state.phase.terminal) return@guarded null
        val next = dao.command(binding.taskId, state.appliedSequence + 1) ?: return@guarded null
        if (next.status != BotLiveCommandStatus.RECEIVED) return@guarded null
        val claimed = next.copy(status = BotLiveCommandStatus.CLAIMED, claimToken = UUID.randomUUID().toString())
        dao.updateCommand(claimed)
        BotLiveCommandClaim(binding, claimed)
    }

    suspend fun commandSource(claim: BotLiveCommandClaim): MessageEntity? = guarded(claim.binding.generation) {
        val state = bound(claim.binding) ?: return@guarded null
        if (currentClaim(state, claim) == null) return@guarded null
        commandMessage(claim.command)
    }

    suspend fun appliedAmendments(binding: BotLiveBinding): List<BotLiveCommand>? = guarded(binding.generation) {
        val state = bound(binding) ?: return@guarded null
        dao.appliedAmendments(state.binding.taskId).takeIf { amendments ->
            amendments.all { commandMessage(it) != null }
        }
    }

    suspend fun amendmentSource(binding: BotLiveBinding, sequence: Long): MessageEntity? = guarded(binding.generation) {
        if (bound(binding) == null) return@guarded null
        val command = dao.command(binding.taskId, sequence)?.takeIf {
            it.kind == BotLiveCommandKind.AMEND && it.status == BotLiveCommandStatus.APPLIED
        } ?: return@guarded null
        commandMessage(command)
    }

    suspend fun acknowledgeCommand(
        claim: BotLiveCommandClaim,
        outcome: BotLiveCommandOutcome,
        supersededAmendments: Set<Long> = emptySet(),
    ): BotLiveState? = guarded(claim.binding.generation) {
        val state = bound(claim.binding) ?: return@guarded null
        val command = currentClaim(state, claim) ?: return@guarded null
        val sourceDeleted = command.sourceMessageId != null && commandMessage(command) == null
        val status = if (sourceDeleted) {
            BotLiveCommandStatus.NEEDS_CONFIRMATION
        } else {
            BotLiveCommandStatus.valueOf(outcome.name)
        }
        if (command.kind == BotLiveCommandKind.TAKEOVER && status == BotLiveCommandStatus.APPLIED &&
            dao.unresolvedActions(state.binding.taskId).any { it.status == BotLiveActionStatus.SENT }
        ) {
            return@guarded null
        }
        if (supersededAmendments.isNotEmpty()) {
            if (status != BotLiveCommandStatus.APPLIED || command.kind != BotLiveCommandKind.AMEND) return@guarded null
            val replaced = dao.appliedAmendments(state.binding.taskId).filter { it.sequence in supersededAmendments }
            if (replaced.size != supersededAmendments.size) return@guarded null
            for (amendment in replaced) {
                dao.updateCommand(amendment.copy(status = BotLiveCommandStatus.SUPERSEDED))
            }
        }
        val timestamp = now()
        val priorFreeze = command.sourceMessageId?.let {
            dao.commandBySource(state.binding.taskId, "freeze:$it")
        }?.takeIf { it.sequence < command.sequence && it.status == BotLiveCommandStatus.APPLIED }
        val task = authorizedOrigin(state.binding) ?: return@guarded null
        val lastCommand = command.sequence == state.controlSequence
        val currentPhase = if (status == BotLiveCommandStatus.APPLIED && command.kind == BotLiveCommandKind.AMEND) {
            priorFreeze?.phaseBeforeFreeze ?: state.phase
        } else {
            state.phase
        }
        val receipt = dao.terminalReceipt(state.binding.taskId)
        val phase = commandPhase(state.copy(phase = currentPhase), command.kind, status, lastCommand, task)
        dao.updateCommand(
            command.copy(
                status = status,
                claimToken = null,
                settledAt = timestamp,
                phaseBeforeFreeze = state.phase.takeIf { command.kind == BotLiveCommandKind.FREEZE },
            ),
        )
        var updated = state.copy(
            phase = phase,
            appliedSequence = command.sequence,
            stateVersion = state.stateVersion + 1,
            lastProgressSequence = 0L,
            updatedAt = timestamp,
        )
        if (lastCommand && receipt != null && status == BotLiveCommandStatus.APPLIED) {
            when (command.kind) {
                BotLiveCommandKind.RESUME -> if (phase == BotLivePhase.WAITING_RESULT) {
                    dao.updateReceipt(
                        receipt.copy(
                            manual = true,
                            stateVersion = updated.stateVersion,
                            controlSequence = updated.controlSequence,
                        ),
                    )
                } else if (phase == BotLivePhase.USER_CONTROL && receipt.stage == BotLiveReceiptStage.REVIEW) {
                    // The user took over before a status message could be delivered.
                    dao.updateReceipt(receipt.copy(stage = BotLiveReceiptStage.OBSERVED, nextStep = null))
                }
                BotLiveCommandKind.AMEND, BotLiveCommandKind.TAKEOVER, BotLiveCommandKind.RETURN,
                BotLiveCommandKind.FREEZE, BotLiveCommandKind.CANCEL, BotLiveCommandKind.REVOKE,
                -> if (receipt.stage != BotLiveReceiptStage.DELIVERED) {
                    dao.updateReceipt(receipt.copy(stage = BotLiveReceiptStage.REVIEW, manual = false, nextStep = null))
                }
                BotLiveCommandKind.PAUSE -> if (receipt.stage == BotLiveReceiptStage.CLAIMED) {
                    dao.updateReceipt(receipt.copy(stage = BotLiveReceiptStage.REVIEW, manual = false, nextStep = null))
                }
            }
        }
        if (phase.terminal) {
            dao.markInterruptedActions(state.binding.taskId, timestamp)
            dao.supersedePendingProgress(state.binding.taskId)
        } else if (phase == BotLivePhase.QUEUED && !updated.hasPendingControl &&
            command.kind in setOf(BotLiveCommandKind.AMEND, BotLiveCommandKind.RESUME, BotLiveCommandKind.RETURN)
        ) {
            if (task.status == BotTaskStatus.NEEDS_USER) {
                db.botTaskDao().upsert(task.copy(status = BotTaskStatus.QUEUED, updatedAt = timestamp))
            }
        }
        val kind = when (phase) {
            BotLivePhase.PAUSED -> BotLiveProgressKind.PAUSED
            BotLivePhase.USER_CONTROL -> if (command.kind == BotLiveCommandKind.TAKEOVER ||
                (command.kind == BotLiveCommandKind.RESUME && receipt != null)
            ) {
                BotLiveProgressKind.TAKEN_OVER
            } else {
                BotLiveProgressKind.CONTROL_APPLIED
            }
            BotLivePhase.CANCELLED -> BotLiveProgressKind.CANCELLED
            BotLivePhase.NEEDS_CONFIRMATION, BotLivePhase.RECOVERY -> BotLiveProgressKind.NEEDS_USER
            BotLivePhase.QUEUED, BotLivePhase.RUNNING, BotLivePhase.WAITING_RESULT, BotLivePhase.FINISHED ->
                if (command.kind == BotLiveCommandKind.RETURN) {
                    BotLiveProgressKind.RETURNED
                } else {
                    BotLiveProgressKind.CONTROL_APPLIED
                }
        }
        dao.updateState(updated)
        if (status == BotLiveCommandStatus.APPLIED || phase == BotLivePhase.NEEDS_CONFIRMATION) {
            val milestone = if (phase == BotLivePhase.CANCELLED && state.unresolvedActions > 0) {
                "cancelled-with-unresolved"
            } else {
                command.kind.name
            }
            updated = putProgress(updated, kind, milestone) ?: updated
        }
        updated
    }

    private suspend fun commandPhase(
        state: BotLiveState,
        kind: BotLiveCommandKind,
        status: BotLiveCommandStatus,
        lastCommand: Boolean,
        task: BotTaskEntity,
    ): BotLivePhase {
        if (status == BotLiveCommandStatus.SUPERSEDED) return state.phase
        if (status != BotLiveCommandStatus.APPLIED) {
            return if (state.phase == BotLivePhase.USER_CONTROL) state.phase else BotLivePhase.NEEDS_CONFIRMATION
        }
        return when (kind) {
            BotLiveCommandKind.PAUSE -> if (state.phase == BotLivePhase.USER_CONTROL) state.phase else BotLivePhase.PAUSED
            BotLiveCommandKind.CANCEL, BotLiveCommandKind.REVOKE -> BotLivePhase.CANCELLED
            BotLiveCommandKind.AMEND -> when {
                !lastCommand || state.phase !in setOf(BotLivePhase.RUNNING, BotLivePhase.QUEUED) -> state.phase
                state.unresolvedActions != 0 -> BotLivePhase.RECOVERY
                task.status in setOf(BotTaskStatus.NEEDS_USER, BotTaskStatus.QUEUED) -> BotLivePhase.QUEUED
                else -> state.phase
            }
            BotLiveCommandKind.TAKEOVER -> BotLivePhase.USER_CONTROL
            BotLiveCommandKind.FREEZE -> if (state.phase == BotLivePhase.USER_CONTROL) state.phase else BotLivePhase.NEEDS_CONFIRMATION
            BotLiveCommandKind.RESUME, BotLiveCommandKind.RETURN -> {
                if (kind == BotLiveCommandKind.RESUME && state.phase == BotLivePhase.USER_CONTROL) return state.phase
                if (state.unresolvedActions != 0) return BotLivePhase.RECOVERY
                val receipt = dao.terminalReceipt(state.binding.taskId)
                if (receipt != null) {
                    if (kind != BotLiveCommandKind.RESUME || !receiptAccess(receipt, state)) return BotLivePhase.RECOVERY
                    return if (receipt.stage == BotLiveReceiptStage.READY && now() < receipt.expiresAt &&
                        approvedWakeWork(receipt) != null
                    ) {
                        BotLivePhase.WAITING_RESULT
                    } else {
                        BotLivePhase.USER_CONTROL
                    }
                }
                val run = db.taskRunDao().getById(state.binding.runId)
                if (task.status == BotTaskStatus.RUNNING && run?.status == TaskRunStatus.RUNNING && run.leaseUntil > now()) {
                    BotLivePhase.RUNNING
                } else {
                    BotLivePhase.QUEUED
                }
            }
        }
    }

    /** Capture a version before planning so a delayed caller cannot acquire a permit for a newer plan. */
    suspend fun snapshotScope(scope: ExecutionScope): ExecutionScope? = guarded(scope.storageGeneration) {
        val state = dao.state(scope.taskId) ?: return@guarded null
        if (!scope.matches(state.binding) || scope.liveStateVersion != null) return@guarded null
        val permit = BotLivePermit(state.binding, state.controlSequence, state.stateVersion, scope.generationId)
        if (executable(permit) == null) return@guarded null
        scope.copy(requestRevision = state.requestRevision, liveStateVersion = state.stateVersion)
    }

    suspend fun executionPermit(scope: ExecutionScope): BotLivePermit? = guarded(scope.storageGeneration) {
        val version = scope.liveStateVersion ?: return@guarded null
        val state = dao.state(scope.taskId) ?: return@guarded null
        if (!scope.matches(state.binding) || scope.requestRevision != state.requestRevision) return@guarded null
        val permit = BotLivePermit(state.binding, state.controlSequence, version, scope.generationId)
        permit.takeIf { executable(it) != null }
    }

    private fun ExecutionScope.matches(binding: BotLiveBinding): Boolean =
        botId == assistantId && botId == binding.botId && originAgentSessionId == binding.originSessionId &&
            requestMessageId == binding.requestMessageId && runId == binding.runId && taskRevision == binding.revision &&
            spaceId == binding.spaceId && storageGeneration == binding.generation

    suspend fun canExecute(permit: BotLivePermit): Boolean = guarded(permit.binding.generation) { executable(permit) != null } == true

    suspend fun canOperateAsUser(binding: BotLiveBinding): Boolean = guarded(binding.generation) {
        bound(binding)?.let { it.phase == BotLivePhase.USER_CONTROL && !it.hasPendingControl && !it.revoked } == true
    } == true

    suspend fun recordConfirmedStep(permit: BotLivePermit, stepId: String): Boolean = guarded(permit.binding.generation) {
        val state = executable(permit) ?: return@guarded false
        val step = db.taskStepDao().getById(stepId) ?: return@guarded false
        if (step.runId != permit.binding.runId || step.status != StepExecutionStatus.SUCCEEDED) return@guarded false
        confirmStep(state, step)
    } == true

    internal suspend fun finishLiveStep(permit: BotLivePermit, stepId: String, success: Boolean): Boolean =
        guarded(permit.binding.generation) {
            val state = executable(permit) ?: return@guarded false
            val steps = db.taskStepDao()
            val step = steps.getById(stepId) ?: return@guarded false
            if (step.runId != permit.binding.runId || step.status != StepExecutionStatus.RUNNING) return@guarded false
            if (success && !confirmStep(state, step)) return@guarded false
            steps.upsert(
                step.copy(
                    status = if (success) StepExecutionStatus.SUCCEEDED else StepExecutionStatus.FAILED,
                    finishedAt = now(),
                ),
            )
            true
        } == true

    private suspend fun confirmStep(state: BotLiveState, step: TaskStepEntity): Boolean {
        val previousStep = state.lastConfirmedStepId?.let { db.taskStepDao().getById(it) }
        if (previousStep?.stepId == step.stepId) return true
        if (previousStep?.runId == step.runId && previousStep.stepIndex >= step.stepIndex) return false
        dao.updateState(
            state.copy(
                confirmedSteps = state.confirmedSteps + 1,
                lastConfirmedStepId = step.stepId,
                updatedAt = now(),
            ),
        )
        return true
    }

    internal suspend fun allowsStep(
        permit: BotLivePermit?,
        task: BotTaskEntity,
        run: TaskRunEntity,
        status: String = BotTaskStatus.RUNNING,
    ): Boolean = permit != null && matchesTask(permit.binding, task) && permit.binding.runId == run.runId &&
        run.taskId == task.taskId && permit.fenceToken == run.fenceToken && executable(permit, status) != null

    internal suspend fun allowsApprovalDecision(task: BotTaskEntity, run: TaskRunEntity, approval: ApprovalRequestEntity): Boolean {
        val state = dao.state(task.taskId) ?: return false
        val version = approval.nativeLiveStateVersion ?: return false
        val permit = BotLivePermit(state.binding, state.controlSequence, version, run.fenceToken)
        return allowsStep(permit, task, run, BotTaskStatus.WAITING_APPROVAL)
    }

    private suspend fun executable(permit: BotLivePermit, taskStatus: String = BotTaskStatus.RUNNING): BotLiveState? {
        val state = bound(permit.binding) ?: return null
        val task = executingTask(state) ?: return null
        if (task.status != taskStatus || permit.controlSequence != state.controlSequence ||
            permit.stateVersion != state.stateVersion
        ) {
            return null
        }
        val run = db.taskRunDao().getById(permit.binding.runId) ?: return null
        return state.takeIf {
            run.status == TaskRunStatus.RUNNING && run.fenceToken == permit.fenceToken && run.leaseUntil > now()
        }
    }

    private suspend fun executingTask(state: BotLiveState): BotTaskEntity? {
        if (state.phase != BotLivePhase.RUNNING || state.hasPendingControl || state.revoked || !appliedInputsVisible(state)) {
            return null
        }
        return authorizedOrigin(state.binding)?.takeUnless {
            BotTaskStatus.isTerminal(it.status) || it.status == BotTaskStatus.CANCEL_REQUESTED
        }
    }

    internal suspend fun recordReviewStart(task: BotTaskEntity, runId: String, expectedVersion: Long?): Boolean {
        val state = dao.state(task.taskId) ?: return false
        if (expectedVersion != state.stateVersion || !canPublishRun(state, task, runId)) return false
        dao.updateState(state.copy(reviewStateVersion = expectedVersion))
        return true
    }

    internal suspend fun canPublishRun(task: BotTaskEntity, runId: String, expectedVersion: Long? = null): Boolean {
        val state = dao.state(task.taskId) ?: return false
        return (expectedVersion == null || expectedVersion == state.stateVersion) &&
            state.reviewStateVersion == state.stateVersion && canPublishRun(state, task, runId)
    }

    private suspend fun canPublishRun(state: BotLiveState, task: BotTaskEntity, runId: String): Boolean =
        state.processId == processId && state.binding.runId == runId && state.unresolvedActions == 0 &&
            matchesTask(state.binding, task) && executingTask(state) != null

    internal suspend fun ownsPublishedRun(task: BotTaskEntity, runId: String): Boolean {
        val state = dao.state(task.taskId) ?: return false
        return state.processId == processId && state.binding.runId == runId &&
            state.phase == BotLivePhase.FINISHED && state.unresolvedActions == 0 &&
            matchesTask(state.binding, task) && authorizedOrigin(state.binding) != null
    }

    internal suspend fun hasCancellationRequest(task: BotTaskEntity, claim: BotLiveCommandClaim? = null): Boolean {
        val state = dao.state(task.taskId) ?: return false
        return state.processId == processId && matchesTask(state.binding, task) && authorizedOrigin(state.binding) != null &&
            dao.command(task.taskId, state.controlSequence)?.let {
                it.kind.stopsTask &&
                    (claim == null || (claim.binding == state.binding && claim.command == it)) &&
                    it.status in setOf(BotLiveCommandStatus.RECEIVED, BotLiveCommandStatus.CLAIMED, BotLiveCommandStatus.APPLIED) &&
                    (task.status == BotTaskStatus.CANCEL_REQUESTED || it.sourceMessageId == null || commandMessage(it) != null)
            } == true
    }

    internal suspend fun recordInterrupted(task: BotTaskEntity, runId: String) {
        val state = dao.state(task.taskId) ?: return
        if (state.processId != processId || !matchesTask(state.binding, task) || state.binding.runId != runId ||
            !generationCurrent(state.binding.generation) || state.phase.terminal
        ) {
            return
        }
        parkInterrupted(state)
    }

    internal suspend fun recordStopped(task: BotTaskEntity, run: TaskRunEntity, generation: Long, reason: String): Boolean {
        val state = dao.state(task.taskId) ?: return false
        if (state.processId != processId || state.binding.generation != generation ||
            !matchesTask(state.binding, task) || state.binding.runId != run.runId || state.phase.terminal
        ) {
            return false
        }
        parkInterrupted(state, resetClaims = false)
        closeStoppedAttempt(task, run, reason)
        return true
    }

    private suspend fun closeStoppedAttempt(task: BotTaskEntity, run: TaskRunEntity, reason: String) {
        val timestamp = now()
        db.approvalRequestDao().invalidateLiveAttempt(task.taskId, run.runId, timestamp, "live_attempt_stopped")
        if (!TaskRunStatus.isTerminal(run.status)) {
            db.taskRunDao().upsert(run.copy(status = TaskRunStatus.UNKNOWN, finishedAt = timestamp, errorCode = reason))
        }
        val steps = db.taskStepDao().listByRun(run.runId).filter { it.status == StepExecutionStatus.RUNNING }
        if (steps.isNotEmpty()) {
            db.taskStepDao().upsertAll(steps.map { it.copy(status = StepExecutionStatus.CANCELLED, finishedAt = timestamp) })
        }
        db.botTaskDao().upsert(task.copy(status = BotTaskStatus.NEEDS_USER, updatedAt = timestamp))
    }

    internal suspend fun recordReviewWait(task: BotTaskEntity, runId: String) {
        if (!task.nativeLive || task.status != BotTaskStatus.NEEDS_USER) return
        val state = dao.state(task.taskId) ?: return
        if (!matchesTask(state.binding, task) || state.binding.runId != runId ||
            !generationCurrent(state.binding.generation) || state.phase.terminal || state.revoked || state.hasPendingControl
        ) {
            return
        }
        val version = state.stateVersion + 1
        putProgress(
            state.copy(
                phase = BotLivePhase.NEEDS_CONFIRMATION,
                stateVersion = version,
                reviewStateVersion = version,
                lastProgressSequence = 0,
            ),
            BotLiveProgressKind.NEEDS_USER,
            "review",
        )
    }

    internal suspend fun recordTerminal(task: BotTaskEntity) {
        if (!task.nativeLive || !BotTaskStatus.isTerminal(task.status)) return
        val state = dao.state(task.taskId) ?: return
        if (!matchesTask(state.binding, task) || state.phase.terminal) return
        if (!generationCurrent(state.binding.generation)) return
        settleTerminal(state, task.status)
    }

    private suspend fun settleTerminal(state: BotLiveState, taskStatus: String) {
        val taskId = state.binding.taskId
        val timestamp = now()
        val lastCommand = dao.command(taskId, state.controlSequence)
        val stoppedByControl = taskStatus in setOf(BotTaskStatus.CANCELLED, BotTaskStatus.PARTIAL) &&
            lastCommand?.kind?.stopsTask == true
        if (stoppedByControl && lastCommand != null &&
            lastCommand.status in setOf(BotLiveCommandStatus.RECEIVED, BotLiveCommandStatus.CLAIMED)
        ) {
            dao.updateCommand(lastCommand.copy(status = BotLiveCommandStatus.APPLIED, claimToken = null, settledAt = timestamp))
        }
        dao.invalidateUnsent(taskId, timestamp)
        dao.markInterruptedActions(taskId, timestamp)
        dao.supersedeCommands(taskId, state.controlSequence + 1, timestamp)
        dao.supersedePendingProgress(taskId)
        val kind = when (taskStatus) {
            BotTaskStatus.CANCELLED -> BotLiveProgressKind.CANCELLED
            BotTaskStatus.SUCCEEDED -> BotLiveProgressKind.COMPLETED
            BotTaskStatus.PARTIAL -> if (stoppedByControl) BotLiveProgressKind.CANCELLED else BotLiveProgressKind.COMPLETED
            BotTaskStatus.UNKNOWN -> BotLiveProgressKind.UNKNOWN
            else -> BotLiveProgressKind.FAILED
        }
        val updated = state.copy(
            phase = if (kind == BotLiveProgressKind.CANCELLED) BotLivePhase.CANCELLED else BotLivePhase.FINISHED,
            appliedSequence = state.controlSequence,
            stateVersion = state.stateVersion + 1,
            updatedAt = timestamp,
        )
        dao.updateState(updated)
        putProgress(
            updated,
            kind,
            if (kind == BotLiveProgressKind.CANCELLED && state.unresolvedActions > 0) "cancelled-with-unresolved" else taskStatus,
        )
    }

    suspend fun prepareAction(permit: BotLivePermit, spec: BotLiveActionSpec): BotLiveActionReceipt? = guarded(permit.binding.generation) {
        val state = executable(permit) ?: return@guarded null
        if (!spec.isValid() || state.unresolvedActions != 0) return@guarded null
        val binding = state.binding
        val existing = dao.action(binding.taskId, spec.actionId)
        val sameDigest = dao.actionForDigest(binding.taskId, spec.kind, spec.actionDigest)
        if (sameDigest != null && sameDigest.actionId != spec.actionId) return@guarded null
        val timestamp = now()
        if (existing != null) {
            if (!existing.matches(spec)) return@guarded null
            if (existing.status in setOf(
                    BotLiveActionStatus.SENT, BotLiveActionStatus.UNKNOWN,
                    BotLiveActionStatus.VERIFIED, BotLiveActionStatus.ABANDONED,
                )
            ) {
                return@guarded existing
            }
            if (existing.matches(state) && existing.status != BotLiveActionStatus.INVALIDATED &&
                existing.approvalExpiresAt > timestamp
            ) {
                return@guarded existing
            }
        }
        val prepared = BotLiveActionReceipt(
            binding.taskId, spec.actionId, spec.kind, spec.actionDigest, binding.runId, binding.revision,
            binding.generation, processId, state.controlSequence, state.stateVersion, BotLiveActionStatus.PREPARED,
            UUID.randomUUID().toString(), null, timestamp + ACTION_APPROVAL_MS, timestamp,
        )
        if (existing == null) dao.insertAction(prepared) else dao.updateAction(prepared)
        prepared
    }

    /** The native confirmation view passes the ID that belonged to the action it displayed. */
    suspend fun authorizeAction(binding: BotLiveBinding, actionId: String, actionDigest: String, approvalId: String): Boolean =
        guarded(binding.generation) {
            val state = bound(binding) ?: return@guarded false
            val task = executingTask(state) ?: return@guarded false
            val run = db.taskRunDao().getById(binding.runId) ?: return@guarded false
            if (state.unresolvedActions != 0 || run.leaseUntil <= now() || task.status != BotTaskStatus.RUNNING) {
                return@guarded false
            }
            val action = dao.action(binding.taskId, actionId) ?: return@guarded false
            if (!action.matches(state) || action.actionDigest != actionDigest || action.confirmationId != approvalId ||
                action.approvalExpiresAt <= now()
            ) {
                return@guarded false
            }
            if (action.status == BotLiveActionStatus.APPROVED) return@guarded action.approvalId == approvalId
            if (action.status != BotLiveActionStatus.PREPARED || dao.actionForApproval(approvalId) != null) return@guarded false
            dao.updateAction(action.copy(status = BotLiveActionStatus.APPROVED, approvalId = approvalId, updatedAt = now()))
            true
        } == true

    /** Crossing this boundary consumes approval before the caller starts the external operation. */
    suspend fun beginAction(permit: BotLivePermit, spec: BotLiveActionSpec): BotLiveActionReceipt? = guarded(permit.binding.generation) {
        val state = executable(permit) ?: return@guarded null
        val action = dao.action(state.binding.taskId, spec.actionId) ?: return@guarded null
        val timestamp = now()
        if (state.unresolvedActions != 0 || !action.matches(state) || !action.matches(spec) ||
            action.status != BotLiveActionStatus.APPROVED || action.approvalId == null ||
            action.approvalExpiresAt <= timestamp
        ) {
            return@guarded null
        }
        val sent = action.copy(status = BotLiveActionStatus.SENT, updatedAt = timestamp)
        dao.updateAction(sent)
        dao.updateState(state.copy(unresolvedActions = state.unresolvedActions + 1, updatedAt = timestamp))
        sent
    }

    suspend fun markActionVerified(receipt: BotLiveActionReceipt): Boolean = settleAction(receipt, BotLiveActionStatus.VERIFIED)

    suspend fun markActionUnknown(receipt: BotLiveActionReceipt): Boolean = settleAction(receipt, BotLiveActionStatus.UNKNOWN)

    private suspend fun settleAction(receipt: BotLiveActionReceipt, status: BotLiveActionStatus): Boolean = guarded(receipt.generation) {
        if (receipt.processId != processId || receipt.status != BotLiveActionStatus.SENT) return@guarded false
        val state = dao.state(receipt.taskId) ?: return@guarded false
        if (state.processId != processId || authorizedOrigin(state.binding) == null) return@guarded false
        val action = dao.action(receipt.taskId, receipt.actionId) ?: return@guarded false
        if (action.copy(status = receipt.status, updatedAt = receipt.updatedAt) != receipt) return@guarded false
        settleAction(state, action, status)
    } == true

    suspend fun unresolvedActions(binding: BotLiveBinding): List<BotLiveActionReceipt> = guarded(binding.generation) {
        if (bound(binding) == null) return@guarded emptyList()
        dao.unresolvedActions(binding.taskId)
    }.orEmpty()

    /** Recovery callers can record positive evidence without dispatching the operation again. */
    suspend fun reconcileVerifiedAction(binding: BotLiveBinding, receipt: BotLiveActionReceipt): Boolean = guarded(binding.generation) {
        val state = bound(binding) ?: return@guarded false
        if (receipt.taskId != binding.taskId || receipt.generation != binding.generation ||
            dao.action(binding.taskId, receipt.actionId) != receipt || receipt.status != BotLiveActionStatus.UNKNOWN
        ) {
            return@guarded false
        }
        settleAction(state, receipt, BotLiveActionStatus.VERIFIED)
    } == true

    /** A native decision to stop checking keeps the operation ineligible for replay. */
    suspend fun abandonUnknownAction(binding: BotLiveBinding, actionId: String, expectedVersion: Long): Boolean =
        guarded(binding.generation) {
            val state = bound(binding) ?: return@guarded false
            val action = dao.action(binding.taskId, actionId) ?: return@guarded false
            if (state.stateVersion != expectedVersion || action.status != BotLiveActionStatus.UNKNOWN) return@guarded false
            settleAction(state, action, BotLiveActionStatus.ABANDONED)
        } == true

    private suspend fun settleAction(state: BotLiveState, action: BotLiveActionReceipt, status: BotLiveActionStatus): Boolean {
        if (action.status == status) return true
        if (action.status != BotLiveActionStatus.SENT &&
            !(
                action.status == BotLiveActionStatus.UNKNOWN &&
                    status in setOf(BotLiveActionStatus.VERIFIED, BotLiveActionStatus.ABANDONED)
                )
        ) {
            return false
        }
        val timestamp = now()
        dao.updateAction(action.copy(status = status, updatedAt = timestamp))
        if (status == BotLiveActionStatus.VERIFIED || status == BotLiveActionStatus.ABANDONED) {
            dao.updateState(state.copy(unresolvedActions = (state.unresolvedActions - 1).coerceAtLeast(0), updatedAt = timestamp))
        } else if (!state.phase.terminal) {
            dao.invalidateUnsent(state.binding.taskId, timestamp)
            dao.supersedeOrdinaryProgress(state.binding.taskId)
            val blocked = state.copy(
                phase = if (state.phase == BotLivePhase.RUNNING) BotLivePhase.RECOVERY else state.phase,
                stateVersion = state.stateVersion + 1,
                lastProgressSequence = 0,
                updatedAt = timestamp,
            )
            dao.updateState(blocked)
            putProgress(blocked, BotLiveProgressKind.RISK, "outcome-unknown")
        }
        return true
    }

    private fun BotLiveActionReceipt.matches(spec: BotLiveActionSpec): Boolean =
        actionId == spec.actionId && kind == spec.kind && actionDigest == spec.actionDigest

    private fun BotLiveActionReceipt.matches(state: BotLiveState): Boolean =
        taskId == state.binding.taskId && runId == state.binding.runId && revision == state.binding.revision &&
            generation == state.binding.generation && processId == state.processId &&
            controlSequence == state.controlSequence && stateVersion == state.stateVersion

    private fun BotLiveActionSpec.isValid(): Boolean = isOpaqueId(actionId) &&
        actionDigest.length == 64 && actionDigest.all { it in '0'..'9' || it in 'a'..'f' }

    suspend fun appendProgress(
        binding: BotLiveBinding,
        kind: BotLiveProgressKind,
        milestone: String,
        expectedVersion: Long,
        sequence: Long,
    ): Boolean = guarded(binding.generation) {
        val state = bound(binding) ?: return@guarded false
        if (!isOpaqueId(milestone) || state.stateVersion != expectedVersion || state.hasPendingControl ||
            state.phase.terminal || state.revoked || sequence <= state.lastProgressSequence ||
            kind !in PRODUCER_PROGRESS_KINDS
        ) {
            return@guarded false
        }
        putProgress(state.copy(lastProgressSequence = sequence), kind, milestone) != null
    } == true

    fun observePendingProgress(
        botId: String,
        originSessionId: String,
        spaceId: String,
        generation: Long = ProcessWriteGate.generation,
    ): Flow<List<BotLiveProgressEvent>> = dao.observePendingProgress(botId, originSessionId, spaceId, generation, processId).map {
        if (generationCurrent(generation) && currentSpaceId() == spaceId) it else emptyList()
    }.distinctUntilChanged()

    suspend fun latestProgress(binding: BotLiveBinding): BotLiveProgressEvent? = guarded(binding.generation) {
        if (bound(binding) == null) return@guarded null
        dao.latestProgress(binding.taskId)
    }

    suspend fun deliveredProgressMessageIds(botId: String, originSessionId: String): Set<String> = guarded(ProcessWriteGate.generation) {
        (
            dao.deliveredProgressMessageIds(botId, originSessionId) +
                dao.deliveredReceiptMessageIds(botId, originSessionId)
            ).toSet()
    }.orEmpty()

    /** The callback commits the stable message ID through the same database transaction. */
    suspend fun deliverProgress(event: BotLiveProgressEvent, persist: suspend (BotLiveProgressEvent) -> String): Boolean =
        guarded(event.generation) {
            val state = dao.state(event.taskId) ?: return@guarded false
            if (state.processId != processId || authorizedOrigin(state.binding) == null ||
                state.binding.generation != event.generation
            ) {
                return@guarded false
            }
            val stored = dao.progress(event.eventId) ?: return@guarded false
            if (stored.superseded || stored.copy(deliveredAt = event.deliveredAt) != event) return@guarded false
            if (stored.deliveredAt != null) return@guarded true
            if (dao.nextProgress(event.taskId)?.eventId != event.eventId) return@guarded false
            val messageId = persist(stored)
            check(messageId == stored.messageId) { "Live progress must use its stable message ID" }
            val message = db.messageDao().getById(state.binding.originSessionId, messageId)
            check(message?.role == MessageRole.ASSISTANT.name && message.deletedAt == null) {
                "Live progress did not persist an assistant message in the source conversation"
            }
            check(dao.markProgressDelivered(stored.eventId, now()) == 1)
            true
        } == true

    private suspend fun putProgress(
        state: BotLiveState,
        kind: BotLiveProgressKind,
        milestone: String,
        deliveredAt: Long? = null,
    ): BotLiveState? {
        val binding = state.binding
        val next = state.eventSequence + 1
        val event = BotLiveProgressEvent(
            UUID.randomUUID().toString(), binding.taskId, binding.runId, binding.revision, binding.generation,
            state.stateVersion, next, kind, milestone, now(), deliveredAt = deliveredAt, superseded = false,
        )
        if (dao.insertProgress(event) < 0) return null
        return state.copy(eventSequence = next, updatedAt = event.createdAt).also { dao.updateState(it) }
    }

    suspend fun allowsTerminalRequest(permit: BotLivePermit, raw: String): Boolean = guarded(permit.binding.generation) {
        val state = executable(permit) ?: return@guarded false
        val anchor = visibleUserMessage(state.binding.originSessionId, state.binding.requestMessageId)
        dao.terminalReceipt(state.binding.taskId) == null &&
            BotLiveActionsPolicy.matchesUserTerminalCommand(anchor?.content.orEmpty(), raw)
    } == true

    suspend fun userTerminalCommand(permit: BotLivePermit): String? = guarded(permit.binding.generation) {
        val state = executable(permit) ?: return@guarded null
        if (dao.terminalReceipt(state.binding.taskId) != null) return@guarded null
        val anchor = visibleUserMessage(state.binding.originSessionId, state.binding.requestMessageId) ?: return@guarded null
        BotLiveActionsPolicy.userTerminalCommand(anchor.content)
    }

    suspend fun prepareTerminalReceipt(permit: BotLivePermit, callId: String, raw: String): BotLiveReceipt? =
        guarded(permit.binding.generation) {
            val state = executable(permit) ?: return@guarded null
            if (!allowsTerminalRequest(permit, raw) || !isOpaqueId(callId)) return@guarded null
            val run = db.taskRunDao().getById(permit.binding.runId) ?: return@guarded null
            val approval = db.approvalRequestDao().listByTask(state.binding.taskId).singleOrNull {
                it.toolCallId == callId && it.toolName == BOT_LIVE_TERMINAL_START &&
                    it.runId == run.runId && it.taskRevision == run.taskRevision &&
                    it.botId == state.binding.botId && it.originSessionId == state.binding.originSessionId &&
                    it.nativeLiveStateVersion == permit.stateVersion && it.argumentsHash == StagedArtifactStore.hashOf(raw) &&
                    it.status == ApprovalStatus.APPROVED && it.decisionActor == ApprovalService.ACTOR_USER &&
                    it.decisionReason == "consumed_for_resume" && it.expiresAt > now()
            } ?: return@guarded null
            val step = db.taskStepDao().getById(approval.stepId) ?: return@guarded null
            if (step.runId != run.runId || step.approvalId != approval.approvalId ||
                step.status != StepExecutionStatus.RUNNING
            ) {
                return@guarded null
            }
            val anchor = visibleUserMessage(state.binding.originSessionId, state.binding.requestMessageId) ?: return@guarded null
            val goal = BotLiveWakeGoals.fromApprovedRequest(anchor.content)
            val receipt = newReceipt(state, run, BotLiveReceiptSource.TERMINAL, callId).copy(
                followUpGoal = goal,
                requestDigest = goal?.let { Hashing.sha256Hex(anchor.content) },
                approvalControlSequence = state.controlSequence,
            )
            receipt.takeIf { dao.insertReceipt(it) >= 0 }
        }

    suspend fun bindTerminalReceipt(prepared: BotLiveReceipt, jobId: String): BotLiveReceipt? = guarded(prepared.binding.generation) {
        val saved = dao.receipt(prepared.receiptId) ?: return@guarded null
        if (saved != prepared || saved.stage != BotLiveReceiptStage.PREPARED || !isOpaqueId(jobId)) return@guarded null
        val permit = BotLivePermit(saved.binding, saved.controlSequence, saved.stateVersion, saved.fenceToken)
        val state = executable(permit) ?: return@guarded null
        if (!receiptAccess(saved, state)) return@guarded null
        val task = authorizedOrigin(saved.binding) ?: return@guarded null
        val run = receiptRun(saved) ?: return@guarded null
        val parked = state.copy(phase = BotLivePhase.WAITING_RESULT, stateVersion = state.stateVersion + 1, updatedAt = now())
        dao.updateState(parked)
        db.botTaskDao().upsert(task.copy(status = BotTaskStatus.NEEDS_USER, updatedAt = now()))
        db.taskRunDao().upsert(run.copy(status = TaskRunStatus.WAITING_USER))
        saved.copy(sourceKey = jobId, stateVersion = parked.stateVersion, stage = BotLiveReceiptStage.WAITING)
            .also { dao.updateReceipt(it) }
    }

    suspend fun markTerminalSubmissionUnverified(receipt: BotLiveReceipt) {
        guarded(receipt.binding.generation) {
            if (dao.receipt(receipt.receiptId) != receipt || receipt.stage != BotLiveReceiptStage.PREPARED) return@guarded
            val state = bound(receipt.binding)
            if (state != null && !state.hasPendingControl && receiptAccess(receipt, state)) {
                val task = checkNotNull(authorizedOrigin(receipt.binding))
                val run = checkNotNull(receiptRun(receipt))
                dao.updateState(state.copy(phase = BotLivePhase.RECOVERY, updatedAt = now()))
                db.botTaskDao().upsert(task.copy(status = BotTaskStatus.NEEDS_USER, updatedAt = now()))
                db.taskRunDao().upsert(run.copy(status = TaskRunStatus.WAITING_USER))
            }
            dao.updateReceipt(
                receipt.copy(
                    stage = BotLiveReceiptStage.REVIEW,
                    fact = BotLiveReceiptFact.UNVERIFIED,
                    settledAt = now(),
                ),
            )
        }
    }

    suspend fun recordTerminalReceipt(
        observed: BotLiveReceipt,
        fact: BotLiveReceiptFact,
        exitCode: Int?,
        foreground: Boolean = false,
    ): Boolean = guarded(observed.binding.generation) {
        if (fact != BotLiveReceiptFact.UNVERIFIED && terminalStepStatus(fact, exitCode) == BotTaskStatus.UNKNOWN) {
            return@guarded false
        }
        val receipt = dao.receipt(observed.receiptId) ?: return@guarded false
        if (receipt.binding != observed.binding || receipt.source != BotLiveReceiptSource.TERMINAL ||
            receipt.processId != processId || receipt.sourceKey == null || receipt.sourceKey != observed.sourceKey ||
            receiptRun(receipt) == null
        ) {
            return@guarded false
        }
        if (receipt.stage !in setOf(
                BotLiveReceiptStage.WAITING, BotLiveReceiptStage.READY, BotLiveReceiptStage.CLAIMED,
                BotLiveReceiptStage.CONSUMED, BotLiveReceiptStage.REVIEW,
            )
        ) {
            return@guarded false
        }
        if (receipt.fact != null && (receipt.fact != fact || receipt.exitCode != exitCode)) return@guarded false
        if (receipt.fact != null && !foreground) return@guarded true
        val state = bound(receipt.binding)
        val current = state != null && receiptAccess(receipt, state)
        val withFact = receipt.copy(fact = fact, exitCode = exitCode, settledAt = receipt.settledAt ?: now())
        val stage = when {
            !current -> BotLiveReceiptStage.REVIEW
            foreground -> BotLiveReceiptStage.OBSERVED
            approvedWakeWork(withFact) == null -> BotLiveReceiptStage.REVIEW
            else -> BotLiveReceiptStage.READY
        }
        val settled = withFact.copy(stage = stage, nextStep = null)
        dao.updateReceipt(settled)
        if (state != null && current) {
            recordTerminalStep(settled)
        }
        if (state != null && current && !state.hasPendingControl) {
            if (stage == BotLiveReceiptStage.OBSERVED) {
                retainManualWork(state)
            } else if (state.phase == BotLivePhase.WAITING_RESULT &&
                (stage == BotLiveReceiptStage.REVIEW || !autoReceiptCurrent(settled, state))
            ) {
                dao.updateState(state.copy(phase = BotLivePhase.NEEDS_CONFIRMATION, updatedAt = now()))
            }
        }
        true
    } == true

    suspend fun pendingWakeReceipts(generation: Long): List<BotLiveReceipt> = guarded(generation) {
        dao.pendingReceipts(generation)
    }.orEmpty()

    suspend fun shouldStopTerminalJob(receipt: BotLiveReceipt): Boolean {
        if (receipt.processId != processId) return false
        return guarded(receipt.binding.generation) {
            val state = dao.state(receipt.binding.taskId)
            state == null || state.revoked || state.phase == BotLivePhase.CANCELLED ||
                now() >= receipt.expiresAt || (state.phase != BotLivePhase.FINISHED && !receiptAccess(receipt, state))
        } ?: true
    }

    suspend fun reconcileWakeReceipt(receipt: BotLiveReceipt, lostJob: Boolean = false): Boolean = guarded(receipt.binding.generation) {
        if (dao.receipt(receipt.receiptId) != receipt) return@guarded true
        val state = dao.state(receipt.binding.taskId)
        val current = state != null && receiptAccess(receipt, state)
        val expired = now() >= receipt.expiresAt
        val analysisUnavailable = receipt.stage in setOf(BotLiveReceiptStage.READY, BotLiveReceiptStage.CONSUMED) &&
            approvedWakeWork(receipt) == null
        val autoTurnWithdrawn = state != null && receipt.stage == BotLiveReceiptStage.CONSUMED &&
            !receipt.manual && !autoReceiptCurrent(receipt, state)
        if (current && (
                (!expired && !lostJob && !analysisUnavailable && !autoTurnWithdrawn) ||
                    receipt.stage == BotLiveReceiptStage.REVIEW
                )
        ) {
            if (state?.phase == BotLivePhase.WAITING_RESULT && receipt.stage == BotLiveReceiptStage.READY &&
                !receipt.manual && !autoReceiptCurrent(receipt, state)
            ) {
                dao.updateState(state.copy(phase = BotLivePhase.NEEDS_CONFIRMATION, updatedAt = now()))
            }
            return@guarded false
        }
        dao.updateReceipt(
            receipt.copy(
                stage = BotLiveReceiptStage.REVIEW, fact = receipt.fact ?: BotLiveReceiptFact.UNVERIFIED,
                settledAt = receipt.settledAt ?: now(), nextStep = null, manual = false,
            ),
        )
        if (state != null && state.binding == receipt.binding && !state.phase.terminal && !state.hasPendingControl &&
            state.phase == BotLivePhase.WAITING_RESULT
        ) {
            dao.updateState(state.copy(phase = BotLivePhase.RECOVERY, updatedAt = now()))
        }
        if (!current) dao.retireWakeReceipt(receipt.receiptId)
        true
    } == true

    suspend fun claimWakeReceipt(receipt: BotLiveReceipt): BotLiveReceipt? = guarded(receipt.binding.generation) {
        if (dao.receipt(receipt.receiptId) != receipt || receipt.stage != BotLiveReceiptStage.READY) return@guarded null
        val state = bound(receipt.binding) ?: return@guarded null
        if (!wakeCurrent(receipt, state) || approvedWakeWork(receipt) == null) return@guarded null
        receipt.copy(stage = BotLiveReceiptStage.CLAIMED).also { dao.updateReceipt(it) }
    }

    suspend fun wakeWork(receipt: BotLiveReceipt): BotLiveWakeWork? = guarded(receipt.binding.generation) {
        val state = bound(receipt.binding) ?: return@guarded null
        if (dao.receipt(receipt.receiptId) != receipt || receipt.stage != BotLiveReceiptStage.CLAIMED ||
            !wakeCurrent(receipt, state)
        ) {
            return@guarded null
        }
        approvedWakeWork(receipt)
    }

    suspend fun finishWakeExplanation(
        receipt: BotLiveReceipt,
        decision: BotLiveWakeNext?,
        foregroundChanged: Boolean = false,
        dispatchStarted: Boolean = false,
    ): Boolean = guarded(receipt.binding.generation) {
        if (dao.receipt(receipt.receiptId) != receipt || receipt.stage != BotLiveReceiptStage.CLAIMED) return@guarded false
        val state = bound(receipt.binding)
        val work = if (state != null && wakeCurrent(receipt, state)) approvedWakeWork(receipt) else null
        val stage = when {
            work == null -> BotLiveReceiptStage.REVIEW
            foregroundChanged && !dispatchStarted -> BotLiveReceiptStage.READY
            foregroundChanged -> BotLiveReceiptStage.REVIEW
            else -> BotLiveReceiptStage.CONSUMED
        }
        dao.updateReceipt(
            receipt.copy(
                stage = stage,
                nextStep = decision?.takeIf { stage == BotLiveReceiptStage.CONSUMED && it in work?.choices().orEmpty() },
            ),
        )
        stage == BotLiveReceiptStage.CONSUMED
    } == true

    suspend fun recoverWakeClaim(receipt: BotLiveReceipt) {
        guarded(receipt.binding.generation) {
            if (receipt.stage == BotLiveReceiptStage.CLAIMED && dao.receipt(receipt.receiptId) == receipt) {
                dao.updateReceipt(receipt.copy(stage = BotLiveReceiptStage.REVIEW, nextStep = null))
            }
        }
    }

    suspend fun deliverWakeReceipt(receipt: BotLiveReceipt, format: (BotLiveReceipt, BotLiveWakeWork?) -> String): Boolean {
        val botId = receipt.binding.botId
        val idleRevision = BotLiveForegroundReceipts.idleRevision(botId) ?: return false
        return try {
            guarded(receipt.binding.generation) {
                val state = bound(receipt.binding) ?: return@guarded false
                if (dao.receipt(receipt.receiptId) != receipt || !receiptAccess(receipt, state) || state.hasPendingControl ||
                    state.revoked || state.phase.terminal || state.phase in setOf(BotLivePhase.PAUSED, BotLivePhase.USER_CONTROL) ||
                    state.controlSequence != receipt.controlSequence || state.stateVersion != receipt.stateVersion ||
                    receipt.fact == null ||
                    receipt.stage !in setOf(BotLiveReceiptStage.CONSUMED, BotLiveReceiptStage.REVIEW) ||
                    (
                        receipt.stage == BotLiveReceiptStage.CONSUMED && (
                            now() >= receipt.expiresAt ||
                                (!receipt.manual && !autoReceiptCurrent(receipt, state))
                            )
                        )
                ) {
                    return@guarded false
                }
                val work = if (receipt.stage == BotLiveReceiptStage.CONSUMED) approvedWakeWork(receipt) else null
                val messages = db.messageDao()
                val previous = messages.getByMessageId(receipt.receiptId)
                check(
                    previous == null || (
                        previous.sessionId == receipt.binding.originSessionId &&
                            previous.role == MessageRole.ASSISTANT.name
                        ),
                )
                if (previous == null) {
                    val text = format(receipt, work)
                    val sequence = messages.getMaxSeq(receipt.binding.originSessionId) + 1
                    messages.upsert(
                        MessageEntity(
                            id = receipt.receiptId, sessionId = receipt.binding.originSessionId,
                            role = MessageRole.ASSISTANT.name, content = text, contentLength = text.length,
                            createdAt = now(), seq = sequence, commitSeq = sequence, replyToMessageId = receipt.binding.requestMessageId,
                        ),
                    )
                }
                dao.updateReceipt(receipt.copy(stage = BotLiveReceiptStage.DELIVERED, deliveredAt = now()))
                recordTerminalStep(receipt)
                retainManualWork(state)
                // The transaction can be rolled back until the foreground revision is checked.
                if (BotLiveForegroundReceipts.idleRevision(botId) != idleRevision) {
                    throw WakeReceiptForegroundChanged()
                }
                true
            } == true
        } catch (_: WakeReceiptForegroundChanged) {
            // Keep the receipt pending until foreground work settles.
            false
        }
    }

    private class WakeReceiptForegroundChanged : RuntimeException()

    private suspend fun recordTerminalStep(receipt: BotLiveReceipt) {
        if (receipt.source != BotLiveReceiptSource.TERMINAL) return
        val stepId = db.approvalRequestDao().listByTask(receipt.binding.taskId).singleOrNull {
            it.runId == receipt.binding.runId && it.toolCallId == receipt.callId && it.toolName == BOT_LIVE_TERMINAL_START
        }?.stepId
        val step = stepId?.let { db.taskStepDao().getById(it) }?.takeIf { it.status == StepExecutionStatus.RUNNING }
        if (step != null) {
            val status = terminalStepStatus(receipt.fact, receipt.exitCode)
            db.taskStepDao().upsert(step.copy(status = status, finishedAt = now()))
        }
    }

    private suspend fun retainManualWork(state: BotLiveState) {
        if (state.phase !in setOf(BotLivePhase.PAUSED, BotLivePhase.USER_CONTROL) && !state.hasPendingControl) {
            dao.updateState(state.copy(phase = BotLivePhase.NEEDS_CONFIRMATION, updatedAt = now()))
        }
    }

    private fun BotLiveReceipt.canHandOff(): Boolean =
        fact != null && stage in setOf(BotLiveReceiptStage.DELIVERED, BotLiveReceiptStage.OBSERVED, BotLiveReceiptStage.REVIEW)

    private suspend fun approvedWakeWork(receipt: BotLiveReceipt): BotLiveWakeWork? {
        val goal = receipt.followUpGoal ?: return null
        val fact = receipt.fact?.takeIf { it in setOf(BotLiveReceiptFact.EXITED, BotLiveReceiptFact.NONZERO_EXIT) } ?: return null
        val anchor = visibleUserMessage(receipt.binding.originSessionId, receipt.binding.requestMessageId) ?: return null
        if (receipt.requestDigest != Hashing.sha256Hex(anchor.content) ||
            goal != BotLiveWakeGoals.fromApprovedRequest(anchor.content)
        ) {
            return null
        }
        val files = if (goal == BotLiveWakeGoal.VERIFY_SAVED_FILES) {
            dao.verifiedFilesForWake(receipt.binding.taskId, receipt.binding.runId).count {
                it.binding == receipt.binding && it.attempt == receipt.attempt && it.fenceToken == receipt.fenceToken &&
                    it.controlSequence == receipt.approvalControlSequence &&
                    it.settledAt?.let { savedAt -> savedAt <= receipt.registeredAt } == true &&
                    it.sourceKey?.let(::botLiveDeliveryId) == true
            }
        } else {
            0
        }
        return BotLiveWakeWork(goal, fact, receipt.exitCode, files)
    }

    private suspend fun receiptAccess(receipt: BotLiveReceipt, state: BotLiveState): Boolean {
        val flags = BotLiveFeatures.observe(receipt.binding.botId).value
        return flags.enabled && flags.enabledEpoch == receipt.enabledEpoch && state.binding == receipt.binding &&
            !state.phase.terminal && !state.revoked && state.unresolvedActions == 0 && appliedInputsVisible(state) &&
            authorizedOrigin(receipt.binding) != null && receiptRun(receipt) != null
    }

    private fun autoReceiptCurrent(receipt: BotLiveReceipt, state: BotLiveState): Boolean {
        val flags = BotLiveFeatures.observe(receipt.binding.botId).value
        return flags.autoContinue && flags.autoEpoch == receipt.autoEpoch && !state.hasPendingControl &&
            state.stateVersion == receipt.stateVersion && state.controlSequence == receipt.controlSequence
    }

    private suspend fun wakeCurrent(receipt: BotLiveReceipt, state: BotLiveState): Boolean =
        state.phase == BotLivePhase.WAITING_RESULT && !state.hasPendingControl &&
            state.stateVersion == receipt.stateVersion && state.controlSequence == receipt.controlSequence &&
            now() < receipt.expiresAt && (receipt.manual || autoReceiptCurrent(receipt, state)) && receiptAccess(receipt, state)

    private suspend fun receiptRun(receipt: BotLiveReceipt): TaskRunEntity? = db.taskRunDao().getById(receipt.binding.runId)?.takeIf {
        it.taskId == receipt.binding.taskId && it.taskRevision == receipt.binding.revision &&
            it.attempt == receipt.attempt && it.fenceToken == receipt.fenceToken
    }

    private fun newReceipt(state: BotLiveState, run: TaskRunEntity, source: BotLiveReceiptSource, callId: String): BotLiveReceipt {
        val timestamp = now()
        val flags = BotLiveFeatures.observe(state.binding.botId).value
        return BotLiveReceipt(
            receiptId = UUID.randomUUID().toString(), binding = state.binding, processId = processId,
            controlSequence = state.controlSequence, stateVersion = state.stateVersion, attempt = run.attempt,
            fenceToken = run.fenceToken, enabledEpoch = flags.enabledEpoch,
            autoEpoch = flags.autoEpoch.takeIf { flags.autoContinue } ?: -1,
            source = source, callId = callId, sourceKey = null, stage = BotLiveReceiptStage.PREPARED,
            fact = null, exitCode = null, registeredAt = timestamp, expiresAt = timestamp + WAKE_RECEIPT_TTL_MS,
            settledAt = null,
        )
    }

    suspend fun recordConsumedFileReceipt(
        permit: BotLivePermit,
        action: BotLiveActionReceipt,
        callId: String,
        delivery: BotLiveDeliveryReceipt,
    ): Boolean = guarded(permit.binding.generation) {
        val state = executable(permit) ?: return@guarded false
        val run = db.taskRunDao().getById(permit.binding.runId) ?: return@guarded false
        val stored = dao.action(permit.binding.taskId, action.actionId) ?: return@guarded false
        if (!isOpaqueId(callId) || !botLiveDeliveryId(delivery.deliveryId) ||
            stored.kind != BotLiveActionKind.DOWNLOAD || stored != action || !stored.matches(state) ||
            !settleAction(state, stored, BotLiveActionStatus.VERIFIED)
        ) {
            return@guarded false
        }
        dao.insertReceipt(
            newReceipt(state, run, BotLiveReceiptSource.FILE, callId).copy(
                processId = "", sourceKey = delivery.deliveryId, stage = BotLiveReceiptStage.OBSERVED,
                fact = BotLiveReceiptFact.FILE_VERIFIED, settledAt = now(),
            ),
        )
        true
    } == true

    /** Reclaim durable commands, quarantine unanswered effects, and require explicit continuation. */
    suspend fun recoverInterrupted(generation: Long = ProcessWriteGate.generation): Int = guarded(generation) {
        var recovered = 0
        for (state in dao.interrupted(processId, generation)) {
            val task = authorizedOrigin(state.binding) ?: continue
            val receipt = dao.terminalReceipt(state.binding.taskId)
            if (state.phase.terminal) {
                dao.updateState(state.copy(processId = processId))
            } else if (BotTaskStatus.isTerminal(task.status)) {
                settleTerminal(state.copy(processId = processId), task.status)
            } else if (receipt?.stage in setOf(BotLiveReceiptStage.DELIVERED, BotLiveReceiptStage.OBSERVED)) {
                dao.updateState(state.copy(processId = processId))
            } else if (receipt != null && receipt.binding == state.binding &&
                receipt.stage !in setOf(BotLiveReceiptStage.OBSERVED, BotLiveReceiptStage.DELIVERED, BotLiveReceiptStage.DISMISSED)
            ) {
                recoverWakeReceipt(state, task, receipt)
            } else {
                parkInterrupted(state.copy(processId = processId))
                if (task.status in LIVE_PARKABLE_TASK_STATUSES) {
                    db.taskRunDao().getById(state.binding.runId)?.let { closeStoppedAttempt(task, it, "recovery") }
                }
            }
            recovered++
        }
        recovered
    } ?: 0

    private suspend fun recoverWakeReceipt(state: BotLiveState, task: BotTaskEntity, receipt: BotLiveReceipt) {
        val updated = state.copy(
            processId = processId,
            stateVersion = state.stateVersion + 1,
            updatedAt = now(),
            lastProgressSequence = 0L,
            phase = if (state.hasPendingControl || state.phase in setOf(BotLivePhase.PAUSED, BotLivePhase.USER_CONTROL)) {
                state.phase
            } else if (receipt.stage == BotLiveReceiptStage.READY) {
                BotLivePhase.NEEDS_CONFIRMATION
            } else {
                BotLivePhase.RECOVERY
            },
        )
        val stillSamePlan = receipt.stateVersion == state.stateVersion && receipt.controlSequence == state.controlSequence
        val stage = when {
            !stillSamePlan -> BotLiveReceiptStage.DISMISSED
            receipt.stage == BotLiveReceiptStage.READY -> BotLiveReceiptStage.READY
            receipt.stage == BotLiveReceiptStage.CONSUMED -> BotLiveReceiptStage.CONSUMED
            else -> BotLiveReceiptStage.REVIEW
        }
        dao.updateState(updated)
        dao.updateReceipt(
            receipt.copy(
                stateVersion = updated.stateVersion,
                stage = stage,
                fact = receipt.fact ?: BotLiveReceiptFact.UNVERIFIED,
                manual = receipt.manual,
                autoEpoch = if (stage == BotLiveReceiptStage.CONSUMED) receipt.autoEpoch else -1,
                nextStep = receipt.nextStep.takeIf { stage == BotLiveReceiptStage.CONSUMED },
            ),
        )
        dao.resetCommandClaims(task.taskId)
        if (task.status in LIVE_PARKABLE_TASK_STATUSES) {
            // Preserve a missing process result before closing the other running steps.
            receiptRun(receipt)?.let {
                if (stillSamePlan) recordTerminalStep(receipt)
                closeStoppedAttempt(task, it, "receipt_recovery")
            }
        }
    }

    private suspend fun parkInterrupted(state: BotLiveState, resetClaims: Boolean = true) {
        val taskId = state.binding.taskId
        val timestamp = now()
        dao.invalidateUnsent(taskId, timestamp)
        dao.markInterruptedActions(taskId, timestamp)
        if (resetClaims) dao.resetCommandClaims(taskId)
        dao.supersedeOrdinaryProgress(taskId)
        val updated = state.copy(
            phase = if (state.hasPendingControl || (resetClaims && state.phase == BotLivePhase.USER_CONTROL)) {
                state.phase
            } else {
                BotLivePhase.RECOVERY
            },
            stateVersion = state.stateVersion + 1,
            lastProgressSequence = 0L,
            updatedAt = timestamp,
        )
        dao.updateState(updated)
        if (!state.hasPendingControl && state.phase != BotLivePhase.RECOVERY) {
            putProgress(updated, BotLiveProgressKind.NEEDS_USER, "recovery")
        }
    }

    /** The restore owner calls this on the replaced database before live task observers resume. */
    internal suspend fun quarantineRestoredLiveTasks() = db.withTransaction {
        dao.quarantineRestoredStates()
    }

    private suspend fun currentClaim(state: BotLiveState, claim: BotLiveCommandClaim): BotLiveCommand? {
        if (state.appliedSequence + 1 != claim.command.sequence) return null
        return dao.command(state.binding.taskId, claim.command.sequence)?.takeIf {
            it.status == BotLiveCommandStatus.CLAIMED && it == claim.command
        }
    }

    private suspend fun commandMessage(command: BotLiveCommand): MessageEntity? {
        val source = command.sourceMessageId?.let { dao.input(it) } ?: return null
        return if (source.requestRevision == command.inputRevision) inputMessage(source) else null
    }

    private suspend fun appliedInputsVisible(state: BotLiveState): Boolean =
        dao.appliedAmendments(state.binding.taskId).all { commandMessage(it) != null }

    private suspend fun bound(binding: BotLiveBinding): BotLiveState? {
        val state = dao.state(binding.taskId) ?: return null
        if (state.binding != binding || state.processId != processId || authorizedOrigin(binding) == null) return null
        return state
    }

    private suspend fun authorizedOrigin(binding: BotLiveBinding): BotTaskEntity? {
        if (!generationCurrent(binding.generation) ||
            !ownsConversation(binding.botId, binding.originSessionId, binding.spaceId)
        ) {
            return null
        }
        val source = dao.input(binding.requestMessageId) ?: return null
        if (source.botId != binding.botId || source.originSessionId != binding.originSessionId ||
            source.spaceId != binding.spaceId || source.generation != binding.generation || !inputStillVisible(source)
        ) {
            return null
        }
        val task = db.botTaskDao().getById(binding.taskId)?.takeIf { matchesTask(binding, it) } ?: return null
        if (binding.runId.isEmpty()) return task
        val run = db.taskRunDao().latestByTask(binding.taskId) ?: return null
        return task.takeIf {
            run.runId == binding.runId && run.taskId == binding.taskId && run.taskRevision == binding.revision &&
                run.parentTaskId.isEmpty() && run.leaseOwner == binding.botId
        }
    }

    private fun matchesTask(binding: BotLiveBinding, task: BotTaskEntity): Boolean =
        task.nativeLive && task.taskId == binding.taskId && task.botId == binding.botId &&
            task.originSessionId == binding.originSessionId && task.requestMessageId == binding.requestMessageId &&
            task.revision == binding.revision && task.hasStoredTaskSpace() && task.executionSpaceId() == binding.spaceId

    private suspend fun ownsConversation(botId: String, sessionId: String, spaceId: String): Boolean {
        if (botId.isBlank() || sessionId.isBlank() || spaceId.isBlank() || currentSpaceId() != spaceId) return false
        val session = db.sessionDao().getById(sessionId) ?: return false
        if (session.assistantId != botId || !session.isAgentSession || session.archived || session.isMiniPhone ||
            session.deletedAt != null || session.externalA2aSession || !db.sessionDao().canReadAgentChatHistory(botId, sessionId)
        ) {
            return false
        }
        val bot = db.botBindingDao().getById(botId) ?: return false
        return bot.assistantId == botId && bot.enabled && db.assistantDao().getById(botId)?.enabled == true
    }

    private suspend fun inputStillVisible(input: BotLiveInput): Boolean = inputMessage(input) != null

    private suspend fun inputMessage(input: BotLiveInput): MessageEntity? =
        visibleUserMessage(input.originSessionId, input.messageId)?.takeIf {
            (it.commitSeq.takeIf { sequence -> sequence > 0 } ?: it.seq) == input.messageSequence
        }

    private suspend fun visibleUserMessage(sessionId: String, messageId: String): MessageEntity? =
        db.messageDao().getById(sessionId, messageId)?.takeIf { it.deletedAt == null && it.role == MessageRole.USER.name }

    private suspend fun <T> guarded(generation: Long, operation: suspend () -> T): T? {
        if (!generationCurrent(generation)) return null
        return db.withTransaction {
            if (!generationCurrent(generation)) return@withTransaction null
            val result = operation()
            check(generationCurrent(generation)) { "Storage changed during the live task transaction" }
            result
        }
    }

    private fun generationCurrent(generation: Long): Boolean = !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation

    private fun isOpaqueId(value: String): Boolean =
        value.length in 1..128 && value.all { (it.isLetterOrDigit() && it.code < 128) || it in "-_:." }

    private val BotLiveCommandKind.stopsTask: Boolean
        get() = this == BotLiveCommandKind.CANCEL || this == BotLiveCommandKind.REVOKE

    private companion object {
        const val WAKE_RECEIPT_TTL_MS = 30L * 60L * 1000L
        const val ACTION_APPROVAL_MS = 5L * 60L * 1000L
        val PRODUCER_PROGRESS_KINDS = setOf(
            BotLiveProgressKind.MILESTONE,
            BotLiveProgressKind.CHECKPOINT,
            BotLiveProgressKind.NEEDS_USER,
            BotLiveProgressKind.BLOCKED,
            BotLiveProgressKind.RISK,
        )
        val CLARIFICATION_KINDS = setOf(
            BotLiveCommandKind.AMEND,
            BotLiveCommandKind.PAUSE,
            BotLiveCommandKind.CANCEL,
            BotLiveCommandKind.RESUME,
        )
    }
}

internal val LIVE_PARKABLE_TASK_STATUSES = setOf(
    BotTaskStatus.RUNNING,
    BotTaskStatus.WAITING_APPROVAL,
    BotTaskStatus.WAITING_RESOURCE,
    BotTaskStatus.REVIEWING,
    BotTaskStatus.NEEDS_USER,
)
