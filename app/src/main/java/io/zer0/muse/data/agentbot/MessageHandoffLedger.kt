package io.zer0.muse.data.agentbot

import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.MessageAttachmentPayload
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.knowledge.retrieval.KnowledgeDocumentSelection
import io.zer0.muse.ui.chat.FirstSendCheckpoint
import io.zer0.muse.ui.chat.FirstSendRecoveryPlan
import io.zer0.muse.ui.chat.planFirstSendRecovery
import io.zer0.muse.knowledge.retrieval.resolveReadAccess
import io.zer0.muse.rag.RagService
import io.zer0.muse.rag.SessionAttachmentService
import io.zer0.muse.ui.knowledge.resolveGuardedReaderPassage
import io.zer0.muse.tools.DelegationPermission
import io.zer0.muse.workspace.ImmediateWorkspaceRead
import io.zer0.muse.workspace.WorkspaceManager
import io.zer0.muse.workspace.WorkspaceSessionBindingStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.koin.core.context.GlobalContext

internal class MessageHandoffLedger(
    private val db: MuseDb,
    private val currentSpace: suspend () -> String,
) {
    private val events = db.botEventDao()
    private val messages = db.messageDao()

    suspend fun capture(scope: BotGoalScope, sessionId: String, messageId: String): MessageHandoffOrigin? {
        if (!scope.isCurrentStorage() || currentSpace() != scope.spaceId) return null
        val source = messages.getById(sessionId, messageId)?.takeIf { it.activeHandoffMessage() } ?: return null
        val owner = db.sessionDao().getById(sessionId)?.assistantId ?: return null
        if (!canRead(scope, sessionId, owner)) return null
        val materials = materialVersion(source, owner, scope) ?: return null
        if (!scope.isCurrentStorage() || currentSpace() != scope.spaceId) return null
        return MessageHandoffOrigin(
            owner,
            sessionId,
            messageId,
            source.handoffVersion(),
            scope.botId,
            scope.sessionId,
            scope.spaceId,
            materials,
        )
    }

    class Prepared(
        val origin: MessageHandoffOrigin,
        val binding: BotBindingEntity,
        val documents: Map<String, io.zer0.muse.data.knowledge.KnowledgeDocEntity>,
        private val permission: DelegationPermission,
        private val revision: Long,
    ) {
        fun current() = permission.current(origin.sourceAssistantId) &&
            revision == WorkspaceSessionBindingStore.scopeChanges.value
    }

    // 先完成文件与选段读取，提交事务只复核已读材料的归属、版本和权限。
    suspend fun prepare(origin: MessageHandoffOrigin, generation: Long): Prepared? {
        val scope = BotGoalScope(origin.targetAssistantId, origin.targetSessionId, origin.spaceId, generation)
        val revision = WorkspaceSessionBindingStore.scopeChanges.value
        val permission = DelegationPermission.capture(scope.botId)
        val binding = db.botBindingDao().getById(scope.botId) ?: return null
        val source = messages.getById(origin.sourceSessionId, origin.sourceMessageId) ?: return null
        if (!origin.matches(source, origin.sourceAssistantId)) return null
        val ids = KnowledgeDocumentSelection.ids(source.content)
        val docs = if (ids.isEmpty()) emptyMap() else db.knowledgeDocDao().getByIds(ids).associateBy { it.id }
        if (capture(scope, source.sessionId, source.id) != origin) return null
        return Prepared(origin, binding, docs, permission, revision).takeIf { it.current() }
    }

    suspend fun matchesPrepared(scope: BotGoalScope, origin: MessageHandoffOrigin, snapshot: Prepared): Boolean {
        if (snapshot.origin != origin || !snapshot.current() || !origin.targets(scope) || !scope.isCurrentStorage()) return false
        val row = messages.getById(origin.sourceSessionId, origin.sourceMessageId) ?: return false
        if (!origin.matches(row, origin.sourceAssistantId) || !canRead(scope, row.sessionId, origin.sourceAssistantId) ||
            db.botBindingDao().getById(scope.botId) != snapshot.binding
        ) return false
        val ids = KnowledgeDocumentSelection.ids(row.content)
        if (ids.isNotEmpty() && (ids.toSet() != snapshot.documents.keys ||
                db.knowledgeDocDao().getByIds(ids).associateBy { it.id } != snapshot.documents)
        ) return false
        return currentSpace() == scope.spaceId && snapshot.current()
    }

    private suspend fun canRead(scope: BotGoalScope, sessionId: String, owner: String): Boolean {
        val source = db.sessionDao().getById(sessionId) ?: return false
        val target = db.sessionDao().getById(scope.sessionId) ?: return false
        if (source.assistantId != owner || owner.isBlank() || source.deletedAt != null || source.archived ||
            source.externalA2aSession || source.isMiniPhone || target.assistantId != scope.botId ||
            target.deletedAt != null || target.archived || target.externalA2aSession || target.isMiniPhone || !target.isAgentSession
        ) {
            return false
        }
        if (source.isAgentSession && (sessionId != scope.sessionId || owner != scope.botId)) return false
        if (db.assistantDao().getById(owner)?.enabled != true || db.assistantDao().getById(scope.botId)?.enabled != true) return false
        val binding = db.botBindingDao().getById(scope.botId) ?: return false
        return binding.enabled && binding.assistantId == scope.botId
    }

    suspend fun request(id: String): StoredMessageHandoff? = events.getById(id)?.let(StoredMessageHandoff::read)

    // 输入事件、消息、交办记录须同时可验证。残缺的历史记录不能当成未发送。
    suspend fun hasFirstSendTrace(origin: MessageHandoffOrigin): Boolean =
        events.findByDedupeKey("input:${origin.requestId}") != null ||
            messages.getById(origin.targetSessionId, origin.requestId) != null || request(origin.requestId) != null

    // 会话先于交办存在。输入事件和交办记录由 commitAgentInput 同事务写入，才算接手方已接收。
    suspend fun firstSendRecovery(scope: BotGoalScope, origin: MessageHandoffOrigin): FirstSendRecoveryPlan {
        if (!origin.targets(scope) || !scope.isCurrentStorage() ||
            !db.sessionDao().isLocalAgentTarget(scope.botId, scope.sessionId) ||
            capture(scope, origin.sourceSessionId, origin.sourceMessageId) != origin
        ) return FirstSendRecoveryPlan.VerifyFirst
        val accepted = verified(scope, origin.requestId)
        if (accepted?.origin != origin && (accepted != null || hasFirstSendTrace(origin) ||
                events.getById(origin.requestId) != null || events.findByDedupeKey(origin.eventKey) != null ||
                events.findByDedupeKey(origin.taskKey) != null)
        ) return FirstSendRecoveryPlan.VerifyFirst
        return planFirstSendRecovery(
            FirstSendCheckpoint(origin.requestId, scope.sessionId, sessionCreated = true, firstSendReceipt = accepted?.origin?.eventKey),
            foundSessionId = origin.targetSessionId,
        )
    }

    suspend fun verified(scope: BotGoalScope, requestId: String): StoredMessageHandoff? {
        val saved = request(requestId) ?: return null
        val origin = saved.origin
        if (!origin.targets(scope) || !scope.isCurrentStorage()) return null
        if (!db.sessionDao().canReadAgentChatHistory(scope.botId, scope.sessionId)) return null
        val request = messages.getById(scope.sessionId, requestId) ?: return null
        if (!saved.matchesRequest(request) || !ownsInput(origin)) return null
        return saved.takeIf { capture(scope, origin.sourceSessionId, origin.sourceMessageId) == origin }
    }

    // 一旦已确认任务，旧生成请求不能越过停止或重试后重新发送。
    suspend fun canGenerate(origin: MessageHandoffOrigin): Boolean =
        request(origin.requestId)?.origin == origin && events.findByDedupeKey(origin.taskKey) == null

    private suspend fun ownsInput(origin: MessageHandoffOrigin): Boolean = events.findByDedupeKey("input:${origin.requestId}")?.let {
        it.kind == BotEventKind.USER_INPUT_RECEIVED && it.botId == origin.targetAssistantId &&
            it.originSessionId == origin.targetSessionId
    } == true

    suspend fun proposalOrigin(scope: BotGoalScope, proposal: MessageEntity): MessageHandoffOrigin? {
        val requestId = proposal.parentMessageId ?: return null
        if (!isHandoffRequest(requestId) || !proposal.activeHandoffMessage()) return null
        val saved = verified(scope, requestId) ?: return null
        val publications = db.publicationOutboxDao()
        if (publications.handoffReplyId(scope.botId, scope.sessionId, requestId) != proposal.id ||
            !publications.isPublishedGoalDraft(scope.botId, scope.sessionId, scope.spaceId, proposal.id)
        ) {
            return null
        }
        return saved.origin
    }

    private fun attachmentPermissions(): Flow<Unit> {
        val services = GlobalContext.getOrNull()
        val attachments = services?.getOrNull<SessionAttachmentService>()?.attachmentsFlow ?: flowOf(emptyList())
        val enabled = services?.getOrNull<io.zer0.muse.data.SettingsRepository>()?.ragConfigFlow
            ?.map { it.sessionAttachmentEnabled }?.distinctUntilChanged() ?: flowOf(false)
        return combine(WorkspaceSessionBindingStore.scopeChanges, attachments, enabled) { _, _, _ -> Unit }
    }

    fun previewChanges(): Flow<Unit> = db.invalidationTracker.createFlow(
        "messages", "sessions", "bot_bindings", "assistants", "knowledge_docs", "knowledge_bases",
        "knowledge_v2_docs", "knowledge_v2_revisions", "knowledge_v2_dataset_epoch",
    ).combine(ProcessWriteGate.restoreChanges) { _, _ -> Unit }
        .combine(DelegationPermission.changesFlow) { _, _ -> Unit }
        .combine(attachmentPermissions()) { _, _ -> Unit }

    fun observe(sessionId: String): Flow<Map<String, List<HandoffDestination>>> = db.invalidationTracker.createFlow(
        "bot_events", "messages", "sessions", "bot_tasks", "bot_task_runs",
        "bot_publications", "bot_bindings", "assistants", "knowledge_docs", "knowledge_bases",
        "knowledge_v2_docs", "knowledge_v2_revisions", "knowledge_v2_dataset_epoch",
    ).combine(ProcessWriteGate.restoreChanges) { _, _ -> Unit }
        .combine(BotLiveFeatures.permissionChanges) { _, _ -> Unit }
        .combine(attachmentPermissions()) { _, _ ->
            val generation = ProcessWriteGate.generation
            if (sessionId.isBlank() || ProcessWriteGate.restoring) return@combine emptyMap()
            val links = events.handoffRequests(handoffPrefix(sessionId) + "*").mapNotNull { event ->
                val saved = StoredMessageHandoff.read(event) ?: return@mapNotNull null
                if (saved.origin.sourceSessionId != sessionId) return@mapNotNull null
                destination(saved.origin, generation)
            }
            if (ProcessWriteGate.restoring || generation != ProcessWriteGate.generation) {
                emptyMap()
            } else {
                links.groupBy { it.origin.sourceMessageId }
            }
        }.distinctUntilChanged().catch { error ->
            Logger.w("MessageHandoff", "Could not check handoff destinations", error)
            emit(emptyMap())
        }.flowOn(Dispatchers.IO)

    suspend fun destination(origin: MessageHandoffOrigin, generation: Long): HandoffDestination? {
        val scope = BotGoalScope(origin.targetAssistantId, origin.targetSessionId, origin.spaceId, generation)
        if (verified(scope, origin.requestId)?.origin != origin) return null
        val assistant = db.assistantDao().getById(scope.botId)?.takeIf { it.enabled } ?: return null
        val proposalId = db.publicationOutboxDao().handoffReplyId(scope.botId, scope.sessionId, origin.requestId)
        val link = events.findByDedupeKey(origin.taskKey)
        val task = if (link == null) {
            null
        } else {
            if (link.kind != BotEventKind.HANDOFF_TASK || link.botId != scope.botId ||
                link.originSessionId != scope.sessionId || link.payloadRef != proposalId
            ) {
                return null
            }
            var task = db.botTaskDao().getById(link.taskId) ?: return null
            val seen = mutableSetOf<String>()
            while (true) {
                if (!seen.add(task.taskId)) return null
                val next = events.findByDedupeKey(BotGoalPlanStore.repeatKey(task.taskId)) ?: break
                if (next.kind != BotEventKind.GOAL_PLAN_RECEIPT || next.botId != scope.botId ||
                    next.taskId != task.taskId || next.originSessionId != scope.sessionId
                ) {
                    return null
                }
                task = db.botTaskDao().getById(next.payloadRef) ?: return null
            }
            val store = BotGoalPlanStore(db, this)
            val binding = store.readBinding(task) ?: return null
            if (binding.source?.handoff != origin || binding.accepted.plan.sourceMessageId != proposalId ||
                task.originSessionId != scope.sessionId || task.botId != scope.botId || task.executionSpaceId() != scope.spaceId
            ) {
                return null
            }
            val confirmation = messages.getById(scope.sessionId, task.requestMessageId) ?: return null
            if (!confirmation.activeHandoffMessage() || confirmation.role != "USER" ||
                Hashing.sha256Hex(confirmation.content) != binding.userMessageDigest
            ) {
                return null
            }
            if (store.currentAccepted(task) == null) return null
            task
        }
        val run = task?.let { db.taskRunDao().latestByTask(it.taskId) }
        if (run != null && (run.taskRevision != task.revision || run.taskId != task.taskId)) return null
        if (!scope.isCurrentStorage() || currentSpace() != scope.spaceId) return null
        val target = HandoffDestination(
            origin, assistant.name, proposalId, task?.taskId, task?.revision, run?.runId, task?.status, generation,
        )
        val receipt = if (task != null && run != null && task.status == BotTaskStatus.SUCCEEDED) {
            approvedReceipt(target, task, run)
        } else null
        if (task != null && (db.botTaskDao().getById(task.taskId) != task ||
                db.taskRunDao().latestByTask(task.taskId) != run || !BotLiveFeatures.enabled(scope.botId))
        ) return null
        if (currentSpace() != scope.spaceId || !scope.isCurrentStorage()) return null
        return target.copy(approvedReceiptId = receipt)
    }

    private suspend fun approvedReceipt(target: HandoffDestination, task: BotTaskEntity, run: TaskRunEntity): String? {
        val review = events.latestOfKind(task.taskId, run.runId, BotEventKind.REVIEW_READY) ?: return null
        if (review.botId != task.botId || review.originSessionId != task.originSessionId) return null
        val decision = ReviewDecision.decode(review.payloadRef) ?: return null
        if (!target.permitsResult(task, run, decision)) return null
        val publication = db.publicationOutboxDao().listByPublication("pk:${decision.publicationKey}").singleOrNull() ?: return null
        if (publication.status != PublicationStatus.COMMITTED || publication.originSessionId != task.originSessionId ||
            publication.botId != task.botId || publication.taskRevision != task.revision
        ) return null
        val receipt = messages.getById(task.originSessionId, publication.messageId) ?: return null
        return receipt.id.takeIf {
            receipt.activeHandoffMessage() && receipt.role == "ASSISTANT" && receipt.parentMessageId == task.requestMessageId
        }
    }

    private suspend fun materialVersion(source: MessageEntity, owner: String, scope: BotGoalScope): String? {
        val revision = WorkspaceSessionBindingStore.scopeChanges.value
        val attachments = MessageAttachmentPayload.decode(source.attachmentsJson).attachments
        val ids = KnowledgeDocumentSelection.ids(source.content).distinct()
        if (attachments.isEmpty() && ids.isEmpty()) return goalLedgerKey("no-materials")
        val services = GlobalContext.getOrNull() ?: return null
        val digests = mutableListOf<String>()
        if (ids.isNotEmpty()) {
            val assistants = services.getOrNull<AssistantRepository>() ?: return null
            val rag = services.getOrNull<RagService>() ?: return null
            val attachmentAccess = services.getOrNull<SessionAttachmentService>()
            val passages = KnowledgeDocumentSelection.passages(source.content)
            for ((bot, session) in setOf(owner to source.sessionId, scope.botId to scope.sessionId)) {
                val assistant = assistants.getById(bot)?.takeIf { it.enabled } ?: return null
                val granted = attachmentAccess?.authorizedAttachmentDocIds(session).orEmpty()
                val access = rag.resolveReadAccess(assistant, assistants, granted)
                val selected = rag.resolveSelectedKnowledge(access, ids)
                if (!selected.docIds.orEmpty().containsAll(ids)) return null
                for (passage in passages) {
                    val context = services.getOrNull<android.content.Context>() ?: return null
                    if (resolveGuardedReaderPassage(db, context, passage, selected) == null) return null
                }
            }
            val docs = db.knowledgeDocDao().getByIds(ids).associateBy { it.id }
            for (id in ids) {
                val doc = docs[id] ?: return null
                digests += goalLedgerKey(id, doc.updatedAt.toString(), doc.contentHash.orEmpty(), Hashing.sha256Hex(doc.content))
            }
        }
        if (attachments.isNotEmpty()) {
            val workspace = services.getOrNull<WorkspaceManager>() ?: return null
            val from = workspace.sessionMountIds(source.sessionId)
            val to = workspace.sessionMountIds(scope.sessionId)
            val readContext = if (db.inTransaction()) ImmediateWorkspaceRead() else kotlin.coroutines.EmptyCoroutineContext
            val files = withContext(readContext) {
                attachments.map { attachment ->
                    val path = attachment.workspacePath?.takeIf(String::isNotBlank) ?: return@withContext null
                    val digest = workspace.handoffDigest(path, from) ?: return@withContext null
                    if (workspace.handoffDigest(path, to) != digest) return@withContext null
                    goalLedgerKey(attachment.id, digest)
                }
            } ?: return null
            digests += files
        }
        if (revision != WorkspaceSessionBindingStore.scopeChanges.value) return null
        return goalLedgerKey(*digests.toTypedArray())
    }
}

