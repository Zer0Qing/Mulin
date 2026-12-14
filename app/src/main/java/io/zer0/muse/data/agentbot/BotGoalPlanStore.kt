package io.zer0.muse.data.agentbot

import androidx.room.withTransaction
import io.zer0.ai.core.MessageRole
import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.data.MultiAgentConfig
import io.zer0.muse.data.session.MuseDb
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.coroutines.flow.distinctUntilChanged

internal const val BOT_PLAN_GOAL_PREFIX = "bot-plan-goal:"

internal class BotGoalPlanStore(private val database: MuseDb) {
    private val events = database.botEventDao()
    private val runs = database.taskRunDao()
    private val tasks = database.botTaskDao()
    private val goals = database.agentGoalDao()
    private val messages = database.messageDao()
    private val publications = database.publicationOutboxDao()
    private val steps = database.taskStepDao()
    private val approvals = database.approvalRequestDao()
    private val milestonesSerializer = ListSerializer(AgentGoalMilestone.serializer())

    suspend fun validSession(botId: String, sessionId: String): Boolean {
        val session = database.sessionDao().getById(sessionId) ?: return false
        return session.isAgentSession && session.assistantId == botId && session.deletedAt == null &&
            !session.archived && !session.externalA2aSession && !session.isMiniPhone &&
            database.assistantDao().getById(botId)?.enabled == true &&
            database.botBindingDao().getById(botId)?.enabled != false
    }

    suspend fun teamOptions(config: MultiAgentConfig, botId: String): List<BotGoalTeamOption> {
        if (!config.enabled || config.teams.isEmpty()) return emptyList()
        val revoked = database.botBindingDao().getAll().filterNot { it.enabled }.mapTo(hashSetOf()) { it.botId }
        val eligible = database.assistantDao().getAll().filter { it.enabled && it.id !in revoked }
            .associate { it.id to it.name }
        return goalTeamOptions(config, botId, eligible)
    }

    suspend fun readDraft(scope: BotGoalScope, plan: BotGoalPlan): BotGoalPlanDraft? {
        if (!validSession(scope.botId, scope.sessionId)) return null
        val source = messages.getById(scope.sessionId, plan.sourceMessageId)
            ?.takeIf { it.deletedAt == null && it.role == MessageRole.ASSISTANT.name } ?: return null
        if (!publications.isPublishedGoalDraft(scope.botId, scope.sessionId, scope.spaceId, source.id)) return null
        return BotGoalPlanDraft.read(source.id, source.content)?.takeIf { it.plan == plan }
    }

    suspend fun readBinding(task: BotTaskEntity): BotGoalPlanBinding? {
        val event = events.findByDedupeKey(bindingKey(task.taskId)) ?: return null
        return bindingFromEvent(task, event)
    }

    fun bindingFromEvent(task: BotTaskEntity, event: BotEventEntity): BotGoalPlanBinding? {
        if (!event.belongsTo(task, BotEventKind.GOAL_PLAN_ACCEPTED) || event.runId.isNotEmpty()) return null
        return resultOf { AppJson.decodeFromString(BotGoalPlanBinding.serializer(), event.payloadRef) }
            .onError { _, error -> Logger.w("BotGoalPlanStore", "Could not read the accepted plan", error) }
            .getOrNull()?.takeIf {
                val accepted = it.accepted
                val origin = accepted.origin
                val scope = BotGoalScope(origin.botId, origin.sessionId, origin.spaceId, ProcessWriteGate.generation)
                origin.messageId == botGoalMessageId(scope, accepted.plan, it.previousTaskId).toString() &&
                    origin.botId == task.botId && origin.sessionId == task.originSessionId &&
                    origin.spaceId == task.executionSpaceId() && origin.messageId == task.requestMessageId &&
                    accepted.goalId == BOT_PLAN_GOAL_PREFIX + task.requestMessageId &&
                    task.taskId == goalPlanTaskId(origin.messageId, accepted.target != null) &&
                    ((accepted.target == null) == (accepted.reviewerId == null))
            }
    }

