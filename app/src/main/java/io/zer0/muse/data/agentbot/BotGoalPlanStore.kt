package io.zer0.muse.data.agentbot

import androidx.room.withTransaction
import io.zer0.ai.core.MessageRole
import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.data.MultiAgentConfig
import io.zer0.muse.data.session.MessageAttachmentPayload
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.knowledge.retrieval.KnowledgeDocumentSelection
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.coroutines.flow.distinctUntilChanged

internal const val BOT_PLAN_GOAL_PREFIX = "bot-plan-goal:"

internal class BotGoalPlanStore(
    private val database: MuseDb,
    private val handoffs: MessageHandoffLedger? = null,
) {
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
            ?.takeIf { it.deletedAt == null && !it.superseded && it.role == MessageRole.ASSISTANT.name } ?: return null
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
            ?.takeIf { it.deletedAt == null && !it.superseded && it.role == MessageRole.USER.name } ?: return null
        if (Hashing.sha256Hex(message.content) != record.userMessageDigest) return null
        if (record.sourceRequired) {
            val source = record.source ?: return null
            if (!source.isComplete()) return null
            if (source.handoff != null) {
                if (!source.handoff.targets(scope) || !BotLiveFeatures.enabled(scope.botId)) return null
                val link = events.findByDedupeKey(source.handoff.taskKey) ?: return null
                if (link.kind != BotEventKind.HANDOFF_TASK || link.botId != task.botId ||
                    link.originSessionId != task.originSessionId || link.payloadRef != accepted.plan.sourceMessageId ||
                    previousTaskId == null && link.taskId != task.taskId
                ) return null
            }
            if (buildSourceSnapshot(origin.sessionId, accepted.plan) != source) return null
        }
        return accepted
    }

    suspend fun buildSourceSnapshot(sessionId: String, plan: BotGoalPlan): BotGoalPlanSourceSnapshot {
        val proposal = messages.getById(sessionId, plan.sourceMessageId)
            ?.takeIf { it.deletedAt == null && !it.superseded && it.role == MessageRole.ASSISTANT.name }
            ?: return BotGoalPlanSourceSnapshot()
        val request = sourceRequest(sessionId, proposal)
        val handoff = if (request != null && isHandoffRequest(request.id)) {
            val ledger = handoffs ?: return BotGoalPlanSourceSnapshot()
            val origin = ledger.request(request.id)?.origin ?: return BotGoalPlanSourceSnapshot()
            val scope = BotGoalScope(origin.targetAssistantId, sessionId, origin.spaceId, ProcessWriteGate.generation)
            ledger.proposalOrigin(scope, proposal) ?: return BotGoalPlanSourceSnapshot()
        } else {
            null
        }
        return BotGoalPlanSourceSnapshot(
            handoff = handoff,
            executionEpoch = handoff?.let { BotLiveFeatures.observe(it.targetAssistantId).value.enabledEpoch },
            proposalSeq = proposal.seq,
            proposalCommitSeq = proposal.commitSeq,
            proposalVariantGroupId = proposal.variantGroupId,
            proposalVariantIndex = proposal.variantIndex,
            proposalVariantCount = proposal.variantCount,
            proposalContentDigest = Hashing.sha256Hex(proposal.content),
            requestMessageId = request?.id.orEmpty(),
            requestSeq = request?.seq ?: 0L,
            requestCommitSeq = request?.commitSeq ?: 0L,
            requestVariantGroupId = request?.variantGroupId,
            requestVariantIndex = request?.variantIndex ?: 0,
            requestVariantCount = request?.variantCount ?: 1,
            requestContentDigest = request?.let { Hashing.sha256Hex(it.content) }.orEmpty(),
            requestImageDigest = request?.let(::messageImageDigest).orEmpty(),
            materials = request?.let { sourceMaterials(it) }.orEmpty(),
        )
    }

    suspend fun sourceState(task: BotTaskEntity): BotGoalPlanSourceState {
        val binding = readBinding(task) ?: return BotGoalPlanSourceState.NEEDS_RECHECK
        val state = sourceState(binding)
        if (state != BotGoalPlanSourceState.LEGACY) return state
        return if (currentAccepted(task) != null) BotGoalPlanSourceState.LEGACY else BotGoalPlanSourceState.NEEDS_RECHECK
    }

    suspend fun sourceState(scope: BotGoalScope, plan: BotGoalPlan): BotGoalPlanSourceState {
        if (readDraft(scope, plan) == null) return BotGoalPlanSourceState.NEEDS_RECHECK
        return if (buildSourceSnapshot(scope.sessionId, plan).isComplete()) {
            BotGoalPlanSourceState.VERIFIED
        } else {
            BotGoalPlanSourceState.NEEDS_RECHECK
        }
    }

    private suspend fun sourceState(binding: BotGoalPlanBinding): BotGoalPlanSourceState {
        if (!binding.sourceRequired) return BotGoalPlanSourceState.LEGACY
        val source = binding.source ?: return BotGoalPlanSourceState.NEEDS_RECHECK
        if (!source.isComplete()) return BotGoalPlanSourceState.NEEDS_RECHECK
        val current = buildSourceSnapshot(binding.accepted.origin.sessionId, binding.accepted.plan)
        return if (current == source) BotGoalPlanSourceState.VERIFIED else BotGoalPlanSourceState.NEEDS_RECHECK
    }

    private suspend fun sourceRequest(sessionId: String, proposal: MessageEntity): MessageEntity? {
        val parentId = proposal.parentMessageId
        if (!parentId.isNullOrBlank()) {
            return messages.getById(sessionId, parentId)
                ?.takeIf { it.deletedAt == null && !it.superseded && it.role == MessageRole.USER.name }
        }
        val sequence = if (proposal.commitSeq > 0L) proposal.commitSeq else proposal.seq
        return messages.getHistoryUserBefore(sessionId, sequence, proposal.createdAt, proposal.id)
    }

    private suspend fun sourceMaterials(request: MessageEntity): List<BotGoalPlanMaterialSnapshot> {
        val attachments = MessageAttachmentPayload.decode(request.attachmentsJson).attachments.map {
            BotGoalPlanMaterialSnapshot(
                attachmentId = it.id,
                workspacePath = it.workspacePath,
                attachmentSize = it.size,
            )
        }
        val docIds = KnowledgeDocumentSelection.ids(request.content).distinct()
        val docs = if (docIds.isEmpty()) {
            emptyMap()
        } else {
            database.knowledgeDocDao().getByIds(docIds).associateBy { it.id }
        }
        return attachments + docIds.map { id ->
            val doc = docs[id]
            BotGoalPlanMaterialSnapshot(
                knowledgeDocId = id,
                knowledgeUpdatedAt = doc?.updatedAt,
                knowledgeContentHash = doc?.contentHash,
            )
        }
    }

    private fun messageImageDigest(message: MessageEntity): String =
        Hashing.sha256Hex(message.imageBase64Json + "\u0000" + message.imageUrlsJson)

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
        "sessions", "messages", "bot_publications", "assistants", "bot_bindings", "knowledge_docs",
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
                val stepList = accepted.plan.steps.mapIndexed { index, title -> projectGoalStep(title, index, latest[index], task.status) }
                BotGoalPlanRun(
                    accepted.plan,
                    task,
                    accepted.goalId,
                    run?.runId,
                    controlFromEvent(task, control),
                    stepList,
                    canRepeat = isLatest && canRepeat(scope, task, accepted),
                    dockInContext = dockKey != null,
                    dockHidden = dockKey != null && timeline.any {
                        it.kind == BotEventKind.GOAL_PLAN_DOCK_HIDDEN && it.dedupeKey == dockKey
                    },
                    dockContextSequence = restart?.sequence ?: 0L,
                    sourceState = sourceState(binding),
                    handoffExecutionEpoch = binding.source?.executionEpoch,
                    related = scopeRelatedSummary(scope, task, accepted, binding, stepList),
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

    /**
     * 目标相关只读聚合：来源、参与人、状态、下一步与原链接，仅限同一用户空间内当前仍可读的会话。
     * 不写入、不移动任何消息或附件；读不到的链接仅保留标签而不再引用来源。
     */
    private suspend fun scopeRelatedSummary(
        scope: BotGoalScope,
        task: BotTaskEntity,
        accepted: AcceptedBotGoalPlan,
        binding: BotGoalPlanBinding,
        steps: List<BotGoalStepProgress>,
    ): BotGoalRelatedSummary? {
        if (!scope.isCurrentStorage() || task.executionSpaceId() != scope.spaceId) return null
        val origin = accepted.origin
        if (origin.spaceId != scope.spaceId) return null
        val handoff = binding.source?.handoff?.takeIf { it.spaceId == scope.spaceId }
        suspend fun readable(botId: String, sessionId: String): Boolean = canReadRelated(scope, botId, sessionId)
        suspend fun versionOf(assistantId: String, sessionId: String, messageId: String): String? =
            if (messageId.isBlank()) null else messages.getById(sessionId, messageId)
                ?.takeIf { it.activeHandoffMessage() }?.handoffVersion()
        val originReadable = readable(origin.botId, origin.sessionId)
        val links = buildList {
            if (originReadable) {
                val planVersion = versionOf(origin.botId, origin.sessionId, accepted.plan.sourceMessageId)
                add(
                    BotGoalRelatedLink(
                        origin.sessionId,
                        accepted.plan.sourceMessageId,
                        "plan",
                        readable = planVersion != null,
                        assistantId = origin.botId,
                        spaceId = origin.spaceId,
                        version = planVersion.orEmpty(),
                    ),
                )
                if (origin.messageId != accepted.plan.sourceMessageId) {
                    val confirmVersion = versionOf(origin.botId, origin.sessionId, origin.messageId)
                    add(
                        BotGoalRelatedLink(
                            origin.sessionId,
                            origin.messageId,
                            "confirm",
                            readable = confirmVersion != null,
                            assistantId = origin.botId,
                            spaceId = origin.spaceId,
                            version = confirmVersion.orEmpty(),
                        ),
                    )
                }
            }
            if (handoff != null) {
                val handoffReadable = readable(handoff.sourceAssistantId, handoff.sourceSessionId)
                val handoffVersion = versionOf(handoff.sourceAssistantId, handoff.sourceSessionId, handoff.sourceMessageId)
                add(
                    BotGoalRelatedLink(
                        handoff.sourceSessionId,
                        handoff.sourceMessageId,
                        "handoff",
                        readable = handoffReadable && handoffVersion != null && handoffVersion == handoff.sourceVersion,
                        assistantId = handoff.sourceAssistantId,
                        spaceId = handoff.spaceId,
                        version = handoffVersion.orEmpty(),
                    ),
                )
            }
            addAll(relatedUserLinks(scope, task))
        }.let(::mergeGoalRelatedLinks)
        val participants = buildList {
            database.assistantDao().getById(origin.botId)?.name?.takeIf(String::isNotBlank)?.let(::add)
            accepted.target?.label?.takeIf(String::isNotBlank)?.let(::add)
            accepted.reviewerId?.let { id ->
                database.assistantDao().getById(id)?.name?.takeIf(String::isNotBlank)?.let(::add)
            }
        }.distinct()
        val nextStep = steps.firstOrNull {
            it.state != BotGoalStepState.VERIFIED && it.state != BotGoalStepState.SKIPPED
        }?.title
        return BotGoalRelatedSummary(
            goalId = accepted.goalId,
            status = task.status,
            participants = participants,
            nextStep = nextStep,
            links = links,
        )
    }

    private suspend fun relatedUserLinks(scope: BotGoalScope, task: BotTaskEntity): List<BotGoalRelatedLink> {
        val events = events.listGoalRelatedEvents(scope.botId, scope.sessionId, task.taskId)
        if (events.isEmpty()) return emptyList()
        val records = linkedMapOf<String, BotGoalRelatedRecord>()
        for (event in events) {
            if (event.kind == BotEventKind.GOAL_PLAN_RELATED_REMOVED) {
                records.remove(event.payloadRef)
                continue
            }
            val record = resultOf {
                AppJson.decodeFromString(BotGoalRelatedRecord.serializer(), event.payloadRef)
            }.onError { _, error -> Logger.w("BotGoalPlanStore", "Could not read a related link", error) }.getOrNull()
                ?: continue
            records[relatedKey(record.sessionId, record.messageId)] = record
        }
        return records.values.mapNotNull { record ->
            if (record.spaceId != scope.spaceId) return@mapNotNull null
            val currentVersion = messages.getById(record.sessionId, record.messageId)
                ?.takeIf { it.activeHandoffMessage() }?.handoffVersion()
            val permitted = canReadRelated(scope, record.assistantId, record.sessionId)
            BotGoalRelatedLink(
                sessionId = record.sessionId,
                messageId = record.messageId,
                label = record.label,
                readable = permitted && currentVersion != null && currentVersion == record.version,
                assistantId = record.assistantId,
                spaceId = record.spaceId,
                version = record.version,
                userLinked = true,
            )
        }
    }

    /** 同一用户空间内可读的来源：普通聊天与当前作用域的 Agent 会话。 */
    private suspend fun canReadRelated(scope: BotGoalScope, assistantId: String, sessionId: String): Boolean {
        if (assistantId.isBlank() || sessionId.isBlank()) return false
        val session = database.sessionDao().getById(sessionId) ?: return false
        if (session.assistantId != assistantId || session.deletedAt != null || session.archived ||
            session.externalA2aSession || session.isMiniPhone
        ) return false
        if (session.isAgentSession && (sessionId != scope.sessionId || assistantId != scope.botId)) return false
        return database.assistantDao().getById(assistantId)?.enabled == true
    }

    /** 验当前权限与版本后才允许跳转；不移动或修改原消息与附件。 */
    suspend fun verifyRelatedLink(scope: BotGoalScope, link: BotGoalRelatedLink): Boolean {
        if (!scope.isCurrentStorage() || link.spaceId != scope.spaceId) return false
        val permitted = canReadRelated(scope, link.assistantId, link.sessionId)
        val row = messages.getById(link.sessionId, link.messageId)?.takeIf { it.activeHandoffMessage() }
        return link.isOpenable(permitted, row?.handoffVersion())
    }

    /** 把一段原聊天里的消息关联到这件事；只写关联记录，不动原文或附件。 */
    suspend fun linkRelatedMessage(
        scope: BotGoalScope,
        task: BotTaskEntity,
        sessionId: String,
        messageId: String,
    ): Boolean {
        if (!scope.isCurrentStorage() || task.botId != scope.botId || task.originSessionId != scope.sessionId ||
            task.executionSpaceId() != scope.spaceId
        ) return false
        val session = database.sessionDao().getById(sessionId) ?: return false
        val assistantId = session.assistantId
        if (session.isAgentSession && (sessionId != scope.sessionId || assistantId != scope.botId)) return false
        if (!canReadRelated(scope, assistantId, sessionId)) return false
        val row = messages.getById(sessionId, messageId)?.takeIf { it.activeHandoffMessage() } ?: return false
        val record = BotGoalRelatedRecord(
            sessionId = sessionId,
            messageId = messageId,
            assistantId = assistantId,
            spaceId = scope.spaceId,
            version = row.handoffVersion(),
        )
        return appendRelatedEvent(scope, task, BotEventKind.GOAL_PLAN_RELATED, relatedKey(sessionId, messageId), record)
    }

    /** 解除关联只追加撤销记录；原消息、附件与原文保留。 */
    suspend fun unlinkRelatedMessage(
        scope: BotGoalScope,
        task: BotTaskEntity,
        sessionId: String,
        messageId: String,
    ): Boolean {
        if (!scope.isCurrentStorage() || task.botId != scope.botId || task.originSessionId != scope.sessionId ||
            task.executionSpaceId() != scope.spaceId
        ) return false
        if (sessionId.isBlank() || messageId.isBlank()) return false
        return appendRelatedEvent(scope, task, BotEventKind.GOAL_PLAN_RELATED_REMOVED, "removed:${relatedKey(sessionId, messageId)}", null, relatedKey(sessionId, messageId))
    }

    private suspend fun appendRelatedEvent(
        scope: BotGoalScope,
        task: BotTaskEntity,
        kind: String,
        dedupeSuffix: String,
        record: BotGoalRelatedRecord?,
        payload: String? = null,
    ): Boolean = database.withTransaction {
        val dao = database.botEventDao()
        val sequence = (dao.maxSequence(scope.botId) ?: 0L) + 1
        val now = System.currentTimeMillis()
        val encoded = payload ?: record?.let {
            AppJson.encodeToString(BotGoalRelatedRecord.serializer(), it)
        } ?: return@withTransaction false
        val id = java.util.UUID.randomUUID().toString()
        dao.insertIgnore(
            BotEventEntity(
                eventId = id,
                botId = scope.botId,
                originSessionId = scope.sessionId,
                taskId = task.taskId,
                runId = "",
                kind = kind,
                sequence = sequence,
                payloadRef = encoded,
                dedupeKey = "goal-related:$dedupeSuffix:$id",
                createdAt = now,
                consumedAt = now.coerceAtLeast(1L),
            ),
        ) >= 0L
    }

    private fun relatedKey(sessionId: String, messageId: String): String = goalLedgerKey(sessionId, messageId)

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

