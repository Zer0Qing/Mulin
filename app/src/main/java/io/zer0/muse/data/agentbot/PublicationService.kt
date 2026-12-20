package io.zer0.muse.data.agentbot

import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.room.withTransaction
import io.zer0.ai.core.MessageRole
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.agentdm.recordLocalUserDelivery
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.chat.delegationReceiptGroupId
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.uuid.Uuid

/**
 * 对外发布的唯一出口。
 *
 * ## 输出边界
 *
 * 主 Bot 的模型文本只有经这里提交才可见。普通模型正文、工具结果、内部事件、
 * 审核草稿**没有任何路径**进入公共消息 —— 这不是靠调用方自觉，而是因为
 * 只有本类的 [publish] 会写 messages 表，而它的入参只接受 [PublicationKind] 的封闭集合。
 *
 * ## 为什么 outbox 与 messages 必须同事务
 *
 * 只写 outbox：用户看不到消息，恢复逻辑以为还没发，永远重试。
 * 只写 messages：恢复逻辑以为还没发，同一条消息被发两次。
 * 两者必须在同一个 Room 事务里提交。
 *
 * ## 部分发布恢复
 *
 * 一批多条 item 时，进程可能在中间被杀。恢复时只重投 `PENDING` 的条目，
 * 已 `COMMITTED` 的不动 —— 用户看到的消息不能凭空消失。
 */