    suspend fun currentAccepted(task: BotTaskEntity): AcceptedBotGoalPlan? {
        val record = readBinding(task) ?: return null
        val accepted = record.accepted
        val origin = accepted.origin
        val previousTaskId = record.previousTaskId
        if (previousTaskId != null && !hasRepeatLink(previousTaskId, task)) return null
        val scope = BotGoalScope(origin.botId, origin.sessionId, origin.spaceId, ProcessWriteGate.generation)
        val draft = readDraft(scope, accepted.plan) ?: return null
        if (draft.executionBrief != task.goal || draft.workspaceMarkdownPath != accepted.workspaceMarkdownPath ||
            draft.acceptance != accepted.reviewCriteria
        ) return null
        val message = messages.getById(origin.sessionId, origin.messageId)
            ?.takeIf { it.deletedAt == null && it.role == MessageRole.USER.name } ?: return null
        if (Hashing.sha256Hex(message.content) != record.userMessageDigest) return null
        return accepted
    }

    fun observePermitChanges(): Flow<Set<String>> = database.invalidationTracker.createFlow(
        "bot_tasks", "bot_task_runs", "bot_events", "messages", "sessions", "assistants", "bot_bindings", "bot_publications",
    )

    suspend fun control(task: BotTaskEntity): BotGoalControlState =
        controlFromEvent(task, events.latestOfKind(task.taskId, "", BotEventKind.GOAL_PLAN_CONTROL))

    private fun controlFromEvent(task: BotTaskEntity, event: BotEventEntity?): BotGoalControlState =
        event?.takeIf { it.belongsTo(task, BotEventKind.GOAL_PLAN_CONTROL) }?.payloadRef
            ?.let { value -> BotGoalControlState.entries.firstOrNull { it.name == value } }
            ?: BotGoalControlState.RUNNING

    suspend fun currentRun(task: BotTaskEntity): TaskRunEntity? =
        runs.latestByTask(task.taskId)?.takeIf { it.taskRevision == task.revision }

    suspend fun runningAttempt(task: BotTaskEntity, run: TaskRunEntity): Boolean {
        val current = tasks.getById(task.taskId) ?: return false
        if (current.botId != task.botId || current.originSessionId != task.originSessionId ||
            current.revision != task.revision || current.status != BotTaskStatus.RUNNING
        ) {
            return false
        }
        val latest = currentRun(current) ?: return false
        return latest.runId == run.runId && latest.fenceToken == run.fenceToken &&
            latest.status == TaskRunStatus.RUNNING && latest.cancelRequestedAt == 0L && latest.taskRevision == run.taskRevision
    }

    suspend fun createGoal(accepted: AcceptedBotGoalPlan, timestamp: Long) {
        val milestones = accepted.plan.steps.mapIndexed { index, step ->
            AgentGoalMilestone(id = index.toString(), title = step)
        }
        goals.upsert(
            AgentGoalEntity(
                goalId = accepted.goalId,
                botId = accepted.origin.botId,
                originSessionId = accepted.origin.sessionId,
                title = accepted.plan.title,
                milestonesJson = AppJson.encodeToString(milestonesSerializer, milestones),
                createdAt = timestamp,
                updatedAt = timestamp,
            ),
        )
    }

    suspend fun settleGoal(task: BotTaskEntity, timestamp: Long) {
        val accepted = readBinding(task)?.accepted ?: return
        val goal = goals.getById(accepted.goalId) ?: return
        if (goal.botId != task.botId || goal.originSessionId != task.originSessionId) return
        val run = currentRun(task)
        val verified = run?.let {
            latestStepRecords(task, events.goalPlanSteps(task.taskId, it.runId), it).values
                .filter { record -> record.state == BotGoalStepState.VERIFIED && record.index in accepted.plan.steps.indices }
                .mapTo(hashSetOf()) { record -> record.index }
        }.orEmpty()
        val status = when (task.status) {
            BotTaskStatus.SUCCEEDED -> AgentGoalStatus.ACHIEVED
            BotTaskStatus.CANCELLED, BotTaskStatus.FAILED -> AgentGoalStatus.ABANDONED
            BotTaskStatus.NEEDS_USER, BotTaskStatus.UNKNOWN, BotTaskStatus.PARTIAL -> AgentGoalStatus.PAUSED
            else -> if (control(task) == BotGoalControlState.PAUSED) AgentGoalStatus.PAUSED else AgentGoalStatus.ACTIVE
        }
        val milestones = accepted.plan.steps.mapIndexed { index, step ->
            AgentGoalMilestone(id = index.toString(), title = step, done = index in verified)
        }
        val progress = if (milestones.isEmpty()) 0 else 100 * verified.size / milestones.size
        goals.upsert(
            goal.copy(
                status = status,
                progress = progress,
                milestonesJson = AppJson.encodeToString(milestonesSerializer, milestones),
                updatedAt = timestamp,
            ),
        )
    }