// 工作区返回的相对路径不能按进程工作目录读取，必须在原会话授权范围内取字节。
internal suspend fun WorkspaceManager.handoffDigest(path: String, scope: Set<String>?): String? =
    withContext(Dispatchers.IO) { readBytes(path, scope)?.let(Hashing::sha256Hex) }

private const val HANDOFF_EXCERPT_LIMIT = 280

/** 交办预览卡里实际给用户看的内容：交给谁、哪台电脑、哪个目录、哪段文本和哪些附件。 */
internal data class MessageHandoffPreview(
    val targetAssistantId: String,
    val targetAssistantName: String,
    val computerName: String?,
    val directory: String?,
    val excerpt: String,
    val attachments: List<String>,
    val editedText: String,
)

/** 正文之外的历史默认不附：预览只取来源消息本身的正文与显式选中的附件。 */
internal fun messageHandoffPreview(
    origin: MessageHandoffOrigin,
    assistantName: String,
    computerName: String?,
    directory: String?,
    sourceBody: String,
    attachments: List<String>,
): MessageHandoffPreview {
    val body = sourceBody.trim()
    return MessageHandoffPreview(
        targetAssistantId = origin.targetAssistantId,
        targetAssistantName = assistantName,
        computerName = computerName?.takeIf(String::isNotBlank),
        directory = directory?.takeIf(String::isNotBlank),
        excerpt = body.take(HANDOFF_EXCERPT_LIMIT),
        attachments = attachments.filter(String::isNotBlank),
        editedText = body,
    )
}

/** 用户可在预览卡里改后的正文；历史仍然不随行。 */
internal fun MessageHandoffPreview.withEditedText(text: String): MessageHandoffPreview = copy(editedText = text.trim())

/** 确认后实际发出的文本：只有改过的正文和列出的附件，不带来源会话的其他消息。 */
internal fun MessageHandoffPreview.requestText(): String? {
    val body = editedText.trim().takeIf(String::isNotBlank) ?: return null
    if (attachments.isEmpty()) return body
    return body + "\n" + attachments.joinToString("\n") { "- $it" }
}