class PublicationService(
    private val db: MuseDb,
    private val repository: AgentBotRepository,
    private val sessionRepository: SessionRepository,
) {

    /** 一条待发布 item。 */
    data class Item(
        val kind: String,
        /** 文本内容或资源引用。资源类由调用方先落地再传引用。 */
        val payload: String,
        val imageUrls: List<String> = emptyList(),
    )

    /** 发布结果。 */
    data class Result(
        /** 实际落进公共消息的条数。 */
        val committed: Int,
        /** 因新输入到达而被放弃的条数。 */
        val superseded: Int,
        /** 失败的条数；非 0 时界面应给重试入口，不用私有文本兜底。 */
        val failed: Int,
        /** 已提交的消息 id，按 item 顺序。 */
        val messageIds: List<String>,
    ) {
        val allCommitted: Boolean get() = failed == 0 && superseded == 0
    }

    /**
     * 一条发布事实的作用域。
     *
     * 不能只传 botId：审核后的发布要能回溯到具体任务与轮次，
     * 否则出问题时说不清"这句话是哪一次执行、哪一次审核的结果"。
     */
    data class PublicationScope(
        val botId: String,
        val originSessionId: String,
        /** 产生这条事实的任务；空表示与任务无关的对话发布。 */
        val taskId: String = "",
        val runId: String = "",
        val taskRevision: Int = 0,
    )

    /**
     * 审核允许之后才存在的发布内容。
     *
     * [text] 只能来自审核事实。子 Agent 的自述、工具回执、模型正文都不该出现在这里。
     */
    data class PublishedContent(
        val text: String,
        val kind: String = PublicationKind.TEXT,
    )

    /**
     * 幂等发布的结果。
     *
     * [created] 与 [messageIds] 分开：重复调用返回的是"已有事实"，
     * 调用方据此区分"这次真的发了"和"早就发过了"，而不是去数消息。
     */
    data class PublicationResult(
        val publicationKey: String,
        val messageIds: List<String>,
        /** true = 本次新建并落库；false = 复用了已有发布事实。 */
        val created: Boolean,
        val failed: Int = 0,
        val superseded: Int = 0,
        /**
         * 复核不通过的原因；空表示这次不是"被拒绝"。
         *
         * 与 [failed] 分开：`failed` 是"该发但没发成，值得重试"，
         * `refusedReason` 是"依据不足，重试也不会变" —— 消费方据此决定
         * 是留着重试还是确认消费，避免无依据的事实长期占住收件箱。
         */
        val refusedReason: String = "",
    ) {
        val committed: Int get() = messageIds.size
        val allCommitted: Boolean
            get() = failed == 0 && superseded == 0 && messageIds.isNotEmpty()
    }

    /**
     * 提交一批对外 item。
     *
     * [requestRevision] 用于判断"这批是否已过期"：如果用户在这批生成期间又说了话，
     * 旧批次不该继续发布 —— 主 Bot 会自相矛盾。
     *
     * @param currentRequestRevision 当前用户输入版本；传入时与 [requestRevision] 比对
     */
    suspend fun publish(
        botId: String,
        originSessionId: String,
        causeEventIds: String,
        requestRevision: Long,
        taskRevision: Int,
        items: List<Item>,
        currentRequestRevision: Long = requestRevision,
        reasoningByItem: List<String?> = emptyList(),
        reasoningDurationMsByItem: List<Long?> = emptyList(),
        moodByItem: List<String?> = emptyList(),
        citationsByItem: List<List<String>> = emptyList(),
        knowledgeCitationsByItem: List<List<io.zer0.muse.knowledge.integration.SelectedCitation>> = emptyList(),
        modelId: String? = null,
        completedCheckpointId: String? = null,
        reasoningReceiptJson: String? = null,
        relayEvent: BotEventEntity? = null,
        replyRecoveryCardId: String? = null,
        agentRestoreGeneration: Long? = null,
        foregroundCurrent: () -> Boolean = { true },
        requireSourceAnchor: Boolean = false,
        retry: AgentReplyRetry? = null,
        foregroundOwner: ForegroundReplyOwner? = null,
    ): Result = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext Result(0, 0, 0, emptyList())
        if (originSessionId.isBlank()) {
            Logger.e("PublicationService", "拒绝发布：缺少 originSessionId")
            return@withContext Result(0, 0, items.size, emptyList())
        }
        var replacementId: String? = null
        var previousSeq = 0L
        suspend fun commit(): Result = db.withTransaction {
            if (agentRestoreGeneration != null && (
                    ProcessWriteGate.restoring || ProcessWriteGate.generation != agentRestoreGeneration ||
                        !foregroundCurrent()
                    )
            ) {
                return@withTransaction Result(0, items.size, 0, emptyList())
            }
            if (foregroundOwner != null) {
                val turn = foregroundOwner.turn
                if (foregroundOwner.storage != agentRestoreGeneration || relayEvent != null ||
                    turn.assistantId != botId || turn.sessionId != originSessionId ||
                    turn.requestId != causeEventIds || turn.requestRevision != requestRevision ||
                    (retry != null && turn.retry !== retry) || hasForegroundOutcome(foregroundOwner)
                ) return@withTransaction Result(0, items.size, 0, emptyList())
            }
            val persistedRevision = if (requestRevision > 0L) {
                db.botEventDao().latestUserInputSequence(botId, originSessionId) ?: 0L
            } else {
                db.botEventDao().latestContextRestart(botId, originSessionId)?.sequence ?: requestRevision
            }
            val latestRevision = maxOf(currentRequestRevision, persistedRevision)
            // 新输入已到达：整批放弃。已经发出的条目不受影响（这里还没发任何一条）。
            if (latestRevision != requestRevision) {
                Logger.i("PublicationService", "新输入已到达，放弃本批: rev=$requestRevision -> $latestRevision")
                completedCheckpointId?.let { db.generationCheckpointDao().deleteByAssistantMessageId(it) }
                return@withTransaction Result(0, items.size, 0, emptyList())
            }
            if (isHandoffRequest(causeEventIds)) {
                val ledger = repository.handoffs ?: return@withTransaction Result(0, items.size, 0, emptyList())
                val stored = ledger.request(causeEventIds) ?: return@withTransaction Result(0, items.size, 0, emptyList())
                val scope = BotGoalScope(botId, originSessionId, stored.origin.spaceId, ProcessWriteGate.generation)
                if (ledger.verified(scope, causeEventIds) == null || db.botEventDao().findByDedupeKey(stored.origin.taskKey) != null) {
                    return@withTransaction Result(0, items.size, 0, emptyList())
                }
            }
            if (agentRestoreGeneration != null && relayEvent == null) {
                val session = db.sessionDao().getById(originSessionId)
                if (session == null || session.assistantId != botId || !session.isAgentSession ||
                    session.deletedAt != null || session.externalA2aSession || session.isMiniPhone ||
                    !repository.belongsToAgentContext(botId, originSessionId, causeEventIds)
                ) return@withTransaction Result(0, items.size, 0, emptyList())
            }
            val anchor = conversationAnchor(originSessionId, causeEventIds)
            if ((requireSourceAnchor || foregroundOwner != null) && anchor == null ||
                agentRestoreGeneration != null && !foregroundCurrent()
            ) {
                return@withTransaction Result(0, items.size, 0, emptyList())
            }
            if (replyRecoveryCardId != null) {
                val card = db.botMessageCardDao().getById(replyRecoveryCardId)
                if (card == null || card.agentReplyFailure()?.canRetry != true || card.status != BotCardStatus.ACTIVE ||
                    card.botId != botId || card.originSessionId != originSessionId || card.anchorMessageId != causeEventIds ||
                    anchor == null
                ) {
                    return@withTransaction Result(0, items.size, 0, emptyList())
                }
            }

            val relay = relayEvent?.let { event ->
                if (items.size != 1) return@withTransaction Result(0, 0, items.size, emptyList())
                val verified = verifiedRelay(event, botId, originSessionId)
                    ?: return@withTransaction Result(0, 0, 1, emptyList())
                if (db.publicationOutboxDao().listByPublication(verified.publicationId).isNotEmpty()) {
                    // 已提交或待恢复的同一批次交回审核发布器，不重复执行转述的后续动作。
                    completedCheckpointId?.let { db.generationCheckpointDao().deleteByAssistantMessageId(it) }
                    return@withTransaction Result(0, 1, 0, emptyList())
                }
                verified
            }
            if (retry != null) {
                if (items.size != 1 || items.single().kind != PublicationKind.TEXT ||
                    (items.single().payload.isBlank() && items.single().imageUrls.isEmpty()) ||
                    relayEvent != null || replyRecoveryCardId != null || agentRestoreGeneration != retry.generation ||
                    anchor != causeEventIds || requestRevision <= 0 || persistedRevision != requestRevision
                ) {
                    return@withTransaction Result(0, items.size, 0, emptyList())
                }
                previousSeq = sessionRepository.retireAgentReply(
                    originSessionId,
                    botId,
                    retry.previousId,
                    causeEventIds,
                    retry.previousSequence,
                ) ?: return@withTransaction Result(0, items.size, 0, emptyList())
            }
            val publicationId = repository.enqueuePublication(
                botId = botId,
                originSessionId = originSessionId,
                causeEventIds = causeEventIds,
                requestRevision = requestRevision,
                taskRevision = relay?.task?.revision ?: taskRevision,
                items = items.map { it.kind to it.payload },
                publicationId = foregroundOwner?.publicationId ?: relay?.publicationId ?: java.util.UUID.randomUUID().toString(),
            )
            val result = commitPending(
                publicationId = publicationId,
                sessionId = originSessionId,
                reasoningByItem = reasoningByItem,
                reasoningDurationMsByItem = reasoningDurationMsByItem,
                moodByItem = moodByItem,
                citationsByItem = citationsByItem,
                knowledgeCitationsByItem = knowledgeCitationsByItem,
                modelId = modelId,
                reasoningReceiptJson = reasoningReceiptJson,
                anchorMessageId = relay?.task?.requestMessageId ?: anchor,
                imageUrlsByItem = items.map(Item::imageUrls),
                allocating = { id -> if (retry != null) replacementId = id },
            )
            if (agentRestoreGeneration != null || items.any { it.imageUrls.isNotEmpty() }) {
                // A recoverable response or live-only image must commit with its whole message.
                check(result.committed == items.size && result.allCommitted)
            }
            if (foregroundOwner != null && retry == null && result.committed > 0) {
                // commitPending writes directly to the DAO. Retry already refreshes the timeline below.
                db.sessionDao().setMessageCount(originSessionId, db.messageDao().countBySession(originSessionId))
            }
            if (agentRestoreGeneration != null) check(foregroundCurrent())
            if (replyRecoveryCardId != null) {
                check(
                    db.botMessageCardDao().dismissActiveForScope(
                        replyRecoveryCardId, botId, originSessionId, System.currentTimeMillis(),
                    ) == 1,
                )
            }
            if (relay != null) {
                check(result.allCommitted && result.messageIds.size == 1)
                recordDelivery(PublicationScope(botId, originSessionId, relay.task.taskId), result.messageIds)
            }
            if (result.allCommitted) {
                completedCheckpointId?.let { db.generationCheckpointDao().deleteByAssistantMessageId(it) }
            }
            if (retry != null) {
                check(result.messageIds.single() == replacementId)
                retry.replacementId = result.messageIds.single()
                sessionRepository.completeAgentReplacement(originSessionId, retry.previousId, retry.savedAtStart)
                check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == retry.generation && foregroundCurrent())
            }
            result
        }
        try {
            commit()
        } finally {
            val allocated = replacementId
            if (retry != null && allocated != null) {
                sessionRepository.finishAgentRetry(originSessionId, retry.previousId, allocated, previousSeq, retry.generation)
            }
        }
    }

    internal suspend fun recordAgentReplyFailure(
        identity: AgentTurnIdentity,
        failure: AgentReplyFailure,
        route: AgentReplyRecoveryRoute?,
        completedCheckpointId: String?,
        restoreGeneration: Long,
        foregroundCurrent: () -> Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        db.withTransaction {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != restoreGeneration ||
                (db.botEventDao().latestUserInputSequence(identity.assistantId, identity.sessionId) ?: 0L) > identity.requestRevision ||
                conversationAnchor(identity.sessionId, identity.requestId) == null
            ) {
                return@withTransaction false
            }
            if (!foregroundCurrent()) return@withTransaction false
            val now = System.currentTimeMillis()
            db.botMessageCardDao().upsert(
                BotMessageCardEntity(
                    cardId = identity.replyFailureCardId(),
                    botId = identity.assistantId,
                    originSessionId = identity.sessionId,
                    anchorMessageId = identity.requestId,
                    cardKind = BotCardKind.REPLY_FAILURE,
                    title = failure.name,
                    payloadJson = route?.let { io.zer0.common.AppJson.encodeToString(AgentReplyRecoveryRoute.serializer(), it) } ?: "{}",
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            completedCheckpointId?.let { db.generationCheckpointDao().deleteByAssistantMessageId(it) }
            true
        }
    }

    // An allocated ID can outlive rollback. Both candidates verify persisted evidence
    // inside their own Room write transaction before touching the original or inserting.
    private suspend fun hasForegroundOutcome(owner: ForegroundReplyOwner): Boolean =
        storedReply(owner.turn, owner.stoppedMessageId) || committedForegroundMessageId(owner) != null

    private suspend fun storedReply(turn: AgentTurnIdentity, id: String?): Boolean {
        if (id == null) return false
        val row = db.messageDao().getById(turn.sessionId, id) ?: return false
        return row.role == MessageRole.ASSISTANT.name && row.parentMessageId == turn.requestId
    }

    internal suspend fun committedForegroundMessageId(owner: ForegroundReplyOwner): String? {
        val turn = owner.turn
        val replacement = turn.retry?.replacementId
        if (storedReply(turn, replacement)) return replacement
        return db.publicationOutboxDao().listByPublication(owner.publicationId).firstOrNull {
            it.status == PublicationStatus.COMMITTED && it.messageId.isNotEmpty() &&
                it.botId == turn.assistantId && it.originSessionId == turn.sessionId &&
                it.causeEventIds == turn.requestId && it.requestRevision == turn.requestRevision
        }?.messageId
    }

    // 与发布事务串行，空稿也要等已经开始的正式写入提交或回滚。
    internal suspend fun committedAfterStop(owner: ForegroundReplyOwner): String? =
        db.withTransaction { committedForegroundMessageId(owner) }

    internal suspend fun saveStoppedReply(
        owner: ForegroundReplyOwner,
        message: io.zer0.ai.core.UIMessage,
        current: () -> Boolean,
    ): Boolean = db.withTransaction {
        val turn = owner.turn
        fun valid() = current() && !ProcessWriteGate.restoring && ProcessWriteGate.generation == owner.storage
        if (!valid() || message.parentMessageId != turn.requestId || message.role != MessageRole.ASSISTANT) {
            return@withTransaction false
        }
        val session = db.sessionDao().getById(turn.sessionId) ?: return@withTransaction false
        if (!session.isAgentSession || session.assistantId != turn.assistantId || session.deletedAt != null ||
            session.externalA2aSession || session.isMiniPhone || session.archived ||
            repository.latestUserInputSequence(turn.assistantId, turn.sessionId) != turn.requestRevision ||
            !repository.belongsToAgentContext(turn.assistantId, turn.sessionId, turn.requestId) ||
            !hasAgentReplySource(turn) || hasForegroundOutcome(owner) || !valid()
        ) return@withTransaction false
        owner.stoppedMessageId = message.id.toString()
        sessionRepository.appendImportedMessage(turn.sessionId, message)
        check(valid())
        true
    }

    internal fun observeSelectionSource(
        assistantId: String,
        sessionId: String,
        messageId: String,
        assistantCreatedAt: Long?,
    ): kotlinx.coroutines.flow.Flow<Boolean> = db.invalidationTracker.createFlow("messages", "sessions", "assistants")
        .map {
            db.withTransaction {
                val session = db.sessionDao().getById(sessionId) ?: return@withTransaction false
                if (session.assistantId != assistantId || !session.isAgentSession || session.deletedAt != null ||
                    session.externalA2aSession || session.isMiniPhone
                ) return@withTransaction false
                if (assistantCreatedAt != null && db.assistantDao().getById(assistantId)?.createdAt != assistantCreatedAt) {
                    return@withTransaction false
                }
                val message = db.messageDao().getById(sessionId, messageId) ?: return@withTransaction false
                message.deletedAt == null && !message.superseded
            }
        }.distinctUntilChanged()

    internal suspend fun hasAgentReplySource(identity: AgentTurnIdentity): Boolean =
        conversationAnchor(identity.sessionId, identity.requestId) != null

    /**
     * 按稳定 publicationKey 发布一条审核通过的内容。
     *
     * ## 为什么必须有这一条
     *
     * 发布链路是"写发件箱 + 写消息 + 确认事件"三步，进程可能在任意两步之间被杀。
     * 恢复后重投同一条事实时，[publish] 会再生成一个随机批次，于是用户看到两条
     * 一模一样的话。这里用 key 把"同一条事实"钉成一个固定批次：
     *
     *  1. `publicationId` 由 key 决定，不是随机 UUID；
     *  2. 批次里已经有行时不再创建（已 COMMITTED 的行绝不能被重置成 PENDING）；
     *  3. 提交复用 [commitPending]：事务内先 CAS 标记 COMMITTED 再写消息，
     *     并发下只有一个能成功，另一个回头读到已有 messageId。
     *
     * 因此重复调用返回的是**已有的 messageId**，消息与发件箱都只有一份。
     */
    suspend fun publishIdempotent(publicationKey: String, scope: PublicationScope, content: PublishedContent): PublicationResult {
        // 与 [publish] 一样切到 IO：写入的是 Room，不该占调用方的线程。
        return withContext(Dispatchers.IO) { publishLocked(publicationKey, scope, content) }
    }

    internal suspend fun publishTaskFailure(event: BotEventEntity, text: String, unknownText: String = text): PublicationResult =
        withContext(Dispatchers.IO) {
            db.withTransaction {
                val key = failurePublicationKeyFor(event.eventId)
                val task = repository.getTask(event.taskId)
                val latest = task?.let { repository.listRuns(it.taskId).maxByOrNull(TaskRunEntity::attempt) }
                val failedAttempt = latest?.status == TaskRunStatus.FAILED || latest?.status == TaskRunStatus.TIMED_OUT ||
                    (latest?.status == TaskRunStatus.UNKNOWN && task.status == BotTaskStatus.UNKNOWN)
                val settledFailure = task?.status == BotTaskStatus.FAILED || task?.status == BotTaskStatus.UNKNOWN
                if (task == null || latest == null || event.runId.isBlank() || event.taskId.isBlank() ||
                    !settledFailure || !failedAttempt ||
                    task.botId != event.botId || task.originSessionId.isBlank() || task.originSessionId != event.originSessionId ||
                    latest.runId != event.runId || latest.taskRevision != task.revision
                ) {
                    return@withTransaction PublicationResult(
                        key,
                        emptyList(),
                        created = false,
                        refusedReason = "Failure notice is outside the current task attempt",
                    )
                }
                val scope = PublicationScope(task.botId, task.originSessionId, task.taskId, latest.runId, task.revision)
                val identity = scope.receiptIdentity()
                val unknown = task.status == BotTaskStatus.UNKNOWN || latest.status == TaskRunStatus.TIMED_OUT
                val outcome = if (unknown) BotTaskReceiptOutcome.NEEDS_VERIFICATION else BotTaskReceiptOutcome.FAILED
                val stableKey = identity.failureKey(task.revision)
                priorOrRefused(task, identity, outcome, stableKey)?.let { return@withTransaction it }
                val content = PublishedContent(if (unknown) unknownText else text)
                if (task.isRoutineWorkflowStep) publishLocked(stableKey, scope, content) else publishToLocalUser(stableKey, scope, content)
            }
        }

    private fun PublicationScope.receiptIdentity() = BotTaskReceiptIdentity(botId, originSessionId, taskId, runId)

    private suspend fun priorOrRefused(
        task: BotTaskEntity,
        identity: BotTaskReceiptIdentity,
        outcome: BotTaskReceiptOutcome,
        key: String,
    ): PublicationResult? {
        val sessionId = identity.originSessionId
        val session = db.sessionDao().getById(sessionId)
        val source = db.messageDao().getById(sessionId, task.requestMessageId)
        val refused = PublicationResult(key, emptyList(), created = false, refusedReason = "Task origin unavailable")
        if (ProcessWriteGate.restoring || session == null || session.deletedAt != null || session.archived ||
            session.externalA2aSession || session.isMiniPhone || source?.deletedAt != null || source?.superseded == true
        ) return refused
        // 仅已登记的例行任务允许没有对话锚点。消息键的格式不能证明来源类型。
        val routine = parseRoutineTaskLink(task.requestMessageId)?.first?.let { repository.getRoutine(it) }
        val scheduled = routine != null && routine.botId == task.botId
        if (!task.isRoutineWorkflowStep && !scheduled) {
            if (source?.role != MessageRole.USER.name || !repository.ownsBoardTask(task, session.assistantId, sessionId)) return refused
            if (task.isGoalPlanTask && repository.loadAcceptedGoalPlan(task) == null) return refused
        }
        val existing = db.previousOriginReceipt(identity, task.revision, outcome) ?: return null
        val message = db.messageDao().getById(sessionId, existing)
        if (message == null || message.deletedAt != null || message.superseded || message.role != MessageRole.ASSISTANT.name) return refused
        if (source != null && message.parentMessageId != source.id && message.replyToMessageId != source.id) return refused
        return PublicationResult(key, listOf(existing), created = false)
    }

    internal suspend fun deliverNoticeToLocalUser(
        publicationKey: String,
        scope: PublicationScope,
        content: PublishedContent,
    ): PublicationResult = withContext(Dispatchers.IO) {
        db.withTransaction { publishToLocalUser(publicationKey, scope, content) }
    }

    internal suspend fun publishFailureToUser(publicationKey: String, scope: PublicationScope, text: String): PublicationResult =
        withContext(Dispatchers.IO) {
            db.withTransaction {
                val task = repository.getTask(scope.taskId)
                if (task == null || task.botId != scope.botId || task.originSessionId != scope.originSessionId) {
                    return@withTransaction PublicationResult(
                        publicationKey,
                        emptyList(),
                        created = false,
                        refusedReason = "Missing task origin",
                    )
                }
                val content = PublishedContent(text)
                if (task.isRoutineWorkflowStep) {
                    publishLocked(publicationKey, scope, content)
                } else {
                    publishToLocalUser(publicationKey, scope, content)
                }
            }
        }

    private suspend fun publishToLocalUser(publicationKey: String, scope: PublicationScope, content: PublishedContent): PublicationResult {
        val result = publishLocked(publicationKey, scope, content)
        recordDelivery(scope, result.messageIds)
        return result
    }

    private suspend fun recordDelivery(scope: PublicationScope, messageIds: List<String>) {
        val owner = db.sessionDao().getById(scope.originSessionId)?.assistantId ?: return
        if (owner != scope.botId) {
            val task = repository.getTask(scope.taskId) ?: return
            if (task.botId != scope.botId || !repository.ownsBoardTask(task, owner, scope.originSessionId)) return
        }
        for (id in messageIds) {
            val message = db.messageDao().getById(scope.originSessionId, id) ?: continue
            if (message.superseded || message.deletedAt != null) continue
            db.recordLocalUserDelivery(
                assistantId = owner,
                originSessionId = scope.originSessionId,
                messageId = id,
                content = message.content,
                createdAt = message.createdAt,
                taskId = scope.taskId,
            )
        }
    }

    private data class Relay(val publicationId: String, val task: BotTaskEntity)

    private suspend fun verifiedRelay(event: BotEventEntity, assistantId: String, sessionId: String): Relay? {
        if (event.kind != BotEventKind.TASK_PUBLICATION_READY || event.originSessionId != sessionId) return null
        val decision = ReviewDecision.decode(event.payloadRef) ?: return null
        val scope = PublicationScope(event.botId, sessionId, event.taskId, event.runId, decision.taskRevision)
        if (reviewRefusal(decision, scope) != null) return null
        val session = db.sessionDao().getById(sessionId) ?: return null
        if (session.assistantId != assistantId || !session.isAgentSession || session.deletedAt != null || session.externalA2aSession) return null
        val task = repository.getTask(event.taskId) ?: return null
        if (!repository.ownsBoardTask(task, assistantId, sessionId)) return null
        val anchor = db.messageDao().getById(sessionId, task.requestMessageId) ?: return null
        if (anchor.deletedAt != null || anchor.superseded || anchor.role != MessageRole.USER.name) return null
        if (db.previousOriginReceipt(scope.receiptIdentity(), task.revision, BotTaskReceiptOutcome.DONE) != null) return null
        return Relay(publicationIdFor(decision.publicationKey), task)
    }

    internal suspend fun canRelay(event: BotEventEntity, assistantId: String, sessionId: String): Boolean = db.withTransaction {
        val relay = verifiedRelay(event, assistantId, sessionId) ?: return@withTransaction false
        db.publicationOutboxDao().listByPublication(relay.publicationId).isEmpty()
    }

    internal data class ExternalArtifact(val key: String, val title: String, val content: String, val json: Boolean)

    internal suspend fun publishExternalResult(
        publicationKey: String,
        scope: PublicationScope,
        content: PublishedContent,
        artifacts: List<ExternalArtifact>,
        generation: Long,
    ): String = withContext(Dispatchers.IO) {
        check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
        db.withTransaction {
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            val origin = db.sessionDao().getById(scope.originSessionId)
            check(origin != null && origin.isAgentSession && origin.deletedAt == null)
            val published = publishLocked(publicationKey, scope, content)
            check(published.allCommitted)
            val messageId = published.messageIds.single()
            check(db.messageDao().getById(scope.originSessionId, messageId) != null)
            for (artifact in artifacts) {
                val id = "external:" + Hashing.sha256Hex("$publicationKey\u0000${artifact.key}")
                val row = ArtifactEntity(
                    id = id,
                    sessionId = scope.originSessionId,
                    messageId = messageId,
                    title = artifact.title,
                    type = if (artifact.json) "json" else "text",
                    content = artifact.content,
                )
                val dao = db.artifactDao()
                if (dao.insertIfMissing(row) == -1L) {
                    val committed = dao.getById(id)
                    check(committed?.messageId == messageId && committed.sessionId == scope.originSessionId)
                }
            }
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            messageId
        }
    }

    /**
     * 消费一条审核允许的发布事实。
     *
     * ## 为什么消费前还要复核一遍
     *
     * 发布事实是生成那一刻的快照。它在收件箱里排队时，任务可能已经被取消、
     * 被追加约束（revision 变了），或者审核又判了一次返工。
     * 只信事件自带的 `publicationAllowed`，等于允许一条过期事实以审核的名义发言。
     *
     * 所以这里重新读库核对审核结论、作用域、任务当前状态与轮次版本；
     * 任何一项对不上就不写任何东西，并带上 [PublicationResult.refusedReason]。
     */
    suspend fun publishReviewed(decision: ReviewDecision, scope: PublicationScope): PublicationResult = withContext(Dispatchers.IO) {
        db.withTransaction {
            val refusal = reviewRefusal(decision, scope)
            if (refusal != null) {
                Logger.e(
                    "PublicationService",
                    "拒绝发布: $refusal (task=${scope.taskId}, key=${decision.publicationKey})",
                )
                return@withTransaction PublicationResult(
                    publicationKey = decision.publicationKey,
                    messageIds = emptyList(),
                    created = false,
                    refusedReason = refusal,
                )
            }
            val task = checkNotNull(repository.getTask(scope.taskId))
            priorOrRefused(task, scope.receiptIdentity(), BotTaskReceiptOutcome.DONE, decision.publicationKey)
                ?.let { return@withTransaction it }
            publishToLocalUser(
                publicationKey = decision.publicationKey,
                scope = scope,
                content = PublishedContent(text = decision.userVisibleSummary),
            )
        }
    }

    internal suspend fun publishRoutineWorkflowSummary(
        runId: String,
        noticeAt: Long,
        generation: Long,
        text: (RoutineWorkflowRun, RoutineWorkflowPlan) -> String,
    ) = withContext(Dispatchers.IO) {
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withContext
        db.withTransaction {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) {
                return@withTransaction
            }
            val runs = db.routineWorkflowRunDao()
            val run = runs.get(runId)?.takeIf { it.summaryPending } ?: return@withTransaction
            val plan = RoutineWorkflowPlan.decode(run.planJson)
            val session = db.sessionDao().getById(run.originSessionId)
            if (plan == null || run.stepIndex != plan.steps.lastIndex ||
                !RoutineWorkflowStatus.hasSummary(run.status) || !session.isRoutineWorkflowOrigin(run.botId)
            ) {
                runs.settleSummary(runId, nextNoticeAt = 0L)
            } else {
                val key = "routine-workflow:$runId"
                val scope = PublicationScope(run.botId, run.originSessionId, taskId = run.currentTaskId)
                val content = PublishedContent(text(run, plan))
                val result = if (run.remoteAccess == null) {
                    publishToLocalUser(key, scope, content)
                } else {
                    publishLocked(key, scope, content)
                }
                if (result.allCommitted) check(runs.settleSummary(runId, nextNoticeAt = noticeAt) == 1)
            }
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation) {
                "Database changed during workflow summary publication"
            }
        }
    }

    /**
     * Publish a decision request, not a completed result. Verify the current scope and review
     * inside the same transaction that commits the durable conversation message.
     */
    suspend fun publishDecisionRequest(event: BotEventEntity, decision: ReviewDecision): PublicationResult = withContext(Dispatchers.IO) {
        db.withTransaction {
            val rejection = decision.disposition == ReviewDisposition.REJECT
            val state = if (rejection) BotTaskStatus.FAILED else BotTaskStatus.NEEDS_USER
            val prefix = if (rejection) "goal-review-rejection:" else "decision:"
            val key = prefix + publicationKeyFor(event.taskId, event.runId, decision.taskRevision)
            val task = repository.getTask(event.taskId)
            val run = task?.let { repository.listRuns(it.taskId).maxByOrNull { run -> run.attempt } }
            val latest = repository.latestTaskEvent(event.taskId, event.runId, BotEventKind.REVIEW_READY)
            if (event.kind != BotEventKind.REVIEW_READY ||
                !rejection && decision.disposition != ReviewDisposition.NEEDS_USER ||
                decision.publicationAllowed ||
                decision.finalState != state ||
                decision.userVisibleSummary.isBlank() ||
                event.botId.isBlank() || event.originSessionId.isBlank() ||
                event.taskId.isBlank() || event.runId.isBlank() ||
                task == null || task.status != state ||
                rejection && !task.isGoalPlanTask ||
                task.botId != event.botId || task.originSessionId != event.originSessionId ||
                task.revision != decision.taskRevision ||
                run == null || run.runId != event.runId || run.taskRevision != decision.taskRevision ||
                run.status != TaskRunStatus.COMPLETED ||
                decision.publicationKey != publicationKeyFor(event.taskId, event.runId, decision.taskRevision) ||
                latest == null || latest.eventId != event.eventId || latest.payloadRef != event.payloadRef ||
                ReviewDecision.decode(event.payloadRef) != decision
            ) {
                return@withTransaction PublicationResult(
                    key,
                    emptyList(),
                    created = false,
                    refusedReason = "Decision request is stale or outside its task scope",
                )
            }
            val session = sessionRepository.getSessionById(event.originSessionId)
            if (session == null || session.deletedAt != null || rejection && !currentGoalRejection(task, run, decision)) {
                return@withTransaction PublicationResult(
                    key,
                    emptyList(),
                    created = false,
                    refusedReason = "Decision request has no active origin session or approved goal review",
                )
            }
            val scope = PublicationScope(event.botId, event.originSessionId, event.taskId, event.runId, decision.taskRevision)
            val content = PublishedContent(text = decision.userVisibleSummary)
            if (task.isRoutineWorkflowStep) {
                publishLocked(key, scope, content)
            } else {
                publishToLocalUser(key, scope, content)
            }
        }
    }

    private suspend fun currentGoalRejection(task: BotTaskEntity, run: TaskRunEntity, decision: ReviewDecision): Boolean {
        val accepted = repository.loadAcceptedGoalPlan(task) ?: return false
        val reviewer = accepted.reviewerId ?: return false
        val record = repository.loadGoalPlanReceipt(task, run, BotGoalRunCoordinator.FINAL_RECEIPT) ?: return false
        return io.zer0.common.resultOf {
            io.zer0.common.AppJson.decodeFromString(BotGoalTeamSettlement.serializer(), record)
        }.onError { _, cause ->
            Logger.w("PublicationService", "Invalid goal rejection settlement", cause)
        }.getOrNull()?.let { it.reviewerId == reviewer && it.reviewDigest.isNotBlank() && it.decision == decision } == true
    }

    /**
     * 发布前复核。返回 null 表示可以发，否则返回拒绝原因。
     *
     * 判据顺序按"最可能过期的在前"：审核结论 → 作用域 → 任务状态 → 轮次版本 → 落库的审核事实。
     */
    private suspend fun reviewRefusal(decision: ReviewDecision, scope: PublicationScope): String? {
        if (decision.disposition != ReviewDisposition.ACCEPT) {
            return "审核结论是 ${decision.disposition}，不是已完成"
        }
        if (!decision.publicationAllowed) return "审核没有允许发布"
        if (decision.publicationKey.isBlank()) return "缺少发布键"
        if (decision.userVisibleSummary.isBlank()) return "审核摘要为空"
        if (scope.taskId.isBlank() || scope.runId.isBlank()) return "发布事实缺少任务或轮次"
        if (scope.taskRevision != decision.taskRevision) return "发布作用域任务版本不一致"
        if (decision.finalState != BotTaskStatus.SUCCEEDED) return "审核终态不是成功"
        val expectedKey = publicationKeyFor(scope.taskId, scope.runId, decision.taskRevision)
        if (decision.publicationKey != expectedKey) return "发布键与任务、轮次或版本不一致"

        val task = repository.getTask(scope.taskId) ?: return "任务不存在"
        if (task.botId != scope.botId) return "发布身份与任务不符"
        if (task.isGoalPlanTask && repository.loadAcceptedGoalPlan(task) == null) return "计划来源已失效"
        if (task.originSessionId != scope.originSessionId) {
            return "作用域不符：任务属于 ${task.originSessionId}，本次面向 ${scope.originSessionId}"
        }
        if (task.revision != decision.taskRevision) {
            return "任务版本已变（当前=${task.revision}, 审核=${decision.taskRevision}）"
        }
        // 取消/返工之后仍可能留着一条待消费的发布事实；用户已被告知"停了"，
        // 这时再说"已完成"是自相矛盾。
        if (task.status != BotTaskStatus.SUCCEEDED) {
            return "任务当前状态是 ${task.status}，不能对外声称已完成"
        }

        val run = repository.listRuns(scope.taskId).maxByOrNull { it.attempt }?.takeIf { it.runId == scope.runId }
            ?: return "轮次不属于该任务"
        if (run.taskRevision != decision.taskRevision) {
            return "轮次版本已变（run=${run.taskRevision}, 事实=${decision.taskRevision}）"
        }

        // 最后一条审核事实才是依据：发布事实之后若又落了别的结论，以新结论为准。
        val fact = db.botEventDao()
            .latestOfKind(scope.taskId, scope.runId, BotEventKind.REVIEW_READY)
            ?.let { ReviewDecision.decode(it.payloadRef) }
            ?: return "找不到审核事实"
        if (!fact.publicationAllowed || fact.disposition != ReviewDisposition.ACCEPT) {
            return "最后一条审核结论不允许发布（${fact.disposition}）"
        }
        if (fact.publicationKey != decision.publicationKey) return "发布键与审核事实不一致"
        if (fact != decision) return "审核事实与待发布结论不一致"
        if (fact.finalState != task.status) return "审核终态与任务状态不一致"
        return null
    }

    /** 幂等发布的实际写入步骤。公开入口只负责切线程，写入逻辑单独成函数便于阅读。 */
    private suspend fun publishLocked(publicationKey: String, scope: PublicationScope, content: PublishedContent): PublicationResult {
        require(publicationKey.isNotBlank()) { "发布键不能为空：没有键就分不清是不是同一条事实" }
        require(content.kind in PublicationKind.all) { "非法发布类型: ${content.kind}" }
        if (scope.originSessionId.isBlank()) {
            Logger.e("PublicationService", "拒绝发布：缺少 originSessionId（key=$publicationKey）")
            return PublicationResult(publicationKey, emptyList(), created = false, failed = 1)
        }
        val publicationId = publicationIdFor(publicationKey)
        val task = scope.taskId.takeIf { it.isNotBlank() }?.let { repository.getTask(it) }
        val source = task?.let { db.messageDao().getById(scope.originSessionId, it.requestMessageId) }
        if (source?.superseded == true || source?.deletedAt != null) {
            return PublicationResult(publicationKey, emptyList(), created = false, refusedReason = "Task origin unavailable")
        }

        // 先看有没有已结算的事实：有就原样返回，不再写任何东西。
        settledResult(publicationId, publicationKey, scope)?.let { return it }

        // 只在批次为空时创建。用 upsert 重建会把已 COMMITTED 的行打回 PENDING，
        // 下次"恢复"就会再发一遍 —— 那正是幂等要防的。
        db.withTransaction {
            val existing = db.publicationOutboxDao().listByPublication(publicationId)
            if (existing.isEmpty()) {
                db.publicationOutboxDao().upsert(
                    PublicationOutboxEntity(
                        id = "$publicationId:$FIRST_ITEM_INDEX",
                        publicationId = publicationId,
                        botId = scope.botId,
                        originSessionId = scope.originSessionId,
                        // 触发这次发布的是审核事实，不是某条事件 id；留空而不是编一个。
                        causeEventIds = "",
                        // 后台结果不属于任何一次用户输入，不参与"新输入到达就放弃"的判定。
                        requestRevision = 0L,
                        taskRevision = scope.taskRevision,
                        itemIndex = FIRST_ITEM_INDEX,
                        kind = content.kind,
                        payloadRef = content.text,
                        status = PublicationStatus.PENDING,
                        createdAt = System.currentTimeMillis(),
                    ),
                )
            }
        }

        val anchor = task?.requestMessageId?.takeIf { id ->
            task.botId == scope.botId && task.originSessionId == scope.originSessionId &&
                db.messageDao().getById(scope.originSessionId, id)?.let { !it.superseded && it.deletedAt == null } == true
        }
        val attempt = commitPending(publicationId, scope.originSessionId, anchorMessageId = anchor)
        val rows = db.publicationOutboxDao().listByPublication(publicationId)
        val committedIds = rows
            .filter { it.status == PublicationStatus.COMMITTED && it.messageId.isNotBlank() }
            .map { it.messageId }
        if (!availableReceipt(scope, committedIds)) {
            return PublicationResult(publicationKey, emptyList(), created = false, refusedReason = "Publication unavailable")
        }
        if (committedIds.isEmpty()) {
            Logger.w(
                "PublicationService",
                "发布未成功（key=$publicationKey, attempt=${attempt.committed}/${attempt.failed}）",
            )
            return PublicationResult(
                publicationKey = publicationKey,
                messageIds = emptyList(),
                created = false,
                failed = rows.count { it.status == PublicationStatus.PENDING },
                superseded = rows.count { it.status == PublicationStatus.SUPERSEDED },
            )
        }
        // attempt.committed == 0 但已有 messageId：并发下另一个 writer 先提交了，
        // 这里返回的是它的结果，不能算本次新建。
        return PublicationResult(
            publicationKey = publicationKey,
            messageIds = committedIds,
            created = attempt.committed > 0,
            failed = rows.count { it.status == PublicationStatus.PENDING },
            superseded = rows.count { it.status == PublicationStatus.SUPERSEDED },
        )
    }

    // 历史行仍占用发布键，不能再投递，也不能作为活跃结果返回。
    private suspend fun availableReceipt(scope: PublicationScope, ids: List<String>): Boolean =
        ids.all { id ->
            db.messageDao().getById(scope.originSessionId, id)?.let {
                !it.superseded && it.deletedAt == null && it.role == MessageRole.ASSISTANT.name
            } == true
        }

    private suspend fun settledResult(publicationId: String, publicationKey: String, scope: PublicationScope): PublicationResult? {
        val rows = db.publicationOutboxDao().listByPublication(publicationId)
        if (rows.isEmpty()) return null
        val committed = rows
            .filter { it.status == PublicationStatus.COMMITTED && it.messageId.isNotBlank() }
            .map { it.messageId }
        if (rows.any { it.botId != scope.botId || it.originSessionId != scope.originSessionId } ||
            !availableReceipt(scope, committed)
        ) {
            return PublicationResult(publicationKey, emptyList(), created = false, refusedReason = "Publication unavailable")
        }
        if (committed.isNotEmpty()) {
            return PublicationResult(publicationKey, committed, created = false)
        }
        if (rows.any { it.status == PublicationStatus.SUPERSEDED }) {
            return PublicationResult(publicationKey, emptyList(), created = false, superseded = 1)
        }
        return null
    }

    /**
     * 恢复：把某批次里还没发出的条目补发。
     *
     * 只重投 `PENDING`。
     *
     * `COMMITTED` 与 `SUPERSEDED` 天然不动 —— 这里的 filter 只挑 `PENDING`，
     * 另外两种状态不会被选中。不需要额外的排除逻辑，但**依赖 filter 是唯一入口**。
     */
    suspend fun resumePublication(publicationId: String): Result = withContext(Dispatchers.IO) {
        db.withTransaction {
            val pending = db.publicationOutboxDao().listByPublication(publicationId)
                .filter { it.status == PublicationStatus.PENDING }
            val first = pending.firstOrNull() ?: return@withTransaction Result(0, 0, 0, emptyList())
            val sessionId = first.originSessionId
            var anchor: String? = null
            if (!publicationId.startsWith("pk:")) {
                val restart = db.botEventDao().latestContextRestart(first.botId, sessionId)
                if (restart != null && first.requestRevision <= restart.sequence) {
                    return@withTransaction Result(0, supersede(publicationId), 0, emptyList())
                }
                anchor = conversationAnchor(sessionId, first.causeEventIds)
            }
            commitPending(publicationId, sessionId, anchorMessageId = anchor)
        }
    }

    private suspend fun conversationAnchor(sessionId: String, causeId: String): String? {
        val candidate = if (causeId.startsWith("relay:")) {
            val event = db.botEventDao().getById(causeId.removePrefix("relay:")) ?: return null
            val task = db.botTaskDao().getById(event.taskId) ?: return null
            task.requestMessageId.takeIf { task.originSessionId == sessionId && event.originSessionId == sessionId }
        } else {
            causeId
        }
        return candidate?.takeIf {
            val request = db.messageDao().getById(sessionId, it)
            request != null && request.deletedAt == null && !request.superseded && request.role == MessageRole.USER.name
        }
    }

    /**
     * 把 PENDING 条目逐条提交。
     *
     * 每条 item 一个事务：一条失败不影响已成功的那些 —— 用户至少能看到前半句，
     * 而不是整批消失。
     */
    private suspend fun commitPending(
        publicationId: String,
        sessionId: String,
        reasoningByItem: List<String?> = emptyList(),
        reasoningDurationMsByItem: List<Long?> = emptyList(),
        moodByItem: List<String?> = emptyList(),
        citationsByItem: List<List<String>> = emptyList(),
        knowledgeCitationsByItem: List<List<io.zer0.muse.knowledge.integration.SelectedCitation>> = emptyList(),
        modelId: String? = null,
        reasoningReceiptJson: String? = null,
        anchorMessageId: String? = null,
        imageUrlsByItem: List<List<String>> = emptyList(),
        allocating: (String) -> Unit = {},
    ): Result {
        val session = sessionRepository.getSessionById(sessionId)
        if (session == null || session.deletedAt != null) {
            Logger.w("PublicationService", "发布目标会话不存在，保留待发布条目: $sessionId")
            return Result(0, 0, 0, emptyList())
        }
        val pending = db.publicationOutboxDao().listByPublication(publicationId)
            .filter { it.status == PublicationStatus.PENDING }
        var committed = 0
        var failed = 0
        val messageIds = mutableListOf<String>()

        for ((index, item) in pending.withIndex()) {
            // 用 kotlin.uuid.Uuid 生成，与 UIMessage.id 同一套类型。
            //
            // 之前用 java.util.UUID.randomUUID().toString()：格式上兼容，
            // 但 SessionRepository 读回时走 Uuid.parse，解析失败会**静默回退成随机 id**
            // —— 那样重建出来的 messageId 与库里的对不上，去重失效、消息可能重复。
            // 用同一个生成器就从源头消除了这个风险。
            val messageId = kotlin.uuid.Uuid.random().toString()
            allocating(messageId)
            val ok = runCatching {
                db.withTransaction {
                    // 事务内先核对该 item 仍是 PENDING：并发恢复时另一个 worker 可能已提交。
                    if (anchorMessageId != null &&
                        db.messageDao().getById(sessionId, anchorMessageId)?.let { !it.superseded && it.deletedAt == null } != true
                    ) {
                        return@withTransaction false
                    }
                    val still = db.publicationOutboxDao().markCommitted(
                        id = item.id,
                        status = PublicationStatus.COMMITTED,
                        messageId = messageId,
                    )
                    if (still == 0) return@withTransaction false
                    // 直接用 DAO 而不是 sessionRepository.appendMessage：
                    // 后者内部会再开一次 withTransaction，与外层事务嵌套后
                    // 写入不随外层提交 —— 表现为 outbox 已标 COMMITTED 但消息没落库。
                    //
                    // ## seq / commitSeq 必须自己算，不能传 0
                    //
                    // 审查 P1-7：这里原本传 `seq = 0L`，注释写"交给 DAO 侧自增语义"。
                    // 但 `messageDao().upsert` 是 `@Insert(REPLACE)`，**没有自增语义**；
                    // 补 seq 的是 `SessionRepository.appendMessage`，而这里绕过了它。
                    //
                    // 结果：bot 消息 seq=0，而所有正常消息 seq>=1。
                    // 排序键是 `CASE WHEN commitSeq > 0 THEN commitSeq ELSE seq END`，
                    // seq=0 把它排到最前；`getRecentBySession` 是 DESC + LIMIT，
                    // 长会话里 bot 消息被挤出窗口 → 用户「消息丢了」。
                    val nextSeq = db.messageDao().getMaxSeq(sessionId) + 1
                    db.messageDao().upsert(
                        io.zer0.muse.data.session.MessageEntity(
                            id = messageId,
                            sessionId = sessionId,
                            role = MessageRole.ASSISTANT.name,
                            content = item.payloadRef,
                            reasoning = reasoningByItem.getOrNull(index)?.takeIf { it.isNotBlank() },
                            thinkingSignature = null,
                            thinkingEncryptedContent = null,
                            modelId = modelId,
                            createdAt = System.currentTimeMillis(),
                            seq = nextSeq,
                            commitSeq = nextSeq,
                            imageUrlsJson = imageUrlsByItem.getOrNull(index)?.takeIf { it.isNotEmpty() }?.let { urls ->
                                io.zer0.common.AppJson.encodeToString(sessionRepository.toPersistableImageUrls(messageId, urls))
                            } ?: "[]",
                            voiceUri = null,
                            voiceDurationMs = 0L,
                            favorite = false,
                            favoriteTag = null,
                            citationUrlsJson = citationsByItem.getOrNull(index)?.takeIf { it.isNotEmpty() }?.let {
                                io.zer0.common.AppJson.encodeToString(it)
                            } ?: "[]",
                            ragCitationsJson = io.zer0.common.AppJson.encodeToString(
                                io.zer0.muse.knowledge.integration.bindKnowledgeCitations(
                                    knowledgeCitationsByItem.getOrNull(index).orEmpty(),
                                    sessionId,
                                    messageId,
                                    item.payloadRef,
                                ),
                            ),
                            imageBase64Json = "[]",
                            mood = moodByItem.getOrNull(index)?.takeIf { it.isNotBlank() },
                            reasoningDurationMs = reasoningDurationMsByItem.getOrNull(index),
                            reasoningReceiptJson = reasoningReceiptJson,
                            parentMessageId = anchorMessageId,
                            variantGroupId = anchorMessageId?.takeIf { !session.isAgentSession }?.let {
                                delegationReceiptGroupId(
                                    messageId,
                                )
                            },
                        ),
                    )
                    true
                }
            }.onFailure {
                Logger.w("PublicationService", "发布 item 失败: ${item.id}", it)
            }.getOrDefault(false)

            if (ok) {
                committed++
                messageIds += messageId
            } else {
                failed++
            }
        }

        return Result(committed = committed, superseded = 0, failed = failed, messageIds = messageIds)
    }

    /**
     * 新输入到达时放弃未发布的旧批次。
     *
     * 已提交的条目不动 —— 用户看到的消息不能凭空消失。
     */
    suspend fun supersede(publicationId: String): Int = withContext(Dispatchers.IO) {
        repository.supersedePublication(publicationId)
    }

    /** 待发布的条目（诊断与恢复用）。 */
    suspend fun pendingItems(): List<PublicationOutboxEntity> = withContext(Dispatchers.IO) {
        repository.pendingPublications()
    }

    companion object {
        /** 审核事实天然是一条消息，不拆成多个 item。 */
        private const val FIRST_ITEM_INDEX = 0

        /**
         * 由发布键推导固定批次 id。
         *
         * 带前缀是为了让幂等批次与普通 `bot_say` 批次（随机 UUID）在库里一眼可分 ——
         * 排查"这条为什么重复/为什么没发"时能立刻看出它走的是哪条链路。
         */
        private fun publicationIdFor(publicationKey: String): String = "pk:" + publicationKey

        /**
         * 审核事实的稳定发布键。
         *
         * 组成：任务 + 轮次 + 任务版本。同一轮同一版本的审核只对应一条对外消息；
         * 换轮次或换版本就是另一件事，允许各自拥有自己的消息。
         */
        fun publicationKeyFor(taskId: String, runId: String, taskRevision: Int): String =
            "task=" + taskId + ":run=" + runId + ":rev=" + taskRevision

        fun failurePublicationKeyFor(eventId: String): String = "event=" + eventId + ":failure"
    }
}