    suspend fun receipt(task: BotTaskEntity, run: TaskRunEntity, key: String): String? {
        val event = events.findByDedupeKey(receiptKey(task.taskId, run.runId, key)) ?: return null
        return event.takeIf { it.belongsTo(task, BotEventKind.GOAL_PLAN_RECEIPT) && it.runId == run.runId }?.payloadRef
    }

    suspend fun verifiedStepCount(task: BotTaskEntity, run: TaskRunEntity): Int =
        latestStepRecords(task, events.goalPlanSteps(task.taskId, run.runId), run).count { it.value.state == BotGoalStepState.VERIFIED }

    suspend fun latestGoalStep(task: BotTaskEntity, run: TaskRunEntity, index: Int): BotGoalStepState? =
        latestStepRecords(task, events.goalPlanSteps(task.taskId, run.runId), run)[index]?.state

    suspend fun hasRepeatLink(previousTaskId: String, successor: BotTaskEntity): Boolean =
        events.findByDedupeKey(repeatKey(previousTaskId))?.let {
            it.kind == BotEventKind.GOAL_PLAN_RECEIPT && it.taskId == previousTaskId && it.runId.isEmpty() &&
                it.botId == successor.botId && it.originSessionId == successor.originSessionId && it.payloadRef == successor.taskId
        } == true

    suspend fun repeatablePredecessor(scope: BotGoalScope, plan: BotGoalPlan, previousTaskId: String): BotTaskEntity? {
        val facts = events.listGoalPlanEvents(scope.botId, scope.sessionId)
        val (task, binding) = scopedBindings(scope, facts).firstOrNull { (_, binding) -> binding.accepted.plan == plan } ?: return null
        return task.takeIf { it.taskId == previousTaskId && canRepeat(scope, it, binding.accepted) }
    }

    suspend fun chatTargets(scope: BotGoalScope): List<BotGoalChatTarget> {
        if (!scope.isCurrentStorage()) return emptyList()
        val inScope = tasks.listGoalPlanTasks(scope.botId, scope.sessionId).filter { it.executionSpaceId() == scope.spaceId }
        if (inScope.isEmpty() || !validSession(scope.botId, scope.sessionId)) return emptyList()
        return inScope.mapNotNull { task ->
            val binding = readBinding(task) ?: return@mapNotNull null
            BotGoalChatTarget(task, binding.accepted.plan, currentRun(task)?.runId)
        }
    }

    private suspend fun scopedBindings(scope: BotGoalScope, facts: List<BotEventEntity>): List<Pair<BotTaskEntity, BotGoalPlanBinding>> {
        val byId = tasks.listGoalPlanTasks(scope.botId, scope.sessionId).associateBy { it.taskId }
        return facts.asReversed().mapNotNull { event ->
            if (event.kind != BotEventKind.GOAL_PLAN_ACCEPTED) return@mapNotNull null
            val task = byId[event.taskId] ?: return@mapNotNull null
            val binding = bindingFromEvent(task, event)?.takeIf { it.accepted.origin.spaceId == scope.spaceId } ?: return@mapNotNull null
            task to binding
        }
    }

    private suspend fun sourceBelongsToCurrentContext(scope: BotGoalScope, messageId: String): Boolean {
        val restart = events.latestContextRestart(scope.botId, scope.sessionId) ?: return true
        val boundary = restart.payloadRef.toLongOrNull() ?: return false
        return messages.getById(scope.sessionId, messageId)?.let { it.deletedAt == null && it.seq > boundary } == true
    }

    private suspend fun canRepeat(scope: BotGoalScope, task: BotTaskEntity, accepted: AcceptedBotGoalPlan): Boolean =
        events.findByDedupeKey(repeatKey(task.taskId)) == null &&
            hasSettledEffects(task) && currentAccepted(task) == accepted &&
            sourceBelongsToCurrentContext(scope, accepted.plan.sourceMessageId)

