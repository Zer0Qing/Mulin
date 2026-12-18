package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.room.withTransaction
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

internal class BotLiveProgressDelivery(
    private val context: Context,
    private val db: MuseDb,
    private val ledger: BotLiveLedger,
    private val settings: SettingsRepository,
    private val progressEnabled: (String) -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val dao = db.botLiveLedgerDao()
    private val visibility = BotLiveProgressVisibility()
    private val notifications = BotLiveProgressNotifications(context, visibility)
    private val drainMutex = Mutex()

    fun enterPage(page: BotLiveProgressPage): AutoCloseable = visibility.enter(page)

    fun observePending(page: BotLiveProgressPage): Flow<List<BotLiveProgressEvent>> =
        ledger.observePendingProgress(page.botId, page.originSessionId, page.spaceId, page.generation)

    fun observeMessages(page: BotLiveProgressPage): Flow<List<MessageEntity>> =
        db.invalidationTracker.createFlow("messages", "bot_live_progress", "sessions", "bot_bindings")
            .combine(settings.currentSpaceIdFlow) { _, spaceId -> spaceId }
            .map { currentSpace ->
                if (currentSpace != page.spaceId) return@map emptyList()
                db.withTransaction {
                    if (!pageIsCurrent(page)) return@withTransaction emptyList()
                    val delivered = ledger.deliveredProgressMessageIds(page.botId, page.originSessionId)
                    db.messageDao().getRecentBySession(page.originSessionId, OBSERVE_LIMIT).asReversed()
                        .filter { message -> message.id in delivered }
                }
            }.distinctUntilChanged()

    /** Only move the unread cursor once the page has displayed the current end of this conversation. */
    suspend fun markReadThrough(page: BotLiveProgressPage, displayedLastMessageId: String): Boolean = db.withTransaction {
        if (!visibility.isVisible(page) || !pageIsCurrent(page)) return@withTransaction false
        val delivered = ledger.deliveredProgressMessageIds(page.botId, page.originSessionId)
        if (delivered.isEmpty()) return@withTransaction false
        val messages = db.messageDao()
        if (messages.getRecentBySession(page.originSessionId, 1).singleOrNull()?.id != displayedLastMessageId) {
            return@withTransaction false
        }
        val count = messages.countBySession(page.originSessionId)
        if (!visibility.isVisible(page) || !pageIsCurrent(page)) return@withTransaction false
        db.sessionDao().updateLastReadMessage(page.originSessionId, displayedLastMessageId, count)
        check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == page.generation) {
            "Storage changed while marking a progress message read"
        }
        true
    }

    suspend fun readModelHistory(
        botId: String,
        originSessionId: String,
        limit: Int,
        read: suspend (Int) -> List<UIMessage>,
    ): List<UIMessage> = db.withTransaction {
        val generation = ProcessWriteGate.generation
        if (ProcessWriteGate.restoring) return@withTransaction emptyList()
        val excluded = ledger.deliveredProgressMessageIds(botId, originSessionId)
        val readLimit = limit.toLong().plus(excluded.size).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val history = read(readLimit)
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withTransaction emptyList()
        history.filterNot { it.id.toString() in excluded }.takeLast(limit)
    }

    fun observeWakeups(): Flow<Unit> = combine(
        db.invalidationTracker.createFlow("bot_live_progress", "bot_live_tasks"),
        settings.currentSpaceIdFlow,
    ) { _, _ -> Unit }

    suspend fun drain() = drainMutex.withLock {
        if (ProcessWriteGate.restoring) return@withLock
        val generation = ProcessWriteGate.generation
        val spaceId = settings.currentSpaceIdFlow.first()
        for (session in db.sessionDao().observeAgentSessions().first()) {
            val botId = session.assistantId
            if (session.archived || session.isMiniPhone || !progressEnabled(botId)) continue
            val page = BotLiveProgressPage(botId, session.id, spaceId, generation)
            val pending = observePending(page).first()
            for ((taskId, events) in pending.groupBy(BotLiveProgressEvent::taskId)) {
                var remaining = events
                while (remaining.isNotEmpty()) {
                    val consumed = seal(page, taskId, remaining)
                    if (consumed.isEmpty()) break
                    for (event in remaining) {
                        if (event.eventId !in consumed || BotLiveProgressPolicy.notice(event.kind) == null) continue
                        val notice = findNotice(event.eventId)
                        if (notice != null) post(notice)
                    }
                    remaining = remaining.filterNot { it.eventId in consumed }
                }
            }
            for (state in ledger.observeTasks(botId, session.id, spaceId, generation).first()) {
                if (!fresh(state.updatedAt, NOTICE_SEND_AGE_MS)) continue
                val binding = state.binding
                val latest = ledger.latestProgress(binding)
                val reviewed = db.botEventDao().latestOfKind(
                    binding.taskId,
                    binding.runId,
                    if (state.phase == BotLivePhase.FINISHED) BotEventKind.TASK_PUBLICATION_READY else BotEventKind.REVIEW_READY,
                )
                val notice = reviewed?.let { reviewNotice(it) } ?: latest?.let { progressNotice(it) }
                if (notice != null) post(notice)
            }
        }
    }

    private suspend fun seal(page: BotLiveProgressPage, taskId: String, pending: List<BotLiveProgressEvent>): Set<String> =
        db.withTransaction {
            val state = currentState(taskId) ?: return@withTransaction emptySet()
            if (!page.owns(state.binding) || !progressEnabled(page.botId)) return@withTransaction emptySet()
            val batch = BotLiveProgressPolicy.next(pending, state, now()) ?: return@withTransaction emptySet()
            if (dao.nextProgress(taskId) != batch.events.first()) return@withTransaction emptySet()
            if (batch.events.any { dao.progress(it.eventId) != it }) return@withTransaction emptySet()

            val activeSource = hasActiveSource(state.binding)
            val transcriptEvent = batch.message?.takeUnless {
                !activeSource || coveredByReviewedMessage(state, it)
            }
            val advanced = mutableSetOf<String>()
            for (event in batch.events) {
                if (event == transcriptEvent) {
                    val committed = ledger.deliverProgress(event) { stored ->
                        writeMessage(state.binding, stored)
                    }
                    check(committed) { "Progress origin changed before committing its message" }
                } else {
                    // Folded and display-only checkpoints advance the same durable cursor.
                    check(dao.markProgressDelivered(event.eventId, now()) == 1)
                }
                advanced += event.eventId
            }
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == page.generation) {
                "Storage changed during progress delivery"
            }
            advanced
        }

    private suspend fun writeMessage(binding: BotLiveBinding, event: BotLiveProgressEvent): String {
        val messages = db.messageDao()
        val previous = messages.getByMessageId(event.messageId)
        if (previous != null) {
            check(previous.sessionId == binding.originSessionId) { "Progress message ID belongs to another conversation" }
            return previous.id
        }
        val text = context.getString(checkNotNull(BotLiveProgressPolicy.message(event)))
        val next = messages.getMaxSeq(binding.originSessionId) + 1
        messages.upsert(
            MessageEntity(
                id = event.messageId,
                sessionId = binding.originSessionId,
                role = MessageRole.ASSISTANT.name,
                content = text,
                contentLength = text.length,
                createdAt = now(),
                seq = next,
                commitSeq = next,
                replyToMessageId = binding.requestMessageId,
            ),
        )
        return event.messageId
    }

    suspend fun isNativeTask(taskId: String): Boolean = db.botTaskDao().getById(taskId)?.nativeLive == true

    suspend fun ownsNativeFailure(event: BotEventEntity): Boolean {
        val state = currentState(event.taskId) ?: return false
        if (!state.matches(event)) return false
        val latest = ledger.latestProgress(state.binding) ?: return false
        return BotLiveProgressPolicy.isCurrent(latest, state) &&
            latest.kind in setOf(BotLiveProgressKind.FAILED, BotLiveProgressKind.UNKNOWN) &&
            (
                progressEnabled(state.binding.botId) ||
                    db.messageDao().getById(state.binding.originSessionId, latest.messageId) != null
                )
    }

    suspend fun allowsNativePublication(event: BotEventEntity): Boolean {
        val state = currentState(event.taskId) ?: return false
        if (!state.matches(event) || state.revoked || state.hasPendingControl) return false
        return when (event.kind) {
            BotEventKind.REVIEW_READY -> decisionIsCurrent(event, state)
            BotEventKind.TASK_PUBLICATION_READY -> {
                val task = db.botTaskDao().getById(event.taskId) ?: return false
                approvedResult(event, state) && ledger.ownsPublishedRun(task, event.runId)
            }
            BotEventKind.TASK_FAILED -> state.phase.terminal
            else -> false
        }
    }

    suspend fun <T> sealNativePublication(event: BotEventEntity, publish: suspend () -> T): T? = db.withTransaction {
        val generation = ProcessWriteGate.generation
        if (!allowsNativePublication(event)) return@withTransaction null
        val result = publish()
        check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation) {
            "Storage changed during live task publication"
        }
        result
    }

    suspend fun notifyPublished(event: BotEventEntity): Boolean {
        val notice = reviewNotice(event) ?: return false
        post(notice)
        return true
    }

    suspend fun resolveNotification(originSessionId: String, eventId: String): BotLiveBinding? {
        if (!isStableId(eventId)) return null
        return findNotice(eventId)?.takeIf {
            it.binding.originSessionId == originSessionId && fresh(it.createdAt, NOTICE_LINK_AGE_MS) &&
                !ProcessWriteGate.restoring && it.binding.generation == ProcessWriteGate.generation &&
                progressEnabled(it.binding.botId)
        }?.binding
    }

    private suspend fun findNotice(eventId: String): BotLiveProgressNotice? = db.withTransaction {
        val progress = dao.progress(eventId)
        if (progress != null) return@withTransaction progressNotice(progress)
        val reviewed = db.botEventDao().getById(eventId) ?: return@withTransaction null
        reviewNotice(reviewed)
    }

    private suspend fun post(notice: BotLiveProgressNotice) = withContext(Dispatchers.IO) {
        if (!fresh(notice.createdAt, NOTICE_SEND_AGE_MS)) return@withContext
        val policy = settings.notificationPolicyFlow.first()
        db.withTransaction {
            if (findNotice(notice.eventId) != notice) return@withTransaction
            notifications.post(notice, policy) { progressEnabled(notice.binding.botId) }
        }
    }

    private suspend fun progressNotice(event: BotLiveProgressEvent): BotLiveProgressNotice? {
        val text = BotLiveProgressPolicy.notice(event.kind) ?: return null
        val state = currentState(event.taskId) ?: return null
        val binding = state.binding
        if (!progressEnabled(binding.botId) || state.revoked || state.hasPendingControl || !hasActiveSource(binding) ||
            !BotLiveProgressPolicy.isCurrent(event, state) || event.deliveredAt == null ||
            db.messageDao().getById(binding.originSessionId, event.messageId)?.let { !it.superseded && it.deletedAt == null } != true
        ) {
            return null
        }
        return BotLiveProgressNotice(event.eventId, binding, text, event.createdAt, event.terminalOutcome())
    }

    private suspend fun hasActiveSource(binding: BotLiveBinding): Boolean =
        db.messageDao().getById(binding.originSessionId, binding.requestMessageId)?.let {
            !it.superseded && it.deletedAt == null && it.role == MessageRole.USER.name
        } == true

    private suspend fun reviewNotice(event: BotEventEntity): BotLiveProgressNotice? {
        val state = currentState(event.taskId) ?: return null
        val binding = state.binding
        if (!state.matches(event) || state.revoked || state.hasPendingControl ||
            !progressEnabled(binding.botId) || !hasActiveSource(binding)
        ) return null
        val key = PublicationService.publicationKeyFor(binding.taskId, binding.runId, binding.revision)
        val (publicationKey, text) = when (event.kind) {
            BotEventKind.TASK_PUBLICATION_READY -> {
                val latest = ledger.latestProgress(binding) ?: return null
                if (latest.kind != BotLiveProgressKind.COMPLETED || !BotLiveProgressPolicy.isCurrent(latest, state) ||
                    !approvedResult(event, state)
                ) {
                    return null
                }
                key to R.string.bot_live_progress_notice_result
            }
            BotEventKind.REVIEW_READY -> {
                if (!decisionIsCurrent(event, state)) return null
                "decision:$key" to R.string.bot_live_progress_notice_action
            }
            else -> return null
        }
        if (db.botEventDao().latestOfKind(binding.taskId, binding.runId, event.kind)?.eventId != event.eventId ||
            !committedPublication(binding, publicationKey)
        ) {
            return null
        }
        val outcome = BotTaskReceiptOutcome.DONE.takeIf { event.kind == BotEventKind.TASK_PUBLICATION_READY }
        return BotLiveProgressNotice(event.eventId, binding, text, event.createdAt, outcome)
    }

    private suspend fun decisionIsCurrent(event: BotEventEntity, state: BotLiveState): Boolean =
        event.kind == BotEventKind.REVIEW_READY && state.matches(event) && !state.revoked &&
            !state.hasPendingControl && !state.phase.terminal && state.reviewStateVersion == state.stateVersion &&
            db.botTaskDao().getById(event.taskId)?.status == BotTaskStatus.NEEDS_USER &&
            db.botEventDao().latestOfKind(event.taskId, event.runId, event.kind)?.eventId == event.eventId &&
            reviewMatches(event, state) {
                it.disposition == ReviewDisposition.NEEDS_USER && !it.publicationAllowed &&
                    it.finalState == BotTaskStatus.NEEDS_USER
            }

    private fun approvedResult(event: BotEventEntity, state: BotLiveState): Boolean =
        event.kind == BotEventKind.TASK_PUBLICATION_READY && state.matches(event) &&
            reviewMatches(event, state) {
                it.disposition == ReviewDisposition.ACCEPT && it.publicationAllowed
            }

    private fun reviewMatches(event: BotEventEntity, state: BotLiveState, checkDecision: (ReviewDecision) -> Boolean): Boolean {
        val binding = state.binding
        val key = PublicationService.publicationKeyFor(binding.taskId, binding.runId, binding.revision)
        val decision = ReviewDecision.decode(event.payloadRef) ?: return false
        return decision.taskRevision == binding.revision && decision.publicationKey == key && checkDecision(decision)
    }

    private suspend fun coveredByReviewedMessage(state: BotLiveState, event: BotLiveProgressEvent): Boolean {
        val binding = state.binding
        val outcome = event.terminalOutcome()
        if (outcome != null && binding.runId.isNotBlank()) {
            val identity = BotTaskReceiptIdentity(binding.botId, binding.originSessionId, binding.taskId, binding.runId)
            if (db.previousOriginReceipt(identity, binding.revision, outcome) != null) return true
        }
        return when (event.kind) {
            BotLiveProgressKind.COMPLETED ->
                db.botEventDao().latestOfKind(event.taskId, event.runId, BotEventKind.TASK_PUBLICATION_READY)
                    ?.let { approvedResult(it, state) } == true
            BotLiveProgressKind.NEEDS_USER ->
                db.botEventDao().latestOfKind(event.taskId, event.runId, BotEventKind.REVIEW_READY)
                    ?.let { decisionIsCurrent(it, state) } == true
            else -> false
        }
    }

    private suspend fun committedPublication(binding: BotLiveBinding, key: String): Boolean =
        db.publicationOutboxDao().listByPublication("pk:$key").any { item ->
            item.status == PublicationStatus.COMMITTED && item.botId == binding.botId &&
                item.originSessionId == binding.originSessionId &&
                db.messageDao().getById(binding.originSessionId, item.messageId)?.let { !it.superseded && it.deletedAt == null } == true
        }

    private suspend fun currentState(taskId: String): BotLiveState? = ledger.get(taskId)?.takeIf { it.processId == ledger.claimProcessId }

    private suspend fun pageIsCurrent(page: BotLiveProgressPage): Boolean =
        !ProcessWriteGate.restoring && page.generation == ProcessWriteGate.generation &&
            page.spaceId == settings.currentSpaceIdFlow.first() &&
            db.sessionDao().getById(page.originSessionId)?.let { !it.archived && !it.isMiniPhone } == true &&
            db.sessionDao().canReadAgentChatHistory(page.botId, page.originSessionId)

    private fun BotLiveState.matches(event: BotEventEntity): Boolean = event.taskId == binding.taskId && event.botId == binding.botId &&
        event.originSessionId == binding.originSessionId && event.runId == binding.runId && event.runId.isNotBlank()

    private fun fresh(timestamp: Long, maxAge: Long): Boolean = now() - timestamp in 0..maxAge

    private fun isStableId(id: String): Boolean =
        id.length == 36 && runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)

    private companion object {
        const val OBSERVE_LIMIT = 120
        const val NOTICE_SEND_AGE_MS = 5 * 60_000L
        const val NOTICE_LINK_AGE_MS = 24 * 60 * 60_000L
    }
}
