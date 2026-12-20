package io.zer0.muse.data.session

import android.content.Context
import io.zer0.common.VerificationPrivacy
import androidx.room.withTransaction
import androidx.datastore.preferences.core.edit
import io.zer0.ai.core.CallReceipt
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.RagCitation
import io.zer0.ai.core.StoredMessageKey
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.ErrorMessage
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AssistantReaction
import io.zer0.muse.data.agentbot.BotAnnotationService
import io.zer0.muse.data.agentdm.recordLocalUserDelivery
import io.zer0.muse.data.assistant.ProactiveDeliveryChannel
import io.zer0.muse.data.audit.AuditLogger
import io.zer0.muse.data.chat.ChatMessageAddress
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.data.chat.delegationReceiptAnchor
import io.zer0.muse.data.chat.orderConversationMessages
import io.zer0.muse.data.chat.pendingChatMessageAddresses
import io.zer0.muse.data.chat.planChatMessageDeletion
import io.zer0.muse.data.chat.rewrite.ConversationEventDraft
import io.zer0.muse.data.chat.rewrite.ConversationEventType
import io.zer0.muse.data.chat.rewrite.ConversationProjector
import io.zer0.muse.data.chat.rewrite.ConversationRebuildFlagStore
import io.zer0.muse.data.chat.rewrite.MessageCommitRequest
import io.zer0.muse.data.chat.rewrite.MessageCommitResult
import io.zer0.muse.data.schedule.PendingMessage
import io.zer0.muse.data.schedule.PendingMessageManager
import io.zer0.muse.data.schedule.ScheduledMessageDelivery
import io.zer0.muse.session.TurnPhase
import io.zer0.muse.tools.DelegationOrigin
import io.zer0.muse.tools.SessionPermissionStore
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.transformer.MoodSkinParser
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.widget.MuseWidgetRefresher
import io.zer0.muse.data.museSettingsDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.coroutines.flow.combine
import kotlin.uuid.Uuid

/**
 * 会话仓库:封装 SessionDao + MessageDao,提供领域模型 API。
 *
 * - 会话列表 / 创建 / 删除 / 切换
 * - 消息持久化(发送时写库,流式增量更新 assistant,编辑/重生成截断)
 * - [MessageEntity] ↔ [UIMessage] 双向转换
 *
 * H-SESS1: 跨表操作(messages + messages_fts + sessions)统一用 [database.withTransaction]
 * 包裹,保证崩溃后数据一致;[database] 由 Koin 注入(见 AppKoinModule)。
 *
 * ── i18n 改造示范(v1.90 收口,已完成 5 处)──────────────────────────────
 * 本类作为 i18n 架构骨架的示范改造点,展示如何把硬编码日志 / catch 消息替换为
 * [ErrorMessage] 子类。示范改造点 1..5 已全部落地(见各 `// i18n 示范改造点 N` 标注),
 * 后续其余待迁移点可按本模式逐步推进:
 *   1. catch / resultOf.onError 中:用 `Logger.w(TAG, ErrorMessage.X.toLogString(), t)`
 *      替换裸中英文消息([toLogString] 输出 [code] + 英文兜底,可日志可埋点)
 *   2. 上抛给 UI 的错误:返回 `io.zer0.common.Result.Error` 包裹 [ErrorMessage]
 *   3. UI 层用 [io.zer0.muse.ui.toLocalizedString] 翻译为当前 locale 字符串
 * ──────────────────────────────────────────────────────────────────────
 */