    private suspend fun hasSettledEffects(task: BotTaskEntity): Boolean {
        if (task.status !in setOf(BotTaskStatus.SUCCEEDED, BotTaskStatus.FAILED, BotTaskStatus.CANCELLED)) return false
        val roots = runs.listByTask(task.taskId)
        val children = runs.listByParentTask(task.taskId)
        if ((roots + children).any { run ->
                run.status !in setOf(TaskRunStatus.COMPLETED, TaskRunStatus.FAILED, TaskRunStatus.CANCELLED) ||
                    run.finishedAt <= 0L || run.deviceWorkflowId.isNotBlank()
            }
        ) return false
        if ((listOf(task.taskId) + children.map { it.taskId }).distinct().any { id ->
                approvals.listByTask(id).any { !ApprovalStatus.isSettled(it.status) }
            }
        ) return false

        val latest = roots.firstOrNull()
        val outcome = latest?.let { settledReview(task, it) }
        val allSteps = steps.listByTask(task.taskId) + children.flatMap { steps.listByRun(it.runId) }
        val delegates = children.mapTo(hashSetOf()) { it.runId }
        if (allSteps.any { !hasSettledRepeatStep(it, outcome?.disposition == ReviewDisposition.ACCEPT && it.runId in delegates) }) {
            return false
        }
        val noExecutionEvidence = children.isEmpty() && allSteps.isEmpty() && roots.none { run ->
            terminalFact(task, run.runId, BotEventKind.GOAL_PLAN_RECEIPT) != null
        }
        return when (task.status) {
            BotTaskStatus.SUCCEEDED -> latest?.status == TaskRunStatus.COMPLETED &&
                outcome?.disposition == ReviewDisposition.ACCEPT && outcome.publicationAllowed
            BotTaskStatus.FAILED -> outcome?.disposition == ReviewDisposition.REJECT ||
                (latest?.status == TaskRunStatus.FAILED && noExecutionEvidence &&
                    terminalFact(task, latest.runId, BotEventKind.TASK_FAILED) != null)
            BotTaskStatus.CANCELLED -> noExecutionEvidence &&
                terminalFact(task, latest?.runId.orEmpty(), BotEventKind.TASK_CANCELLED)?.payloadRef == ""
            else -> false
        }
    }

    private suspend fun terminalFact(task: BotTaskEntity, runId: String, kind: String): BotEventEntity? =
        events.latestOfKind(task.taskId, runId, kind)?.takeIf { it.belongsTo(task, kind) }

    private suspend fun settledReview(task: BotTaskEntity, run: TaskRunEntity): ReviewDecision? =
        terminalFact(task, run.runId, BotEventKind.REVIEW_READY)?.let { ReviewDecision.decode(it.payloadRef) }?.takeIf {
            it.taskRevision == task.revision && run.taskRevision == task.revision && it.finalState == task.status &&
                it.unverifiedItems.isEmpty() && it.sideEffects.isEmpty() &&
                it.publicationKey == PublicationService.publicationKeyFor(task.taskId, run.runId, task.revision)
        }


    suspend fun dockVisibilityKey(
        scope: BotGoalScope,
        task: BotTaskEntity,
        plan: BotGoalPlan,
        restart: BotEventEntity?,
    ): String? {
        if (!scope.isCurrentStorage() || task.botId != scope.botId ||
            task.originSessionId != scope.sessionId || task.executionSpaceId() != scope.spaceId
        ) return null
        val source = messages.getById(scope.sessionId, task.requestMessageId)
            ?.takeIf { it.deletedAt == null } ?: return null
        val boundary = if (restart == null) 0L else restart.payloadRef.toLongOrNull() ?: return null
        if (restart != null && source.seq <= boundary) return null
        val proposal = messages.getById(scope.sessionId, plan.sourceMessageId)
            ?.takeIf { it.deletedAt == null } ?: return null
        if (restart != null && proposal.seq <= boundary) return null
        return "goal-plan-dock:" + goalLedgerKey(
            scope.botId, scope.sessionId, scope.spaceId, task.taskId, task.revision.toString(), restart?.eventId.orEmpty(),
        )
    }

