package io.zer0.muse.ui.chat

import io.zer0.ai.core.UIMessage
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.data.chat.ConversationTreeSnapshotStore
import io.zer0.muse.data.chat.mergeRebuildMessages
import io.zer0.muse.data.chat.orderConversationMessages
import io.zer0.muse.data.session.MessageHistoryCursor
import io.zer0.muse.data.session.MessageHistoryPage
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.tools.SkillExecutor
import io.zer0.muse.ui.common.chat.ReplyProcessExpansion
import io.zer0.muse.ui.taskcard.AgentPlan
import io.zer0.muse.ui.taskcard.restoreAgentPlansFromHistory
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid

/**
 * v1.x: 从 ChatViewModel 抽离的消息加载 Controller。
 *
 * 职责(消息读取与分页,不含流式生成/工具执行):
 *  - [loadMessagesPaged] 初始分页加载(无状态,纯 repository 读取)
 *  - [loadMoreHistory] 上滑加载更早历史(分页锚点用稳定 seq,合并去重,恢复计划)
 *  - [restoreAgentPlansForSession] 从落库的 tool 消息重放 Agent 计划
 *
 * 共享 state 走 [ChatStateAccessor](_state/_messages),不复制 StateFlow 或 Room 事实源。
 * 树重建经 [onTreeRebuild] 回调(ConversationTree StateFlow 仍在宿主),不反向依赖 ChatViewModel。
 */