class SessionRepository(
    private val sessionDao: SessionDao,
    private val messageDao: MessageDao,
    private val database: MuseDb,
    private val context: Context,
    private val messageImageStore: MessageImageStore,
    /** v1.135-A: 视觉辅助缓存清理(会话删除时清理 sidecar)。 */
    private val visionCache: io.zer0.muse.vision.VisionCache? = null,
    /** P3: 会话权限模式清理(会话删除时清理持久化设置)。 */
    private val sessionPermissionStore: SessionPermissionStore? = null,
    /** P2-4: 审计日志记录器(会话删除等用户操作)。 */
    private val auditLogger: AuditLogger? = null,
    /**
     * 会话删除后的记忆侧清理(摘要/检查点/事实)。
     *
     * 放在仓库层而不是 controller:SessionManageTools、
     * RecentlyDeletedScreen、A2aHandler 都直接调本类的删除方法,下沉到这里所有入口自动覆盖。
     * null 时跳过(单测/无 DI 环境)。
     */
    private val sessionMemoryCleanup: io.zer0.muse.data.memory.SessionMemoryCleanup? = null,
    /**
     * 文件夹冗余计数的维护者。
     *
     * `folders.sessionCount` 是双写字段：移动会话时由 [FolderRepository] 增减，
     * 删除会话时也必须递减，否则计数会漂移（往文件夹加一个再删掉会变成 -1）。
     * null 时跳过（单测/无 DI 环境）。
     */
    private val folderDao: FolderDao? = null,
    /**
     * 删除/编辑消息后同步失效摘要检查点。null = 未装配（单测/无记忆环境）。
     *
     * 检查点在独立的 MemoryDb，无法与 MuseDb 共用一个 SQLite 事务；实现方在消息事务
     * 提交后立即执行，确保"历史已改"与"摘要不可用"在同一次调用里先后落地。
     */
    private val contextCheckpointInvalidator: io.zer0.muse.data.memory.ContextCheckpointInvalidator? = null,
    private val pendingMessages: PendingMessageManager? = null,
) {

    internal val taskNotes = TaskNotes(database)
    private val json = AppJson
    private val messageFtsDao: MessageFtsDao get() = database.messageFtsDao()
    private val regeneratedReplyRecoveryLock = Mutex()

    @Volatile
    internal var startupChatRecovery: kotlinx.coroutines.Job? = null

    @Volatile private var regeneratedReplyRecoveryFinished = false
    private val urlListSerializer = ListSerializer(String.serializer())

    /** v1.133: RAG 引用列表序列化器(持久化到 messages.ragCitationsJson)。 */
    private val ragCitationListSerializer = ListSerializer(RagCitation.serializer())

    /**
     * v2.0: Room 单例在备份恢复后可能短暂保留已关闭的 SQLite 连接。
     * 只对明确的 closed 错误做一次重开重试,避免普通数据库错误被重复执行;
     * 重试前通过 openHelper.writableDatabase 触发同一 Room 实例重新打开。
     */
    private suspend fun <T> withDatabaseRecovery(operation: String, block: suspend () -> T): T {
        try {
            return block()
        } catch (e: Exception) {
            if (!isClosedDatabaseError(e)) throw e
            Logger.w(TAG, "$operation 遇到已关闭数据库连接,尝试重开后重试", e)
            withContext(Dispatchers.IO) { database.openHelper.writableDatabase }
            delay(50L)
            return block()
        }
    }

    private fun isClosedDatabaseError(error: Throwable): Boolean {
        val message = generateSequence(error) { it.cause }
            .joinToString(" ") { it.message.orEmpty() }
            .lowercase()
        return "connection is closed" in message ||
            "database is closed" in message ||
            "database not open" in message ||
            "cannot perform this operation because there is no current transaction" in message
    }

    /** 防止启动自愈与用户首次搜索并行重建同一张 FTS 表。 */
    private val ftsEnsureGuard = java.util.concurrent.atomic.AtomicBoolean(false)

    companion object {
        private const val TAG = "SessionRepo"

        /** H-SESS3: observeBySession 默认加载条数,与分页加载配合避免 OOM。 */
        private const val OBSERVE_LIMIT = 200

        /** 会话预览(lastMessagePreview)最大长度。 */
        private const val MESSAGE_PREVIEW_LENGTH = 50

        /** 首条 user 消息自动命名时取内容前缀长度。 */
        private const val AUTO_TITLE_LENGTH = 20

        /** 搜索片段匹配位置前后保留字数。 */
        private const val SNIPPET_RADIUS = 30

        /** 搜索片段无匹配时回退取前缀长度。 */
        private const val SNIPPET_FALLBACK_LENGTH = 60

        /** C-23: FTS 内容一致性抽查条数。 */
        private const val FTS_SAMPLE_COUNT = 10

        /**
         * A9: 悬挂 turn 收敛的保守窗口(毫秒)。
         *
         * 只有 `startedAt` 早于启动时刻这个窗口的 open turn 才判定为上一个进程遗留。取 15 分钟:
         * 一次生成里单条视频工具就能占数分钟,多轮工具 + 审批等待超过 10 分钟并不罕见,窗口再短
         * 就有误杀正在进行的 turn 的风险。不允许设为 0 —— 那会把本进程刚创建的 turn 一起改掉。
         */
        const val STALE_TURN_GRACE_MS = 15 * 60 * 1000L

        /** C-23: 内容抽查时每个样本用于构造 MATCH 探测的 token 数量上限。 */
        private const val FTS_PROBE_TOKEN_LIMIT = 3

        /** Keep each Room `IN` query below SQLite's bind-argument limit. */
        private const val SESSION_ID_QUERY_BATCH_SIZE = 900

        /**
         * v2.6.13: 卡片收藏专用会话的 folderId 哨兵值。
         *
         * 真实文件夹的 id 都是 UUID，这个常量不会与它们撞；同时它不随语言变化，
         * 切界面语言后仍然复用同一个会话。
         */
        private const val TRASH_RETENTION_MS = 7L * 24 * 60 * 60 * 1000

        /**
         * v2.6.13: 卡片收藏条目的稳定消息 id —— 由卡片 id 派生。
         *
         * 为什么不用现成 UUID：收藏是幂等的（同一张卡点两次不该变成两条），
         * 而 messages 主键冲突时是 REPLACE，所以只要 id 稳定，重复收藏天然是一条。
         * 用 nameUUIDFromBytes（UUID v3）保证同一 cardId 永远得到同一 id。
         */
        private fun cardFavoriteMessageId(cardId: String): Uuid {
            val bytes = java.security.MessageDigest.getInstance("MD5")
                .digest(("muse-card-favorite:" + cardId).toByteArray(Charsets.UTF_8))
            // 按 RFC 4122 打上 v3 标记，避免得到一个看起来像 v4 的异构 id。
            bytes[6] = ((bytes[6].toInt() and 0x0F) or 0x30).toByte()
            bytes[8] = ((bytes[8].toInt() and 0x3F) or 0x80).toByte()
            val hex = bytes.joinToString("") { "%02x".format(it) }
            return Uuid.parse(
                "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-" +
                    "${hex.substring(16, 20)}-${hex.substring(20, 32)}",
            )
        }
    }

    /**
     * 观察未归档会话(置顶优先,再按 updatedAt 降序)。主列表用。
     * v1.28: 排除 Agent Tab 会话(isAgentSession=0),Agent 日常聊天不污染任务列表。
     */
    fun observeSessions(): Flow<List<SessionEntity>> = observeTaskSessions()

    /** 观察全部会话,供备份/选择性导出等数据管理入口使用。 */
    fun observeAllSessions(): Flow<List<SessionEntity>> = sessionDao.observeAll()

    /** 按 id 获取会话(通知深链等一次性导航场景使用)。 */
    suspend fun getSessionById(sessionId: String): SessionEntity? = sessionDao.getById(sessionId)

    internal fun observeSessionMemoryEnabled(sessionId: String): Flow<Boolean?> = sessionDao.observeMemoryEnabled(sessionId)

    internal fun observePromptInjectionMode(sessionId: String): Flow<String?> = sessionDao.observePromptInjectionMode(sessionId)

    internal suspend fun getPromptInjectionMode(sessionId: String): String = sessionDao.getPromptInjectionMode(sessionId) ?: "default"

    internal suspend fun setPromptInjectionMode(sessionId: String, mode: String, generation: Long): Boolean = database.withTransaction {
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withTransaction false
        val changed = sessionDao.setPromptInjectionMode(sessionId, mode) > 0
        check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
        changed
    }

    /**
     * v2.5.3 (P3-2): 写入会话级配置快照。仅在首次生成时拍摄一次（已有快照则不覆盖）。
     *
     * @return true 表示本次写入生效；false 表示会话已有快照（保持“当时配置”）或写入失败。
     */
    suspend fun saveConfigSnapshotIfAbsent(sessionId: String, snapshot: SessionConfigSnapshot): Boolean {
        val existing = resultOf { sessionDao.getById(sessionId) }.getOrNull()
        val encoded = SessionConfigSnapshot.encode(snapshot)
        val alreadyCaptured = existing == null || !existing.configSnapshotJson.isNullOrBlank()
        return if (alreadyCaptured || encoded == null) {
            false
        } else {
            resultOf { sessionDao.setConfigSnapshot(sessionId, encoded) }.isSuccess
        }
    }

    /** v2.5.3 (P3-2): 读取会话级配置快照；未拍摄/坏数据返回 null。 */
    suspend fun getConfigSnapshot(sessionId: String): SessionConfigSnapshot? =
        SessionConfigSnapshot.decode(resultOf { sessionDao.getById(sessionId) }.getOrNull()?.configSnapshotJson)

    /** 按 id 批量获取会话,保留请求顺序并忽略重复/空 id。 */
    /**
     * 保存会话的输入草稿（重写版，按会话落在 sessions.input_draft 列）。
     *
     * 旧实现写在全局 DataStore 的 Map 里，而且只存不读（loadChatDraft 从未被调用），
     * 表现为“草稿永远没了”。这里改为随会话自身持久化：
     *  - 会话被删除时草稿跟着消失，不残留脏数据；
     *  - 读取与会话加载同一条链路，恢复时机确定。
     */
    suspend fun saveInputDraft(sessionId: String, draft: String) {
        withContext(Dispatchers.IO) { sessionDao.updateInputDraft(sessionId, draft) }
    }

    internal suspend fun readComposerDraft(sessionId: String): String = withContext(Dispatchers.IO) {
        sessionDao.getById(sessionId)?.inputDraft.orEmpty()
    }

    /**
     * 读取会话的输入草稿（无草稿返回空串）。
     *
     * 数据库不可用时返回空串，绝不让草稿读取中断会话加载。
     */
    suspend fun loadInputDraft(sessionId: String): String = withContext(Dispatchers.IO) {
        runCatching { sessionDao.getById(sessionId)?.inputDraft.orEmpty() }
            .onFailure { Logger.w(TAG, "读取输入草稿失败: ${it.message}") }
            .getOrDefault("")
    }

    suspend fun getSessionsByIds(sessionIds: Collection<String>): List<SessionEntity> = withContext(Dispatchers.IO) {
        val uniqueIds = sessionIds.filter { it.isNotBlank() }.distinct()
        if (uniqueIds.isEmpty()) return@withContext emptyList()

        val sessions = mutableListOf<SessionEntity>()
        for (batch in uniqueIds.chunked(SESSION_ID_QUERY_BATCH_SIZE)) {
            sessions += sessionDao.getByIds(batch)
        }
        val byId = sessions.associateBy { it.id }
        uniqueIds.mapNotNull(byId::get)
    }

    /**
     * v0.45: 观察已归档会话(按 updatedAt 降序)。归档列表用。
     *
     * 卡片收藏容器([ensureCardFavoriteSession])也是 archived=1，但它是收藏夹的存储载体而非
     * 用户对话。露在归档列表里会被当成普通归档删掉，messages 的 FK 级联会连带清空整个收藏夹。
     */
    fun observeArchived(): Flow<List<SessionEntity>> =
        sessionDao.observeArchived().map { sessions -> sessions.filter { it.isLocalArchivedConversation() } }

    internal suspend fun getArchivedConversation(id: String): SessionEntity? =
        sessionDao.getById(id)?.takeIf { it.isLocalArchivedConversation() }

    internal suspend fun getFolderConversation(id: String, folderId: String): SessionEntity? =
        getTaskConversation(id)?.takeIf { it.folderId == folderId }

    internal suspend fun getTaskConversation(id: String): SessionEntity? =
        getSearchConversation(id)?.takeIf { !it.archived && !it.isAgentSession }

    internal suspend fun getSearchConversation(id: String, messageId: String? = null): SessionEntity? = sessionDao.getById(id)?.takeIf {
        it.deletedAt == null && !it.isMiniPhone && !it.externalA2aSession && it.folderId != CARD_FAVORITE_SESSION_MARKER &&
            (messageId == null || messageDao.existsInSession(id, messageId))
    }

    private fun SessionEntity.isLocalArchivedConversation(): Boolean =
        archived && deletedAt == null && !isMiniPhone && !externalA2aSession && folderId != CARD_FAVORITE_SESSION_MARKER

    /** v0.45: 切换会话归档状态。 */
    suspend fun setArchived(sessionId: String, archived: Boolean) {
        if (isCardFavoriteContainer(sessionId)) return
        sessionDao.setArchived(sessionId, archived)
        MuseWidgetRefresher.refreshChatWidget(context)
    }

    /** B7-03: 更新会话已读位置。 */
    suspend fun updateLastReadMessage(sessionId: String, messageId: String, readCount: Int) {
        sessionDao.updateLastReadMessage(sessionId, messageId, readCount)
    }

    /** B7-05: 置顶会话拖拽排序持久化。 */
    suspend fun reorderPinnedSessions(ids: List<String>): Boolean = editTaskConversationList {
        val currentIds = sessionDao.getPinnedTaskIds().toSet()
        if (ids.size != currentIds.size || ids.toSet() != currentIds) return@editTaskConversationList false
        ids.forEachIndexed { index, id ->
            check(sessionDao.updateSortOrder(id, index) == 1) { "Could not save the pinned conversation order" }
        }
        true
    }

    /** B8-01: 更新会话级主动消息排期(null=清除排期)。 */
    suspend fun updateProactiveNextTriggerAt(id: String, nextTriggerAt: Long?) {
        sessionDao.updateProactiveNextTriggerAt(id, nextTriggerAt)
    }

    // ── v2.0: 软删除 ──

    /**
     * v2.0: 软删除会话。
     *
     * 软删除必须同时清理 outbox、generation checkpoint 和新链路残留，
     * 否则应用重启时恢复任务可能再次向已删除会话写入消息。
     */
    suspend fun softDeleteSession(id: String) {
        val generation = ProcessWriteGate.generation
        val now = System.currentTimeMillis()
        val changed = withContext(Dispatchers.IO) {
            database.withTransaction {
                if (ProcessWriteGate.restoring || generation != ProcessWriteGate.generation || isCardFavoriteContainer(id)) {
                    return@withTransaction false
                }
                if (sessionDao.softDelete(id, now) == 0) return@withTransaction false
                refreshFolderSessionCount(sessionDao.getById(id)?.folderId)
                database.messageOutboxDao().deleteBySession(id)
                database.generationCheckpointDao().deleteBySession(id)
                check(!ProcessWriteGate.restoring && generation == ProcessWriteGate.generation)
                // 搜索按 deletedAt 过滤，会话与索引保留至永久删除以支持恢复。
                true
            }
        }
        if (!changed || ProcessWriteGate.restoring || generation != ProcessWriteGate.generation) return
        withContext(Dispatchers.IO) { clearPendingConversationFiles(id) }
        io.zer0.muse.workspace.WorkspaceSessionTempFiles.release(context, id)
        MuseWidgetRefresher.refreshChatWidget(context)
        // 记忆侧同样清 —— 用户预期是“删了就没了”:即使 7 天内从“最近删除”里恢复会话,
        // 摘要与事实也不会回来(恢复只还原消息,不重建记忆)。
        cleanSessionMemory(listOf(id))
        auditLogger?.log(
            category = "user_action",
            action = "soft_delete_session",
            target = id,
        )
    }

    enum class RestoreDestination { Chats, Archive, AgentHistory, OtherHistory }

    suspend fun restoreSession(id: String, expectedDeletedAt: Long? = null): RestoreDestination? = withContext(Dispatchers.IO) {
        val generation = ProcessWriteGate.generation
        database.withTransaction {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withTransaction null
            val deleted = sessionDao.getById(id) ?: return@withTransaction null
            val deletedAt = deleted.deletedAt ?: return@withTransaction null
            if (deleted.folderId == CARD_FAVORITE_SESSION_MARKER) return@withTransaction null
            if (deletedAt < trashRetentionCutoff() || (expectedDeletedAt != null && deletedAt != expectedDeletedAt)) {
                return@withTransaction null
            }
            check(sessionDao.restore(id) == 1)
            if (!MessageFtsRuntime.useFts5) {
                // 兼容曾在软删除时清理过索引的会话，也避免已有索引的会话被重复索引。
                syncFtsDeleteBySession(id)
                messageDao.getForFtsRebuildInSession(id).forEach { syncFtsInsert(it.id, it.content) }
            }
            refreshFolderSessionCount(deleted.folderId)
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            when {
                deleted.externalA2aSession || deleted.isMiniPhone -> RestoreDestination.OtherHistory
                deleted.archived -> RestoreDestination.Archive
                deleted.isAgentSession -> RestoreDestination.AgentHistory
                else -> RestoreDestination.Chats
            }
        }.also { if (it != null) MuseWidgetRefresher.refreshChatWidget(context) }
    }

    /** v2.0: 观察 7 天内软删除的会话。 */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observeDeletedSessions(): Flow<List<SessionEntity>> =
        sessionDao.observeDeleted(trashRetentionCutoff()).transformLatest { sessions ->
            // 即使数据库没有发生写入，跨过保留期时也要撤下不可恢复的条目。
            var visible = sessions.filterNot { it.folderId == CARD_FAVORITE_SESSION_MARKER }
            while (true) {
                val cutoff = trashRetentionCutoff()
                visible = visible.filter { row -> row.deletedAt?.let { it >= cutoff } == true }
                emit(visible)
                val oldest = visible.mapNotNull { it.deletedAt }.minOrNull() ?: break
                kotlinx.coroutines.delay((oldest - cutoff + 1).coerceIn(1L, TRASH_RETENTION_MS))
            }
        }

    /** v2.0: 永久过期清理(7 天前的软删除会话)。 */
    suspend fun purgeOldDeletedSessions() = purgeOldDeletedSessions(trashRetentionCutoff())

    internal suspend fun purgeOldDeletedSessions(cutoff: Long) {
        withContext(Dispatchers.IO) {
            val generation = ProcessWriteGate.generation
            for (id in sessionDao.listIdsDeletedBefore(cutoff)) {
                if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) break
                resultOf {
                    deleteSessionPermanently(id, generation) { row -> row.deletedAt?.let { it < cutoff } == true }
                }.onError { _, cause -> Logger.w(TAG, "Could not purge one expired conversation", cause) }
            }
        }
    }

    internal fun trashRetentionCutoff(): Long = System.currentTimeMillis() - TRASH_RETENTION_MS

    internal data class DeletionReport(val sessionIds: List<String>, val failures: Int)

    private val deletionLock = Mutex()
    private var cleanupGeneration = -1L
    private val unfinishedCleanup = mutableMapOf<String, List<String>>()
    private val unfinishedImages = mutableSetOf<String>()

    suspend fun hardDeleteAllSessions(): List<String> = clearConversations { 0 }.sessionIds

    // 仅在同一恢复代次内重试，避免清除同 ID 的恢复数据。
    internal suspend fun clearConversations(purgeArtifacts: suspend (List<String>) -> Int): DeletionReport =
        withContext(Dispatchers.IO + NonCancellable) {
            val generation = ProcessWriteGate.generation
            deletionLock.withLock {
                fun current() = !ProcessWriteGate.restoring && generation == ProcessWriteGate.generation
                val deleted = database.withTransaction {
                    check(current())
                    val cleanup = io.zer0.muse.data.agentbot.AgentBotDataCleanup(database)
                    val folders = mutableSetOf<String>()
                    val ids = sessionDao.conversationIdsForDeletion()
                    val messages = ids.associateWith { messageDao.getMessageIdsBySessionId(it) }
                    val paths = referencedSidecars(messages.values.flatten())
                    ids.forEach { id ->
                        sessionDao.getById(id)?.folderId?.let(folders::add)
                        syncFtsDeleteBySession(id)
                        cleanup.deleteSessionRowsInCurrentTransaction(id)
                        check(sessionDao.deleteSessionRow(id) == 1)
                    }
                    folders.forEach { refreshFolderSessionCount(it) }
                    check(current())
                    messages to paths
                }
                if (generation != cleanupGeneration) {
                    unfinishedCleanup.clear()
                    unfinishedImages.clear()
                }
                cleanupGeneration = generation
                unfinishedCleanup.putAll(deleted.first)
                unfinishedImages.addAll(deleted.second)
                val ids = unfinishedCleanup.keys.toList()
                var failures = 0
                suspend fun step(block: suspend () -> Unit) {
                    if (!current()) {
                        failures++
                        return
                    }
                    resultOf { block() }.onError { _, cause ->
                        failures++
                        Logger.w(TAG, "Conversation cleanup incomplete", cause)
                    }
                }
                if (ids.isNotEmpty()) {
                    step { ids.forEach(::clearPendingConversationFiles) }
                    step { MuseWidgetRefresher.refreshChatWidget(context) }
                    val targets = ids.toSet()
                    step { pendingMessages?.cancelForSessions(targets, generation) }
                    step { targets.forEach { io.zer0.muse.workspace.WorkspaceSessionTempFiles.release(context, it) } }
                    step { visionCache?.clearSessions(targets) }
                    step { sessionPermissionStore?.clearModes(targets) }
                    step { failures += cleanSessionMemory(ids) }
                    step { cleanUnreferencedImages(unfinishedCleanup.values.flatten().toSet(), generation, unfinishedImages) }
                    step { failures += purgeArtifacts(ids) }
                }
                step { auditLogger?.log(category = "user_action", action = "delete_all_sessions") }
                if (failures == 0) {
                    unfinishedCleanup.clear()
                    unfinishedImages.clear()
                }
                DeletionReport(ids, failures)
            }
        }

    /** 观察会话总数(统计面板用)。 */
    fun observeSessionCount(): Flow<Int> = sessionDao.observeCount()

    /** 观察消息总数(统计面板用)。 */
    fun observeMessageCount(): Flow<Int> = messageDao.observeCount()

    /** v2.0: 一次性获取会话总数。 */
    suspend fun getSessionCount(): Int = sessionDao.countConversations()

    /** v2.0: 一次性获取消息总数。 */
    suspend fun getTotalMessageCount(): Int = sessionDao.countConversationMessages()

    /**
     * 2026-11-20(P2-3):尝试复用一条空会话,避免每次进对话页都多出一条「新会话」。
     *
     * @return 可复用的会话 id;没有则 null(调用方照常新建)
     */
    suspend fun findReusableEmptySession(assistantId: String): String? = withContext(Dispatchers.IO) {
        resultOf { sessionDao.findReusableEmptySession(assistantId) }.getOrNull()?.id
    }

    private class WorkspaceSeeds : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
        companion object Key : kotlin.coroutines.CoroutineContext.Key<WorkspaceSeeds>
        val revisions = java.util.concurrent.ConcurrentHashMap<String, String>()

        fun reserve(id: String): String = revisions.computeIfAbsent(id) { Uuid.random().toString() }
    }

    // 导入事务可在创建多条会话后才回滚。只撤销未落库且仍持有本次版本的绑定。
    private suspend fun <T> withWorkspaceSeeds(block: suspend WorkspaceSeeds.() -> T): T {
        currentCoroutineContext()[WorkspaceSeeds]?.let { return it.block() }
        val seeds = WorkspaceSeeds()
        try {
            return withContext(seeds) { seeds.block() }
        } catch (error: Exception) {
            withContext(NonCancellable) {
                try {
                    if (seeds.revisions.isNotEmpty()) database.withTransaction {
                        val absent = seeds.revisions.filterKeys { sessionDao.getById(it) == null }
                        io.zer0.muse.workspace.WorkspaceSessionBindingStore(context).discardUncommittedSeeds(absent)
                    }
                } catch (cleanup: Exception) {
                    Logger.w(TAG, "无法核实未提交会话，保留目录限制", cleanup)
                    error.addSuppressed(cleanup)
                }
            }
            throw error
        }
    }

    private suspend fun WorkspaceSeeds.seedAssistantWorkspace(sessionId: String, assistantId: String) {
        val assistant = database.assistantDao().getById(assistantId)
        io.zer0.muse.workspace.WorkspaceSessionBindingStore(context)
            .seedAssistantDirectory(sessionId, assistantId, assistant?.createdAt, reserve(sessionId))
    }

    /**
     * 创建新会话。返回会话 id。标题默认"新会话"。
     * @param warmupPending v2.x 导入预热:外部导入/备份恢复的会话置 true,首轮以全量历史构建上下文。
     */
    suspend fun createSession(
        assistantId: String = "default",
        warmupPending: Boolean = false,
        folderId: String? = null,
        awaitingWorkspaceFile: Boolean = false,
    ): String = withWorkspaceSeeds {
        val id = Uuid.random().toString()
        val now = System.currentTimeMillis()
        val session = SessionEntity(
            id = id,
            title = context.getString(R.string.session_repo_default_title),
            createdAt = now,
            updatedAt = now,
            assistantId = assistantId,
            warmupPending = warmupPending,
            folderId = folderId,
        )
        if (awaitingWorkspaceFile) {
            check(io.zer0.muse.workspace.WorkspaceSessionBindingStore(context).prepareFileGrantSession(id, reserve(id)))
        } else {
            seedAssistantWorkspace(id, assistantId)
        }
        if (folderId == null) {
            sessionDao.insert(session)
        } else {
            database.withTransaction {
                val folders = database.folderDao()
                requireNotNull(folders.getById(folderId)) { "目标文件夹不存在" }
                sessionDao.insert(session)
                folders.incrementSessionCount(folderId, 1)
            }
        }
        id
    }

    internal suspend fun <T> importConversations(block: suspend () -> T): T = withWorkspaceSeeds {
        val generation = ProcessWriteGate.generation
        database.withTransaction {
            check(!ProcessWriteGate.restoring)
            val result = block()
            check(!ProcessWriteGate.restoring && generation == ProcessWriteGate.generation)
            result
        }
    }

    internal suspend fun openBriefingConversation(
        sessionId: String,
        assistantId: String,
        title: String,
        message: UIMessage,
        canSeed: (suspend () -> Boolean)? = null,
    ): Boolean =
        withDatabaseRecovery("openBriefingConversation") {
            withWorkspaceSeeds {
                database.withTransaction {
                    if (ProcessWriteGate.restoring || database.assistantDao().getById(assistantId)?.enabled != true) {
                        return@withTransaction false
                    }
                    val existing = sessionDao.getById(sessionId)
                    if (canSeed != null && !canSeed()) return@withTransaction false
                    if (existing != null) {
                        return@withTransaction existing.deletedAt == null && existing.assistantId == assistantId
                    }
                    val now = message.createdAt
                    seedAssistantWorkspace(sessionId, assistantId)
                    // Throw after seeding so both the transaction and the reserved workspace roll back.
                    check(canSeed == null || canSeed())
                    sessionDao.insert(SessionEntity(sessionId, title, now, now, assistantId = assistantId))
                    appendMessageInternal(sessionId, message)
                    sessionDao.updateLastReadMessage(sessionId, message.id.toString(), 1)
                    check(canSeed == null || canSeed())
                    true
                }
            }
        }

    /** v1.28: 创建 Agent Tab 专用会话(独立于任务会话,不在任务列表显示)。 */
    suspend fun createAgentSession(assistantId: String = "default"): String = withWorkspaceSeeds {
        val id = Uuid.random().toString()
        val now = System.currentTimeMillis()
        seedAssistantWorkspace(id, assistantId)
        sessionDao.insert(
            SessionEntity(
                id = id,
                title = "Agent",
                createdAt = now,
                updatedAt = now,
                assistantId = assistantId,
                isAgentSession = true,
            ),
        )
        id
    }

    /** v1.28: 获取最近的 Agent 会话(用于自动恢复)。 */
    internal suspend fun getBoundAgentConversation(assistantId: String): SessionEntity? {
        val binding = database.botBindingDao().getById(assistantId) ?: return null
        if (binding.assistantId != assistantId) return null
        return getSearchConversation(binding.canonicalAgentSessionId)?.takeIf {
            it.isAgentSession && !it.archived && it.assistantId == assistantId
        }
    }

    internal fun observeHomeAssistantUnread(): Flow<Set<String>> = database.invalidationTracker.createFlow(
        "assistants", "sessions", "bot_bindings", "bot_routine_workflow_runs", "bot_events",
        "messages", "message_parts", "proactive_outcome", "pending_thought",
    ).combine(ProcessWriteGate.restoreChanges) { _, _ -> Unit }.mapLatest {
        val generation = ProcessWriteGate.generation
        if (ProcessWriteGate.restoring) return@mapLatest emptySet()
        val store = context.museSettingsDataStore
        val trackedSince = store.data.first()[homeAssistantUnreadSince] ?: store.edit { preferences ->
            if (!preferences.contains(homeAssistantUnreadSince) &&
                !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation
            ) preferences[homeAssistantUnreadSince] = System.currentTimeMillis()
        }[homeAssistantUnreadSince] ?: return@mapLatest emptySet()
        database.withTransaction {
            val unread = buildSet {
                for (session in sessionDao.getHomeAssistantConversations()) {
                    if (hasHomeAssistantUnread(session, trackedSince)) add(session.assistantId)
                }
            }
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) emptySet() else unread
        }
    }.flowOn(Dispatchers.IO).distinctUntilChanged()

    internal suspend fun markHomeAssistantRead(
        assistantId: String, sessionId: String, displayedMessageId: String, displayedSequence: Long,
        restartSequence: Long, generation: Long, assistantCreatedAt: Long,
        stillVisible: () -> Boolean,
    ) {
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation || !stillVisible()) return
        database.withTransaction {
            if (database.assistantDao().getById(assistantId)?.createdAt != assistantCreatedAt) return@withTransaction
            val session = sessionDao.getHomeAssistantConversations(assistantId).singleOrNull()
                ?.takeIf { it.id == sessionId } ?: return@withTransaction
            val restart = database.botEventDao().latestContextRestart(assistantId, sessionId)
            if ((restart?.sequence ?: 0L) != restartSequence) return@withTransaction
            val boundary = restart?.payloadRef?.toLongOrNull()
            if (restart != null && boundary == null) return@withTransaction
            if (displayedSequence <= (homeAssistantReadCursor(session) ?: 0L)) return@withTransaction
            val row = messageDao.getHomeAssistantReadTargets(sessionId, boundary, displayedSequence)
                .singleOrNull { displayMessageId(it.id).toString() == displayedMessageId } ?: return@withTransaction
            if (isPrivateReply(row.id) || row.role == MessageRole.ASSISTANT.name && row.id in retiredHomeReplies(listOf(row.id))) {
                return@withTransaction
            }
            val count = messageDao.countHomeMessagesReadThrough(sessionId, displayedSequence)
            currentCoroutineContext().ensureActive()
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation || !stillVisible()) return@withTransaction
            sessionDao.updateLastReadMessage(sessionId, row.id, count)
            currentCoroutineContext().ensureActive()
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation && stillVisible()) {
                "Assistant transcript changed during read confirmation"
            }
        }
    }

    private suspend fun hasHomeAssistantUnread(session: SessionEntity, trackedSince: Long): Boolean {
        val restart = database.botEventDao().latestContextRestart(session.assistantId, session.id)
        val boundary = restart?.payloadRef?.toLongOrNull()
        if (restart != null && boundary == null) return false
        val cursor = homeAssistantReadCursor(session)
        val rows = if (cursor == null) {
            messageDao.getHomeAssistantRepliesSince(session.id, boundary, trackedSince, OBSERVE_LIMIT)
        } else {
            messageDao.getHomeAssistantRepliesAfter(session.id, boundary, cursor, OBSERVE_LIMIT)
        }
        val local = rows.filterNot { isPrivateReply(it.id) }
        val retired = retiredHomeReplies(local.map { it.id })
        val eligible = local.filterNot { it.id in retired }
        val projectParts = ConversationRebuildFlagStore.current.useMessageProjection
        val parts = if (projectParts && eligible.isNotEmpty()) {
            messageDao.getHomeAssistantReplyParts(eligible.map { it.id }).groupBy { it.messageId }
        } else {
            emptyMap()
        }
        return eligible.any { row -> row.hasAssistantHomeReply(projectParts, parts[row.id].orEmpty().asSequence().map { it.text }) }
    }

    private suspend fun retiredHomeReplies(ids: List<String>): Set<String> =
        io.zer0.muse.data.milestone.CompanionshipMilestones.retiredMessageIds(database, ids)

    private suspend fun homeAssistantReadCursor(session: SessionEntity): Long? =
        session.lastReadMessageId?.let { messageDao.getHomeAssistantReadSequence(session.id, it) }?.takeIf { it > 0L }

    suspend fun getLatestAgentSession(): SessionEntity? = sessionDao.getLatestAgentSession()

    /** v1.0.54: 按助手查最近 Agent 会话。 */
    suspend fun getRecentAgentByAssistant(assistantId: String, limit: Int): List<SessionEntity> =
        sessionDao.getRecentAgentByAssistant(assistantId, limit)

    internal fun observeAgentChatHistory(assistantId: String): Flow<List<AgentChatHistoryEntry>> =
        sessionDao.observeAgentChatHistory(assistantId)

    internal suspend fun readAgentChatHistory(
        assistantId: String,
        sessionId: String,
        before: MessageHistoryCursor?,
        pageSize: Int = 32,
    ): MessageHistoryPage? = withContext(Dispatchers.IO) {
        val generation = ProcessWriteGate.generation
        if (ProcessWriteGate.restoring || !sessionDao.canReadAgentChatHistory(assistantId, sessionId)) {
            return@withContext null
        }
        val limit = pageSize.coerceIn(1, 64)
        val descending = readHistoryWindow(sessionId, before, limit + 1)
        val window = descending.take(limit)
        val older = window.lastOrNull()?.takeIf { descending.size > limit }?.historyCursor()
        val messages = projectMessagesForRead(window.reversed())
        if (!sessionDao.canReadAgentChatHistory(assistantId, sessionId) || ProcessWriteGate.restoring ||
            ProcessWriteGate.generation != generation
        ) {
            return@withContext null
        }
        MessageHistoryPage(messages, older)
    }

    private suspend fun readHistoryWindow(sessionId: String, before: MessageHistoryCursor?, limit: Int): List<MessageEntity> =
        if (before == null) {
            messageDao.getRecentBySession(sessionId, limit)
        } else {
            messageDao.getOlderHistoryWindow(sessionId, before.sequence, before.createdAt, before.messageId, limit)
        }

    internal suspend fun readChatHistoryPage(
        sessionId: String,
        before: MessageHistoryCursor? = null,
        pageSize: Int,
        selectedPathIds: List<String> = emptyList(),
    ): MessageHistoryPage = withContext(Dispatchers.IO) {
        // Wait outside Room. The first page must include a reply recovered during startup.
        startupChatRecovery?.join()
        database.withTransaction {
            val limit = pageSize.coerceIn(1, 100)
            val descending = readHistoryWindow(sessionId, before, limit + 1)
            val window = descending.take(limit)
            val older = window.lastOrNull()?.takeIf { descending.size > limit }?.historyCursor()
            val missing = selectedPathIds.toSet() - window.mapTo(HashSet()) { it.id }
            val selected = missing.chunked(400).flatMap { messageDao.getByIds(it) }
                .filter { it.sessionId == sessionId && it.deletedAt == null && !it.superseded }
            val expanded = messageDao.expandChatHistoryBranches(sessionId, (window + selected).distinctBy { it.id })
            MessageHistoryPage(projectMessagesForRead(expanded), older)
        }
    }

    internal suspend fun readChatMessageContext(sessionId: String, messageId: String): MessageContextPage? = withContext(Dispatchers.IO) {
        database.withTransaction {
            val anchor = messageDao.getById(sessionId, messageId)?.takeIf { it.deletedAt == null } ?: return@withTransaction null
            if (anchor.contextOnly) return@withTransaction null
            if (anchor.superseded || Uuid.parseOrNull(anchor.id)?.toString() != anchor.id) {
                if (sessionDao.getById(sessionId)?.isLegacyMiniFavoriteContainer() == true) {
                    return@withTransaction MessageContextPage(listOf(anchor.toUIMessage()), null, null)
                }
                // 原件只能在只读窗口回看，避免把后来的回复也拼到同一个问题上。
                val parent = (anchor.parentMessageId ?: anchor.parentGroupId)?.let { messageDao.getById(sessionId, it) }
                    ?.takeIf { it.deletedAt == null && it.role == MessageRole.USER.name }
                return@withTransaction MessageContextPage(
                    listOfNotNull(parent, anchor).map { it.toUIMessage() },
                    null,
                    null,
                )
            }
            val branch = readContextBranch(sessionId, messageId)
            if (branch != null) {
                val index = branch.indexOfFirst { it.id == messageId }
                if (index < 0) return@withTransaction MessageContextPage(projectMessagesForRead(listOf(anchor)), null, null)
                return@withTransaction readProjectedContext(branch, (index - 12).coerceAtLeast(0), index + 13)
            }
            val cursor = anchor.historyCursor()
            val older = readHistoryWindow(sessionId, cursor, 13)
            val newer = readNewerHistoryWindow(sessionId, cursor, 13)
            val rows = older.take(12).asReversed() + anchor + newer.take(12)
            MessageContextPage(
                projectMessagesForRead(rows),
                rows.first().historyCursor().takeIf { older.size > 12 },
                rows.last().historyCursor().takeIf { newer.size > 12 },
            )
        }
    }

    internal suspend fun readChatContextPage(
        sessionId: String,
        cursor: MessageHistoryCursor,
        earlier: Boolean,
        anchorMessageId: String? = null,
    ): MessageContextPage = withContext(Dispatchers.IO) {
        database.withTransaction {
            val branch = anchorMessageId?.let { readContextBranch(sessionId, it) }
            if (branch != null) {
                val index = branch.indexOfFirst { it.id == cursor.messageId }
                if (index < 0) return@withTransaction MessageContextPage(emptyList(), null, null)
                return@withTransaction if (earlier) {
                    readProjectedContext(branch, (index - 24).coerceAtLeast(0), index)
                } else {
                    readProjectedContext(branch, index + 1, index + 25)
                }
            }
            val window = if (earlier) readHistoryWindow(sessionId, cursor, 25) else readNewerHistoryWindow(sessionId, cursor, 25)
            val trimmed = window.take(24)
            val rows = if (earlier) trimmed.asReversed() else trimmed
            val first = rows.firstOrNull()?.historyCursor() ?: cursor
            val last = rows.lastOrNull()?.historyCursor() ?: cursor
            val hasOlder = if (earlier) window.size > 24 else readHistoryWindow(sessionId, first, 1).isNotEmpty()
            val hasNewer = if (!earlier) window.size > 24 else readNewerHistoryWindow(sessionId, last, 1).isNotEmpty()
            MessageContextPage(projectMessagesForRead(rows), first.takeIf { hasOlder }, last.takeIf { hasNewer })
        }
    }

    private suspend fun readContextBranch(sessionId: String, sourceId: String): List<MessageEntity>? {
        if (!messageDao.hasChatVariants(sessionId)) return null
        val id = Uuid.parseOrNull(sourceId) ?: return emptyList()
        val rows = messageDao.getRecentBySession(sessionId, Int.MAX_VALUE)
        val tree = io.zer0.muse.data.chat.ConversationTree.build(rows.map { it.toUIMessage() })
        val byId = rows.associateBy { it.id }
        return tree.selectMessageVersion(id)?.displayMessages.orEmpty().mapNotNull { byId[it.id.toString()] }
    }

    private suspend fun readProjectedContext(projected: List<MessageEntity>, start: Int, requestedEnd: Int): MessageContextPage {
        val end = requestedEnd.coerceAtMost(projected.size)
        val rows = projected.subList(start, end)
        return MessageContextPage(
            projectMessagesForRead(rows),
            rows.firstOrNull()?.historyCursor()?.takeIf { start > 0 },
            rows.lastOrNull()?.historyCursor()?.takeIf { end < projected.size },
        )
    }

    private suspend fun readNewerHistoryWindow(sessionId: String, cursor: MessageHistoryCursor, limit: Int): List<MessageEntity> =
        messageDao.getNewerHistoryWindow(sessionId, cursor.sequence, cursor.createdAt, cursor.messageId, limit)

    internal suspend fun findChatMessageIds(sessionId: String, query: String): List<String> = withContext(Dispatchers.IO) {
        val keyword = query.trim()
        if (keyword.isEmpty()) return@withContext emptyList()
        val hits = mutableListOf<String>()
        var cursor: MessageHistoryCursor? = null
        do {
            val rows = messageDao.getChatSearchTexts(sessionId, cursor?.sequence, cursor?.createdAt, cursor?.messageId, 200)
            for (row in rows) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (InternalMarkupSanitizer.stripForDisplay(row.content).contains(keyword, ignoreCase = true)) hits += row.id
            }
            cursor = rows.lastOrNull()?.cursor()
        } while (rows.size == 200)
        hits.asReversed()
    }

    /** 主动消息落点:该助手最近有用户发言、且未删除/未归档的会话。 */
    suspend fun getRecentActiveByAssistant(assistantId: String): SessionEntity? = sessionDao.getRecentActiveByAssistant(assistantId)

    /** 该助手最近有用户发言的普通会话（排除 Agent Tab），主动消息的首选落点。 */
    suspend fun getRecentChatByAssistant(assistantId: String): SessionEntity? = sessionDao.getRecentChatByAssistant(assistantId)

    /** v1.0.72: 设置会话"不参考记忆"标志。 */
    suspend fun setSessionIgnoreMemory(sessionId: String, ignore: Boolean): Boolean = withContext(Dispatchers.IO) {
        resultOf {
            io.zer0.memory.runtime.ConversationMemoryAuthorization.changeSession(sessionId) { sessionDao.setIgnoreMemory(sessionId, ignore) }
        }
            .onError { msg, t -> Logger.w(TAG, "setSessionIgnoreMemory 失败: $msg", t) }
            .getOrNull() == 1
    }

    /**
     * 从源会话的锚点复制可见分支，保留必要的关联记录。
     *
     * - 复用源会话的 assistantId / folderId
     * - 消息重新生成 id(避免主键冲突),保留原 createdAt 顺序
     * - 标题改为"分叉自 {源标题}"
     *
     * @return 新会话 id。源会话、锚点或可复制的祖先路径不可用时返回 null。
     */
    suspend fun forkSession(sourceSessionId: String, untilMessageId: String): String? {
        val generation = ProcessWriteGate.generation
        if (ProcessWriteGate.restoring) return null
        // H-SESS1: 跨表(sessions + messages + messages_fts)复制,用事务包裹,
        // 崩溃时整体回滚,避免分叉会话消息/FTS 索引不完整。
        return withWorkspaceSeeds {
            database.withTransaction {
                if (ProcessWriteGate.restoring || generation != ProcessWriteGate.generation) return@withTransaction null
                val sourceSession = sessionDao.getById(sourceSessionId)?.takeIf { it.deletedAt == null } ?: return@withTransaction null
                val anchor = messageDao.getById(sourceSessionId, untilMessageId)?.takeIf { it.deletedAt == null } ?: return@withTransaction null
                val anchorOrder = if (anchor.commitSeq > 0) anchor.commitSeq else anchor.seq
                val prefix = messageDao.getUpToBySession(
                    sessionId = sourceSessionId,
                    untilOrder = anchorOrder,
                    untilCreatedAt = anchor.createdAt,
                    untilMessageId = anchor.id,
                )
                val messages = selectSessionForkMessages(prefix, anchor.id) ?: return@withTransaction null
                val newId = Uuid.random().toString()
                val now = System.currentTimeMillis()
                io.zer0.muse.workspace.WorkspaceSessionBindingStore(context)
                    .inheritWorkspaceDirectory(sourceSessionId, newId, reserve(newId))
                sessionDao.insert(
                    SessionEntity(
                        id = newId,
                        title = context.getString(
                            R.string.session_repo_fork_title,
                            sourceSession.title.ifBlank {
                                context.getString(R.string.session_repo_default_title)
                            },
                        ),
                        createdAt = now,
                        updatedAt = now,
                        assistantId = sourceSession.assistantId,
                        folderId = sourceSession.folderId,
                        parentSessionId = sourceSessionId,
                    ),
                )
                sessionDao.incrementChildCount(sourceSessionId)
                // Copy original rows so the projection cannot drop attachment or tool payload fields.
                val messageIdMap = messages.associate { it.id to Uuid.random().toString() }
                // A parent may reference a message UUID or a variant group. Preserve aliases across both namespaces.
                val groupIdMap = messages.mapNotNull { it.variantGroupId }.distinct().associateWith {
                    messageIdMap[it] ?: Uuid.random().toString()
                }
                val remapped = messages.mapIndexed { index, msg ->
                    val id = messageIdMap.getValue(msg.id)
                    msg.copy(
                        id = id,
                        sessionId = newId,
                        seq = index.toLong() + 1,
                        commitSeq = index.toLong() + 1,
                        parentMessageId = msg.parentMessageId?.let(messageIdMap::get),
                        replyToMessageId = msg.replyToMessageId?.let(messageIdMap::get),
                        translationSourceId = msg.translationSourceId?.let(messageIdMap::get),
                        variantGroupId = if (msg.variantGroupId == io.zer0.muse.data.chat.delegationReceiptGroupId(msg.id)) {
                            io.zer0.muse.data.chat.delegationReceiptGroupId(id)
                        } else {
                            msg.variantGroupId?.let(groupIdMap::get)
                        },
                        parentGroupId = msg.parentGroupId?.let { messageIdMap[it] ?: groupIdMap[it] },
                        variantIndex = 0,
                        variantCount = 1,
                        // §11-11: 副本不继承收藏位（收藏是"这条我要留着"的意图，不是内容属性）。
                        deletedAt = null, favorite = false, favoriteTag = null,
                    )
                }
                remapped.forEach { msg ->
                    messageDao.upsert(msg)
                    resultOf {
                        syncFtsDelete(msg.id)
                        syncFtsInsert(msg.id, msg.content)
                    }.onError { _, t ->
                        Logger.w(TAG, "forkSession FTS 写入失败: ${t?.message ?: ""}", t)
                    }
                }
                sessionDao.setMessageCount(newId, remapped.size)
                val copiedAnchor = remapped.first { it.id == messageIdMap.getValue(anchor.id) }
                sessionDao.updatePreviewOnly(
                    id = newId,
                    preview = previewText(copiedAnchor.content, copiedAnchor.id),
                    now = now,
                )
                database.sessionBranchHeadDao().upsert(
                    SessionBranchHeadEntity(
                        sessionId = newId,
                        headMessageId = copiedAnchor.id,
                        nextCommitSeq = remapped.size.toLong() + 1,
                        projectionVersion = 1,
                        updatedAt = now,
                    ),
                )
                check(!ProcessWriteGate.restoring && generation == ProcessWriteGate.generation)
                newId
            }
        }
    }

    /** v1.28: 观察任务会话(排除 Agent Tab 会话)。 */
    fun observeTaskSessions(): Flow<List<SessionEntity>> = sessionDao.observeTaskSessions().map { sessions ->
        sessions.map sessionRow@{ session ->
            if (!io.zer0.muse.data.milestone.CompanionshipMilestones.isAnnouncement(session.lastMessagePreview)) return@sessionRow session
            val recent = messageDao.getRecentBySession(session.id, 8)
            val visible = withoutRetiredMilestoneMessages(recent)
            if (visible.size == recent.size) {
                session
            } else {
                session.copy(lastMessagePreview = visible.firstOrNull()?.let { previewText(it.content, it.id) }.orEmpty())
            }
        }
    }

    /** 删除会话(级联删消息 + FTS 索引)。 */
    suspend fun deleteSession(id: String) {
        deleteSessionPermanently(id)
    }

    suspend fun deleteRecentlyDeletedSession(id: String, expectedDeletedAt: Long? = null, expectedAssistantId: String? = null): Boolean =
        deleteSessionPermanently(id) { row ->
            row.deletedAt != null &&
                (expectedDeletedAt == null || expectedDeletedAt == row.deletedAt) &&
                (expectedAssistantId == null || expectedAssistantId == row.assistantId)
        }

    private fun clearPendingConversationFiles(id: String) {
        resultOf {
            io.zer0.muse.ui.chat.PendingCallReceiptStore(context).forgetSession(id)
            val dir = java.io.File(context.filesDir, "selection-followup")
            val source = io.zer0.muse.ui.chat.SelectionFollowup.originFile(dir, id)
            if (source.isFile && !source.delete()) Logger.w(TAG, "Followup origin cleanup failed")
        }.onError { _, error -> Logger.w(TAG, "Pending conversation cleanup failed", error) }
    }

    private suspend fun deleteSessionPermanently(
        id: String,
        generation: Long = ProcessWriteGate.generation,
        canDelete: (SessionEntity) -> Boolean = { true },
    ): Boolean = withContext(Dispatchers.IO + NonCancellable) {
        val (deletedSession, messageIds, shared) = database.withTransaction {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withTransaction null
            val session = sessionDao.getById(id) ?: return@withTransaction null
            if (!canDelete(session)) return@withTransaction null
            val folderId = session.folderId
            if (folderId == CARD_FAVORITE_SESSION_MARKER) {
                Logger.w(TAG, "拒绝删除卡片收藏容器 [sessionId=$id]")
                return@withTransaction null
            }
            val deletedMessageIds = messageDao.getMessageIdsBySessionId(id)
            val shared = referencedSidecars(deletedMessageIds)
            // FTS4 按消息 ID 清理索引，必须先于消息级联删除。
            syncFtsDeleteBySession(id)
            io.zer0.muse.data.agentbot.AgentBotDataCleanup(database)
                .deleteSessionRowsInCurrentTransaction(id)
            check(sessionDao.deleteSessionRow(id) == 1)
            refreshFolderSessionCount(folderId)
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            Triple(session, deletedMessageIds, shared)
        } ?: return@withContext false
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withContext true
        clearPendingConversationFiles(id)
        io.zer0.muse.workspace.WorkspaceSessionTempFiles.release(context, id)
        resultOf { pendingMessages?.cancelForSessions(setOf(id), generation) }
            .onError { _, cause -> Logger.w(TAG, "Could not cancel scheduled messages after deletion", cause) }
        if (deletedSession.deletedAt == null && messageIds.isNotEmpty()) MuseWidgetRefresher.refreshChatWidget(context)
        resultOf { cleanUnreferencedImages(messageIds.toSet(), generation, shared) }
            .onError { _, error -> Logger.w(TAG, "Could not clean up deleted session images", error) }
        // 记忆侧同步清理:会话行删了但摘要/事实还在,记忆页的记忆轴就还在显示它的卡片
        cleanSessionMemory(listOf(id))
        // v1.135-A: 清理该会话的视觉辅助缓存 sidecar,避免孤儿文件
        // i18n 示范改造点 1:原硬编码中文 "清理视觉缓存失败: $id" 改为
        // ErrorMessage.StorageError.IoError + sessionId 作为日志 metadata。
        // Locale 无关,toLogString() 输出 "[ERR:storage_io_error] Local storage read/write failed"
        resultOf { visionCache?.clearSession(id) }
            .onError { _, t ->
                Logger.w(
                    TAG,
                    "${ErrorMessage.StorageError.IoError.toLogString()} [sessionId=$id]",
                    t,
                )
            }
        // P3: 清理该会话的权限模式设置
        // i18n 示范改造点 2:原硬编码中文 "清理会话权限模式失败: $id" 改为
        // ErrorMessage.StorageError.IoError,与上条同 code 不同 metadata 区分场景。
        resultOf { sessionPermissionStore?.clearMode(id) }
            .onError { _, t ->
                Logger.w(
                    TAG,
                    "${ErrorMessage.StorageError.IoError.toLogString()} [sessionId=$id, scope=permission]",
                    t,
                )
            }
        // P2-4: 审计日志 — 删除会话
        resultOf { auditLogger?.log(category = "user_action", action = "delete_session", target = id) }
            .onError { _, error -> Logger.w(TAG, "永久删除后写入审计记录失败", error) }
        true
    }

    private suspend fun refreshFolderSessionCount(folderId: String?) {
        if (folderId != null) (folderDao ?: database.folderDao()).refreshSessionCount(folderId)
    }

    /**
     * 调记忆清理器并吞掉异常。
     *
     * 清理是收尾动作:它失败不该让已经把会话/消息删掉的删除流程抛错(那会让 UI 以为删除失败)。
     * 清理器内部已按步骤隔离失败,这里再包一层只是为了防御装配/取消以外的意外。
     */
    private suspend fun cleanSessionMemory(sessionIds: Collection<String>): Int {
        sessionIds.forEach { id -> io.zer0.memory.runtime.ConversationMemoryAuthorization.changeSession(id) { Unit } }
        val cleanup = sessionMemoryCleanup ?: return 0
        if (sessionIds.isEmpty()) return 0
        return resultOf { cleanup.cleanSessions(sessionIds) }
            .onError { msg, t -> Logger.w(TAG, "清理会话记忆失败: $msg", t) }
            .getOrNull() ?: 1
    }

    /** 重命名会话。 */
    suspend fun renameSession(id: String, title: String) {
        // H-SESS2: 原子 UPDATE,避免读-改-写并发丢失更新
        sessionDao.updateTitle(id, title, System.currentTimeMillis())
    }

    internal suspend fun renameTaskConversation(id: String, title: String): Boolean = title.isNotBlank() && editTaskConversationList {
        sessionDao.updateTaskTitle(id, title.trim(), System.currentTimeMillis()) == 1
    }

    /** Phase 8.2: 切换会话绑定的 Assistant。 */
    suspend fun setSessionAssistant(sessionId: String, assistantId: String, generation: Long): Boolean = database.withTransaction {
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withTransaction false
        val saved = sessionDao.setAssistantId(sessionId, assistantId) == 1
        check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
        saved
    }

    /** Phase 8.2: 切换会话置顶状态。 */
    suspend fun setSessionPinned(sessionId: String, pinned: Boolean): Boolean =
        editTaskConversationList { sessionDao.setPinned(sessionId, pinned) == 1 }

    private suspend fun editTaskConversationList(edit: suspend () -> Boolean): Boolean {
        val generation = ProcessWriteGate.generation
        return database.withTransaction {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withTransaction false
            val saved = edit()
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            saved
        }
    }

    /** Phase 8.2: 取会话绑定的 Assistant id(无则默认 'default')。 */
    suspend fun getAssistantId(sessionId: String): String {
        return sessionDao.getById(sessionId)?.assistantId ?: "default"
    }

    /**
     * v2.6.7 fix (AUDIT F16): 取某助手名下全部会话 id。
     *
     * 供 `search_conversation` 的跨会话检索一次性过滤，
     * 替代旧实现“每条结果都 getSessionById 一次”的 N+1 查询。
     */
    suspend fun sessionsOfAssistant(assistantId: String): List<String> = withContext(Dispatchers.IO) {
        resultOf { sessionDao.listIdsByAssistant(assistantId) }.getOrNull().orEmpty()
    }

    private suspend fun displayMessageId(raw: String): Uuid = messageDao.projectMessageId(raw)

    internal suspend fun inspectDisplayedFavorite(displayId: String, address: FavoriteAddress): FavoriteSourceLookup =
        database.withTransaction {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != address.generation ||
                displayMessageId(address.messageId).toString() != displayId
            ) return@withTransaction FavoriteSourceLookup.Missing
            val row = messageDao.getFavoriteMessageStates(listOf(address.messageId)).singleOrNull()
            if (row == null || !row.favorite || row.sessionId != address.sessionId || row.createdAt != address.createdAt) {
                return@withTransaction FavoriteSourceLookup.Missing
            }
            inspectFavoriteMessageSource(address.messageId)
        }

    internal suspend fun changeMessageFavorites(
        ids: Set<String>,
        change: MessageFavoriteChange,
        generation: Long,
        addresses: Map<String, FavoriteAddress> = emptyMap(),
        activeSession: String? = null,
    ): MessageFavoriteResult? = withContext(Dispatchers.IO) {
        withDatabaseRecovery("changeMessageFavorites") {
            database.withTransaction {
                if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withTransaction null
                val targets = mutableMapOf<String, FavoriteAddress>()
                for ((display, address) in addresses) {
                    if (display !in ids || address.generation != generation ||
                        displayMessageId(address.messageId).toString() != display
                    ) return@withTransaction null
                    targets[address.messageId] = address
                }
                val direct = ids - addresses.keys
                val requested = targets.keys + direct
                val current = requested.chunked(200).flatMap { messageDao.getFavoriteMessageStates(it) }.toMutableList()
                if (targets.isNotEmpty()) {
                    val byId = current.associateBy { it.id }
                    if (targets.any { (id, expected) ->
                            val row = byId[id]
                            row == null || row.sessionId != expected.sessionId || row.createdAt != expected.createdAt
                        }
                    ) return@withTransaction null
                }
                if (activeSession != null) {
                    val unresolved = direct - current.map { it.id }.toSet()
                    if (unresolved.isNotEmpty()) {
                        current += messageDao.legacyFavoriteKeys(activeSession).filter {
                            displayMessageId(it.id).toString() in unresolved
                        }
                    }
                    if (current.size != ids.size || current.any {
                            it.sessionId != activeSession || messageDao.getById(activeSession, it.id)?.superseded != false
                        }
                    ) return@withTransaction null
                }
                var changed = 0
                val updated = current.mapNotNull { message ->
                    val next = when (change) {
                        is MessageFavoriteChange.SetFavorite -> message.copy(favorite = change.value)
                        is MessageFavoriteChange.SetTag -> if (message.favorite) {
                            message.copy(
                                favoriteTag = change.tag,
                            )
                        } else {
                            return@mapNotNull null
                        }
                    }
                    if (next != message) {
                        when (change) {
                            is MessageFavoriteChange.SetFavorite -> messageDao.setFavorite(next.id, next.favorite)
                            is MessageFavoriteChange.SetTag -> messageDao.setMessageFavoriteTag(next.id, next.favoriteTag)
                        }
                        changed++
                    }
                    if (activeSession == null) next else next.copy(id = displayMessageId(next.id).toString())
                }
                check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
                MessageFavoriteResult(updated, changed)
            }
        }
    }

    internal fun observeRetainedFavorites() = messageDao.observeRetainedFavorites()

    internal suspend fun restoreRetainedFavorite(item: RetainedFavorite, generation: Long): Boolean = database.withTransaction {
        if (ProcessWriteGate.restoring || generation != ProcessWriteGate.generation) return@withTransaction false
        val owner = sessionDao.getById(item.sessionId) ?: return@withTransaction false
        if (!owner.acceptsRetainedFavorites()) return@withTransaction false
        val row = messageDao.getById(item.sessionId, item.id) ?: return@withTransaction false
        if (!row.superseded || row.contextOnly || row.deletedAt != null || row.createdAt != item.createdAt || row.favorite) {
            return@withTransaction false
        }
        messageDao.setFavorite(row.id, true)
        check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
        check(messageDao.getById(item.sessionId, item.id)?.favorite == true)
        true
    }

    internal suspend fun deleteRetainedFavorite(item: RetainedFavorite, generation: Long): Boolean = withContext(Dispatchers.IO) {
        val shared = mutableSetOf<String>()
        val purged = mutableSetOf(item.id)
        val deleted = database.withTransaction {
            if (ProcessWriteGate.restoring || generation != ProcessWriteGate.generation) return@withTransaction false
            val session = sessionDao.getById(item.sessionId) ?: return@withTransaction false
            if (!session.acceptsRetainedFavorites()) return@withTransaction false
            val row = messageDao.getById(item.sessionId, item.id) ?: return@withTransaction false
            if (!row.superseded || row.contextOnly || row.favorite || row.deletedAt != null || row.createdAt != item.createdAt ||
                messageDao.hasRetainedChild(session.id, row.id)
            ) {
                return@withTransaction false
            }
            shared += referencedSidecars(listOf(item.id))
            deleteMessageAndCheckpoints(row.id)
            check(messageDao.getByMessageId(row.id) == null)
            // 只有最后一个依赖已明确删除，才可回收从未作为收藏保留的上下文。
            val parentId = row.parentMessageId ?: row.parentGroupId
            if (session.isAgentSession && parentId != null) {
                val parent = messageDao.getById(session.id, parentId)
                if (parent != null && parent.contextOnly && parent.superseded && !parent.favorite &&
                    parent.role == MessageRole.USER.name && parent.deletedAt == null &&
                    !messageDao.hasRetainedChild(session.id, parent.id)
                ) {
                    shared += referencedSidecars(listOf(parent.id))
                    purged += parent.id
                    deleteMessageAndCheckpoints(parent.id)
                    check(messageDao.getByMessageId(parent.id) == null)
                }
            }
            if (session.isLegacyMiniFavoriteContainer()) {
                val remaining = messageDao.getMessageIdsBySessionId(session.id)
                if (remaining.isEmpty()) check(sessionDao.deleteSessionRow(session.id) == 1)
                else sessionDao.setMessageCount(session.id, remaining.size)
            }
            check(!ProcessWriteGate.restoring && generation == ProcessWriteGate.generation)
            true
        }
        if (deleted) {
            resultOf { cleanUnreferencedImages(purged, generation, shared) }
                .onError { _, error -> Logger.w(TAG, "Could not clean up a removed original", error) }
        }
        deleted
    }

    /** 功能1: 设置消息表情回应(null = 取消回应)。 */
    suspend fun setMessageReaction(messageId: String, reaction: String?) {
        messageDao.setReaction(messageId, reaction)
    }

    /**
     * v2.6.13: 取（或建）卡片收藏专用会话。
     *
     * 卡片本身不是消息，而收藏夹（[MessageDao.observeAllFavorites]）只认 messages 表，
     * 所以「收藏一张卡」= 在一个专用会话里落一条 `favorite = true` 的消息。
     *
     * 为什么专用会话 + 归档：
     *  - 专用会话：不往当前对话里塞一条用户会看到的记录，也不会把卡片源码带进上下文；
     *  - 归档：不进任务列表（[SessionDao.observeTaskSessions] 过滤 archived=1），
     *    但 [MessageDao.observeAllFavorites] 不按 archived 过滤，收藏页照常能看到；
     *  - 幂等：按标题复用，重复收藏不会每次新建会话。
     */
    /**
     * 该会话是否是卡片收藏的存储容器。
     *
     * 收藏内容以独立快照消息存在这个容器里，容器一旦被删，FK 级联会清空整个收藏夹。
     * 删除入口不止归档页（会话管理工具、web 网关、最近删除都能删），所以护栏放在 repository。
     */
    private suspend fun isCardFavoriteContainer(id: String): Boolean = sessionDao.getById(id)?.folderId == CARD_FAVORITE_SESSION_MARKER

    /** 解析收藏消息所属的真实会话 ID；卡片收藏容器或已不存在的会话返回 null。 */
    suspend fun resolveSourceSessionIdForMessage(messageId: String): String? = resolveFavoriteMessageSource(messageId)?.sessionId

    internal suspend fun resolveFavoriteMessageSource(messageId: String): FavoriteMessageSource? =
        (inspectFavoriteMessageSource(messageId) as? FavoriteSourceLookup.Available)?.source

    internal suspend fun inspectFavoriteMessageSource(messageId: String): FavoriteSourceLookup = withContext(Dispatchers.IO) {
        val row = messageDao.findFavoriteMessageSource(messageId) ?: return@withContext FavoriteSourceLookup.Missing
        when {
            row.folderId == CARD_FAVORITE_SESSION_MARKER -> {
                val container = sessionDao.getById(row.sessionId) ?: return@withContext FavoriteSourceLookup.Missing
                when {
                    container.isLegacyMiniFavoriteContainer() -> FavoriteSourceLookup.LegacySnapshot
                    container.isFavoriteSnapshotContainer() -> FavoriteSourceLookup.CardSnapshot
                    else -> FavoriteSourceLookup.OtherConversation
                }
            }
            row.externalA2aSession || row.isMiniPhone -> FavoriteSourceLookup.OtherConversation
            else -> FavoriteSourceLookup.Available(FavoriteMessageSource(row.sessionId, row.messageId, row.isAgentSession, row.superseded))
        }
    }

    suspend fun ensureCardFavoriteSession(): String = database.withTransaction { ensureCardContainer() }

    private suspend fun ensureCardContainer(): String {
        sessionDao.getByFolderId(CARD_FAVORITE_SESSION_MARKER)?.let { return it.id }
        val id = Uuid.random().toString()
        val now = System.currentTimeMillis()
        sessionDao.insert(
            SessionEntity(
                id = id,
                title = context.getString(R.string.card_favorite_session_title),
                createdAt = now,
                updatedAt = now,
                assistantId = "default",
                archived = true,
                // folderId 当“这是卡片收藏专用会话”的持久标记：不随语言/标题变化，
                // 也不会和真实文件夹（UUID）撞。归档后不进任务列表，用户看不到它。
                folderId = CARD_FAVORITE_SESSION_MARKER,
            ),
        )
        return id
    }

    /** 旧收藏按消息编号保存。只认正文一致的旧行，避免不同围栏互相覆盖或抹掉分组。 */
    suspend fun favoriteCard(cardId: String, language: String, content: String): Boolean = database.withTransaction {
        require(cardId.isNotBlank() && content.isNotBlank())
        val fence = language.lowercase().trim().ifBlank { "html" }
        val body = "```$fence\n$content\n```"
        val legacy = messageDao.getByMessageId(cardFavoriteMessageId(cardId).toString())
        val key = "$cardId\u0000$body"
        if (legacy != null && canReuseSnapshot(legacy, body)) {
            return@withTransaction restoreSnapshot(legacy)
        }
        saveSnapshot(key, body)
    }

    private suspend fun canReuseSnapshot(row: MessageEntity, body: String): Boolean {
        if (row.deletedAt != null || row.superseded || row.content != body || row.role != MessageRole.ASSISTANT.name) return false
        val owner = sessionDao.getById(row.sessionId) ?: return false
        return owner.isFavoriteSnapshotContainer() && !owner.isLegacyMiniFavoriteContainer()
    }

    private suspend fun restoreSnapshot(row: MessageEntity): Boolean {
        if (row.favorite) return false
        messageDao.setFavorite(row.id, true)
        check(messageDao.getByMessageId(row.id)?.favorite == true)
        return true
    }

    private suspend fun saveSnapshot(key: String, body: String): Boolean {
        // 叠加恢复会带来多个容器。主键在全库唯一，不能按最近一个容器判断是否已存在。
        var id = cardFavoriteMessageId(key)
        var conflict = 0
        while (true) {
            val previous = messageDao.getByMessageId(id.toString()) ?: break
            if (canReuseSnapshot(previous, body)) return restoreSnapshot(previous)
            // 同名旧私信、普通消息和已删除行都不能被 REPLACE；重试仍要命中同一个副本。
            id = cardFavoriteMessageId("snapshot:${++conflict}\u0000$key\u0000$body")
        }
        appendMessageInternal(
            sessionId = ensureCardContainer(),
            message = UIMessage(id = id, role = MessageRole.ASSISTANT, content = body, favorite = true),
        )
        return true
    }

    // 群消息与普通会话的表不同，收藏夹保存可独立阅读的公开正文副本。
    internal suspend fun favoriteGroupText(
        chatId: String,
        texts: Map<String, String>,
        generation: Long,
        cardKey: String? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        if (texts.isEmpty() || texts.values.any { it.isBlank() }) return@withContext false
        database.withTransaction {
            if (ProcessWriteGate.restoring || generation != ProcessWriteGate.generation) return@withTransaction false
            for (ids in texts.keys.chunked(500)) {
                if (database.groupChatMessageDao().countPublicMessages(chatId, ids) != ids.size) return@withTransaction false
            }
            for ((sourceId, text) in texts) {
                saveSnapshot("group:$chatId:$sourceId:${cardKey.orEmpty()}", text)
            }
            check(!ProcessWriteGate.restoring && generation == ProcessWriteGate.generation)
            true
        }
    }

    /** v1.104 U7: 观察所有已命名的收藏分组标签(去 NULL / 去重 / 升序)。 */
    fun observeAllFavoriteTags(): Flow<List<String>> {
        return messageDao.observeAllFavoriteTags()
    }

    /** v1.48: 按 id 删除单条消息(长按菜单"删除消息")。同时清理 FTS 索引。 */
    suspend fun deleteMessage(messageId: String) {
        deleteMessageTree(messageId)
    }

    internal suspend fun deleteMessageFromSession(messageId: String, sessionId: String, generation: Long): Set<String>? =
        deleteMessageTree(messageId, sessionId, generation)

    private suspend fun deleteMessageTree(messageId: String, sessionId: String? = null, generation: Long? = null): Set<String>? =
        withContext(Dispatchers.IO) {
            val cleanupGeneration = generation ?: ProcessWriteGate.generation
            val shared = mutableSetOf<String>()
            val visited = mutableSetOf<String>()
            val deleted = database.withTransaction {
                if (generation != null && (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation)) return@withTransaction null
                if (sessionId == null && messageDao.getByMessageId(messageId)?.superseded == true) return@withTransaction null
                if (sessionId != null) {
                    val session = sessionDao.getById(sessionId) ?: return@withTransaction null
                    val root = messageDao.getById(sessionId, messageId) ?: return@withTransaction null
                    if (session.deletedAt != null || session.archived || root.deletedAt != null || root.superseded) return@withTransaction null
                }
                // Keep the subtree lookup and deletion in the same transaction, so new children cannot be orphaned.
                val queue = ArrayDeque<String>()
                queue.add(messageId)
                while (queue.isNotEmpty()) {
                    val id = queue.removeFirst()
                    if (!visited.add(id)) continue
                    val owner = sessionId ?: messageDao.getByMessageId(id)?.sessionId ?: continue
                    messageDao.getChildrenByParentId(id).filter { it.sessionId == owner }
                        .forEach { child -> queue.add(child.id) }
                }
                val removed = linkedMapOf<String, Pair<Long, String>>()
                shared += referencedSidecars(visited)
                visited.forEach { id -> deleteMessageRow(id)?.let { removed[id] = it } }
                if (generation != null) check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
                removed
            } ?: return@withContext null
            if (generation == null || (!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)) {
                val deletedSessionId = deleted.values.firstOrNull()?.second
                if (deletedSessionId != null) {
                    MuseWidgetRefresher.refreshChatWidget(context)
                    val firstAffectedSeq = deleted.values.minOf { it.first }
                    // 事务已提交：立即失效摘要；失败只记日志，删除本身不能被记忆侧拖垮。
                    resultOf {
                        contextCheckpointInvalidator?.invalidateIfCovered(
                            sessionId = deletedSessionId,
                            firstAffectedSeq = firstAffectedSeq,
                            reason = "message_deleted",
                        )
                    }.onError { _, t -> Logger.w(TAG, "context checkpoint invalidation failed: ${t?.message ?: ""}") }
                }
                val imagesToRemove = if (sessionId == null) visited else deleted.keys
                resultOf { cleanUnreferencedImages(imagesToRemove, cleanupGeneration, shared) }
                    .onError { _, error -> Logger.w(TAG, "Could not clean up deleted message images", error) }
            }
            deleted.keys.toSet()
        }

    private data class DeletedChatMessages(
        val committed: List<ChatMessageAddress>,
        val removedIds: Set<String>,
        val shared: Set<String>,
    )

    internal suspend fun deleteChatMessages(
        sessionId: String,
        messageIds: Set<String>,
        includeFollowing: Boolean,
        previousTree: ConversationTree,
        generation: Long,
        stoppedOutboxId: String? = null,
        stoppedAssistantId: String? = null,
        allHistory: Boolean = false,
    ): Set<Uuid>? = withContext(Dispatchers.IO) {
        val removed = withDatabaseRecovery("deleteChatMessages") {
            database.withTransaction {
                if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withTransaction null
                val session = sessionDao.getById(sessionId) ?: return@withTransaction null
                if (session.deletedAt != null) return@withTransaction null
                val rows = messageDao.getChatMessageAddresses(sessionId, includeSuperseded = allHistory)
                val outboxDao = database.messageOutboxDao()
                val checkpoints = database.generationCheckpointDao()
                val pending = outboxDao.getBySessionId(sessionId)
                val uncommitted = pendingChatMessageAddresses(rows, pending, checkpoints.getBySession(sessionId))
                val addresses = rows + uncommitted
                val targets = if (allHistory) addresses.mapTo(HashSet()) { it.id } else messageIds
                val plan = planChatMessageDeletion(addresses, targets, includeFollowing, previousTree)
                val deleted = rows.filter { allHistory || it.id in plan.ids }
                val shared = referencedSidecars(deleted.map { it.id })
                deleted.forEach { deleteMessageAndCheckpoints(it.id) }
                val removedIds = plan.ids.toMutableSet()
                val uncommittedIds = uncommitted.mapTo(HashSet()) { it.id }
                // Outbox rows and checkpoints must close with the deletion transaction or they can replay it.
                var materializedUsers = 0
                pending.filter { row ->
                    allHistory || row.id == stoppedOutboxId || row.userMessageId in removedIds || row.assistantMessageId in removedIds
                }.forEach { row ->
                    if (!allHistory && row.userMessageId !in removedIds && row.userMessageId in uncommittedIds &&
                        messageDao.getByMessageId(row.userMessageId) == null
                    ) {
                        appendMessageInternal(sessionId, row.readUserMessage())
                        materializedUsers++
                    }
                    outboxDao.deleteById(row.id)
                    if (row.assistantMessageId in uncommittedIds) removedIds.add(row.assistantMessageId)
                }
                val storedIds = rows.mapTo(HashSet()) { it.id }
                if (stoppedAssistantId != null && stoppedAssistantId !in storedIds) removedIds.add(stoppedAssistantId)
                for (id in removedIds - storedIds) {
                    checkpoints.deleteByAssistantMessageId(id)
                    checkpoints.deleteByUserMessageId(id)
                }
                // Only queued drafts are editable. Do not rewrite the body of an already submitted request.
                outboxDao.getQueued(sessionId).forEach { entry ->
                    val source = entry.replyToMessageId ?: return@forEach
                    if (allHistory || source in removedIds) outboxDao.upsert(entry.withoutQueuedQuote())
                }
                if (allHistory) checkpoints.deleteBySession(sessionId)
                if (allHistory || deleted.isNotEmpty() || materializedUsers > 0) {
                    val previewId = if (uncommitted.isEmpty()) {
                        plan.previewId
                    } else {
                        val remaining = messageDao.getChatMessageAddresses(sessionId)
                        planChatMessageDeletion(remaining, emptySet(), false, previousTree).previewId
                    }
                    val preview = previewId?.let { messageDao.getById(sessionId, it) }
                    sessionDao.updatePreview(sessionId, preview?.let { previewText(it.content, it.id) }.orEmpty(), System.currentTimeMillis())
                    sessionDao.setMessageCount(sessionId, rows.size - deleted.size + materializedUsers)
                }
                check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
                DeletedChatMessages(deleted, removedIds, shared)
            }
        } ?: return@withContext null

        if (removed.committed.isNotEmpty()) {
            resultOf {
                contextCheckpointInvalidator?.invalidateIfCovered(sessionId, removed.committed.minOf { it.seq }, "message_deleted")
                MuseWidgetRefresher.refreshChatWidget(context)
            }.onError { _, error -> Logger.w(TAG, "Could not refresh derived state after deleting chat messages", error) }
            resultOf {
                cleanUnreferencedImages(removed.committed.mapTo(HashSet()) { it.id }, generation, removed.shared)
            }.onError { _, error -> Logger.w(TAG, "Could not clean up images after deleting chat messages", error) }
        }
        removed.removedIds.mapNotNullTo(HashSet(), Uuid::parseOrNull)
    }

    private suspend fun deleteMessageAndCheckpoints(messageId: String) {
        syncFtsDelete(messageId)
        messageDao.deleteById(messageId)
        database.generationCheckpointDao().deleteByAssistantMessageId(messageId)
        database.generationCheckpointDao().deleteByUserMessageId(messageId)
    }

    /** 删除单条消息行(FTS + messages + 检查点 + 冗余计数 + 预览),调用方负责事务。返回 (seq, sessionId)。 */
    private suspend fun deleteMessageRow(messageId: String, clearLaterCheckpoints: Boolean = true): Pair<Long, String>? {
        // v1.107 冗余: 先查出 sessionId,用于维护冗余计数
        val entity = messageDao.getByMessageId(messageId) ?: return null
        // v1.0.80 (M-1): 同步删除生成检查点 — 用户删除生成中断残留的消息后,
        // 若检查点仍在 DB,重启时 recoverInterruptedGenerations 会把该消息
        // "重建"复活(消息不存在且无更新消息时走重建分支)。删消息即删检查点,
        // 从源头阻止删除的消息在重启后复活。
        deleteMessageAndCheckpoints(messageId)
        // 用户反馈 2（v2.6.4）: 「截断的聊天删了又重新出现，还自动开始生成」。
        //
        // 原因：生成被中断时，checkpoint 的 assistantMessageId 可能与用户删的那条
        // 消息对不上（流式中断时预生成的 id 与实际落盘行可能不同），上面两条按 id
        // 精确删除就漏掉了。残留 checkpoint 在下次进会话时被 recoverInterruptedGenerations
        // 重建成一条新 assistant 消息，且用 cp.createdAt 排序 → 跑到消息列表末尾。
        //
        // 兜底：把该会话里 createdAt 不早于本条消息的 checkpoint 一并清掉。
        // 语义上安全 —— 比被删消息更早的 checkpoint 不属于本次删除范围，保留。
        if (clearLaterCheckpoints) {
            resultOf {
                database.generationCheckpointDao().deleteBySessionAndCreatedAtFrom(entity.sessionId, entity.createdAt)
            }.onError { _, t -> Logger.w(TAG, "清理残留 checkpoint 失败: ${t?.message ?: ""}") }
        }
        // v1.107 冗余: 递减 sessions.messageCount
        resultOf { if (!entity.superseded) sessionDao.incrementMessageCount(entity.sessionId, -1) }
            .onError { _, t -> Logger.w(TAG, "decrementMessageCount failed: ${t?.message ?: ""}") }
        // v1.0.80 (T-4): 删除后同步会话 preview — 若删的是最后一条消息,
        // 会话列表预览应回退到新的最后一条,否则仍显示已删消息文本。
        resultOf {
            val newLast = messageDao.getLastBySession(entity.sessionId)
            sessionDao.updatePreview(
                id = entity.sessionId,
                preview = newLast?.let { previewText(it.content, it.id) } ?: "",
                now = System.currentTimeMillis(),
            )
        }.onError { _, t -> Logger.w(TAG, "updatePreview after delete failed: ${t?.message ?: ""}") }
        return entity.seq to entity.sessionId
    }

    private suspend fun retryParent(previous: MessageEntity): MessageEntity? {
        if (previous.role != MessageRole.ASSISTANT.name || previous.deletedAt != null || previous.superseded) return null
        val parentId = previous.parentMessageId ?: previous.parentGroupId
        val parent = if (parentId != null) {
            messageDao.getById(previous.sessionId, parentId)
        } else {
            // 旧回复没有显式父键，按持久化顺序回溯，不能从当前屏幕猜测。
            messageDao.getHistoryUserBefore(previous.sessionId, previous.historyCursor().sequence, previous.createdAt, previous.id)
        }
        return parent?.takeIf { it.role == MessageRole.USER.name && it.deletedAt == null && !it.superseded }
    }

    internal data class RetrySource(val question: UIMessage, val saved: Boolean, val sequence: Long)

    internal suspend fun agentRetryQuestion(sessionId: String, previousId: String): RetrySource? = database.withTransaction {
        val previous = messageDao.getById(sessionId, previousId) ?: return@withTransaction null
        val question = retryParent(previous) ?: return@withTransaction null
        RetrySource(question.toUIMessage(), previous.favorite, previous.seq)
    }

    /** 由发布事务持有写锁，重新读取最新收藏状态；失败时连同新回复和发件箱回滚。 */
    internal suspend fun retireAgentReply(
        sessionId: String,
        assistantId: String,
        previousId: String,
        requestId: String,
        previousSequence: Long?,
    ): Long? {
        check(database.inTransaction())
        val session = sessionDao.getById(sessionId) ?: return null
        if (session.assistantId != assistantId || !session.isAgentSession || session.archived || session.deletedAt != null) return null
        val previous = messageDao.getById(sessionId, previousId) ?: return null
        if (previousSequence != null && previous.seq != previousSequence) return null
        if (retryParent(previous)?.id != requestId) return null
        // 先占用旧序号，直到新回复已分配更大的序号，防止分页和重启水位倒退。
        retireSavedMessage(previous, knownParent = requestId)
        return previous.seq
    }

    internal suspend fun completeAgentReplacement(sessionId: String, previousId: String, savedAtStart: Boolean) {
        val previous = checkNotNull(messageDao.getById(sessionId, previousId))
        check(previous.superseded)
        // 生成期间撤星只改变收藏状态，不授予删除原件的权限。
        if (!previous.favorite && !savedAtStart) {
            deleteMessageAndCheckpoints(previousId)
            check(messageDao.getByMessageId(previousId) == null)
        }
        refreshAgentTimeline(sessionId)
    }

    private suspend fun retireSavedMessage(message: MessageEntity, contextOnly: Boolean = false, knownParent: String? = null) {
        check(messageDao.retireMessage(message.sessionId, message.id, contextOnly, knownParent) == 1)
        syncFtsDelete(message.id)
        database.generationCheckpointDao().deleteByAssistantMessageId(message.id)
        database.generationCheckpointDao().deleteByUserMessageId(message.id)
    }

    private suspend fun refreshAgentTimeline(sessionId: String) {
        val last = messageDao.getRecentBySession(sessionId, 1).firstOrNull()
        sessionDao.setMessageCount(sessionId, messageDao.countBySession(sessionId))
        sessionDao.updatePreview(sessionId, last?.let { previewText(it.content, it.id) }.orEmpty(), System.currentTimeMillis())
    }

    internal suspend fun finishAgentRetry(sessionId: String, previousId: String, replacementId: String, seq: Long, generation: Long) {
        withContext(NonCancellable + Dispatchers.IO) {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withContext
            resultOf {
                // 提交与协程取消可能同时发生，只有持久化结果能决定清理哪组文件。
                val committed = messageDao.getById(sessionId, replacementId) != null
                if (committed) {
                    contextCheckpointInvalidator?.invalidateIfCovered(sessionId, seq, "message_regenerated")
                    MuseWidgetRefresher.refreshChatWidget(context)
                }
                val candidate = if (committed) previousId else replacementId
                if (messageDao.getByMessageId(candidate) == null) cleanUnreferencedImages(setOf(candidate), generation)
            }.onError { _, error -> Logger.w(TAG, "Could not refresh Agent retry state", error) }
        }
    }

    private suspend fun referencedSidecars(ids: Collection<String>): Set<String> =
        messageImageStore.deletionPaths(ids, messageDao::imageReferencesForDeletion)

    private suspend fun cleanUnreferencedImages(ids: Set<String>, generation: Long, shared: Set<String>? = null) {
        if (ids.isEmpty() || ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return
        val paths = shared ?: messageImageStore.storedFilePathsForMessages(ids)
        if (paths.isEmpty()) return
        database.withTransaction {
            val encoded = messageDao.getMessageImageFileReferences() + database.groupChatMessageDao().getImageFileReferences()
            val references = encoded.flatMapTo(HashSet()) { json.decodeFromString(urlListSerializer, it) }
            references.addAll(messageImageStore.draftImagePaths(database) ?: return@withTransaction)
            currentCoroutineContext().ensureActive()
            if (!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation) {
                messageImageStore.deleteSnapshotFilesNotReferenced(paths, references)
            }
        }
    }

    /** Phase 8.3: 观察跨会话的全部收藏消息(收藏面板用)。 */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal fun observeAllFavorites(): Flow<MessageFavorites> = ProcessWriteGate.restoreChanges.flatMapLatest {
        if (ProcessWriteGate.restoring) flowOf(MessageFavorites(emptyList(), emptySet()))
        else observeFavoriteRows(ProcessWriteGate.generation)
    }

    private fun observeFavoriteRows(generation: Long): Flow<MessageFavorites> = messageDao.observeAllFavorites()
        .map { rows ->
            val messages = rows.map { it.entity.toUIMessage() }
            val originalIds = rows.indices.associate { index ->
                val row = rows[index].entity
                messages[index].id.toString() to FavoriteAddress(row.id, row.sessionId, row.createdAt, generation)
            }
            check(originalIds.size == messages.size)
            val olderVersionIds = rows.indices.filter { rows[it].hasNewerVersion }.mapTo(HashSet()) { messages[it].id }
            MessageFavorites(messages, olderVersionIds, originalIds)
        }
        .distinctUntilChanged()
        .flowOn(Dispatchers.IO)

    /** 观察指定会话的消息列表(转 UIMessage)。 */
    fun observeMessages(sessionId: String): Flow<List<UIMessage>> {
        // H-SESS3: 限最近 OBSERVE_LIMIT 条,避免长会话全量加载 OOM;更早历史走分页加载
        return messageDao.observeRecentBySession(sessionId, OBSERVE_LIMIT)
            .mapLatest { entities -> projectMessagesForRead(entities) }
            .flowOn(Dispatchers.IO)
            .distinctUntilChanged()
    }

    /**
     * v1.53-A1: 分页加载 — 取指定会话最近 limit 条消息(按 createdAt 升序)。
     *
     * DAO 返回降序(最新在前),这里 reversed() 转为升序,便于直接渲染。
     * 用于初始加载,避免一次性加载全部消息导致卡顿/OOM。
     */
    suspend fun getRecentMessages(sessionId: String, limit: Int): List<UIMessage> = withContext(Dispatchers.IO) {
        projectMessagesForRead(messageDao.getRecentBySession(sessionId, limit).reversed())
    }

    internal suspend fun getRecentAgentContextMessages(sessionId: String, boundarySequence: Long, limit: Int): List<UIMessage> =
        withContext(Dispatchers.IO) {
            projectMessagesForRead(messageDao.getRecentAgentContextMessages(sessionId, boundarySequence, limit).reversed())
        }

    /** 新对话链路读取当前窗口消息；按请求顺序返回，并复用完整 legacy 字段投影。 */
    suspend fun getMessagesForConversationWindow(messageIds: List<String>): List<UIMessage> = withContext(Dispatchers.IO) {
        val ids = messageIds.filter(String::isNotBlank).distinct()
        if (ids.isEmpty()) return@withContext emptyList()
        val byId = messageDao.getByIds(ids).filterNot { it.superseded }.associateBy { it.id }
        val ordered = ids.mapNotNull(byId::get)
        val projectedById = projectMessagesInOrder(ordered).associateBy { it.id.toString() }
        ids.mapNotNull(projectedById::get)
    }

    /** Returns true if a non-deleted message with [messageId] exists in [sessionId]. */
    suspend fun messageExistsInSession(sessionId: String, messageId: String): Boolean = withContext(Dispatchers.IO) {
        messageDao.existsInSession(sessionId, messageId)
    }

    /** 计划卡恢复用:读取会话中已持久化的工具展示消息,不受聊天首屏分页限制。 */
    suspend fun getToolCallMessages(sessionId: String): List<UIMessage> = withContext(Dispatchers.IO) {
        messageDao.getToolCallMessagesBySession(sessionId).map { it.toUIMessage() }
    }

    /** 每日总结用:读取指定本地日历区间内的用户消息。 */
    suspend fun getUserMessagesBetween(fromCreatedAt: Long, toCreatedAt: Long, limit: Int): List<UIMessage> = withContext(Dispatchers.IO) {
        messageDao.getUserMessagesBetween(fromCreatedAt, toCreatedAt, limit).map { it.toUIMessage() }
    }

    internal suspend fun getBriefingSourceCandidates(from: Long, until: Long): List<MessageEntity> =
        messageDao.getBriefingSourceCandidates(from, until)

    internal suspend fun getBriefingTreeMessages(sessionId: String): List<UIMessage> =
        messageDao.getBriefingTreeRows(sessionId).mapNotNull(DailyBriefingTreeRow::toTreeMessage)

    internal suspend fun getBriefingFollowUp(id: String): io.zer0.muse.data.proactive.PendingThoughtEntity? =
        database.pendingThoughtDao().getById(id)

    internal fun observeBriefingSourceChanges(): Flow<Set<String>> =
        database.invalidationTracker.createFlow("messages", "sessions", "assistants", "pending_thought")

    internal val briefingImages by lazy {
        io.zer0.muse.data.DailyBriefingImages(java.io.File(context.filesDir, "muse_images"))
    }

    internal fun historyForModel(sessionId: String, messages: List<UIMessage>): List<UIMessage> {
        val briefingId = io.zer0.muse.data.briefingSeedId(sessionId)
        return messages.filterNot { message ->
            message.role == MessageRole.ASSISTANT &&
                (message.id.toString() == briefingId || isPrivateReply(message.id.toString()))
        }
    }

    /** Validates a paged summary against the durable history of a plain, linear conversation. */
    internal suspend fun verifyPagedCheckpointSources(
        checkpoint: io.zer0.memory.summary.ContextCheckpointEntity,
        sourceIds: List<String>,
        window: List<UIMessage>,
        requireLatestWindow: Boolean = true,
    ): Set<String>? = withContext(Dispatchers.IO) {
        database.withTransaction {
            val sessionId = checkpoint.sessionId
            val session = sessionDao.getById(sessionId) ?: return@withTransaction null
            if (session.deletedAt != null || session.ignoreMemory || session.isAgentSession || session.isMiniPhone ||
                session.externalA2aSession || session.assistantId != checkpoint.assistantId ||
                checkpoint.summary.isBlank() || checkpoint.sourceStartSeq != 1L || sourceIds.isEmpty() ||
                messageDao.hasChatVariants(sessionId)
            ) {
                return@withTransaction null
            }

            val addresses = messageDao.getChatMessageAddresses(sessionId)
            val firstWindowId = window.firstOrNull()?.id?.toString()
            val windowStart = if (requireLatestWindow) addresses.size - window.size else addresses.indexOfFirst { it.id == firstWindowId }
            val windowEnd = windowStart + window.size
            if (windowStart <= 0 || window.firstOrNull()?.role != MessageRole.USER ||
                window.lastOrNull()?.role != MessageRole.USER || windowEnd > addresses.size ||
                !isLinearCheckpointHistory(addresses.subList(0, windowEnd))
            ) {
                return@withTransaction null
            }

            val prefix = addresses.take(sourceIds.size)
            val boundary = prefix.lastOrNull() ?: return@withTransaction null
            if (prefix.map { it.id } != sourceIds || boundary.id != checkpoint.lastCoveredMessageId ||
                boundary.seq != checkpoint.coveredSeq || boundary.role != MessageRole.ASSISTANT.name ||
                sourceIds.size > windowStart
            ) {
                return@withTransaction null
            }

            val matchesWindow = window.indices.all { index ->
                val row = addresses[windowStart + index]
                val message = window[index]
                row.id == message.id.toString() && row.seq == message.seq && row.commitSeq == message.commitSeq &&
                    row.role == message.role.name && message.toolCallInfo == null && message.toolCalls.isNullOrEmpty() &&
                    message.toolCallId == null && message.callReceipt == null
            }
            if (!matchesWindow) return@withTransaction null

            val briefingId = io.zer0.muse.data.briefingSeedId(sessionId)
            val earlierIds = addresses.subList(0, windowStart).map { it.id }
            val earlierRowsCanEnterModel = earlierIds.chunked(200).all { ids ->
                val rows = messageDao.getByIds(ids)
                rows.size == ids.size && rows.all { row ->
                    row.sessionId == sessionId && row.deletedAt == null && row.toolCallInfoJson == null &&
                        row.callReceiptJson == null && (
                            row.role != MessageRole.ASSISTANT.name ||
                                (row.id != briefingId && !isPrivateReply(row.id) && !MessageMarkers.isMissingVisibleReply(row.content))
                            )
                }
            }
            if (earlierRowsCanEnterModel) sourceIds.toSet() else null
        }
    }

    private fun isLinearCheckpointHistory(rows: List<ChatMessageAddress>): Boolean {
        val hasCommitOrder = rows.firstOrNull()?.commitSeq?.let { it > 0L } == true
        val groups = HashSet<String>()
        return rows.indices.all { index ->
            val row = rows[index]
            val previous = rows.getOrNull(index - 1)
            val expectedRole = if (index % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT
            // A gap or ambiguous parent could hide an edited or deleted turn in the summarized prefix.
            val hasStableOrder = row.seq == index + 1L && if (hasCommitOrder) {
                row.commitSeq > (previous?.commitSeq ?: 0L)
            } else {
                row.commitSeq == 0L
            }
            val parent = previous?.id
            hasStableOrder && row.role == expectedRole.name && row.variantIndex == 0 &&
                groups.add(row.variantGroupId ?: row.id) &&
                (row.parentMessageId == null || row.parentMessageId == parent) &&
                (row.parentGroupId == null || row.parentGroupId == parent || row.parentGroupId == previous?.variantGroupId)
        }
    }

    internal suspend fun visibleCheckpointSources(sessionId: String, assistantId: String, requiredIds: Set<String>): Set<String> =
        withContext(Dispatchers.IO) {
            database.withTransaction {
                val session = sessionDao.getById(sessionId)
                if (session == null || session.deletedAt != null || session.ignoreMemory || session.assistantId != assistantId) {
                    return@withTransaction emptySet()
                }
                val briefingId = io.zer0.muse.data.briefingSeedId(sessionId)
                getVisibleMessageIds(sessionId, requiredIds).filterTo(mutableSetOf()) { it != briefingId && !isPrivateReply(it) }
            }
        }

    private fun isPrivateReply(messageId: String): Boolean = io.zer0.muse.devicecontext.isDeviceContextReply(context, messageId)

    /**
     * v1.53-A1: 分页加载 — 取有效序列早于 beforeSeq 的 limit 条消息(升序)。
     *
     * 用于上滑加载更多:以当前列表最早一条消息的有效序列为锚点,取更早的历史。
     * 返回升序,可直接前置拼接到现有 messages 列表。
     */
    suspend fun getOlderMessages(sessionId: String, beforeSeq: Long, limit: Int): List<UIMessage> = withContext(Dispatchers.IO) {
        projectMessagesForRead(messageDao.getOlderBySession(sessionId, beforeSeq, limit).reversed())
    }

    /**
     * v1.0.72: 取指定时间之后(含)的用户消息(升序,限量)。
     * 今日总结 Worker 用:汇总当天用户说了什么,作为 LLM 生成素材。
     */
    suspend fun getUserMessagesSince(fromCreatedAt: Long, limit: Int): List<UIMessage> = withContext(Dispatchers.IO) {
        messageDao.getUserMessagesSince(fromCreatedAt, limit).map { it.toUIMessage() }
    }

    /**
     * v1.0.51: 一次性获取指定会话的【全量】消息(按 createdAt 升序),供存量记忆迁移 backfill 用。
     *
     * 与 [observeMessages] / [getRecentMessages] 的差异:不走分页 limit,加载完整历史。
     * backfill 需要全量 messages 喂给 SessionSummaryManager.rollingSummary 重建摘要。
     * 用 Flow.first() 拿一次性快照,不持续观察。
     */
    suspend fun getAllMessagesForBackfill(sessionId: String): List<UIMessage> = withContext(Dispatchers.IO) {
        messageDao.observeBySession(sessionId).first().filter { it.deletedAt == null && !it.superseded }.map { it.toUIMessage() }
    }

    /**
     * v2.x 导入预热:一次性读取会话全部有效消息(升序,排除软删除)。
     *
     * 与 [getRecentMessages] 的窗口加载不同,此处不走 limit —— 预热轮需要把导入的
     * 完整历史交给 token 预算截断(见 WarmupHistory),而不是先按条数砍掉。
     */
    suspend fun getAllMessagesForWarmup(sessionId: String): List<UIMessage> = withContext(Dispatchers.IO) {
        messageDao.observeBySession(sessionId).first()
            .filter { it.deletedAt == null && !it.superseded }
            .map { it.toUIMessage() }
    }

    internal fun observeExportableSessions(): Flow<List<SessionEntity>> = sessionDao.observeAll().map { sessions ->
        sessions.filter { it.deletedAt == null && !it.isMiniPhone && !it.externalA2aSession && it.folderId != CARD_FAVORITE_SESSION_MARKER }
    }

    internal suspend fun readSessionForExport(id: String, createdAt: Long): Pair<SessionEntity, List<UIMessage>>? =
        withContext(Dispatchers.IO) {
            val generation = ProcessWriteGate.generation
            database.withTransaction {
                if (ProcessWriteGate.restoring) return@withTransaction null
                val session = getSearchConversation(id)?.takeIf { it.createdAt == createdAt } ?: return@withTransaction null
                val messages = projectMessagesForRead(messageDao.getRecentBySession(id, Int.MAX_VALUE).asReversed())
                if (ProcessWriteGate.restoring || generation != ProcessWriteGate.generation) return@withTransaction null
                session to messages
            }
        }

    internal suspend fun readMessagesForExport(sessionId: String): List<UIMessage> = withContext(Dispatchers.IO) {
        database.withTransaction {
            val session = sessionDao.getById(sessionId)
            if (session == null || session.deletedAt != null) return@withTransaction emptyList()
            projectMessagesForRead(messageDao.getRecentBySession(sessionId, Int.MAX_VALUE).asReversed())
        }
    }

    internal suspend fun getVisibleMessageIds(sessionId: String, ids: Set<String>): Set<String> =
        ids.chunked(500).flatMap { messageDao.getVisibleMessageIds(sessionId, it) }.toSet()

    /** v2.x 导入预热:首轮成功回复后清除标记(幂等;清除失败不阻断主流程)。 */
    suspend fun clearWarmupPending(sessionId: String) {
        resultOf { sessionDao.setWarmupPending(sessionId, false) }
            .onError { msg, _ -> Logger.w(TAG, "clearWarmupPending failed: $msg") }
    }

    /**
     * v1.0.51: 一次性获取所有未归档未删除的会话(含 Agent 会话),供存量记忆迁移遍历用。
     *
     * 用 Flow.first() 拿一次性快照,不持续观察。backfill 只关心启动时刻的 session 列表。
     */
    suspend fun getAllActiveSessionsForBackfill(): List<SessionEntity> = withContext(Dispatchers.IO) {
        sessionDao.observeActive().first()
    }

    /**
     * v1.0.52: 获取指定助手最近 N 条会话(供 Recent Chats Reference 注入 system prompt)。
     *
     * 排除已归档/软删除/Agent Tab 会话,按 updatedAt DESC 限制条数。
     * 调用方(SystemPromptAssembler.buildRecentChatsSection)用标题 + lastMessagePreview
     * 构造简洁的最近对话列表,让 LLM 感知用户近期上下文,但不作为指令执行。
     */
    suspend fun getRecentByAssistant(assistantId: String, limit: Int): List<SessionEntity> = withContext(Dispatchers.IO) {
        sessionDao.getRecentByAssistant(assistantId, limit)
    }

    /** v1.53-A1: 会话消息总数(分页判断 hasMoreHistory 用)。 */
    suspend fun getMessageCount(sessionId: String): Int = messageDao.countBySession(sessionId)

    /** 单会话实测用量合计(token 消耗自查用;只计有实测 token 的助手消息)。 */
    suspend fun getUsageTotalsBySession(sessionId: String): SessionUsageAggregate = withContext(Dispatchers.IO) {
        messageDao.usageTotalsBySession(sessionId)
    }

    /** 持久化一条消息,返回其 id。同时更新会话的 updatedAt + lastMessagePreview + FTS 索引。 */
    suspend fun appendMessage(sessionId: String, message: UIMessage): String {
        // H-SESS1: 跨表(messages + FTS + sessions)用事务包裹,保证一致性
        return withDatabaseRecovery("appendMessage") {
            withContext(Dispatchers.IO) {
                database.withTransaction {
                    appendMessageInternal(sessionId, message)
                }
            }
        }
    }

    /** Persists an imported message within the caller's transaction. */
    internal suspend fun appendImportedMessage(sessionId: String, message: UIMessage) {
        check(database.inTransaction())
        appendMessageInternal(sessionId, message, strictWrites = true)
    }

    internal suspend fun appendForwardedText(
        sourceSessionId: String,
        sourceMessageId: Uuid,
        targetSessionId: String,
        message: UIMessage,
        generation: Long,
    ): ForwardMessageResult = withDatabaseRecovery("appendForwardedText") {
        withContext(Dispatchers.IO) {
            database.withTransaction {
                if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withTransaction ForwardMessageResult.SourceUnavailable
                val target = sessionDao.getById(targetSessionId)
                if (target?.canReceiveForwardedText(sourceSessionId) != true) return@withTransaction ForwardMessageResult.TargetUnavailable
                val existing = messageDao.getByMessageId(message.id.toString())
                if (existing != null) {
                    val identical = existing.sessionId == targetSessionId && existing.deletedAt == null &&
                        existing.role == MessageRole.USER.name && existing.content == message.content
                    return@withTransaction if (identical) ForwardMessageResult.Saved else ForwardMessageResult.Failed
                }
                val sourceSession = sessionDao.getById(sourceSessionId)
                val source = messageDao.getById(sourceSessionId, sourceMessageId.toString())
                if (sourceSession == null || sourceSession.deletedAt != null || source == null || source.deletedAt != null ||
                    source.toolCallInfoJson != null || (source.role != MessageRole.USER.name && source.role != MessageRole.ASSISTANT.name)
                ) {
                    return@withTransaction ForwardMessageResult.SourceUnavailable
                }
                appendMessageInternal(targetSessionId, message)
                check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
                ForwardMessageResult.Saved
            }
        }
    }

    /** Compare and update the original row in one transaction. A deleted call must never be recreated. */
    internal suspend fun removeCallTranscript(
        sessionId: String,
        assistantId: String,
        source: UIMessage,
        generation: Long,
    ): Boolean = withDatabaseRecovery("removeCallTranscript") {
        database.withTransaction {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation ||
                sessionDao.getById(sessionId)?.canStoreCallReceipt(assistantId) != true
            ) return@withTransaction false
            val receipt = source.callReceipt ?: return@withTransaction false
            if (source.id != receipt.callId || !receipt.hasRemovableTranscript()) return@withTransaction false
            val row = messageDao.getById(sessionId, source.id.toString()) ?: return@withTransaction false
            if (row.deletedAt != null || row.superseded ||
                !callReceiptRemovalVersionMatches(receipt, source.content, row.callReceiptJson?.decodeCallReceipt(), row.content)
            ) return@withTransaction false
            val retained = receipt.withoutTranscript()
            val updated = retained.toHistoryMessage()
            messageDao.upsert(row.copy(content = updated.content, callReceiptJson = AppJson.encodeToString(CallReceipt.serializer(), retained)))
            database.messagePartDao().deleteByMessage(row.id)
            syncFtsDelete(row.id)
            if (updated.content.isNotBlank()) syncFtsInsert(row.id, updated.content)
            if (messageDao.getLastBySession(sessionId)?.id == row.id) updateSessionPreview(sessionId, updated)
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            true
        }
    }

    internal suspend fun appendLiveCallReceipt(
        sessionId: String,
        assistantId: String,
        receipt: CallReceipt,
        generation: Long,
    ): UIMessage? = withDatabaseRecovery("appendLiveCallReceipt") {
        withContext(Dispatchers.IO) {
            database.withTransaction {
                if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation ||
                    receipt.startedAt <= 0L || receipt.endedAt < receipt.startedAt
                ) {
                    return@withTransaction null
                }
                val session = sessionDao.getById(sessionId)
                if (session?.canStoreCallReceipt(assistantId) != true) return@withTransaction null

                val id = receipt.callId.toString()
                val existing = messageDao.getByMessageId(id)
                if (existing != null) {
                    if (existing.sessionId != sessionId || existing.deletedAt != null) return@withTransaction null
                    return@withTransaction existing.toUIMessage().takeIf { it.callReceipt?.callId == receipt.callId }
                }
                appendMessageInternal(sessionId, receipt.toHistoryMessage())
                val stored = checkNotNull(messageDao.getById(sessionId, id)).toUIMessage()
                check(stored.callReceipt == receipt)
                check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
                stored
            }
        }
    }

    internal suspend fun appendQueuedMessages(sessionId: String, messages: List<UIMessage>, generation: Long): List<UIMessage> =
        withDatabaseRecovery("appendQueuedMessages") {
            withContext(Dispatchers.IO) {
                database.withTransaction {
                    check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
                    val session = sessionDao.getById(sessionId)
                    check(session != null && session.deletedAt == null && !session.archived)
                    val dao = database.messageOutboxDao()
                    val accepted = messages.filter { message ->
                        val id = message.id.toString()
                        dao.deleteQueued(sessionId, listOf(id)) == 1 && messageDao.getByMessageId(id) == null
                    }
                    accepted.forEach { appendMessageInternal(sessionId, it) }
                    check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
                    accepted
                }
            }
        }

    internal suspend fun appendScheduledMessage(pending: PendingMessage, generation: Long, now: Long): ScheduledMessageDelivery =
        withDatabaseRecovery("appendScheduledMessage") {
            withContext(Dispatchers.IO) {
                database.withTransaction {
                    if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) {
                        return@withTransaction ScheduledMessageDelivery.RETRY
                    }
                    val session = sessionDao.getById(pending.sessionId)
                    if (session == null || session.deletedAt != null) {
                        return@withTransaction ScheduledMessageDelivery.SESSION_UNAVAILABLE
                    }
                    if (session.archived) return@withTransaction ScheduledMessageDelivery.RETRY
                    val messageId = pending.deliveredMessageId
                    if (messageDao.getByMessageId(messageId.toString()) == null) {
                        appendMessageInternal(
                            session.id,
                            UIMessage(id = messageId, role = MessageRole.USER, content = pending.content, createdAt = now),
                        )
                    }
                    check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
                    ScheduledMessageDelivery.DELIVERED
                }
            }
        }

    internal val proactiveNotificationSources by lazy {
        io.zer0.muse.proactive.ProactiveNotificationSources(database)
    }

    internal suspend fun getProactiveInboxContent(assistantId: String, sessionId: String, messageId: String): String? {
        if (!messageId.startsWith("proactive-inbox:")) return null
        return database.agentMessageDao().observeUserInboxMessage("local-user:$messageId").first()
            ?.takeIf { it.fromAgentId == assistantId && it.originSessionId == sessionId }
            ?.content
    }

    internal suspend fun appendProactiveUserDelivery(
        sessionId: String,
        message: UIMessage,
        assistantId: String,
        assistantName: String,
        commitAdditionalRows: suspend (messageId: String) -> Unit,
    ): String? = appendProactiveUserDelivery(
        sessionId, message, assistantId, assistantName, ProactiveDeliveryChannel.BOTH, commitAdditionalRows,
    )

    internal suspend fun appendProactiveUserDelivery(
        sessionId: String,
        message: UIMessage,
        assistantId: String,
        assistantName: String,
        channel: ProactiveDeliveryChannel,
        commitAdditionalRows: suspend (messageId: String) -> Unit,
    ): String? {
        val generation = ProcessWriteGate.generation
        suspend fun commit(messageId: String) {
            val origin = checkNotNull(sessionDao.getById(sessionId))
            check(origin.assistantId == assistantId && origin.deletedAt == null && !origin.archived)
            commitAdditionalRows(messageId)
            if (channel != ProactiveDeliveryChannel.CONVERSATION) {
                database.recordLocalUserDelivery(
                    assistantId = assistantId,
                    originSessionId = sessionId,
                    messageId = messageId,
                    content = message.content,
                    createdAt = message.createdAt,
                    senderName = assistantName,
                )
            }
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
        }
        if (channel != ProactiveDeliveryChannel.INBOX) {
            return appendMessageWithTransaction(sessionId, message) { commit(it) }
        }
        return withDatabaseRecovery("appendProactiveUserDelivery") {
            withContext(Dispatchers.IO) {
                database.withTransaction {
                    val messageId = "proactive-inbox:${message.id}"
                    commit(messageId)
                    messageId
                }
            }
        }
    }

    /** 主动消息的结果账必须和会话消息、FTS 及计数投影一起提交。 */
    suspend fun appendMessageWithTransaction(
        sessionId: String,
        message: UIMessage,
        commitAdditionalRows: suspend (messageId: String) -> Unit,
    ): String? = withDatabaseRecovery("appendMessageWithTransaction") {
        withContext(Dispatchers.IO) {
            database.withTransaction {
                val session = sessionDao.getById(sessionId)
                if (session == null || session.deletedAt != null) return@withTransaction null
                val messageId = appendMessageInternal(sessionId, message)
                check(messageDao.getById(sessionId, messageId) != null) {
                    "会话消息在事务中写入后无法读回: $messageId"
                }
                commitAdditionalRows(messageId)
                check(messageDao.getById(sessionId, messageId) != null) {
                    "附加事务写入后会话消息缺失: $messageId"
                }
                messageId
            }
        }
    }

    internal suspend fun handoffDisplayId(rawId: String): String = displayMessageId(rawId).toString()

    internal suspend fun handoffSource(
        sessionId: String,
        displayId: String,
        createdAt: Long,
        generation: Long,
        address: FavoriteAddress? = null,
    ): MessageEntity? = database.withTransaction {
        if (sessionId.isBlank() || ProcessWriteGate.restoring || generation != ProcessWriteGate.generation) return@withTransaction null
        val raw = when {
            address != null -> address.takeIf {
                it.generation == generation && it.sessionId == sessionId && it.createdAt == createdAt
            }?.messageId
            messageDao.containsMessageId(displayId) -> displayId
            else -> messageDao.legacyFavoriteKeys(sessionId).filter {
                it.createdAt == createdAt && it.sessionId == sessionId && handoffDisplayId(it.id) == displayId
            }.singleOrNull()?.id
        } ?: return@withTransaction null
        val row = messageDao.getById(sessionId, raw) ?: return@withTransaction null
        row.takeIf {
            it.createdAt == createdAt && it.deletedAt == null && !it.superseded &&
                handoffDisplayId(raw) == displayId && !ProcessWriteGate.restoring && generation == ProcessWriteGate.generation
        }
    }

    internal suspend fun deferredReceipt(
        sessionId: String,
        receiptId: String,
        origin: DelegationOrigin?,
        generation: Long,
    ): DeferredReceiptState? = database.withTransaction {
        val session = sessionDao.getById(sessionId) ?: return@withTransaction null
        if (session.deletedAt != null || session.archived || session.isMiniPhone || session.externalA2aSession ||
            ProcessWriteGate.restoring || generation != ProcessWriteGate.generation
        ) return@withTransaction null
        if (origin != null && !currentReceiptOrigin(origin, session)) return@withTransaction null
        val receipt = messageDao.getById(sessionId, receiptId)
        if (receipt == null) {
            if (messageDao.containsMessageId(receiptId)) return@withTransaction null
            return@withTransaction DeferredReceiptState(null, false)
        }
        if (receipt.role != MessageRole.ASSISTANT.name || receipt.parentMessageId != origin?.anchorMessageId ||
            (origin != null && receipt.variantGroupId != io.zer0.muse.data.chat.delegationReceiptGroupId(receiptId))
        ) return@withTransaction null
        DeferredReceiptState(sessionId, receipt.deletedAt != null || receipt.superseded)
    }

    private suspend fun currentReceiptOrigin(origin: DelegationOrigin, session: SessionEntity): Boolean {
        if (origin.sessionId != session.id || origin.assistantId != null && origin.assistantId != session.assistantId) return false
        val anchor = messageDao.getById(session.id, origin.anchorMessageId) ?: return false
        if (!origin.acceptsReceiptAnchor(session.isAgentSession, anchor)) return false
        if (origin.assistantId != null && database.assistantDao().getById(session.assistantId)?.enabled != true) return false
        if (origin.surface != DelegationOrigin.Surface.AGENT) return true
        val run = database.taskRunDao().getById(origin.runId) ?: return false
        val task = database.botTaskDao().getById(run.taskId) ?: return false
        return task.originSessionId == session.id && task.requestMessageId == origin.anchorMessageId &&
            task.revision == run.taskRevision && database.taskRunDao().latestByTask(task.taskId)?.runId == origin.runId &&
            database.botBindingDao().getById(session.assistantId)?.enabled == true &&
            sessionDao.canReadAgentChatHistory(session.assistantId, session.id)
    }

    internal suspend fun appendAnchoredDelegationReceipt(
        message: UIMessage,
        origin: DelegationOrigin,
        generation: Long,
        canCommit: () -> Boolean = { true },
    ): Boolean =
        withDatabaseRecovery("appendAnchoredDelegationReceipt") {
            withContext(Dispatchers.IO) {
                database.withTransaction {
                    if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation || !canCommit()) {
                        return@withTransaction false
                    }
                    val session = sessionDao.getById(origin.sessionId) ?: return@withTransaction false
                    if (session.deletedAt != null || (origin.assistantId != null && session.assistantId != origin.assistantId)) {
                        return@withTransaction false
                    }
                    val anchor = messageDao.getById(origin.sessionId, origin.anchorMessageId) ?: return@withTransaction false
                    if (session.archived || session.isMiniPhone || session.externalA2aSession ||
                        message.delegationReceiptAnchor != anchor.id || !currentReceiptOrigin(origin, session)
                    ) return@withTransaction false
                    val receipt = messageDao.getById(session.id, message.id.toString())
                    if (receipt != null) {
                        return@withTransaction receipt.sessionId == session.id && receipt.parentMessageId == anchor.id &&
                            receipt.role == MessageRole.ASSISTANT.name && receipt.deletedAt == null && !receipt.superseded &&
                            receipt.variantGroupId == message.variantGroupId
                    }
                    if (messageDao.containsMessageId(message.id.toString())) return@withTransaction false
                    appendMessageInternal(session.id, message, updateTimeline = false)
                    check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation && canCommit())
                    true
                }
            }
        }

    internal suspend fun commitAgentInput(
        sessionId: String,
        message: UIMessage,
        replacedMessageId: String?,
        textDraftClaim: AgentTextDraftClaim? = null,
        appendEvent: suspend () -> Unit,
    ): Set<String>? = withDatabaseRecovery("commitAgentInput") {
        withContext(Dispatchers.IO) {
            val removed = mutableListOf<String>()
            val purged = mutableSetOf<String>()
            var shared = emptySet<String>()
            val generation = ProcessWriteGate.generation
            val messageId = message.id.toString()
            var writingNewMessage = false
            val committed = try {
                database.withTransaction {
                    val session = sessionDao.getById(sessionId)
                    if (session == null || session.deletedAt != null) return@withTransaction false
                    if (messageDao.getByMessageId(messageId) != null) return@withTransaction false
                    if (textDraftClaim != null) {
                        if (session.archived || session.assistantId != textDraftClaim.botId ||
                            ProcessWriteGate.restoring || ProcessWriteGate.generation != textDraftClaim.generation
                        ) {
                            return@withTransaction false
                        }
                        val dao = database.messageOutboxDao()
                        val queueId = agentTextDraftRowId(sessionId)
                        val drafts = dao.getById(queueId).agentTextDraftItems(sessionId)
                        val ids = textDraftClaim.items.map { it.id }.toSet()
                        if (ids.isEmpty() || drafts.filter { it.id in ids } != textDraftClaim.items) return@withTransaction false
                        val remaining = drafts.filterNot { it.id in ids }
                        if (remaining.isEmpty()) dao.deleteById(queueId) else dao.upsert(agentTextDraftRow(sessionId, remaining))
                    }
                    if (replacedMessageId != null) {
                        val original = messageDao.getById(sessionId, replacedMessageId)
                        if (original?.role != MessageRole.USER.name || original.superseded || original.deletedAt != null) return@withTransaction false
                        val pending = ArrayDeque<String>()
                        val seen = mutableSetOf<String>()
                        pending.add(replacedMessageId)
                        while (pending.isNotEmpty()) {
                            val id = pending.removeFirst()
                            if (!seen.add(id)) continue
                            removed += id
                            messageDao.getChildrenByParentId(id)
                                .filter { it.sessionId == sessionId }
                                .forEach { pending.add(it.id) }
                        }
                        val rows = removed.chunked(200).flatMap { messageDao.getByIds(it) }
                        shared = referencedSidecars(removed)
                        val keepParent = rows.any { it.favorite || it.superseded }
                        for (row in rows) {
                            if (row.superseded) continue
                            if (row.favorite || (row.id == original.id && keepParent)) {
                                retireSavedMessage(row, contextOnly = row.id == original.id && !row.favorite)
                            } else {
                                deleteMessageAndCheckpoints(row.id)
                                purged += row.id
                            }
                        }
                        refreshAgentTimeline(sessionId)
                    }
                    writingNewMessage = true
                    val contextBoundary = database.botEventDao()
                        .latestContextRestart(session.assistantId, sessionId)
                        ?.payloadRef?.toLongOrNull() ?: 0L
                    appendMessageInternal(sessionId, message, sequenceFloor = contextBoundary)
                    check(messageDao.getById(sessionId, messageId) != null) { "Agent input was not persisted" }
                    appendEvent()
                    if (textDraftClaim != null) {
                        check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == textDraftClaim.generation)
                    }
                    true
                }
            } catch (error: Exception) {
                if (writingNewMessage && message.imageBase64List.isNotEmpty()) {
                    withContext(NonCancellable) {
                        resultOf {
                            if (messageDao.getByMessageId(messageId) == null) cleanUnreferencedImages(setOf(messageId), generation)
                        }.onError { _, cleanupError -> Logger.w(TAG, "Agent attachment rollback cleanup failed", cleanupError) }
                    }
                }
                throw error
            }
            if (committed) {
                resultOf { cleanUnreferencedImages(purged, generation, shared) }
                    .onError { _, error -> Logger.w(TAG, "Agent attachment cleanup failed", error) }
            }
            if (committed) removed.toSet() else null
        }
    }

    /** 增量写入单个工具轮结果，供工具执行完成后立即落盘。 */
    suspend fun upsertToolRound(round: ToolRoundEntity) {
        withContext(Dispatchers.IO) {
            database.toolRoundDao().upsert(round)
        }
    }

    /**
     * 新链路一次性提交消息、parts、工具轮、分支头和 turn 完成状态。
     *
     * 同一 turn 的第二次提交在事务入口返回 AlreadyCommitted；任何写入异常都会回滚
     * turn、消息和分支头，避免出现“已完成但正文未落盘”的半提交状态。
     */
    suspend fun commitConversationMessage(request: MessageCommitRequest): MessageCommitResult = withContext(Dispatchers.IO) {
        database.withTransaction {
            if (request.expectedWriteGeneration != null &&
                (ProcessWriteGate.restoring || ProcessWriteGate.generation != request.expectedWriteGeneration)
            ) {
                return@withTransaction MessageCommitResult.Rejected
            }
            val session = sessionDao.getById(request.sessionId)
                ?: return@withTransaction MessageCommitResult.Rejected
            if (session.deletedAt != null) return@withTransaction MessageCommitResult.Rejected
            val turn = database.conversationTurnDao().getById(request.turnId)
                ?: return@withTransaction MessageCommitResult.Rejected
            if (turn.sessionId != request.sessionId) return@withTransaction MessageCommitResult.Rejected
            if (turn.finishedAt != null) return@withTransaction MessageCommitResult.AlreadyCommitted
            val missingReply = request.missingVisibleReply || request.message.content == MessageMarkers.NO_VISIBLE_REPLY
            val terminalPhase = if (missingReply) "FAILED" else "COMPLETED"
            val finished = database.conversationTurnDao().finishIfOpen(
                turnId = request.turnId,
                phase = terminalPhase,
                finishedAt = System.currentTimeMillis(),
            )
            if (finished != 1) return@withTransaction MessageCommitResult.AlreadyCommitted

            val existing = messageDao.getById(request.sessionId, request.message.id.toString())
            check(existing?.superseded != true)
            val branch = database.sessionBranchHeadDao().get(request.sessionId)
            val nextCommitSeq = branch?.nextCommitSeq
                ?.coerceAtLeast(messageDao.getMaxSeq(request.sessionId) + 1)
                ?: (messageDao.getMaxSeq(request.sessionId) + 1)
            var entity = request.message.toEntity(request.sessionId)
            entity = if (existing != null) {
                entity.copy(
                    seq = existing.seq,
                    commitSeq = existing.commitSeq,
                    createdAt = existing.createdAt,
                    deletedAt = existing.deletedAt,
                )
            } else {
                entity.copy(
                    seq = if (entity.seq > 0) entity.seq else messageDao.getMaxSeq(request.sessionId) + 1,
                    commitSeq = if (entity.commitSeq > 0) entity.commitSeq else nextCommitSeq,
                    parentMessageId = entity.parentMessageId ?: turn.inputUserMessageId,
                )
            }
            messageDao.upsert(entity)
            resultOf {
                syncFtsDelete(entity.id)
                syncFtsInsert(entity.id, entity.content)
            }.onError { _, t -> Logger.w(TAG, "MessageCommit FTS 写入失败: ${t?.message ?: ""}", t) }

            if (request.parts.isNotEmpty()) {
                database.messagePartDao().deleteByMessage(entity.id)
                database.messagePartDao().upsertAll(
                    request.parts.map { it.copy(messageId = entity.id) },
                )
            }
            if (request.toolRounds.isNotEmpty()) {
                database.toolRoundDao().upsertAll(
                    request.toolRounds.map { it.copy(turnId = request.turnId) },
                )
            }
            if (existing == null) sessionDao.incrementMessageCount(request.sessionId, 1)
            updateSessionPreview(request.sessionId, request.message)

            val now = System.currentTimeMillis()
            val branchHead = SessionBranchHeadEntity(
                sessionId = request.sessionId,
                headMessageId = entity.id,
                nextCommitSeq = entity.commitSeq + 1,
                projectionVersion = (branch?.projectionVersion ?: 0) + 1,
                updatedAt = now,
            )
            database.sessionBranchHeadDao().upsert(branchHead)
            val event = ConversationEventDraft(
                sessionId = request.sessionId,
                turnId = request.turnId,
                type = if (missingReply) ConversationEventType.TURN_FAILED else ConversationEventType.TURN_FINISHED,
                streamId = turn.streamId,
                generationSerial = turn.generationSerial,
                payloadJson = if (missingReply) {
                    "{\"messageId\":\"${entity.id}\",\"reason\":\"missing_visible_reply\"}"
                } else {
                    "{\"messageId\":\"${entity.id}\",\"contentLength\":${entity.content.length}," +
                        "\"contentHash\":\"${io.zer0.muse.data.chat.rewrite.sha256(entity.content)}\"}"
                },
            )
            request.editedQuestionId?.let {
                database.messageOutboxDao().deleteEditedQuestion(request.sessionId, editedQuestionOutboxId(it))
            }
            if (request.expectedWriteGeneration != null) {
                check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == request.expectedWriteGeneration)
            }
            database.conversationEventDao().insert(
                event.toEntity(
                    eventSeq = database.conversationEventDao().nextEventSeq(request.sessionId),
                    eventId = Uuid.random().toString(),
                ),
            )
            request.regeneratedReplyId?.let { finishRegeneratedReply(request.sessionId, it, entity.id) }
            database.generationCheckpointDao().deleteByAssistantMessageId(request.assistantMessageId)
            database.generationCheckpointDao().deleteByUserMessageId(request.userMessageId)
            val committedTurn = database.conversationTurnDao().getById(request.turnId)
            val committedMessage = messageDao.getById(request.sessionId, entity.id)
            check(committedTurn?.phase == terminalPhase && committedMessage?.id == entity.id) {
                "conversation commit did not become visible in the transaction"
            }
            MessageCommitResult.Committed
        }
    }

    /** A2A 等无头入口：用户消息与助手回复在同一事务内落盘，失败时两条都不留。 */
    suspend fun appendMessagePair(sessionId: String, user: UIMessage, assistant: UIMessage): Boolean = withContext(Dispatchers.IO) {
        val session = sessionDao.getById(sessionId) ?: return@withContext false
        if (session.deletedAt != null) return@withContext false
        database.withTransaction {
            appendMessageInternal(sessionId, user)
            appendMessageInternal(sessionId, assistant)
        }
        true
    }

    internal suspend fun submitDrawing(sessionId: String, user: UIMessage, submittedDraft: String?, generation: Long) =
        withContext(Dispatchers.IO) {
            database.withTransaction {
                val session = checkNotNull(sessionDao.getById(sessionId))
                check(session.deletedAt == null && !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
                appendMessageInternal(sessionId, user)
                if (submittedDraft != null && session.inputDraft == submittedDraft) {
                    sessionDao.updateInputDraft(sessionId, "")
                }
                check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            }
        }

    internal suspend fun saveDrawingReply(sessionId: String, userId: String, reply: UIMessage, generation: Long) =
        withContext(Dispatchers.IO) {
            database.withTransaction {
                check(messageDao.getById(sessionId, userId) != null)
                check(sessionDao.getById(sessionId)?.let { it.deletedAt == null } == true)
                check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
                appendMessageInternal(sessionId, reply)
                check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            }
        }

    internal suspend fun saveTaskerTurn(
        sessionId: String,
        title: String,
        user: UIMessage,
        assistant: UIMessage,
        generation: Long,
        isAuthorized: suspend () -> Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        val written = database.withTransaction {
            if (!isAuthorized() || ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) {
                return@withTransaction false
            }
            val existing = sessionDao.getById(sessionId)
            if (existing == null) {
                val now = System.currentTimeMillis()
                sessionDao.insert(SessionEntity(id = sessionId, title = title, createdAt = now, updatedAt = now))
            } else if (existing.deletedAt != null || existing.assistantId != "default") {
                return@withTransaction false
            }
            appendMessageInternal(sessionId, user)
            appendMessageInternal(sessionId, assistant)
            check(isAuthorized() && !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            true
        }
        // 派生索引的内层写入失败可能令外层事务回滚，提交后读回才能确认两条消息已落盘。
        written && hasTaskerTurn(sessionId, user.id.toString(), assistant.id.toString())
    }

    internal suspend fun hasTaskerTurn(sessionId: String, userId: String, assistantId: String): Boolean = database.withTransaction {
        val session = sessionDao.getById(sessionId)
        session != null && session.deletedAt == null &&
            messageDao.getById(sessionId, userId) != null && messageDao.getById(sessionId, assistantId) != null
    }

    /**
     * appendMessage 的非事务版本,供已在事务内的调用方(如 [forkSession])复用,
     * 避免嵌套事务的 savepoint 开销。
     */
    private suspend fun appendMessageInternal(
        sessionId: String,
        message: UIMessage,
        updateTimeline: Boolean = true,
        sequenceFloor: Long = 0L,
        strictWrites: Boolean = false,
    ): String {
        check(!sessionId.startsWith(LEGACY_MINI_FAVORITE_PREFIX) || sessionDao.getById(sessionId)?.isLegacyMiniFavoriteContainer() != true)
        var entity = message.toEntity(sessionId)
        // v1.0.90 (S-5): 用户消息同样分配 seq — 此前 appendMessageInternal 直接 upsert,
        // entity.seq 恒为 0,导致用户消息 seq=0、assistant seq=1、多会话 seq 冲突。
        // 与 upsertMessage 统一分配逻辑。
        val existing = messageDao.getByMessageId(entity.id)
        check(existing == null || (!existing.superseded && existing.sessionId == sessionId))
        val branchHead = if (ConversationRebuildFlagStore.current.useCommitSeq) {
            database.sessionBranchHeadDao().get(sessionId)
        } else {
            null
        }
        if (existing != null) {
            if (entity.seq == 0L) entity = entity.copy(seq = existing.seq)
            if (entity.commitSeq == 0L) entity = entity.copy(commitSeq = existing.commitSeq)
            if (existing.createdAt != entity.createdAt) entity = entity.copy(createdAt = existing.createdAt)
        } else {
            val nextSeq = maxOf(messageDao.getMaxSeq(sessionId), sequenceFloor) + 1
            if (entity.seq == 0L) {
                entity = entity.copy(seq = nextSeq)
            }
            if (ConversationRebuildFlagStore.current.useCommitSeq && entity.commitSeq == 0L) {
                val next = branchHead?.nextCommitSeq?.coerceAtLeast(nextSeq) ?: nextSeq
                entity = entity.copy(commitSeq = next)
            }
        }
        messageDao.upsert(entity)
        if (ConversationRebuildFlagStore.current.useCommitSeq && existing == null) {
            val now = System.currentTimeMillis()
            database.sessionBranchHeadDao().upsert(
                SessionBranchHeadEntity(
                    sessionId = sessionId,
                    headMessageId = if (updateTimeline) entity.id else branchHead?.headMessageId,
                    nextCommitSeq = entity.commitSeq + 1,
                    projectionVersion = (branchHead?.projectionVersion ?: 0) + 1,
                    updatedAt = now,
                ),
            )
        }
        // Phase 10.3: 同步 FTS 索引(toNgram 预处理中文 2-gram)
        // v1.63: 加前置 deleteFts 防御,避免未来误用 appendMessage 更新已存在 id 时 FTS 重复
        // i18n 示范改造点 4:原硬编码英文 "FTS insert failed: ..." 改为 ErrorMessage。
        // 导入需要整批提交，派生索引失败也要传给外层事务。
        val indexed = resultOf {
            syncFtsDelete(entity.id)
            syncFtsInsert(entity.id, entity.content)
        }.onError { _, t ->
            Logger.w(
                TAG,
                "${ErrorMessage.StorageError.IoError.toLogString()} [messageId=${entity.id}, scope=fts_insert]",
                t,
            )
        }
        if (strictWrites) indexed.getOrThrow()
        if (existing == null && updateTimeline) {
            updateSessionPreview(sessionId, message)
        }
        // v1.107 冗余: 仅新消息递增 messageCount；恢复/重试同一 messageId 的 upsert
        // 不能重复计数，否则 outbox 恢复会让会话计数逐次膨胀。
        if (existing == null) {
            val counted = resultOf { sessionDao.incrementMessageCount(sessionId, 1) }
                .onError { _, t -> Logger.w(TAG, "incrementMessageCount failed: ${t?.message ?: ""}") }
            if (strictWrites) counted.getOrThrow()
        }
        return entity.id
    }

    // ── v1.0.15: 消息发送 outbox(持久化发送队列)──────────────────────────
    // 解决"用户刚点击发送就退出 App,进程被系统杀死导致消息丢失"的问题。
    // outbox 记录在 enqueueSend 时同步写入,消费端启动 launchStream 后删除;
    // App 启动时扫描残留记录重新投递。

    /**
     * 追加一条对话影子事件。
     *
     * eventSeq 在 session 事务内分配；软删除会话拒绝追加，避免恢复窗口重新写入。
     */
    suspend fun recordConversationEvent(event: ConversationEventDraft): Boolean = withContext(Dispatchers.IO) {
        database.withTransaction {
            val session = sessionDao.getById(event.sessionId)
            if (session == null || session.deletedAt != null) return@withTransaction false
            val eventDao = database.conversationEventDao()
            val eventId = event.deterministicEventId()
            if (eventDao.getByEventId(eventId) != null) return@withTransaction true
            val eventSeq = eventDao.nextEventSeq(event.sessionId)
            val entity = event.toEntity(eventSeq, eventId)
            eventDao.insert(entity) != -1L
        }
    }

    internal suspend fun getToolRecoveryTurn(sessionId: String, turnId: String): ConversationTurnEntity? =
        database.conversationTurnDao().getById(turnId)?.takeIf { it.sessionId == sessionId }

    internal suspend fun getToolRecoveryReceipts(turn: ConversationTurnEntity): List<ToolRoundEntity> =
        database.toolRoundDao().getByTurn(turn.turnId)

    internal suspend fun hasCompletedToolRecoveryReply(sessionId: String, assistantId: String, since: Long): Boolean =
        database.conversationTurnDao().hasCompletedReplySince(sessionId, assistantId, since)

    /** 写入或更新新链路的持久化回合状态。 */
    suspend fun upsertConversationTurn(turn: ConversationTurnEntity) {
        withContext(Dispatchers.IO) {
            database.conversationTurnDao().upsert(turn)
        }
    }

    /** 幂等完成新链路回合；已完成回合不会被重复 finalize 覆盖。 */
    suspend fun finishConversationTurn(turnId: String, phase: String = "COMPLETED") {
        withContext(Dispatchers.IO) {
            database.conversationTurnDao().finishIfOpen(
                turnId = turnId,
                phase = phase,
                finishedAt = System.currentTimeMillis(),
            )
        }
    }

    /**
     * A9: 启动时收敛上一个进程留下的悬挂 turn(进程被杀时未来得及盖 `finishedAt`)。
     *
     * turn 行只在 [finishConversationTurn] 和 commitConversationMessage 两条收尾路径里写
     * `finishedAt`。进程被强杀时两条都跑不到,于是留下 `phase = "STREAMING"` 且
     * `finishedAt IS NULL` 的行:后续生成用新 turnId,不会接管旧行;B5-01 的检查点恢复只读
     * generation_checkpoints,也不读 turn 行。这些行既不标失败也无人认领,永久悬挂。
     *
     * 收敛终态取 [TurnPhase.FAILED]:本表 phase 的取值集合没有「进程被杀 / 被新进程接管」这一档,
     * `CANCELLED` 在运行时语义里专指用户 stop(本场景不是),`RESUMABLE` 不是终态且没有任何代码
     * 按 turn 行恢复生成,只有 `FAILED` 表达「异常结束、不会再有结果」,语义最贴近,因此不新增枚举值。
     *
     * 只处理 `startedAt` 早于 `now -` [STALE_TURN_GRACE_MS] 的行:定时任务 / 渠道接收器可能与本
     * sweep 并发起跑生成,新行的 `startedAt` 就是当前时刻,不会落进窗口。
     *
     * 幂等:写入条件含 `finishedAt IS NULL`,重复执行第二次返回 0 且不改任何行。
     *
     * @param now 收敛时刻(测试可注入固定值,生产用系统时钟)
     * @return 本次收敛的行数
     */
    suspend fun closeStaleOpenTurns(now: Long = System.currentTimeMillis()): Int = withContext(Dispatchers.IO) {
        val closed = database.conversationTurnDao().closeStaleOpenTurns(
            phase = TurnPhase.FAILED.name,
            startedBefore = now - STALE_TURN_GRACE_MS,
            finishedAt = now,
        )
        if (closed > 0) {
            Logger.i(TAG, "悬挂 turn 收敛: $closed 条 → phase=${TurnPhase.FAILED.name}, 窗口 ${STALE_TURN_GRACE_MS}ms")
        }
        closed
    }

    /** 写入 outbox（发送前落盘，保证“刚点发送就退出”不丢消息）。 */
    suspend fun insertOutbox(entity: MessageOutboxEntity) {
        database.messageOutboxDao().upsert(entity)
    }

    internal suspend fun acceptOutbox(
        entity: MessageOutboxEntity,
        generation: Long,
        submittedDraft: String? = null,
        fromQueue: Boolean = false,
        queuedIds: List<String> = if (fromQueue) listOf(entity.userMessageId) else emptyList(),
    ) {
        database.withTransaction {
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            val session = sessionDao.getById(entity.sessionId)
            check(session != null && session.deletedAt == null && !session.archived)
            if (queuedIds.isNotEmpty()) {
                check(queuedIds.first() == entity.userMessageId)
                check(database.messageOutboxDao().deleteQueued(entity.sessionId, queuedIds) == queuedIds.size)
            }
            insertOutbox(entity)
            if (submittedDraft != null && session.inputDraft == submittedDraft) {
                sessionDao.updateInputDraft(entity.sessionId, "")
            }
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
        }
    }

    internal suspend fun applyOutboxUserMessage(outboxId: String, sessionId: String, message: UIMessage, generation: Long): UIMessage? =
        storeOutboxUserMessage(outboxId, sessionId, message, generation, finishOnStop = false)

    internal suspend fun settleStoppedOutbox(outboxId: String, sessionId: String, message: UIMessage, generation: Long) {
        storeOutboxUserMessage(outboxId, sessionId, message, generation, finishOnStop = true)
    }

    private suspend fun storeOutboxUserMessage(
        outboxId: String,
        sessionId: String,
        message: UIMessage,
        generation: Long,
        finishOnStop: Boolean,
    ): UIMessage? = withDatabaseRecovery("storeOutboxUserMessage") {
        withContext(Dispatchers.IO) {
            database.withTransaction {
                if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withTransaction null
                val dao = database.messageOutboxDao()
                val outbox = dao.getById(outboxId) ?: return@withTransaction null
                val messageId = message.id.toString()
                check(outbox.sessionId == sessionId && outbox.userMessageId == messageId)
                val session = sessionDao.getById(sessionId) ?: return@withTransaction null
                if (session.deletedAt != null || session.archived) return@withTransaction null
                val saved = messageDao.getByMessageId(messageId)
                val reply = messageDao.getById(sessionId, outbox.assistantMessageId)
                val hasCheckpoint = database.generationCheckpointDao().countByUserMessageId(messageId) > 0
                if (saved?.deletedAt != null || reply != null || hasCheckpoint) {
                    dao.deleteById(outboxId)
                    check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
                    return@withTransaction null
                }
                if (saved == null) {
                    appendMessageInternal(sessionId, message)
                } else {
                    check(saved.sessionId == sessionId && saved.role == MessageRole.USER.name)
                }
                // Keep the accepted user turn in history, and close its recovery window in the same commit.
                if (finishOnStop) dao.deleteById(outboxId)
                check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
                saved?.toUIMessage() ?: message
            }
        }
    }

    internal suspend fun outboxExists(id: String): Boolean = database.messageOutboxDao().getById(id) != null

    /** 消费端成功启动 launchStream 后删除 outbox(消息已投递,不再需要恢复)。 */
    suspend fun deleteOutbox(id: String) {
        database.messageOutboxDao().deleteById(id)
    }

    internal suspend fun returnOutboxToQueue(queued: MessageOutboxEntity, outboxId: String, generation: Long): Boolean =
        returnOutboxToQueue(listOf(queued), outboxId, generation)

    internal suspend fun returnOutboxToQueue(queued: List<MessageOutboxEntity>, outboxId: String, generation: Long): Boolean =
        withContext(Dispatchers.IO) {
            database.withTransaction {
                val first = queued.first()
                if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withTransaction false
                val session = sessionDao.getById(first.sessionId) ?: return@withTransaction false
                if (session.deletedAt != null || session.archived || messageDao.getByMessageId(first.userMessageId) != null) {
                    return@withTransaction false
                }
                val dao = database.messageOutboxDao()
                val submitted = dao.getById(outboxId) ?: return@withTransaction false
                if (submitted.queueOrder != null || submitted.sessionId != first.sessionId ||
                    submitted.userMessageId != first.userMessageId
                ) {
                    return@withTransaction false
                }
                check(queued.all { it.queueOrder != null && it.sessionId == first.sessionId })
                dao.deleteById(outboxId)
                queued.forEach { dao.upsert(it) }
                check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
                true
            }
        }

    internal suspend fun saveComposerQueueChange(
        sessionId: String,
        generation: Long,
        removeIds: List<String>,
        queued: MessageOutboxEntity?,
        draft: String?,
    ) = saveComposerQueueChange(sessionId, generation, removeIds, draft, listOfNotNull(queued))

    internal suspend fun saveComposerQueueChange(
        sessionId: String,
        generation: Long,
        removeIds: List<String>,
        draft: String?,
        queued: List<MessageOutboxEntity>,
    ) = withContext(Dispatchers.IO) {
        database.withTransaction {
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            val session = sessionDao.getById(sessionId)
            check(session != null && session.deletedAt == null && !session.archived)
            val dao = database.messageOutboxDao()
            if (removeIds.isNotEmpty()) check(dao.deleteQueued(sessionId, removeIds) == removeIds.size)
            queued.forEach { entry ->
                check(entry.sessionId == sessionId && entry.queueOrder != null)
                dao.upsert(entry)
            }
            if (draft != null) sessionDao.updateInputDraft(sessionId, draft)
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
        }
    }

    internal suspend fun getComposerQueue(sessionId: String): List<MessageOutboxEntity> =
        database.messageOutboxDao().getQueued(sessionId).filterNot { it.id.startsWith(AGENT_TEXT_DRAFT_PREFIX) }

    internal suspend fun readAgentTextDrafts(sessionId: String): List<io.zer0.muse.ui.chat.SavedTextBubble> =
        database.messageOutboxDao().getById(agentTextDraftRowId(sessionId)).agentTextDraftItems(sessionId)

    internal suspend fun saveAgentTextDrafts(
        sessionId: String,
        botId: String,
        generation: Long,
        expected: List<io.zer0.muse.ui.chat.SavedTextBubble>,
        next: List<io.zer0.muse.ui.chat.SavedTextBubble>,
        editorToClear: String? = null,
    ): Boolean = database.withTransaction {
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withTransaction false
        val session = sessionDao.getById(sessionId) ?: return@withTransaction false
        if (session.deletedAt != null || session.archived || session.assistantId != botId) return@withTransaction false
        if (editorToClear != null && session.inputDraft != editorToClear) return@withTransaction false
        val dao = database.messageOutboxDao()
        val queueId = agentTextDraftRowId(sessionId)
        if (dao.getById(queueId).agentTextDraftItems(sessionId) != expected) return@withTransaction false
        if (next.isEmpty()) dao.deleteById(queueId) else dao.upsert(agentTextDraftRow(sessionId, next))
        if (editorToClear != null) sessionDao.updateInputDraft(sessionId, "")
        check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
        true
    }

    internal suspend fun persistQueueImages(sessionId: String, images: List<String>): List<String> =
        withContext(Dispatchers.IO) { persistComposerImages(sessionId, images) }

    internal suspend fun returnOutboxToDraft(
        sessionId: String,
        outboxId: String,
        userMessageId: String,
        buildDraft: (List<String>) -> String,
        images: List<String>,
        generation: Long = ProcessWriteGate.generation,
        allowMissingOutbox: Boolean = false,
        expectedDraft: String? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withContext false
        val imageRefs = persistComposerImages(sessionId, images)
        val recoveredDraft = buildDraft(imageRefs)
        database.withTransaction {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withTransaction false
            if (!allowMissingOutbox && !outboxExists(outboxId)) return@withTransaction false
            val session = sessionDao.getById(sessionId) ?: return@withTransaction false
            if (session.deletedAt != null || session.archived || messageDao.getById(sessionId, userMessageId) != null) {
                return@withTransaction false
            }
            val savedDraft = session.inputDraft
            val canReplace = if (expectedDraft == null) savedDraft.isBlank() || savedDraft == recoveredDraft else savedDraft == expectedDraft
            if (!canReplace) return@withTransaction false
            sessionDao.updateInputDraft(sessionId, recoveredDraft)
            database.messageOutboxDao().deleteById(outboxId)
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            true
        }
    }

    internal suspend fun readDraftImages(imageRefs: List<String>): List<String> = withContext(Dispatchers.IO) {
        messageImageStore.toBase64List(imageRefs.filter(messageImageStore::isOwnedImageReference)).filter(String::isNotEmpty)
    }

    internal suspend fun saveComposerDraft(sessionId: String, images: List<String>, buildDraft: (List<String>) -> String) =
        saveCheckedComposerDraft(sessionId, null, ProcessWriteGate.generation, images, { true }, buildDraft)

    internal suspend fun detachSelection(childId: String, parentId: String, generation: Long): Boolean =
        database.withTransaction {
            if (generation != ProcessWriteGate.generation || ProcessWriteGate.restoring) return@withTransaction false
            if (sessionDao.detachFromParent(childId, parentId) != 1) return@withTransaction false
            sessionDao.refreshChildCount(parentId)
            check(generation == ProcessWriteGate.generation && !ProcessWriteGate.restoring)
            true
        }

    internal suspend fun returnSelectionDraft(
        childId: String, parentId: String, sourceId: String, expected: String, draft: String,
        generation: Long, current: () -> Boolean,
    ): Boolean = database.withTransaction {
        fun validate() = check(current() && !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
        validate()
        val child = checkNotNull(sessionDao.getById(childId))
        val parent = checkNotNull(sessionDao.getById(parentId))
        check(child.parentSessionId == parentId && child.deletedAt == null && !child.externalA2aSession)
        check(parent.deletedAt == null && !parent.externalA2aSession && !parent.archived && !parent.isMiniPhone)
        check(messageDao.getById(parentId, sourceId)?.let { it.deletedAt == null && !it.superseded } == true)
        if (parent.inputDraft != expected) return@withTransaction false
        sessionDao.updateInputDraft(parentId, draft)
        validate()
        true
    }

    internal suspend fun saveOutboxCopyIfEmpty(
        sessionId: String,
        generation: Long,
        images: List<String>,
        current: () -> Boolean,
        buildDraft: (List<String>) -> String,
    ) = saveCheckedComposerDraft(sessionId, null, generation, images, current, buildDraft, requireEmpty = true)

    internal suspend fun saveAgentComposerDraft(
        sessionId: String,
        assistantId: String,
        generation: Long,
        images: List<String>,
        current: () -> Boolean,
        buildDraft: (List<String>) -> String,
    ) = saveCheckedComposerDraft(sessionId, assistantId, generation, images, current, buildDraft)

    // 旧库与新库可能有相同主键，隔离图片命名空间，避免旧写入命中新库的文件。
    private val draftImageNamespace = java.util.UUID.randomUUID()

    private suspend fun saveCheckedComposerDraft(
        sessionId: String,
        assistantId: String?,
        generation: Long,
        images: List<String>,
        current: () -> Boolean,
        buildDraft: (List<String>) -> String,
        requireEmpty: Boolean = false,
    ) = withContext(Dispatchers.IO) {
        fun validate() {
            check(current() && !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
        }
        suspend fun owner(): SessionEntity {
            validate()
            val row = checkNotNull(sessionDao.getById(sessionId))
            check(row.deletedAt == null)
            if (assistantId != null) {
                check(row.assistantId == assistantId && row.isAgentSession && !row.archived && !row.isMiniPhone &&
                    !row.externalA2aSession && database.assistantDao().getById(assistantId)?.enabled == true)
            }
            validate()
            return row
        }

        val original = owner()
        if (requireEmpty) check(original.inputDraft.isEmpty())
        val refs = if (assistantId == null && !requireEmpty) {
            persistComposerImages(sessionId, images)
        } else {
            val key = "$draftImageNamespace/$generation/$sessionId"
            val prefix = "draft-" + java.util.UUID.nameUUIDFromBytes(key.encodeToByteArray())
            messageImageStore.toPersistable(prefix, images, ::validate)
        }
        val afterImages = owner()
        check(afterImages.createdAt == original.createdAt && afterImages.assistantId == original.assistantId)
        val draft = buildDraft(refs)
        validate()
        // 图片处理在事务外，事务内的作用域检查只读原子状态，不等待界面或其他写入任务。
        database.withTransaction {
            val before = owner()
            check(before.createdAt == original.createdAt && before.assistantId == original.assistantId)
            if (assistantId != null || requireEmpty) check(before.inputDraft == original.inputDraft)
            sessionDao.updateInputDraft(sessionId, draft)
            val saved = owner()
            check(saved.createdAt == original.createdAt && saved.assistantId == original.assistantId && saved.inputDraft == draft)
            validate()
        }
    }

    private fun persistComposerImages(sessionId: String, images: List<String>): List<String> =
        messageImageStore.toPersistable("draft-" + java.util.UUID.nameUUIDFromBytes(sessionId.encodeToByteArray()), images)

    /** App 启动时扫描所有未完成 outbox 记录(按创建时间升序)。 */
    suspend fun getPendingOutbox(): List<MessageOutboxEntity> {
        return database.messageOutboxDao().getSubmitted()
    }

    /** 读取目标会话待生成请求，切回会话时用于重新投递。 */
    suspend fun getPendingOutbox(sessionId: String): List<MessageOutboxEntity> {
        return database.messageOutboxDao().getBySessionId(sessionId)
    }

    internal suspend fun getPendingEditedQuestion(sessionId: String): MessageOutboxEntity? =
        database.messageOutboxDao().getLatestEditedQuestion(sessionId)

    /** 检查指定消息 id 是否已持久化到 messages 表(恢复时避免重复 appendMessage)。 */
    suspend fun messageExists(sessionId: String, messageId: String): Boolean {
        return messageDao.getById(sessionId, messageId) != null
    }

    // ── B5-01: 流式生成检查点(生成 outbox)───────────────────────────────

    /** 写入/更新流式生成检查点。 */
    suspend fun upsertGenerationCheckpoint(
        sessionId: String,
        userMessageId: String,
        assistantMessageId: String,
        content: String,
        createdAt: Long,
        pendingToolCallId: String = "",
        toolResultsJson: String = "",
        isRegeneratedReply: Boolean = false,
    ) {
        withDatabaseRecovery("upsertGenerationCheckpoint") {
            withContext(Dispatchers.IO) {
                database.generationCheckpointDao().upsert(
                    GenerationCheckpointEntity(
                        assistantMessageId = assistantMessageId,
                        sessionId = sessionId,
                        userMessageId = userMessageId,
                        content = VerificationPrivacy.readable(content),
                        createdAt = createdAt,
                        updatedAt = System.currentTimeMillis(),
                        pendingToolCallId = pendingToolCallId,
                        toolResultsJson = toolResultsJson.takeUnless(VerificationPrivacy::sensitive).orEmpty(),
                        isRegeneratedReply = isRegeneratedReply,
                    ),
                )
            }
        }
    }

    /**
     * 首个检查点提交时原子消费发送 outbox。
     * 崩溃只能看到“二者都存在”或“检查点存在且 outbox 已移除”，不会在检查点写入后留下可重放 outbox。
     */
    suspend fun upsertGenerationCheckpointAndDeleteOutbox(
        sessionId: String,
        userMessageId: String,
        assistantMessageId: String,
        content: String,
        createdAt: Long,
        outboxId: String,
    ) {
        withDatabaseRecovery("upsertGenerationCheckpointAndDeleteOutbox") {
            withContext(Dispatchers.IO) {
                database.withTransaction {
                    database.messageOutboxDao().deleteById(outboxId)
                    database.generationCheckpointDao().upsert(
                        GenerationCheckpointEntity(
                            assistantMessageId = assistantMessageId,
                            sessionId = sessionId,
                            userMessageId = userMessageId,
                            content = VerificationPrivacy.readable(content),
                            createdAt = createdAt,
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                }
            }
        }
    }

    /** 是否已有生成检查点；启动恢复时用于阻止 checkpoint + outbox 双重投递。 */
    suspend fun hasGenerationCheckpointForUserMessage(userMessageId: String): Boolean =
        withContext(Dispatchers.IO) { database.generationCheckpointDao().countByUserMessageId(userMessageId) > 0 }

    /** 生成正常结束后删除检查点。 */
    suspend fun deleteGenerationCheckpoint(assistantMessageId: String) {
        withContext(Dispatchers.IO) {
            database.generationCheckpointDao().deleteByAssistantMessageId(assistantMessageId)
        }
    }

    /**
     * B-23: 按用户消息删除本轮全部检查点。
     * 多轮工具循环每轮写一条检查点(不同 assistantMessageId),收尾只删最后一轮
     * 会残留中间轮次 — 重启后 recoverInterruptedGenerations 会给已完成轮次追加
     * [已中断]。按 userMessageId 批量清理覆盖全部轮次。
     */
    suspend fun deleteGenerationCheckpointsByUserMessageId(userMessageId: String) {
        withContext(Dispatchers.IO) {
            database.generationCheckpointDao().deleteByUserMessageId(userMessageId)
        }
    }

    /** 截断/重新生成时删除该时间点之后的检查点,避免恢复出已废弃的回复。 */
    suspend fun deleteGenerationCheckpointsBefore(sessionId: String, fromCreatedAt: Long) {
        withContext(Dispatchers.IO) {
            database.generationCheckpointDao().deleteBySessionAndCreatedAtFrom(sessionId, fromCreatedAt)
        }
    }

    /**
     * 审查修复 (2.0 C-14/C-20/B-01): 按"会话 + 精确 createdAt"删除本代生成的全部检查点。
     * 同一代生成的所有轮次共享同一 createdAt(streamStartedAt),精确匹配只清理本代:
     * 并发 regenerate 的检查点 createdAt 不同不会被误删;无 USER 消息时也能清全(不退化单条)。
     */
    suspend fun deleteGenerationCheckpoints(sessionId: String, createdAt: Long) {
        withContext(Dispatchers.IO) {
            database.generationCheckpointDao().deleteBySessionAndCreatedAt(sessionId, createdAt)
        }
    }

    /** 读取全部未完成生成检查点。 */
    suspend fun getPendingGenerationCheckpoints(): List<GenerationCheckpointEntity> =
        withContext(Dispatchers.IO) { database.generationCheckpointDao().getAllPending() }

    /**
     * B5-01: 应用启动时恢复被强杀的中断生成。
     *
     * 每条残留检查点:
     * - 消息已存在:补齐最新内容分片并追加 [已中断] 标记
     * - 消息不存在且无更新助手消息:重建 assistant 消息
     * - 消息不存在但有更新助手消息(已被重新生成):视为过期检查点并删除
     */
    suspend fun recoverInterruptedGenerations(isRunning: (String) -> Boolean = { false }) {
        recoverRegeneratedRepliesBeforeChatReads()
        withContext(Dispatchers.IO) {
            if (ProcessWriteGate.restoring) return@withContext
            val generation = ProcessWriteGate.generation
            val checkpoints = database.generationCheckpointDao()
            val pending = resultOf { checkpoints.getAllPending() }
                .onError { _, error -> Logger.w(TAG, "Could not read interrupted generations", error) }
                .getOrNull() ?: return@withContext
            for (checkpoint in pending) {
                if (checkpoint.isRegeneratedReply) continue
                resultOf {
                    database.withTransaction {
                        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withTransaction
                        if (isRunning(checkpoint.sessionId)) return@withTransaction
                        // The user may delete the message or its entire turn after the initial scan.
                        if (checkpoints.getByAssistantMessageId(checkpoint.assistantMessageId) != checkpoint) return@withTransaction
                        if (isUnansweredReplyCheckpoint(checkpoint)) {
                            checkpoints.upsert(checkpoint.copy(isRegeneratedReply = true))
                        } else {
                            if (restoreInterruptedCheckpoint(checkpoint)) {
                                checkpoints.deleteByAssistantMessageId(checkpoint.assistantMessageId)
                            }
                        }
                        check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
                    }
                }.onError { _, error -> Logger.w(TAG, "Could not restore an interrupted generation", error) }
            }
        }
    }

    internal suspend fun getUnansweredReplyRetry(sessionId: String, questionId: String): GenerationCheckpointEntity? =
        withContext(Dispatchers.IO) {
            database.withTransaction {
                database.generationCheckpointDao().getBySession(sessionId).lastOrNull {
                    it.userMessageId == questionId && it.hasNoReplyProgress()
                }?.takeIf { isUnansweredReplyCheckpoint(it) }
            }
        }

    internal suspend fun settleUnansweredReplyCheckpoint(
        sessionId: String,
        replyId: String,
        startedAt: Long,
        generation: Long,
        keepForRetry: Boolean,
    ) = withContext(Dispatchers.IO) {
        database.withTransaction {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withTransaction
            val checkpoints = database.generationCheckpointDao()
            val raw = checkpoints.getByAssistantMessageId(replyId) ?: return@withTransaction
            val entry = raw.chatBody()?.let { raw.copy(content = it.body) } ?: raw
            if (entry.sessionId != sessionId || entry.createdAt != startedAt || entry.isRegeneratedReply ||
                !entry.hasNoReplyProgress() || messageDao.getByMessageId(replyId) != null
            ) {
                return@withTransaction
            }
            if (keepForRetry && isUnansweredReplyCheckpoint(entry)) {
                checkpoints.upsert(entry.copy(isRegeneratedReply = true))
            } else {
                checkpoints.deleteByAssistantMessageId(replyId)
            }
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
        }
    }

    private suspend fun isUnansweredReplyCheckpoint(checkpoint: GenerationCheckpointEntity): Boolean {
        if (!checkpoint.hasNoReplyProgress() || Uuid.parseOrNull(checkpoint.assistantMessageId) == null) return false
        val sessionId = checkpoint.sessionId
        val session = sessionDao.getById(sessionId) ?: return false
        if (session.deletedAt != null || messageDao.getByMessageId(checkpoint.assistantMessageId) != null) return false
        val last = messageDao.getRecentBySession(sessionId, 1).singleOrNull() ?: return false
        return last.id == checkpoint.userMessageId && last.role == MessageRole.USER.name &&
            !database.toolRoundDao().hasRoundsForReply(sessionId, checkpoint.assistantMessageId)
    }

    private fun GenerationCheckpointEntity.chatBody() = ChatCheckpointBody.read(
        content, sessionId, userMessageId, assistantMessageId, createdAt,
    )

    private suspend fun restoreInterruptedCheckpoint(checkpoint: GenerationCheckpointEntity): Boolean {
        val session = sessionDao.getById(checkpoint.sessionId) ?: return true
        if (session.deletedAt != null) return true
        val existing = messageDao.getByMessageId(checkpoint.assistantMessageId)
        if (existing != null && (existing.sessionId != session.id || existing.role != MessageRole.ASSISTANT.name ||
                existing.superseded || existing.deletedAt != null)
        ) return true
        val origin = checkpoint.chatBody()
        val body = origin?.body ?: checkpoint.content
        // An assistant room can also be driven by AgentTurnCheckpoint. Only the ChatViewModel
        // writer binds a real question, reply, room kind and generation to its checkpoint.
        val owner = chatCheckpointOwner(origin, session.assistantId, session.isAgentSession, session.isMiniPhone || session.externalA2aSession)
        if (owner == CheckpointOwner.MISMATCH) return false
        val chatOwned = owner == CheckpointOwner.CHAT
        val question = messageDao.getById(session.id, checkpoint.userMessageId)
        if (chatOwned && (question?.role != MessageRole.USER.name || question.deletedAt != null || question.superseded ||
                (existing?.parentGroupId != null && existing.parentGroupId != question.id && existing.parentGroupId != question.variantGroupId))
        ) return true
        val checkpoints = database.generationCheckpointDao()
        if (existing == null && checkpoints.countNewerAssistantMessages(session.id, checkpoint.updatedAt) > 0) return true
        // A final commit closes the owned checkpoint atomically. Legacy rows need extra evidence.
        if (existing != null && origin == null && existing.content.length >= body.length &&
            (!chatOwned || existing.durationMs != null || existing.commitSeq > 0 || existing.content != body ||
                messageDao.getLastBySession(session.id)?.id != existing.id)
        ) return true
        val latest = existing?.content?.takeIf { it.length >= body.length } ?: body
        val id = Uuid.parseOrNull(checkpoint.assistantMessageId)
        if (id == null) {
            Logger.w(TAG, "Could not restore a checkpoint with an invalid reply id")
            return true
        }
        val content = if (chatOwned || MessageMarkers.isInterrupted(latest)) latest else {
            val marker = if (checkpoint.pendingToolCallId.isBlank()) MessageMarkers.INTERRUPTED
            else MessageMarkers.INTERRUPTED + "\n" + context.getString(R.string.agent_checkpoint_tool_unknown)
            if (latest.isBlank()) marker else latest + "\n\n" + marker
        }
        val saved = existing?.toUIMessage()?.copy(
            content = content,
            parentGroupId = existing.parentGroupId ?: checkpoint.userMessageId.takeIf { chatOwned },
        ) ?: UIMessage(
            id = id,
            role = MessageRole.ASSISTANT,
            content = content,
            createdAt = checkpoint.createdAt,
            parentGroupId = checkpoint.userMessageId.takeIf { messageDao.getById(session.id, it)?.role == MessageRole.USER.name },
        )
        val restored = if (chatOwned) {
            saved.copy(
                reasoningReceiptJson = MessageMarkers.markRestartInterrupted(
                    saved.reasoningReceiptJson,
                    uncertainTool = checkpoint.pendingToolCallId.isNotBlank(),
                    pendingCallId = checkpoint.pendingToolCallId.takeIf(String::isNotBlank),
                    spaceId = origin?.spaceId,
                    assistantId = session.assistantId.takeIf { origin != null },
                    questionId = checkpoint.userMessageId.takeIf { origin != null },
                    generationId = origin?.generationId,
                ),
            )
        } else saved
        upsertMessage(session.id, restored)
        return true
    }

    internal suspend fun recoverRegeneratedRepliesBeforeChatReads() {
        if (regeneratedReplyRecoveryFinished) return
        withContext(Dispatchers.IO) {
            regeneratedReplyRecoveryLock.withLock {
                if (regeneratedReplyRecoveryFinished || ProcessWriteGate.restoring) return@withLock
                val generation = ProcessWriteGate.generation
                val pending = resultOf { database.generationCheckpointDao().getPendingRegeneratedReplies() }
                    .onError { _, cause -> Logger.w(TAG, "Could not read pending regenerated replies", cause) }
                    .getOrNull() ?: return@withLock
                for (checkpoint in pending) {
                    if (!resultOf { recoverRegeneratedReply(checkpoint, generation) }
                            .onError { _, cause -> Logger.w(TAG, "Could not recover a regenerated reply", cause) }
                            .isSuccess
                    ) {
                        return@withLock
                    }
                }
                regeneratedReplyRecoveryFinished = !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation
            }
        }
    }

    private suspend fun recoverRegeneratedReply(checkpoint: GenerationCheckpointEntity, generation: Long) {
        database.withTransaction {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withTransaction
            val sessionId = checkpoint.sessionId
            val id = checkpoint.assistantMessageId
            if (database.generationCheckpointDao().getByAssistantMessageId(id) != checkpoint) return@withTransaction
            val session = sessionDao.getById(sessionId)
            val row = messageDao.getById(sessionId, id)
            if (row == null && isUnansweredReplyCheckpoint(checkpoint)) return@withTransaction
            if (session != null && session.deletedAt == null && row != null && row.deletedAt == null && !row.superseded &&
                row.role == MessageRole.ASSISTANT.name
            ) {
                val hasPendingTool = checkpoint.pendingToolCallId.isNotBlank()
                val discarded = checkpoint.hasNoReplyProgress() && discardEmptyReplyRow(row)
                if (discarded && row.variantIndex == 0 && isUnansweredReplyCheckpoint(checkpoint)) {
                    database.generationCheckpointDao().upsert(checkpoint)
                    check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
                    return@withTransaction
                }
                if (!discarded) {
                    val latest = if (row.content.length >= checkpoint.content.length) row.content else checkpoint.content
                    val detail = if (hasPendingTool && MessageMarkers.continuationPrefix(latest) == null) {
                        listOf(latest, context.getString(R.string.agent_checkpoint_tool_unknown))
                            .filter { it.isNotBlank() }.joinToString("\n\n")
                    } else {
                        latest
                    }
                    val content = if (MessageMarkers.continuationPrefix(detail) == null) MessageMarkers.markInterrupted(detail) else detail
                    val recovered = row.copy(content = content, contentLength = content.length)
                    messageDao.upsert(recovered)
                    syncFtsDelete(id)
                    syncFtsInsert(id, content)
                    if (messageDao.getLastBySession(sessionId)?.id == id) updateSessionPreview(sessionId, recovered.toUIMessage())
                }
            }
            database.generationCheckpointDao().deleteByAssistantMessageId(id)
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
        }
    }

    /** Atomically close just this stream. A late stop cannot replace a reply that already committed. */
    internal suspend fun finishChatStream(
        sessionId: String,
        message: UIMessage?,
        replyId: String,
        startedAt: Long,
        generation: Long,
        generationId: String,
        endRequested: Boolean = false,
        regeneratedReplyId: String? = null,
        editedQuestionId: String? = null,
    ) = database.withTransaction {
        check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
        val checkpoints = database.generationCheckpointDao()
        val checkpoint = checkpoints.getByAssistantMessageId(replyId)
        if (endRequested && checkpoint == null) return@withTransaction false
        check(checkpoint == null || (checkpoint.sessionId == sessionId && checkpoint.createdAt == startedAt))
        checkpoint?.chatBody()?.let { owner ->
            val session = checkNotNull(sessionDao.getById(sessionId))
            check(owner.generationId == generationId && owner.assistantId == session.assistantId &&
                owner.agentSession == session.isAgentSession && session.deletedAt == null)
        }
        if (message != null) {
            check(message.id.toString() == replyId && message.role == MessageRole.ASSISTANT)
            val old = messageDao.getByMessageId(replyId)
            check(old == null || (old.sessionId == sessionId && old.role == MessageRole.ASSISTANT.name &&
                old.deletedAt == null && !old.superseded))
            upsertMessage(
                sessionId, message,
                regeneratedReplyId = regeneratedReplyId,
                editedQuestionId = editedQuestionId,
                expectedWriteGeneration = generation,
            )
        }
        if (checkpoint != null) checkpoints.deleteByAssistantMessageId(replyId)
        check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
        true
    }

    /**
     * 流式更新 assistant 消息(多次 upsert 同一 id)。每次先删后插保证 FTS 索引幂等。
     *
     * v1.97 (P1-2): 新增 [skipFts] 参数。流式周期性落盘(builder 还在增长)时传 true,
     * 跳过 toNgram + deleteFts + insertFts 的 CPU/IO 开销(长文本 toNgram 可达数十毫秒)。
     * FTS 是派生数据,流式结束后最终落盘或下次启动 ensureFtsIndexConsistent 会补齐。
     * 非流式路径(最终落盘 / 中断落盘 / 工具消息 / 引用消息)用默认 false,保证 FTS 同步。
     */
    suspend fun upsertMessage(
        sessionId: String,
        message: UIMessage,
        skipFts: Boolean = false,
        regeneratedReplyId: String? = null,
        editedQuestionId: String? = null,
        expectedWriteGeneration: Long? = null,
    ) {
        withDatabaseRecovery("upsertMessage") {
            // H-SESS1: 跨表(messages + FTS + sessions)用事务包裹,保证流式更新一致性
            withContext(Dispatchers.IO) {
                database.withTransaction {
                    if (expectedWriteGeneration != null) {
                        check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == expectedWriteGeneration)
                        val session = sessionDao.getById(sessionId)
                        check(session != null && session.deletedAt == null)
                    }
                    if (sessionId.startsWith(LEGACY_MINI_FAVORITE_PREFIX) &&
                        sessionDao.getById(sessionId)?.isLegacyMiniFavoriteContainer() == true
                    ) return@withTransaction
                    val existing = messageDao.getByMessageId(message.id.toString())
                    if (existing != null && (existing.superseded || existing.sessionId != sessionId)) return@withTransaction
                    var entity = message.toEntity(sessionId)
                    // v1.0.85 (T-1): 同 id 更新保留首次 createdAt — REPLACE 语义会覆盖整行,
                    // 若流式/中断恢复/编辑的 UIMessage 用默认 createdAt(当前时间),
                    // 会把消息时序刷到"现在",导致排序错乱(早消息跑到会话末尾)。
                    // 查询旧行,存在且 createdAt 不同时保留旧值,维持原始时序。
                    if (existing != null) {
                        // The stream keeps its own message snapshot while users can update these fields.
                        entity = entity.copy(favorite = existing.favorite, favoriteTag = existing.favoriteTag)
                        if (existing.createdAt != entity.createdAt) {
                            entity = entity.copy(createdAt = existing.createdAt)
                        }
                        // 用户反馈 2（v2.6.4）: 「已经正常生成了回复，重新进聊天框就消失了」。
                        //
                        // 根因：upsertMessage 是 REPLACE 语义。如果已有非空内容，
                        // 后续来了一个 content 为空的 upsert（流式状态重置、
                        // 恢复路径传入空内容、工具轮重建漏字段等），完整回复会被冲成空。
                        // 这里加内容回归保护：旧行有内容而新值为空 → 保留旧内容。
                        if (existing.content.isNotBlank() && entity.content.isBlank()) {
                            Logger.w(
                                TAG,
                                "upsertMessage 阻止空内容覆盖已有回复(id=${entity.id}, 旧长度=${existing.content.length})",
                            )
                            entity = entity.copy(content = existing.content, ragCitationsJson = existing.ragCitationsJson)
                        }
                        // v92: 同 id 更新保留首次 seq(REPLACE 不改变消息的稳定序号)
                        if (entity.seq == 0L) {
                            entity = entity.copy(seq = existing.seq)
                        }
                        // commitSeq 与 seq 一样属于消息身份的一部分；REPLACE 更新时不能清零，
                        // 否则新链路消息会退回旧排序分支，导致历史消息位置漂移。
                        if (entity.commitSeq == 0L) {
                            entity = entity.copy(commitSeq = existing.commitSeq)
                        }
                        // v1.0.88 (R-2): 变体身份字段兜底 — 工具轮/中断恢复/周期性落盘构建的
                        // UIMessage 常丢 variantGroupId 等字段,REPLACE 覆盖后变体身份丢失,
                        // 重进会话树重建时消息挂错位置(重叠/错位)。新值缺失时用旧行兜底;
                        // 新变体(variantGroupId 非空)不受影响。
                        if (entity.variantGroupId == null && existing.variantGroupId != null) {
                            entity = entity.copy(
                                variantGroupId = existing.variantGroupId,
                                variantIndex = existing.variantIndex,
                                variantCount = existing.variantCount,
                                parentGroupId = existing.parentGroupId,
                            )
                        }
                    } else if (entity.seq == 0L) {
                        // v92: 新消息分配会话内单调 seq = max+1(首次插入时固定,后续更新保留)
                        entity = entity.copy(seq = messageDao.getMaxSeq(sessionId) + 1)
                    }
                    messageDao.upsert(entity)
                    editedQuestionId?.let {
                        database.messageOutboxDao().deleteEditedQuestion(sessionId, editedQuestionOutboxId(it))
                    }
                    if (expectedWriteGeneration != null) {
                        check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == expectedWriteGeneration)
                    }
                    // Phase 10.3: 同步 FTS(删后插,避免重复索引项)
                    // v1.97 (P1-2): skipFts=true 时跳过,避免流式周期性落盘反复重建 FTS
                    if (!skipFts) {
                        resultOf {
                            syncFtsDelete(entity.id)
                            syncFtsInsert(entity.id, entity.content)
                        }.onError { _, t -> Logger.w(TAG, "FTS upsert sync failed: ${t?.message ?: ""}") }
                    }
                    if (!skipFts && message.role == MessageRole.ASSISTANT && message.content.isNotEmpty()) {
                        updateSessionPreview(sessionId, message)
                    }
                    regeneratedReplyId?.let { finishRegeneratedReply(sessionId, it, entity.id) }
                }
            }
        }
    }

    internal suspend fun saveAutoDelegationMessages(sessionId: String, reply: UIMessage, receipt: UIMessage, generation: Long) =
        database.withTransaction {
            upsertMessage(sessionId, reply, expectedWriteGeneration = generation)
            upsertMessage(sessionId, receipt, expectedWriteGeneration = generation)
        }

    /** 截断会话:删除 createdAt >= fromCreatedAt 的消息(编辑/重生成用)。同步删 FTS 索引。 */
    suspend fun truncateFrom(sessionId: String, fromCreatedAt: Long) {
        // H-SESS1: 跨表(FTS + messages)用事务包裹
        withContext(Dispatchers.IO) {
            var firstAffectedSeq: Long? = null
            database.withTransaction {
                firstAffectedSeq = truncateFromInternal(sessionId, fromCreatedAt)
            }
            firstAffectedSeq?.let { seq ->
                resultOf {
                    contextCheckpointInvalidator?.invalidateIfCovered(sessionId, seq, "truncate")
                }.onError { _, t -> Logger.w(TAG, "context checkpoint invalidation failed: ${t?.message ?: ""}") }
            }
        }
    }

    /** truncateFrom 的非事务版本,供已在事务内的调用方(如 [deleteLastMessage])复用。返回被删消息最小 seq。 */
    private suspend fun truncateFromInternal(sessionId: String, fromCreatedAt: Long): Long? {
        val firstAffectedSeq = messageDao.minSeqFromCreatedAt(sessionId, fromCreatedAt)
        if (firstAffectedSeq == null) return null
        // Phase 10.3: 先删 FTS(依赖 messages 子查询,必须在 messages 删除之前)
        //   同 deleteSession 里的说明：fts4 模式下这条顺序是硬要求，fts5 由触发器代劳。
        //   守卫见 SessionFtsDeleteOrderTest（截断路径的顺序同理，改这里先看那条）。
        syncFtsDeleteBySessionAndCreatedAt(sessionId, fromCreatedAt)
        messageDao.deleteFromCreatedAt(sessionId, fromCreatedAt)
        database.generationCheckpointDao().deleteBySessionAndCreatedAtFrom(sessionId, fromCreatedAt)
        // B-13: 截断后重算该会话最新消息预览与冗余计数(空则置空预览 + 计数 0),
        // 与 deleteMessageRow 的 updatePreview/递增计数行为对齐,防止会话列表残留旧预览/计数。
        val newLast = messageDao.getLastBySession(sessionId)
        sessionDao.updatePreview(
            id = sessionId,
            preview = newLast?.let { previewText(it.content, it.id) } ?: "",
            now = System.currentTimeMillis(),
        )
        sessionDao.setMessageCount(sessionId, messageDao.countBySession(sessionId))
        return firstAffectedSeq
    }

    /** 删除会话内最后一条 assistant 消息(重生成用)。同步删 FTS 索引。 */
    suspend fun deleteLastMessage(sessionId: String) {
        // H-SESS1/H-SESS2: 跨表(messages + FTS + sessions)读-改-写,用事务包裹保证一致;
        // 预览更新改用原子 UPDATE(无读-改-写)。
        withContext(Dispatchers.IO) {
            var firstAffectedSeq: Long? = null
            database.withTransaction {
                messageDao.getLastBySession(sessionId)?.let { last ->
                    // 复用 truncateFromInternal(含 FTS 同步),避免漏删索引
                    firstAffectedSeq = truncateFromInternal(sessionId, last.createdAt)
                }
                // 更新 preview 为新的最后一条(原子 UPDATE,无读-改-写)
                val newLast = messageDao.getLastBySession(sessionId)
                sessionDao.updatePreview(
                    id = sessionId,
                    preview = newLast?.let { previewText(it.content, it.id) } ?: "",
                    now = System.currentTimeMillis(),
                )
            }
            firstAffectedSeq?.let { seq ->
                resultOf {
                    contextCheckpointInvalidator?.invalidateIfCovered(sessionId, seq, "truncate")
                }.onError { _, t -> Logger.w(TAG, "context checkpoint invalidation failed: ${t?.message ?: ""}") }
            }
        }
    }

    /** 取会话最后一条消息(一次性,非 Flow)。 */
    suspend fun getLastMessage(sessionId: String): UIMessage? {
        return messageDao.getLastBySession(sessionId)?.toUIMessage()
    }

    private suspend fun syncFtsDelete(messageId: String) {
        if (!MessageFtsRuntime.useFts5) messageFtsDao.deleteFts(messageId)
    }

    private suspend fun syncFtsDeleteBySession(sessionId: String) {
        if (!MessageFtsRuntime.useFts5) messageFtsDao.deleteFtsBySession(sessionId)
    }

    private suspend fun syncFtsDeleteBySessionAndCreatedAt(sessionId: String, fromCreatedAt: Long) {
        if (!MessageFtsRuntime.useFts5) messageFtsDao.deleteFtsBySessionAndCreatedAt(sessionId, fromCreatedAt)
    }

    /**
     * v2.6.8: 写入 FTS4 ngram 索引。
     *
     * 索引文本走 [InternalMarkupSanitizer.searchableContent]：卡片状态尾巴是机器字段
     * （`cardId=`、JSON 键值），入索引就等于让用户能搜到 `card_state`、`hours` 这类
     * 不可见内容的碎片，搜出来的片段也是 JSON。卡片回传时附带的那句话摘要仍在正文里，
     * 用户想找的语义不丢。
     */
    private suspend fun syncFtsInsert(messageId: String, content: String) {
        if (!MessageFtsRuntime.useFts5) {
            messageFtsDao.insertFts(messageId, MessageFtsManager.toNgram(InternalMarkupSanitizer.searchableContent(content)))
        }
    }

    private suspend fun searchFtsByMode(matchQuery: String, limit: Int = 50, owner: String? = null): List<MessageSearchJoin> =
        if (MessageFtsRuntime.useFts5) {
            messageFtsDao.searchFts5(
                matchQuery,
                limit,
                owner,
            )
        } else {
            messageFtsDao.searchFts(matchQuery, limit, owner)
        }

    private suspend fun searchFtsByModeInSession(matchQuery: String, sessionId: String, limit: Int): List<MessageSearchJoin> =
        if (MessageFtsRuntime.useFts5) {
            messageFtsDao.searchFts5InSession(matchQuery, sessionId, limit)
        } else {
            messageFtsDao.searchFtsInSession(matchQuery, sessionId, limit)
        }

    /**
     * 全文搜索消息(跨会话)。返回结果含会话标题 + 基于原文的内容片段。
     *
     * 路由(FTS 优先,LIKE 仅兜底,选择规则见 [shouldUseLikeFallback]):
     * - FTS 可用时走 MATCH([MessageFtsManager] 按当前引擎转 FTS5 原文 / FTS4 ngram 查询词)
     * - LIKE 覆盖 FTS 覆盖不到的边界(无可索引 token / 单字)与 FTS 查询异常
     * - 两条路径都 JOIN messages + sessions 一次查出,不再逐条补查 session(B4-01 消除 N+1)
     * - 片段统一由 [buildSnippet] 基于原文 content 构建,与匹配语义对齐
     */
    suspend fun searchMessages(query: String): List<SearchResult> = withContext(Dispatchers.IO) {
        searchMessagesInternal(query)
    }

    /**
     * Search original USER/ASSISTANT text within one session.
     *
     * This is intentionally separate from the cross-session search API: recall
     * injected into a prompt must never borrow a similarly matching message
     * from another conversation.
     */
    suspend fun searchMessagesInSession(sessionId: String, query: String, limit: Int = 8): List<SearchResult> =
        withContext(Dispatchers.IO) {
            val trimmed = query.trim()
            if (sessionId.isBlank() || trimmed.isBlank() || limit <= 0) return@withContext emptyList()
            val boundedLimit = limit.coerceIn(1, 50)
            val joins =
                if (shouldUseLikeFallback(trimmed)) {
                    searchLikeAndJoinInSession(sessionId, trimmed, boundedLimit)
                } else {
                    when (
                        val result = resultOf {
                            searchFtsByModeInSession(
                                matchQuery = ftsMatchQuery(trimmed),
                                sessionId = sessionId,
                                limit = boundedLimit,
                            )
                        }
                    ) {
                        is io.zer0.common.Result.Success -> result.data
                        is io.zer0.common.Result.Error -> {
                            Logger.w(
                                TAG,
                                "${ErrorMessage.StorageError.IoError.toLogString()} " +
                                    "[scope=session_fts_search, fallback=LIKE, raw=${result.message}]",
                            )
                            searchLikeAndJoinInSession(sessionId, trimmed, boundedLimit)
                        }
                    }
                }
            return@withContext joins.map { join ->
                // v2.6.8: 结果里的原文/片段也走搜索出口 —— 即使索引侧（FTS5 external content）
                // 仍按原文建索引，用户看到的片段也不能是卡片状态 JSON。
                val searchable = InternalMarkupSanitizer.searchableContent(join.content)
                SearchResult(
                    messageId = join.messageId,
                    sessionId = join.sessionId,
                    sessionTitle = join.sessionTitle,
                    contentSnippet = buildSnippet(searchable, trimmed),
                    role = join.role,
                    createdAt = join.createdAt,
                    content = searchable,
                )
            }
        }

    /**
     * 搜索核心实现:[searchMessages] 与 [searchMessageContentFlow] 共用的唯一入口,保证
     * 两条搜索链路的命中集合、排序与片段语义一致(避免 FTS / LIKE 两份实现漂移)。
     */
    suspend fun searchRecallMessages(owner: String, query: String, limit: Int): List<SearchResult> =
        withContext(Dispatchers.IO) { searchMessagesInternal(query, owner, limit.coerceIn(1, 20)) }

    private suspend fun searchMessagesInternal(query: String, owner: String? = null, limit: Int = 50): List<SearchResult> {
        // 注意:流式 upsertMessage(skipFts=true)周期性落盘后 FTS 可能滞后,
        // 最终落盘(skipFts=false)或下次启动 ensureFtsIndexConsistent 会补齐。
        val trimmed = query.trim()
        if (trimmed.isBlank()) return emptyList()

        val joins: List<MessageSearchJoin> = if (shouldUseLikeFallback(trimmed)) {
            searchLikeAndJoin(trimmed, limit, owner)
        } else {
            // H-SESS1: FTS 查询异常时回退 LIKE;用 resultOf 正确重抛 CancellationException
            // i18n 示范改造点 5:原硬编码英文 "FTS search failed, fallback to LIKE: ..."
            // 改为 ErrorMessage.StorageError.IoError + raw message 作为补充 debug 信息。
            // FTS 失败已有 LIKE 兜底,不上抛 ErrorMessage,仅标准化日志 code 便于监控告警聚合。
            when (val r = resultOf { searchFtsByMode(ftsMatchQuery(trimmed), limit, owner) }) {
                is io.zer0.common.Result.Success -> r.data
                is io.zer0.common.Result.Error -> {
                    Logger.w(
                        TAG,
                        "${ErrorMessage.StorageError.IoError.toLogString()} [scope=fts_search, fallback=LIKE, raw=${r.message}]",
                    )
                    searchLikeAndJoin(trimmed, limit, owner)
                }
            }
        }

        return joins.map { join ->
            // v2.6.8: 同 [searchMessagesInSession]，片段与原文都走搜索出口。
            val searchable = InternalMarkupSanitizer.searchableContent(join.content)
            SearchResult(
                messageId = join.messageId,
                sessionId = join.sessionId,
                sessionTitle = join.sessionTitle,
                contentSnippet = buildSnippet(searchable, trimmed),
                role = join.role,
                createdAt = join.createdAt,
                // 任务 2:携带原文供 UI 提取前后 2 句上下文 + 关键词高亮
                content = searchable,
            )
        }
    }

    /** 按当前 FTS 引擎生成 MATCH 查询词(FTS5 原文 unicode61 / FTS4 ngram)。 */
    private fun ftsMatchQuery(trimmed: String): String =
        if (MessageFtsRuntime.useFts5) MessageFtsManager.toFts5MatchQuery(trimmed) else MessageFtsManager.toMatchQuery(trimmed)

    /**
     * 判断该 query 是否应跳过 FTS 直接走 LIKE 子串匹配。
     *
     * 两种 FTS 引擎都无法可靠覆盖、必须回退 LIKE 的边界:
     *  - 无可索引 token:query 不含任何中英文/数字字符(如 "!!!"、"~~"),ngram 与 unicode61
     *    都切不出 token,MATCH 必为空集;
     *  - 单字 query:中文单字不是 FTS4 ngram 的独立 token(只有游程末字会保留),FTS5 unicode61
     *    又把连续 CJK 并成一个 token,单字 MATCH 会漏召回;英文单字母在 FTS 里是整词匹配而非子串。
     * 这两种情况用 LIKE 的"包含即命中"语义才与用户预期一致。
     */
    private fun shouldUseLikeFallback(trimmed: String): Boolean =
        MessageFtsManager.requiresSubstringSearch(trimmed, MessageFtsRuntime.useFts5)

    /**
     * LIKE 兜底路径:JOIN messages + sessions 批查(单条 SQL 取回会话标题)。
     *
     * B4-01:已消除原"逐条查 session 补标题"的 N+1;本路径仅在 [shouldUseLikeFallback]
     * 命中或 FTS 查询异常时触发,且有 LIMIT 上界,正常搜索几乎不落此分支。
     */
    private suspend fun searchLikeAndJoin(query: String, limit: Int, owner: String?): List<MessageSearchJoin> =
        messageDao.searchMessageContentLike(buildLikePattern(query), limit, owner)

    private suspend fun searchLikeAndJoinInSession(sessionId: String, query: String, limit: Int): List<MessageSearchJoin> =
        messageDao.searchMessageContentLikeInSession(sessionId, buildLikePattern(query), limit)

    /**
     * v2.x: 消息内容搜索 Flow 版本(供 SearchViewModel 监听)。
     *
     * 直接复用 [searchMessagesInternal](与 [searchMessages] 同一条实现),因此两条搜索
     * 入口的命中集合、排序与片段语义完全一致;片段统一由 [buildSnippet] 基于原文生成
     * (FTS5 不再返回带 `[ ]` 标记的 SQL snippet,UI / 命令面板可直接展示)。
     *
     * 调用方:SearchViewModel 的 searchMessageContent() 一次性 collect 后存入 StateFlow。
     *
     * @param query 用户输入的搜索关键词(未转义)
     * @return [SearchResult] 的 Flow(单次 emit,空查询返回空列表)
     */
    fun searchMessageContentFlow(query: String): Flow<List<SearchResult>> = flow {
        emit(searchMessagesInternal(query))
    }.flowOn(Dispatchers.IO)

    /** M-SESS2: 构造 LIKE 模式串,转义通配符 \ % _ 后包成 %...%。 */
    private fun buildLikePattern(query: String): String {
        val escaped = query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        return "%$escaped%"
    }

    /**
     * Phase 10.3 (C-23 强化): 检查 FTS 索引一致性,不一致则全量 rebuild。
     *
     * 触发场景:
     * - v8→v9 迁移后(messages_fts 空表,需首次全量索引)
     * - 外部修改 messages 表(备份导入后)
     * - 索引损坏(FTS 查询异常后下次启动自愈)
     *
     * 判定分两层:
     * 1. 行数比较:msgCount == ftsCount(messages 与 messages_fts 是否同一基量)。
     * 2. 内容抽查(C-23):行数相等不代表内容一致 —— 编辑/重生成导致消息内容更新而
     *    FTS 同步失败时,行数可能不变但索引里仍是旧内容。此时抽样最近
     *    [FTS_SAMPLE_COUNT] 条消息,用其当前文本构造 MATCH 探测,FTS 能命中该
     *    messageId 视为一致,否则判为不一致并触发 rebuild。
     *
     * messages_fts 两个实现(FTS4 仅 message_id+content_ngram、FTS5 external content
     * 仅 rowid+content)都不存 updated_at 时间列,messages 表也无 updatedAt,故无法
     * 直接比 MAX(updatedAt);选抽样内容校验(改动小、启动时 N 次有界 MATCH,不引入
     * 全量扫描性能问题)。
     *
     * 由 [ChatViewModel] init 在 app 启动时异步调用,IO 线程执行。
     * 万级消息 rebuild 约数百毫秒,不阻塞 UI。
     */
    suspend fun ensureFtsIndexConsistent() = withContext(Dispatchers.IO) {
        // 启动时的自愈与用户第一次搜索可能同时到达，重复触发会并行重建同一张表。
        // 先到先做，后来者直接返回：一致性检查本就是为了自愈，不需要排队重做一遍。
        if (!ftsEnsureGuard.compareAndSet(false, true)) {
            Logger.d(TAG, "ensureFtsIndexConsistent skipped: another run in flight")
            return@withContext
        }
        try {
            ensureFtsIndexConsistentLocked()
        } finally {
            ftsEnsureGuard.set(false)
        }
    }

    private suspend fun ensureFtsIndexConsistentLocked() {
        // FTS5 不带 MATCH 的 COUNT 会直接统计外部内容表。
        val msgCount = resultOf {
            if (MessageFtsRuntime.useFts5) messageDao.countMessages() else messageDao.countIndexableMessages()
        }.getOrNull() ?: -1
        val ftsCount = resultOf { messageFtsDao.countFts() }.getOrNull() ?: -1
        if (msgCount < 0 || ftsCount < 0) {
            Logger.w(TAG, "FTS count check failed: msg=$msgCount fts=$ftsCount")
            return
        }
        if (msgCount != ftsCount) {
            Logger.i(TAG, "FTS index inconsistent (row count): msg=$msgCount fts=$ftsCount, rebuilding...")
            rebuildFtsIndex()
            return
        }
        // C-23: 行数相等后追加内容抽查,捕获"内容更新而 FTS 未同步且行数不变"的漂移。
        val staleSampleIds = ftsSampleIdsStale()
        if (staleSampleIds.isEmpty()) {
            Logger.d(TAG, "FTS index consistent: $ftsCount rows, content spot-check OK")
        } else {
            Logger.i(
                TAG,
                "FTS content spot-check failed for ${staleSampleIds.size} sample(s) " +
                    "(e.g. ${staleSampleIds.first()}), rebuilding...",
            )
            rebuildFtsIndex()
        }
    }

    /**
     * C-23: 返回内容与 FTS 索引不一致的样本 messageId 列表(空白内容样本不参与判定)。
     */
    private suspend fun ftsSampleIdsStale(): List<String> {
        val samples = resultOf { messageDao.getFtsSample(FTS_SAMPLE_COUNT) }
            .onError { msg, t ->
                // 语义上近似"数据库读取瞬时失败",不应据此误判不一致重建全量索引;
                // 记日志,返回空(本次抽查跳过)。
                Logger.w(TAG, "FTS sample fetch failed, skipping content check: $msg", t)
            }
            .getOrNull() ?: return emptyList()
        val stale = mutableListOf<String>()
        for (row in samples) {
            if (row.content.isNotBlank() && !ftsMatchesMessage(row)) {
                stale.add(row.id)
            }
        }
        return stale
    }

    /**
     * C-23: 判断单个样本在当前 FTS 模式下能否以其文本命中自身。
     *
     * 用样本最新内容的 token 子集构造 MATCH 探测,FTS 返回结果里含该 messageId 说明
     * 索引内容与该消息一致;否则视为索引仍为旧内容(漂移)。
     */
    private suspend fun ftsMatchesMessage(sample: FtsRebuildRow): Boolean {
        val probe = buildFtsContentProbe(sample.content)
        if (probe.isBlank()) return true
        return when (val r = resultOf { searchFtsByMode(probe) }) {
            is io.zer0.common.Result.Success -> r.data.any { it.messageId == sample.id }
            is io.zer0.common.Result.Error -> {
                // FTS 查询异常不能证明该样本漂移(且查询错误路径本身已有 LIKE 兜底);
                // 记日志跳过,不据此误重建,避免一次瞬时错误打爆全量索引。
                Logger.w(TAG, "FTS probe search failed for ${sample.id}: ${r.message}")
                true
            }
        }
    }

    /**
     * C-23: 由样本内容构造 FTS MATCH 探测串(取 [FTS_PROBE_TOKEN_LIMIT] 个不重复 token)。
     *
     * 用整段内容的全部 token 做 AND 会对"仅一处 token 变化"的消息产生高灵敏度但高
     * 假阴性;取少量代表 token 即可稳定命中已同步的索引,同时对旧内容足够不命中。
     */
    private fun buildFtsContentProbe(content: String): String {
        // v2.6.8: 探测串必须和索引文本同口径，否则带卡片状态的消息会被误判为
        // “索引漂移”而反复触发全量 rebuild。
        val searchable = InternalMarkupSanitizer.searchableContent(content)
        if (MessageFtsRuntime.useFts5) {
            // FTS5 unicode61 按空白切词原文索引:直接对词做短语包装。
            val terms = searchable.trim().split(Regex("\\s+")).filter { it.isNotBlank() }.distinct()
            return terms.take(FTS_PROBE_TOKEN_LIMIT)
                .joinToString(" ") { "\"${it.replace("\"", "\"\"")}\"" }
        }
        // FTS4 ngram 索引:对当前内容做 2-gram,取前几个不重复 token(token 已含引号转义)。
        val tokens = MessageFtsManager.toNgram(searchable)
            .split(' ')
            .filter { it.isNotBlank() }
            .distinct()
        return tokens.take(FTS_PROBE_TOKEN_LIMIT)
            .joinToString(" ") { "\"${it.replace("\"", "")}\"" }
    }

    internal suspend fun verifySearchIndexBeforeRestore() = withContext(Dispatchers.IO) {
        verifyRestoreMessageFts(database.openHelper.writableDatabase, MessageFtsRuntime.useFts5)
    }

    /**
     * 全量重建 FTS 索引。FTS4 的源行读取、清空和逐条回填在同一事务中完成；
     * 并发消息写入会等事务结束后再执行，取消或插入异常会回滚清空与已完成的插入。
     * FTS5 使用 SQLite 单语句 rebuild，同样由事务保证异常时保持原索引。
     * 调用方应在 IO 线程。
     */
    suspend fun rebuildFtsIndex() = withContext(Dispatchers.IO) {
        if (MessageFtsRuntime.useFts5) {
            // external content 的内建 rebuild 会重新收录所有旧版本。
            database.withTransaction {
                messageFtsDao.clearFts5Index()
                messageFtsDao.rebuildFts5()
            }
            Logger.i(TAG, "FTS5 rebuild done")
        } else {
            // FTS4 无法用单条 SQL rebuild。取源行、清空和回填必须处于同一事务：
            // 否则快照之后发生的编辑/删除会留下旧内容或重复行，取消也会暴露半成品。
            var ok = 0
            var total = 0
            database.withTransaction {
                val rows = messageDao.getAllForFtsRebuild()
                total = rows.size
                messageFtsDao.clearFts()
                rows.forEach { row ->
                    messageFtsDao.insertFts(
                        row.id,
                        MessageFtsManager.toNgram(InternalMarkupSanitizer.searchableContent(row.content)),
                    )
                    ok++
                }
            }
            Logger.i(TAG, "FTS rebuild done: $ok/$total messages indexed")
        }
    }

    /**
     * 构建搜索片段:命中位置前后 [SNIPPET_RADIUS] 字,两端按需补 "…"。
     *
     * 与 FTS 匹配语义对齐:FTS4 ngram 命中不保证原文存在连续的 query 子串(只要求 query
     * 的各个 2-gram token 命中),此时用首个命中的 query token 定位,保证片段落在真实命中
     * 处,而不是无匹配时直接退化成前缀。LIKE 路径必然能精确命中,行为不变。
     */
    private fun buildSnippet(content: String, query: String): String {
        val (matchStart, matchLength) = locateSnippetMatch(content, query)
        if (matchStart < 0) return content.take(SNIPPET_FALLBACK_LENGTH)
        val start = (matchStart - SNIPPET_RADIUS).coerceAtLeast(0)
        val end = (matchStart + matchLength + SNIPPET_RADIUS).coerceAtMost(content.length)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < content.length) "…" else ""
        return prefix + content.substring(start, end) + suffix
    }

    /**
     * 定位片段锚点,返回 (起始下标, 匹配长度);找不到返回 (-1, 0)。
     *
     * 1. 优先精确子串(大小写不敏感):LIKE 路径必然命中,输出与旧实现一致;
     * 2. 否则用 query 的 ngram token 里在原文中出现且位置最靠前的一个作为锚点,
     *    对齐 FTS 的 token 匹配语义(取最早出现的 token 保证片段尽量靠前)。
     */
    private fun locateSnippetMatch(content: String, query: String): Pair<Int, Int> {
        val exact = content.indexOf(query, ignoreCase = true)
        if (exact >= 0) return exact to query.length
        if (query.isBlank()) return -1 to 0
        var bestStart = -1
        var bestLength = 0
        val tokens = MessageFtsManager.toNgram(query).split(' ').filter { it.isNotBlank() }
        for (token in tokens) {
            val idx = content.indexOf(token, ignoreCase = true)
            if (idx >= 0 && (bestStart < 0 || idx < bestStart)) {
                bestStart = idx
                bestLength = token.length
            }
        }
        return bestStart to bestLength
    }

    /**
     * 更新会话预览 + updatedAt。
     *
     * 不再用首条消息前缀自动命名标题,标题保持默认值"新会话",
     * 改由 UI 退出对话时调用 [ChatViewModel.autoTitleOnExit] 触发 AI 摘要命名。
     */
    private suspend fun updateSessionPreview(sessionId: String, message: UIMessage) {
        val preview = previewText(message.content, message.id.toString())
        sessionDao.updatePreviewOnly(
            id = sessionId,
            preview = preview,
            now = System.currentTimeMillis(),
        )
    }

    // ── 转换工具 ──────────────────────────────────────────────────────────

    /** 新 projection 读路径：旧消息无 parts 时从 legacy 字段派生，保持全部旧字段。 */
    private suspend fun projectMessagesForRead(entities: List<MessageEntity>): List<UIMessage> = withContext(Dispatchers.IO) {
        orderConversationMessages(projectMessagesInOrder(entities))
    }

    private suspend fun projectMessagesInOrder(entities: List<MessageEntity>): List<UIMessage> {
        val visible = withoutRetiredMilestoneMessages(entities.filterNot { it.superseded })
        if (!ConversationRebuildFlagStore.current.useMessageProjection || visible.isEmpty()) {
            return visible.map { it.toUIMessage() }
        }
        val ids = visible.map { it.id }
        val parts = ids.chunked(500).flatMap { database.messagePartDao().getByMessages(it) }
        val projection = ConversationProjector.project(
            messages = visible,
            parts = parts,
            useCommitSeq = ConversationRebuildFlagStore.current.useCommitSeq,
        )
        val byId = visible.associateBy { it.id }
        return projection.messages.mapNotNull { projected ->
            byId[projected.id]?.toUIMessage()?.copy(
                content = projected.content,
                reasoning = projected.reasoning,
            )
        }
    }

    private suspend fun withoutRetiredMilestoneMessages(entities: List<MessageEntity>): List<MessageEntity> {
        val assistantIds = entities.filter { it.role == MessageRole.ASSISTANT.name }.map { it.id }
        val retired = io.zer0.muse.data.milestone.CompanionshipMilestones.retiredMessageIds(database, assistantIds)
        return entities.filterNot { it.id in retired }
    }

    /** 会话列表/系统提示只显示正文，隐藏 mood、mod、think 等内部块和卡片状态尾巴。 */
    private fun previewText(content: String, messageId: String): String {
        if (isPrivateReply(messageId)) return ""
        // 这一列是落库的快照，所以只存与语言无关的记号：把记号（含修复前的中文原句）
        // 折成中性写法，那句话留给列表渲染时按当前语言说。
        // 写成本地句子等于换一次语言就把旧快照永久留在旧语言里（走查 §十六）。
        val neutral = MessageMarkers.neutralize(
            InternalMarkupSanitizer.displayContent(content),
            context.getString(R.string.err_reply_truncated),
        )
        return neutral.take(MESSAGE_PREVIEW_LENGTH).ifBlank { "…" }
    }

    internal class TranslationSource internal constructor(
        internal val session: SessionEntity,
        internal val message: MessageEntity,
        internal val rowId: Long,
        internal val generation: Long,
    )

    internal suspend fun resolveTranslationSource(
        sessionId: String,
        displayed: UIMessage,
        generation: Long,
    ): TranslationSource? = withDatabaseRecovery("resolveTranslationSource") {
        database.withTransaction {
            if (!translationGenerationIsCurrent(generation)) return@withTransaction null
            val key = displayed.storedKey ?: StoredMessageKey(displayed.id.toString(), sessionId)
            if (key.sessionId != sessionId || displayMessageId(key.id) != displayed.id) return@withTransaction null
            val session = getSearchConversation(sessionId) ?: return@withTransaction null
            val row = messageDao.getById(sessionId, key.id) ?: return@withTransaction null
            val rowId = messageDao.translationRowId(sessionId, row.id) ?: return@withTransaction null
            if (row.deletedAt != null || row.superseded || row.role != displayed.role.name ||
                row.createdAt != displayed.createdAt || row.reasoning != displayed.reasoning ||
                row.displayMoodAndBody(MessageAttachmentPayload.decode(row.attachmentsJson)).second != displayed.content ||
                row.variantGroupId != displayed.variantGroupId || row.variantIndex != displayed.variantIndex ||
                row.parentMessageId != displayed.parentMessageId || row.parentGroupId != displayed.parentGroupId ||
                ((displayed.storedKey != null || displayed.seq != 0L) && row.seq != displayed.seq) ||
                ((displayed.storedKey != null || displayed.commitSeq != 0L) && row.commitSeq != displayed.commitSeq) ||
                !translationGenerationIsCurrent(generation)
            ) return@withTransaction null
            TranslationSource(session, row, rowId, generation)
        }
    }

    internal suspend fun saveMessageTranslation(source: TranslationSource, language: String, text: String): Boolean =
        withDatabaseRecovery("saveMessageTranslation") {
            database.withTransaction {
                val generation = source.generation
                if (!translationGenerationIsCurrent(generation) || text.isBlank()) return@withTransaction false
                val previous = source.message
                val session = getSearchConversation(previous.sessionId) ?: return@withTransaction false
                val row = messageDao.getById(session.id, previous.id) ?: return@withTransaction false
                if (session.assistantId != source.session.assistantId || session.createdAt != source.session.createdAt ||
                    session.archived != source.session.archived || row.deletedAt != null || row.superseded ||
                    row.role != previous.role || row.createdAt != previous.createdAt || row.content != previous.content ||
                    row.reasoning != previous.reasoning || row.seq != previous.seq || row.commitSeq != previous.commitSeq ||
                    row.variantGroupId != previous.variantGroupId || row.variantIndex != previous.variantIndex ||
                    row.parentGroupId != previous.parentGroupId || row.parentMessageId != previous.parentMessageId ||
                    !translationGenerationIsCurrent(generation)
                ) return@withTransaction false

                // Keep the latest values for other languages and leave every other message column alone.
                val stored = row.translationsJson.ifBlank { "{}" }
                val current = json.decodeFromString(translationMapSerializer, stored)
                val next = json.encodeToString(translationMapSerializer, current + (language to text))
                currentCoroutineContext().ensureActive()
                val changed = messageDao.updateTranslations(session.id, row.id, source.rowId, next)
                currentCoroutineContext().ensureActive()
                check(translationGenerationIsCurrent(generation))
                changed == 1
            }
        }

    private fun translationGenerationIsCurrent(generation: Long): Boolean =
        !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation

    private fun MessageEntity.displayMoodAndBody(attachmentPayload: MessageAttachmentPayload): Pair<String?, String> =
        if (role == MessageRole.USER.name && attachmentPayload.userBubbles.isNotEmpty()) {
            moodSkin to content
        } else {
            MoodSkinParser.extract(content, moodSkin)
        }

    /** MessageEntity → UIMessage。 */
    private suspend fun MessageEntity.toUIMessage(): UIMessage {
        // B6-02: 历史消息清洗 — 兼容旧数据里尚未剥离的 <moodfx> 标签
        val attachmentPayload = MessageAttachmentPayload.decode(attachmentsJson)
        val parsedMoodSkin = displayMoodAndBody(attachmentPayload)
        val storedSignature = decodeReasoningSignature(thinkingSignature)
        return UIMessage(
            id = displayMessageId(id),
            storedKey = StoredMessageKey(id, sessionId),
            role = runCatching { MessageRole.valueOf(role) }.getOrDefault(MessageRole.USER),
            content = parsedMoodSkin.second,
            reasoning = reasoning,
            thinkingSignature = if (storedSignature != null) storedSignature.signature else thinkingSignature,
            thinkingEncryptedContent = thinkingEncryptedContent,
            reasoningOrigin = storedSignature?.origin,
            modelId = modelId,
            createdAt = createdAt,
            seq = seq,
            commitSeq = commitSeq,
            imageUrls = parseImageUrls(imageUrlsJson),
            // v2.6.16: 语音消息往返（旧行 voiceUri=NULL / voiceDurationMs=0，即非语音消息）
            voiceUri = voiceUri,
            voiceDurationMs = voiceDurationMs,
            favorite = favorite,
            favoriteTag = favoriteTag,
            citationUrls = parseImageUrls(citationUrlsJson),
            ragCitations = readKnowledgeCitations(),
            imageBase64List = messageImageStore.toBase64List(parseImageUrls(imageBase64Json)),
            // 审计修复 (S-02): 视频生成结果 URL 往返(此前只存内存,重启丢失)
            videoFileUri = videoFileUri,
            artifactIds = parseImageUrls(artifactIdsJson),
            moodSkin = parsedMoodSkin.first ?: moodSkin,
            mood = mood,
            reflection = reflection,
            reaction = reaction,
            variantGroupId = variantGroupId,
            variantIndex = variantIndex,
            variantCount = variantCount,
            parentGroupId = parentGroupId,
            parentMessageId = parentMessageId,
            // v1.0.72: 工具调用卡片信息恢复(重启后 ToolCallCard 正常显示)
            toolCallInfo = toolCallInfoJson?.let { json ->
                runCatching {
                    io.zer0.common.AppJson.decodeFromString(io.zer0.ai.core.ToolCallInfo.serializer(), json)
                }.getOrNull()
            },
            // A5: 生成元数据往返(旧数据为 null,UI 回退本地估算)
            durationMs = durationMs,
            reasoningDurationMs = reasoningDurationMs,
            reasoningReceiptJson = reasoningReceiptJson,
            promptTokens = promptTokens,
            completionTokens = completionTokens,
            reasoningTokens = reasoningTokens,
            // 旧行只有合并值:按「读」解释,不回填不重算;cacheWriteTokens 旧行为 NULL=未知
            cachedTokens = cachedTokens,
            cacheWriteTokens = cacheWriteTokens,
            // H11: 译文消息的源消息 id(原文对照折叠)
            translationSourceId = translationSourceId,
            replyToMessageId = replyToMessageId,
            // v2.4.6: 译文映射往返(语言名 → 译文)
            translations = parseTranslations(translationsJson),
            // v2.6.13: 附件元数据往返。旧数据的该列为 "[]"，解析为空列表，行为与改动前一致。
            attachments = attachmentPayload.attachments,
            userBubbles = attachmentPayload.userBubbles,
            callReceipt = callReceiptJson?.decodeCallReceipt(),
        )
    }

    /** UIMessage → MessageEntity。 */
    private fun UIMessage.toEntity(sessionId: String): MessageEntity = MessageEntity(
        id = id.toString(),
        sessionId = sessionId,
        role = role.name,
        content = content,
        reasoning = reasoning,
        thinkingSignature = encodeReasoningSignature(),
        thinkingEncryptedContent = thinkingEncryptedContent,
        modelId = modelId,
        createdAt = createdAt,
        seq = 0L,
        commitSeq = 0L,
        imageUrlsJson = encodeImageUrls(imageUrls),
        // v2.6.16: 语音消息音频引用 + 时长
        voiceUri = voiceUri,
        voiceDurationMs = voiceDurationMs,
        favorite = favorite,
        // v1.104 U7: 收藏分组标签往返(默认 NULL,未分组)
        favoriteTag = favoriteTag,
        citationUrlsJson = encodeImageUrls(citationUrls),
        // v1.133: RAG 引用列表持久化往返
        ragCitationsJson = encodeRagCitations(
            io.zer0.muse.knowledge.integration.verifiedKnowledgeCitations(ragCitations, sessionId, id.toString(), content),
        ),
        // Phase 8.6: 多模态图片 base64 列表
        // v1.134 P1-2: MessageImageStore 把大图片 base64 落盘到 filesDir/muse_images/,
        // DB 只存 "file://xxx" 路径,避免 messages 表行体积膨胀;
        // 短数据(< 1024 字符)仍存 base64,旧数据读取时无 "file://" 前缀直接返回
        imageBase64Json = encodeImageUrls(messageImageStore.toPersistable(id.toString(), imageBase64List)),
        // 审计修复 (S-02): 视频生成结果 URL 往返
        videoFileUri = videoFileUri,
        // v1.43: Artifact id 列表
        artifactIdsJson = encodeImageUrls(artifactIds),
        // v1.103: MOOD / reflection 持久化(之前 toEntity 丢弃导致切页后消失)
        moodSkin = moodSkin,
        mood = mood,
        reflection = reflection,
        // 功能1: 消息表情回应往返
        reaction = reaction,
        // v1.0.30: 变体信息持久化
        variantGroupId = variantGroupId,
        variantIndex = variantIndex,
        variantCount = variantCount,
        parentGroupId = parentGroupId,
        parentMessageId = parentMessageId,
        // v1.0.72: 工具调用卡片信息持久化(重启后 ToolCallCard 正常显示)
        toolCallInfoJson = toolCallInfo?.let {
            runCatching { io.zer0.common.AppJson.encodeToString(io.zer0.ai.core.ToolCallInfo.serializer(), it) }.getOrNull()
        },
        // A5: 生成元数据持久化(provider 实测优先,缺失为 null)
        durationMs = durationMs,
        reasoningDurationMs = reasoningDurationMs,
        reasoningReceiptJson = reasoningReceiptJson,
        promptTokens = promptTokens,
        completionTokens = completionTokens,
        reasoningTokens = reasoningTokens,
        cachedTokens = cachedTokens,
        cacheWriteTokens = cacheWriteTokens,
        // H11: 译文消息的源消息 id(原文对照折叠)
        translationSourceId = translationSourceId,
        replyToMessageId = replyToMessageId,
        // v2.4.6: 译文映射持久化
        translationsJson = encodeTranslations(translations),
        // v2.6.13: 附件元数据往返。此前该列一直写默认值 "[]"，
        // 于是消息里的附件只剩正文那行「已存入工作区」文本，重启后连文件名都拼不回来。
        attachmentsJson = MessageAttachmentPayload(attachments, userBubbles).encode(),
        callReceiptJson = callReceipt?.let { json.encodeToString(CallReceipt.serializer(), it) },
    )

    /** v1.0.30: 按 id 获取消息（变体查询用）。 */
    suspend fun getMessageById(messageId: String): MessageEntity? = withContext(Dispatchers.IO) { messageDao.getByMessageId(messageId) }

    /**
     * 审查修复 (2.0 B-02): 按 id 读取消息并转为 UI 消息 — 中断恢复时若内存 builder 无内容
     * (切会话后停止),回退读取 DB 中本轮消息(流式中周期性落盘已写入部分内容)。
     */
    suspend fun getMessageAsUiMessage(messageId: String): UIMessage? =
        withContext(Dispatchers.IO) { messageDao.getByMessageId(messageId)?.toUIMessage() }

    internal suspend fun getMessageAsUiMessage(sessionId: String, messageId: String): UIMessage? = withContext(Dispatchers.IO) {
        messageDao.getById(sessionId, messageId)?.takeIf { it.deletedAt == null && !it.superseded }?.toUIMessage()
    }

    internal fun observeAssistantReactions(sessionId: String) = database.botAnnotationDao().observeActiveBySession(sessionId)

    internal suspend fun recordAssistantReaction(
        sessionId: String,
        reaction: AssistantReaction,
        generation: Long,
        ownsGeneration: () -> Boolean,
    ): Boolean = database.withTransaction {
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation || !ownsGeneration()) {
            return@withTransaction false
        }
        val session = sessionDao.getById(sessionId) ?: return@withTransaction false
        if (session.deletedAt != null || session.isAgentSession || session.isMiniPhone || session.externalA2aSession ||
            session.assistantId != reaction.assistantId
        ) {
            return@withTransaction false
        }
        val target = messageDao.getById(sessionId, reaction.messageId) ?: return@withTransaction false
        if (target.deletedAt != null || target.role != MessageRole.USER.name ||
            BotAnnotationService.hashOf(target.content) != reaction.contentHash
        ) {
            return@withTransaction false
        }
        database.botAnnotationDao().upsert(reaction.toAnnotation(sessionId))
        check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation && ownsGeneration())
        true
    }

    /**
     * 审查修复 (2.0 B-04): 把媒体 URL 列表转为可持久化形式 — 长 base64 data URI 经
     * [MessageImageStore] 落盘为 file:// 路径,DB 只存短路径,避免 MB 级 base64 塞进
     * messages 行(此前 execGenerateImage/QrCode 的 data URI 直写 imageUrlsJson)。
     * http(s) 短 URL 原样返回。文件名带内容哈希后缀,同消息并行写入互不覆盖。
     */
    suspend fun toPersistableImageUrls(messageId: String, urls: List<String>): List<String> =
        withContext(Dispatchers.IO) { messageImageStore.toPersistable(messageId, urls) }

    /**
     * 审查修复 (2.0 A-04): 为已落库的消息附加媒体字段 — 切会话后后台生成仍在跑,
     * exec* 的媒体无法写入当前 UI 的 _messages(消息属于原会话),本方法直接对 DB
     * 中该消息(工具轮占位,已由 persistAssistantToolMsg 落库)合并内容/图片/视频/语音,
     * 用户切回原会话时从 DB 恢复即可看到。内容幂等合并(已含则不重复拼接)。
     */
    suspend fun attachMediaToMessage(
        sessionId: String?,
        messageId: Uuid,
        content: String,
        imageUrls: List<String>? = null,
        videoFileUri: String? = null,
        voiceUri: String? = null,
        voiceDurationMs: Long = 0L,
    ) {
        if (sessionId.isNullOrBlank()) return
        withContext(Dispatchers.IO) {
            database.withTransaction {
                val existing = messageDao.getById(sessionId, messageId.toString()) ?: return@withTransaction
                if (existing.superseded || existing.deletedAt != null) return@withTransaction
                val mergedContent = when {
                    existing.content.isBlank() -> content
                    existing.content.contains(content) -> existing.content
                    else -> existing.content + "\n\n" + content
                }
                val updated = existing.copy(
                    content = mergedContent,
                    imageUrlsJson = if (imageUrls != null) {
                        encodeImageUrls((parseImageUrls(existing.imageUrlsJson) + imageUrls).distinct())
                    } else {
                        existing.imageUrlsJson
                    },
                    videoFileUri = videoFileUri ?: existing.videoFileUri,
                    // 语音同理:不传就保留库里已有的引用,传了就覆写引用与时长
                    // (时长跟引用走:换了语音才换时长,否则单写 0 会把旧时长抹掉)
                    voiceUri = voiceUri ?: existing.voiceUri,
                    voiceDurationMs = if (voiceUri != null) voiceDurationMs else existing.voiceDurationMs,
                )
                messageDao.upsert(updated)
                resultOf {
                    syncFtsDelete(updated.id)
                    syncFtsInsert(updated.id, updated.content)
                }.onError { _, t -> Logger.w(TAG, "attachMediaToMessage FTS sync failed: ${t?.message ?: ""}") }
            }
        }
    }

    /** v1.0.30: 获取同变体组所有消息。 */
    suspend fun getVariants(groupId: String): List<MessageEntity> = withContext(Dispatchers.IO) { messageDao.getVariants(groupId) }

    /** v1.0.30: 更新变体组计数。 */
    suspend fun updateVariantCount(groupId: String, count: Int) {
        withContext(Dispatchers.IO) { messageDao.updateVariantCount(groupId, count) }
    }

    internal suspend fun saveEditedQuestion(
        sessionId: String,
        original: UIMessage,
        edit: ConversationTree.EditUpdate,
        generation: Long,
    ): Boolean = withContext(Dispatchers.IO) {
        val edited = edit.newUserMessage
        val group = edited.variantGroupId ?: return@withContext false
        try {
            withDatabaseRecovery("saveEditedQuestion") {
                database.withTransaction {
                    if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withTransaction false
                    val session = sessionDao.getById(sessionId) ?: return@withTransaction false
                    val source = messageDao.getById(sessionId, original.id.toString()) ?: return@withTransaction false
                    val role = MessageRole.USER.name
                    if (session.deletedAt != null || source.deletedAt != null || source.superseded || source.role != role ||
                        source.content != original.content || (source.variantGroupId ?: source.id) != group ||
                        messageDao.countActiveVariants(sessionId, group, role) != edited.variantIndex
                    ) {
                        return@withTransaction false
                    }

                    val maxSeq = messageDao.getMaxSeq(sessionId)
                    messageDao.upsert(edited.toEntity(sessionId).copy(seq = maxSeq + 1))
                    messageDao.upsert(edit.newAssistantPlaceholder.toEntity(sessionId).copy(seq = maxSeq + 2))
                    database.messageOutboxDao().upsert(
                        MessageOutboxEntity(
                            id = editedQuestionOutboxId(edited.id.toString()),
                            sessionId = sessionId,
                            text = edited.content,
                            userMessageId = edited.id.toString(),
                            assistantMessageId = edit.newAssistantPlaceholder.id.toString(),
                            createdAt = System.currentTimeMillis(),
                        ),
                    )
                    messageDao.normalizeActiveVariantGroup(sessionId, group, role, edited.variantCount)
                    edit.existingReplyParents.forEach { (replyId, parentId) ->
                        messageDao.pinReplyToQuestionVersion(sessionId, replyId.toString(), parentId.toString())
                    }
                    syncFtsInsert(edited.id.toString(), edited.content)
                    sessionDao.incrementMessageCount(sessionId, 2)
                    check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
                    true
                }
            }
        } catch (error: Exception) {
            cleanUnsavedEditImages(sessionId, edited, generation)
            throw error
        }
    }

    internal suspend fun saveEditedAssistantReply(
        sessionId: String,
        original: UIMessage,
        edited: UIMessage,
        generation: Long,
        updatePreview: Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        val group = edited.variantGroupId ?: return@withContext false
        val parentId = edited.parentGroupId ?: return@withContext false
        val originalSeq = try {
            withDatabaseRecovery("saveEditedAssistantReply") {
                database.withTransaction {
                    if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withTransaction null
                    val session = sessionDao.getById(sessionId) ?: return@withTransaction null
                    val source = messageDao.getById(sessionId, original.id.toString()) ?: return@withTransaction null
                    val parent = messageDao.getById(sessionId, parentId) ?: return@withTransaction null
                    val role = MessageRole.ASSISTANT.name
                    if (session.deletedAt != null || source.deletedAt != null || source.superseded || source.role != role ||
                        parent.deletedAt != null || parent.superseded || parent.role != MessageRole.USER.name ||
                        source.content != original.content || (source.variantGroupId ?: source.id) != group ||
                        messageDao.countActiveVariants(sessionId, group, role) != edited.variantIndex
                    ) {
                        return@withTransaction null
                    }

                    val seq = messageDao.getMaxSeq(sessionId) + 1
                    messageDao.upsert(edited.toEntity(sessionId).copy(seq = seq))
                    messageDao.normalizeActiveVariantGroup(sessionId, group, role, edited.variantCount, parentId)
                    syncFtsInsert(edited.id.toString(), edited.content)
                    sessionDao.incrementMessageCount(sessionId, 1)
                    if (updatePreview) updateSessionPreview(sessionId, edited)
                    check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
                    source.seq
                }
            }
        } catch (error: Exception) {
            cleanUnsavedEditImages(sessionId, edited, generation)
            throw error
        } ?: return@withContext false

        resultOf {
            contextCheckpointInvalidator?.invalidateIfCovered(sessionId, originalSeq, "message_edited")
        }.onError { _, error -> Logger.w(TAG, "Could not invalidate the summary after editing a reply", error) }
        true
    }

    private suspend fun cleanUnsavedEditImages(sessionId: String, edited: UIMessage, generation: Long) {
        if (edited.imageBase64List.isEmpty()) return
        withContext(NonCancellable) {
            resultOf {
                val id = edited.id.toString()
                if (messageDao.getById(sessionId, id) == null) cleanUnreferencedImages(setOf(id), generation)
            }.onError { _, cleanup -> Logger.w(TAG, "Could not clean up attachments from an unsaved edit", cleanup) }
        }
    }

    internal suspend fun prepareRegeneratedReply(
        sessionId: String,
        reply: UIMessage,
        generation: Long,
        startedAt: Long = System.currentTimeMillis(),
        reuseFailedReply: Boolean = false,
        failedReplyStartedAt: Long? = null,
    ): Boolean {
        recoverRegeneratedRepliesBeforeChatReads()
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return false
        check(regeneratedReplyRecoveryFinished) { "Could not recover previous reply versions" }
        return withDatabaseRecovery("prepareRegeneratedReply") {
            withContext(Dispatchers.IO) {
                database.withTransaction {
                    val groupId = reply.variantGroupId ?: return@withTransaction false
                    val parentId = reply.parentGroupId ?: return@withTransaction false
                    if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withTransaction false
                    val session = sessionDao.getById(sessionId) ?: return@withTransaction false
                    val parent = messageDao.getById(sessionId, parentId) ?: return@withTransaction false
                    if (session.deletedAt != null || parent.deletedAt != null || parent.superseded || parent.role != MessageRole.USER.name) {
                        return@withTransaction false
                    }
                    val replyId = reply.id.toString()
                    val checkpoints = database.generationCheckpointDao()
                    val checkpoint = checkpoints.getByAssistantMessageId(replyId)
                    if (checkpoint != null && (
                            checkpoint.sessionId != sessionId || checkpoint.userMessageId != parentId ||
                                !checkpoint.hasNoReplyProgress()
                            )
                    ) {
                        return@withTransaction false
                    }
                    val existing = messageDao.getByMessageId(replyId)
                    val count = messageDao.countActiveVariants(sessionId, groupId, MessageRole.ASSISTANT.name)
                    if (reply.variantCount != reply.variantIndex + 1) return@withTransaction false
                    if (reuseFailedReply && (
                            database.toolRoundDao().hasRoundsForReply(sessionId, replyId) ||
                                (reply.variantIndex == 0 && messageDao.getHistoryReplies(sessionId, listOf(parentId)).any { it.id != replyId })
                            )
                    ) {
                        return@withTransaction false
                    }
                    if (existing == null) {
                        if (count != reply.variantIndex) return@withTransaction false
                        val seq = messageDao.getMaxSeq(sessionId) + 1
                        messageDao.upsert(reply.toEntity(sessionId).copy(seq = seq))
                        sessionDao.incrementMessageCount(sessionId, 1)
                    } else {
                        if (!reuseFailedReply || existing.sessionId != sessionId ||
                            (checkpoint?.isRegeneratedReply == true && checkpoint.createdAt != failedReplyStartedAt) ||
                            (existing.parentGroupId ?: existing.parentMessageId ?: checkpoint?.userMessageId) != parentId ||
                            (existing.variantGroupId ?: existing.id) != groupId || existing.variantIndex != reply.variantIndex ||
                            count != reply.variantCount || !canDiscardEmptyReplyRow(existing)
                        ) {
                            return@withTransaction false
                        }
                        messageDao.upsert(existing.copy(parentGroupId = parentId))
                    }
                    messageDao.normalizeActiveVariantGroup(sessionId, groupId, MessageRole.ASSISTANT.name, reply.variantCount)
                    checkpoints.upsert(
                        GenerationCheckpointEntity(
                            assistantMessageId = replyId,
                            sessionId = sessionId,
                            userMessageId = parentId,
                            content = "",
                            createdAt = startedAt,
                            updatedAt = startedAt,
                            isRegeneratedReply = true,
                        ),
                    )
                    check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
                    true
                }
            }
        }
    }

    internal suspend fun discardEmptyRegeneratedReply(
        sessionId: String,
        reply: UIMessage,
        generation: Long,
        keepUnansweredRetry: Boolean = false,
        startedAt: Long? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        database.withTransaction {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withTransaction false
            val row = messageDao.getById(sessionId, reply.id.toString()) ?: return@withTransaction true
            val checkpoints = database.generationCheckpointDao()
            val checkpoint = checkpoints.getByAssistantMessageId(row.id)
            if (startedAt != null && (checkpoint?.isRegeneratedReply != true || checkpoint.createdAt != startedAt)) {
                return@withTransaction false
            }
            if (checkpoint?.hasNoReplyProgress() == false) return@withTransaction false
            val discarded = discardEmptyReplyRow(row)
            if (discarded && keepUnansweredRetry && row.variantIndex == 0 && checkpoint != null &&
                isUnansweredReplyCheckpoint(checkpoint)
            ) {
                checkpoints.upsert(checkpoint)
            }
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            discarded
        }
    }

    private suspend fun finishRegeneratedReply(sessionId: String, regeneratedReplyId: String, finalReplyId: String) {
        // 工具轮有独立消息身份。最终回复落库时，也一起处理本轮的原始占位和检查点。
        if (regeneratedReplyId != finalReplyId) {
            messageDao.getById(sessionId, regeneratedReplyId)?.let { discardEmptyReplyRow(it) }
        }
        database.generationCheckpointDao().deleteByAssistantMessageId(regeneratedReplyId)
    }

    private suspend fun discardEmptyReplyRow(row: MessageEntity): Boolean {
        val groupId = row.variantGroupId ?: return false
        if (!canDiscardEmptyReplyRow(row)) return false
        syncFtsDelete(row.id)
        messageDao.deleteById(row.id)
        database.generationCheckpointDao().deleteByAssistantMessageId(row.id)
        val count = messageDao.countActiveVariants(row.sessionId, groupId, row.role)
        messageDao.normalizeActiveVariantGroup(row.sessionId, groupId, row.role, count)
        sessionDao.incrementMessageCount(row.sessionId, -1)
        return true
    }

    private suspend fun canDiscardEmptyReplyRow(row: MessageEntity): Boolean = !(
        row.role != MessageRole.ASSISTANT.name || row.deletedAt != null || row.superseded || row.content.isNotBlank() ||
            !row.reasoning.isNullOrBlank() || !row.mood.isNullOrBlank() || !row.reflection.isNullOrBlank() ||
            !row.thinkingSignature.isNullOrBlank() || !row.thinkingEncryptedContent.isNullOrBlank() || !row.moodSkin.isNullOrBlank() ||
            row.favorite || row.reaction != null || row.callReceiptJson != null || row.translationsJson != "{}" ||
            row.imageUrlsJson != "[]" || row.imageBase64Json != "[]" || row.videoFileUri != null || row.voiceUri != null ||
            row.toolCallInfoJson != null || row.artifactIdsJson != "[]" || row.attachmentsJson != "[]" ||
            row.citationUrlsJson != "[]" || row.ragCitationsJson != "[]" || messageDao.getChildrenByParentId(row.id).isNotEmpty() ||
            database.artifactDao().getByMessage(row.id).isNotEmpty()
        )

    /** v1.0.30: 直接 upsert MessageEntity（变体字段更新用）。 */
    suspend fun upsertMessageEntity(entity: MessageEntity) {
        database.withTransaction {
            val existing = messageDao.getByMessageId(entity.id)
            if (existing != null && existing.sessionId == entity.sessionId && !existing.superseded) {
                messageDao.upsert(entity.copy(favorite = existing.favorite, favoriteTag = existing.favoriteTag))
            }
        }
    }

    private fun encodeImageUrls(urls: List<String>): String = // v1.100: 空列表短路,避免周期性落盘(每 300 字符)时对 4 个空字段
        // 各做一次 JSON 序列化(虽然开销小,但高频累积)
        if (urls.isEmpty()) "[]" else runCatching { json.encodeToString(urlListSerializer, urls) }.getOrDefault("[]")

    private fun parseImageUrls(s: String): List<String> =
        if (s.isBlank() || s == "[]") emptyList() else runCatching { json.decodeFromString(urlListSerializer, s) }.getOrDefault(emptyList())

    /** v1.133: 序列化 RAG 引用列表(空列表短路,避免高频落盘开销)。 */
    private fun encodeRagCitations(citations: List<RagCitation>): String =
        if (citations.isEmpty()) "[]" else runCatching { json.encodeToString(ragCitationListSerializer, citations) }.getOrDefault("[]")

    private suspend fun MessageEntity.readKnowledgeCitations(): List<RagCitation> {
        if (role != MessageRole.ASSISTANT.name) return emptyList()
        val stored = parseRagCitations(ragCitationsJson)
        val verified = io.zer0.muse.knowledge.integration.verifiedKnowledgeCitations(stored, sessionId, id, content)
        val historic = io.zer0.muse.knowledge.integration.legacyKnowledgeCitationCandidates(stored, content)
        if (historic.isEmpty()) return verified
        val searches = database.toolRoundDao().getCompletedKnowledgeSearches(sessionId, id)
        val selected = historic.mapNotNull { citation ->
            searches.firstOrNull { search ->
                search.toolCallId.isNotBlank() && search.resultJson?.let {
                    io.zer0.muse.knowledge.integration.matchesLegacyKnowledgeSearch(citation, it)
                } == true
            }?.let { io.zer0.muse.knowledge.integration.SelectedCitation(citation, it.toolCallId) }
        }
        val recovered = io.zer0.muse.knowledge.integration.bindKnowledgeCitations(selected, sessionId, id, content)
        return (verified + recovered).distinctBy { it.index }
    }

    private fun parseRagCitations(s: String): List<RagCitation> = if (s.isBlank() || s == "[]") {
        emptyList()
    } else {
        runCatching {
            json.decodeFromString(
                ragCitationListSerializer,
                s,
            )
        }.getOrDefault(emptyList())
    }

    /** v2.6.13: 消息附件元数据序列化。空列表存 "[]"。 */
    /** v2.4.6: 译文映射序列化(语言名 → 译文)。空映射存 "{}"。 */
    private val translationMapSerializer: kotlinx.serialization.KSerializer<Map<String, String>> =
        kotlinx.serialization.builtins.MapSerializer(
            kotlin.String.serializer(),
            kotlin.String.serializer(),
        )
    private fun encodeTranslations(translations: Map<String, String>): String {
        if (translations.isEmpty()) return "{}"
        return runCatching { json.encodeToString(translationMapSerializer, translations) }.getOrDefault("{}")
    }

    private fun parseTranslations(s: String): Map<String, String> = if (s.isBlank() || s == "{}") {
        emptyMap()
    } else {
        runCatching {
            json.decodeFromString(
                translationMapSerializer,
                s,
            )
        }.getOrDefault(emptyMap())
    }
}