    fun observe(scope: BotGoalScope): Flow<List<BotGoalPlanRun>> = database.invalidationTracker.createFlow(
        "bot_tasks", "bot_events", "bot_task_runs", "bot_task_steps", "bot_approvals",
        "sessions", "messages", "bot_publications", "assistants", "bot_bindings",
    ).map {
        if (!scope.isCurrentStorage()) emptyList() else database.withTransaction {
            if (!scope.isCurrentStorage() || !validSession(scope.botId, scope.sessionId)) return@withTransaction emptyList()
            val facts = events.listGoalPlanEvents(scope.botId, scope.sessionId)
            if (facts.isEmpty()) return@withTransaction emptyList()
            val timelines = facts.groupBy { it.taskId }
            val restart = events.latestContextRestart(scope.botId, scope.sessionId)
            val seen = mutableSetOf<BotGoalPlan>()
            scopedBindings(scope, facts).map { (task, binding) ->
                val timeline = timelines[task.taskId].orEmpty()
                val accepted = binding.accepted
                val isLatest = seen.add(accepted.plan)
                val run = currentRun(task)
                val latest = latestStepRecords(task, timeline, run)
                val control = timeline.lastOrNull { it.kind == BotEventKind.GOAL_PLAN_CONTROL }
                val dockKey = dockVisibilityKey(scope, task, accepted.plan, restart)
                BotGoalPlanRun(
                    accepted.plan,
                    task,
                    accepted.goalId,
                    run?.runId,
                    controlFromEvent(task, control),
                    accepted.plan.steps.mapIndexed { index, title -> projectGoalStep(title, index, latest[index], task.status) },
                    canRepeat = isLatest && canRepeat(scope, task, accepted),
                    dockInContext = dockKey != null,
                    dockHidden = dockKey != null && timeline.any {
                        it.kind == BotEventKind.GOAL_PLAN_DOCK_HIDDEN && it.dedupeKey == dockKey
                    },
                    dockContextSequence = restart?.sequence ?: 0L,
                )
            }
        }
    }.distinctUntilChanged()

    suspend fun verifiedObservationDetails(task: BotTaskEntity, run: TaskRunEntity): List<String> {
        if (run.taskId != task.taskId || run.taskRevision != task.revision) return emptyList()
        val plan = readBinding(task)?.accepted?.plan ?: return emptyList()
        val facts = events.goalPlanSteps(task.taskId, run.runId)
        val latest = latestStepRecords(task, facts, run)
        return plan.steps.mapIndexedNotNull { index, title ->
            val record = latest[index]?.takeIf { it.state == BotGoalStepState.VERIFIED } ?: return@mapIndexedNotNull null
            listOf(title, record.detail.orEmpty()).filter(String::isNotBlank)
                .joinToString("\n").let(io.zer0.muse.tools.ToolDataPrivacy::redactText)
        }
    }

    private fun latestStepRecords(task: BotTaskEntity, events: List<BotEventEntity>, run: TaskRunEntity?): Map<Int, BotGoalStepRecord> {
        if (run == null) return emptyMap()
        return events.asSequence().filter { it.belongsTo(task, BotEventKind.GOAL_PLAN_STEP) && it.runId == run.runId }
            .mapNotNull {
                resultOf { AppJson.decodeFromString(BotGoalStepRecord.serializer(), it.payloadRef) }
                    .onError { _, error -> Logger.w("BotGoalPlanStore", "Could not read a plan step receipt", error) }
                    .getOrNull()?.takeIf { record -> record.revision == run.taskRevision }
            }.associateBy { it.index }
    }

    private fun BotEventEntity.belongsTo(task: BotTaskEntity, kind: String): Boolean =
        this.kind == kind && taskId == task.taskId && botId == task.botId && originSessionId == task.originSessionId

    companion object {
        fun repeatKey(taskId: String): String = "goal-plan-successor:" + goalLedgerKey(taskId)

        fun bindingKey(taskId: String): String = "goal-plan-accepted:$taskId"

        fun receiptKey(taskId: String, runId: String, key: String): String = "goal-plan-receipt:" + goalLedgerKey(taskId, runId, key)
    }
}

internal data class BotGoalChatTarget(val task: BotTaskEntity, val plan: BotGoalPlan, val runId: String?) {
    fun intentTask(): BotTaskEntity = task.copy(goal = plan.title)
}

internal fun BotGoalScope.isCurrentStorage(): Boolean =
    !ProcessWriteGate.restoring && generation == ProcessWriteGate.generation