@Suppress("TooManyFunctions")
class ChatMessageController(
    private val accessor: ChatStateAccessor,
    private val sessionRepository: SessionRepository,
    private val skillExecutor: SkillExecutor,
    internal val treeState: MutableStateFlow<ConversationTree>,
    private val treeSnapshotStore: ConversationTreeSnapshotStore?,
    internal val messagePageSize: Int = 50,
) {
    /**
     * v2.6.7: 滚动位置落盘端口（默认不写）。
     *
     * 作为可变属性而非构造参数，避免构造函数超过 6 个参数（detekt LongParameterList）。
     * 只做副作用、不参与消息加载逻辑：写失败不能影响滚动。
     */
    var scrollPersister: ScrollPositionPersister? = null

    var localizeString: ((Int, Array<out Any>) -> String)? = null

    /** 滚动位置写盘端口。 */
    fun interface ScrollPositionPersister {
        suspend fun persist(sessionId: String, index: Int, offset: Int)
    }

    internal suspend fun loadMessagesPaged(sessionId: String, selection: ConversationTree? = null): MessageHistoryPage {
        sessionRepository.recoverRegeneratedRepliesBeforeChatReads()
        val ids = selection?.snapshotVisibleIds.orEmpty()
        return if (ids.isEmpty()) {
            sessionRepository.readChatHistoryPage(sessionId, pageSize = messagePageSize)
        } else {
            sessionRepository.readChatHistoryPage(sessionId, pageSize = messagePageSize, selectedPathIds = ids)
        }
    }

    /**
     * 从已持久化的工具展示消息恢复 Agent 计划。
     * 计划本体只存在 SkillAgentToolsImpl 内存缓存,切换会话/重启后需按消息顺序重放恢复。
     *
     * @param settleUnfinished v2.6.4: 是否把未结束步骤收尾为 CANCELLED。
     *   - 会话已彻底结束（前台打开、无后台流式）：true —— 历史里不应有“正在跑”的计划。
     *   - 会话仍在后台流式：false —— 不要打断活跃计划，让它继续。
     */
    suspend fun restoreAgentPlansForSession(
        sessionId: String,
        visibleMessages: List<UIMessage>,
        settleUnfinished: Boolean = true,
        shouldPublish: () -> Boolean = { true },
    ): Map<String, AgentPlan> {
        val persistedToolMessages =
            resultOf {
                sessionRepository.getToolCallMessages(sessionId)
            }.getOrNull().orEmpty()
        if (!shouldPublish()) return emptyMap()
        val merged = linkedMapOf<String, UIMessage>()
        // 数据库历史先建立稳定顺序,当前窗口再覆盖同 id 的旧投影内容。
        persistedToolMessages.forEach { merged[it.id.toString()] = it }
        visibleMessages.forEach { merged[it.id.toString()] = it }
        val history = orderConversationMessages(merged.values.toList())
        val plans = restoreAgentPlansFromHistory(
            history,
            sessionId,
            settleUnfinished,
            defaultTitle = { auditStateString(localizeString, R.string.audit_plan_default_title, "任务计划") },
            defaultStepTitle = { auditStateString(localizeString, R.string.audit_plan_default_step, "步骤 %1\$d", it) },
        )
        // UI 投影和工具执行缓存必须同时恢复；恢复只替换当前会话，避免并行会话串计划。
        skillExecutor.restoreActivePlans(plans.filter { (key, plan) -> key == plan.id }, sessionId)
        return plans
    }

    private var historyRequest = 0
    private var failedHistorySession: String? = null
    private var historySessionId: String? = null
    private var earlierHistory: MessageHistoryCursor? = null

    internal fun adoptHistoryPage(sessionId: String, page: MessageHistoryPage) {
        invalidateHistoryLoad()
        historySessionId = sessionId
        earlierHistory = page.older
        failedHistorySession = null
    }

    internal fun historyPageForCache(sessionId: String, messages: List<UIMessage>): MessageHistoryPage? =
        if (historySessionId == sessionId) MessageHistoryPage(messages, earlierHistory) else null

    fun loadMoreHistory(automatic: Boolean = false, isCurrentSession: () -> Boolean = { true }, onFailure: () -> Unit = {}) {
        val state = accessor.snapshot
        if (state.isStreaming || state.isSwitchingSession || state.isLoadingMore || !state.hasMoreHistory || !isCurrentSession()) return
        val sessionId = effectiveChatSessionId(state) ?: return
        if (historySessionId != sessionId) return
        val cursor = earlierHistory ?: return
        if (automatic && failedHistorySession == sessionId) return
        val firstMessage = accessor.messagesSnapshot.firstOrNull()
        val request = ++historyRequest
        fun ownsLoadingFlag(): Boolean = request == historyRequest && effectiveChatSessionId(accessor.snapshot) == sessionId
        fun canPublish(): Boolean = ownsLoadingFlag() && isCurrentSession() &&
            !accessor.snapshot.isSwitchingSession && !accessor.snapshot.isStreaming

        accessor.update { it.copy(isLoadingMore = true) }
        accessor.coroutineScope.launch {
            try {
                val page = resultOf { sessionRepository.readChatHistoryPage(sessionId, cursor, messagePageSize) }
                    .onError { _, error -> Logger.w("ChatHistory", "Could not load earlier messages", error) }.getOrNull()
                if (!canPublish()) return@launch
                if (page == null) {
                    failedHistorySession = sessionId
                    onFailure()
                    return@launch
                }
                failedHistorySession = null
                val older = page.messages
                if (older.isEmpty()) {
                    earlierHistory = page.older
                    accessor.update { it.copy(hasMoreHistory = page.older != null) }
                    return@launch
                }
                val restoredAgentPlans = restoreAgentPlansForSession(
                    sessionId,
                    older + accessor.messagesSnapshot,
                    shouldPublish = ::canPublish,
                )
                if (!canPublish()) return@launch
                // Prefer the current projection for overlapping ids, including edits made while the page loaded.
                accessor.updateMessages { current -> (older + current).associateBy { it.id }.values.toList() }
                rebuildConversationTree()
                // Related branches may be older than the raw window, so only its cursor advances paging.
                earlierHistory = page.older
                val addedBeforeAnchor = accessor.messagesSnapshot.indexOfFirst { it.id == firstMessage?.id }.coerceAtLeast(0)
                accessor.update {
                    it.copy(hasMoreHistory = page.older != null, lastHistoryLoadCount = addedBeforeAnchor, agentPlans = restoredAgentPlans)
                }
            } finally {
                if (ownsLoadingFlag()) accessor.update { it.copy(isLoadingMore = false) }
            }
        }
    }

    internal fun invalidateHistoryLoad() {
        historyRequest++
        if (accessor.snapshot.isLoadingMore) accessor.update { it.copy(isLoadingMore = false) }
    }

    internal fun stepMessageVersion(sessionId: String, sourceId: Uuid, direction: Int, onSelected: ((ConversationTree) -> Unit)? = null) {
        val state = accessor.snapshot
        if (effectiveChatSessionId(state) != sessionId || state.isSwitchingSession || state.isStreaming ||
            accessor.messagesSnapshot.none { it.id == sourceId }
        ) {
            return
        }
        val tree = treeState.value
        val info = tree.branchInfoFor(sourceId) ?: return
        val index = info.selectIndex + direction
        if (index !in 0 until info.branchCount) return
        val parent = info.parentGroupId
        val updated = if (parent == null) {
            val user = tree.userNodes.firstOrNull { it.currentVariant?.message?.id == sourceId }
            if (user != null) {
                tree.selectUserVariant(user.userId, index)
            } else {
                tree.selectStandaloneAssistantVariant(info.groupId, index)
            }
        } else {
            tree.selectAssistantVariant(parent, info.groupId, index)
        }
        if (onSelected != null) onSelected(updated) else publishTreeSelection(updated)
    }

    internal fun publishTreeSelection(tree: ConversationTree) {
        treeState.value = tree
        accessor.updateMessages { tree.displayMessages }
        persistTreeSelection(tree)
    }

    internal fun persistTreeSelection(tree: ConversationTree) {
        val store = treeSnapshotStore ?: return
        val sessionId = effectiveChatSessionId(accessor.snapshot) ?: return
        // Register saves in interaction order before the store dispatches disk I/O.
        accessor.coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) {
            store.save(sessionId, tree)
        }
    }

    /** v0.44: 当前树所属会话 id,防止切会话/切 Agent 时把上一个会话的分支带过来。 */
    @Volatile
    private var treeSessionId: String? = null

    /**
     * P0 对话树: 从当前扁平消息列表重建树,并同步显示列表。
     * 流式期间 messages 是扁平事实源;发送/重试/编辑/切会话/流结束等稳定点调用。
     */
    fun rebuildConversationTree(previousOverride: ConversationTree? = null) {
        val snapshot = accessor.snapshot
        val sessionId = if (snapshot.isAgentMode) snapshot.agentSessionId else snapshot.currentSessionId
        val currentTree =
            if (sessionId != null && treeSessionId == sessionId) {
                treeState.value
            } else {
                ConversationTree()
            }
        // 旧树 flat 保留全部重试/编辑分支,current 保留最新内容与新追加消息,二者按 id 合并。
        // v2.3.2 (D): 已被摘要覆盖的原文不再从旧树合并回来(否则"摘要 + 原文"共存 → token 双计)。
        val summarizedIds =
            io.zer0.muse.transformer.CompressionSummaryStore.entry(sessionId)?.coveredIds.orEmpty()
        val messages = mergeRebuildMessages(currentTree, accessor.messagesSnapshot, summarizedIds)
        if (messages.isEmpty()) {
            treeState.value = ConversationTree()
            treeSessionId = sessionId
            return
        }
        val previous = previousOverride ?: currentTree
        val tree = ConversationTree.build(messages, previous)
        treeState.value = tree
        treeSessionId = sessionId
        accessor.updateMessages { tree.displayMessages }
        if (sessionId != null) persistTreeSelection(tree)
    }

    /** 清空 lastHistoryLoadCount(UI 滚动补偿后调用,避免重组重复跳转)。 */
    fun clearHistoryLoadCount() {
        if (accessor.snapshot.lastHistoryLoadCount != 0) {
            accessor.update { it.copy(lastHistoryLoadCount = 0) }
        }
    }

    /** 缓存列表滚动位置,切页/后台后恢复。Agent 模式写入独立缓存(见 ChatUiState 字段注释),退出/切换不互相污染。 */
    fun onListScrollPositionChanged(index: Int, offset: Int) {
        accessor.update {
            if (it.isAgentMode) {
                it.copy(agentListFirstVisibleItemIndex = index, agentListFirstVisibleItemScrollOffset = offset)
            } else {
                it.copy(listFirstVisibleItemIndex = index, listFirstVisibleItemScrollOffset = offset)
            }
        }
        // v2.6.7 修复（杀后台后回不到原位置）: 内存缓存一进程就丢，这里额外落盘。
        // 只记普通会话：Agent 页是独立缓存且语义为"回到离开处"，不经本会话的持久位置。
        val persister = scrollPersister ?: return
        val snapshot = accessor.snapshot
        val sid = snapshot.currentSessionId
        // 仅接收停止后的坐标，异步写入不会阻塞列表测量。
        if (!snapshot.isAgentMode && sid != null) {
            accessor.coroutineScope.launch {
                // 守卫: launch 到真正执行之间可能已切会话，若变了就不写，
                // 否则 A 会话的滚动事件会污染 B 会话的记录。
                if (accessor.snapshot.currentSessionId == sid) {
                    persister.persist(sid, index, offset)
                }
            }
        }
    }

    /** v1.45: 切换指定消息 mood 块的展开/折叠状态。 */
    fun toggleMessageMoodExpanded(messageId: String) {
        accessor.update { current ->
            val currentState = current.messageExpandedStates[messageId] ?: MessageExpandedState()
            val default = current.chatPreferences.moodExpandedByDefault
            val newExpanded = !(currentState.isMoodExpanded ?: default)
            current.copy(
                messageExpandedStates =
                current.messageExpandedStates +
                    (messageId to currentState.copy(isMoodExpanded = newExpanded)),
            )
        }
    }

    /** v1.45: 切换指定消息 reasoning 块的展开/折叠状态。 */
    fun toggleMessageReasoningExpanded(messageId: String) {
        accessor.update { current ->
            val currentState = current.messageExpandedStates[messageId] ?: MessageExpandedState()
            val default = current.chatPreferences.reasoningExpandedByDefault
            val newExpanded = !(currentState.isReasoningExpanded ?: default)
            current.copy(
                messageExpandedStates =
                current.messageExpandedStates +
                    (messageId to currentState.copy(isReasoningExpanded = newExpanded)),
            )
        }
    }

    /** v1.64: 切换指定消息 reflection 块的展开/折叠状态。 */
    fun toggleMessageReflectionExpanded(messageId: String, defaultExpanded: Boolean? = null) {
        accessor.update { current ->
            val currentState = current.messageExpandedStates[messageId] ?: MessageExpandedState()
            val default = defaultExpanded ?: current.chatPreferences.reflectionExpandedByDefault
            val newExpanded = !(currentState.isReflectionExpanded ?: default)
            current.copy(
                messageExpandedStates =
                current.messageExpandedStates +
                    (messageId to currentState.copy(isReflectionExpanded = newExpanded)),
            )
        }
    }

    /** v2.4.6: 切换指定消息译文块的展开/折叠状态(默认展开)。 */
    fun toggleMessageTranslationExpanded(messageId: String) {
        accessor.update { current ->
            val currentState = current.messageExpandedStates[messageId] ?: MessageExpandedState()
            val newExpanded = !(currentState.isTranslationExpanded ?: true)
            current.copy(
                messageExpandedStates =
                current.messageExpandedStates +
                    (messageId to currentState.copy(isTranslationExpanded = newExpanded)),
            )
        }
    }

    /** 更新指定消息过程时间线的展开状态（思考块 / 工具组 / 单步操作）。 */
    fun setMessageProcessExpansion(messageId: String, expansion: ReplyProcessExpansion) {
        accessor.update { current ->
            val currentState = current.messageExpandedStates[messageId] ?: MessageExpandedState()
            if (currentState.processExpansion == expansion) return@update current
            current.copy(
                messageExpandedStates =
                current.messageExpandedStates +
                    (messageId to currentState.copy(processExpansion = expansion)),
            )
        }
    }
}
