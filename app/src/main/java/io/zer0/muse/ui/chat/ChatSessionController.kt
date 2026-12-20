package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.data.session.FavoriteMessageSource
import io.zer0.muse.data.session.MessageHistoryPage
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.tools.BrowserManagerRegistry
import io.zer0.muse.tools.WeakToolUseDetector
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.common.VerificationPrivacy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import io.zer0.muse.ui.memory.SessionMemoryCache
import io.zer0.muse.ui.taskcard.AgentPlan
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext
import kotlin.uuid.Uuid

/**
 * v1.x: 从 ChatViewModel 抽离的会话 CRUD Controller。
 *
 * 职责(会话列表副作用 + 会话生命周期维护,不含消息加载/生成):
 *  - renameSession / setSessionArchived / deleteSession / setSessionIgnoreMemory / forkSessionFromMessage
 *  - 会话删除/归档时:清理浏览器实例、内存消息缓存,并在删除/归档当前会话时切换到剩余首个会话
 *  - 记忆开关变更后经 [SessionFlowBridge.refreshContext] 刷新上下文
 *
 * 跨职责调用(消息加载、上下文刷新、断开流式、分叉失败上报)经 [SessionFlowBridge] 注入,
 * 不反向依赖 ChatViewModel。共享 state 走 [ChatStateAccessor],不复制 StateFlow。
 */
@Suppress("LongParameterList", "TooManyFunctions", "LargeClass")
internal class ChatSessionController(
    private val accessor: ChatStateAccessor,
    private val sessionRepository: SessionRepository,
    private val sessionMemoryCache: SessionMemoryCache,
    private val browserManagerRegistry: BrowserManagerRegistry?,
    private val bridge: SessionFlowBridge,
    private val sessionDeps: SessionDeps,
    /** 切换序号守卫。与调用方共用同一个实例，才能把“同一界面上的连续切换”排成一个序。 */
    private val switchGuard: SessionSwitchGuard = SessionSwitchGuard(),
) {
    private data class ModeSwitch(val token: Int, val toAgent: Boolean)
    private data class RestoredComposer(
        val draft: ChatInputDraft,
        val images: List<String>,
        val queue: List<PendingMessage>? = null,
    )
    private data class OpenedTranscript(val page: MessageHistoryPage, val plans: Map<String, AgentPlan>)

    private var modeSwitch: ModeSwitch? = null
    private var lastAgentRoom: String? = null
    private var lastAgentPreference: String? = null

    private fun loadAfterSavingDraft(
        token: Int,
        source: ChatUiState,
        reportSwitchFailure: Boolean = true,
        load: suspend (Long) -> Unit,
    ): Job {
        val generation = ProcessWriteGate.generation
        val saved = sessionDeps.flushComposerDraft(source)
        accessor.update { it.copy(isSwitchingSession = true) }
        sessionDeps.onCancelTranslation()
        return accessor.coroutineScope.launch {
            try {
                if (switchGuard.isStale(token)) return@launch
                val completed = saved?.await() != false
                if (completed && source.isStreaming && !switchGuard.isStale(token)) {
                    effectiveChatSessionId(source)?.let { sessionDeps.awaitSendHandoff(it) }
                }
                if (switchGuard.isStale(token)) return@launch
                if (!completed) {
                    MuseToast.show(sessionDeps.appContext.getString(R.string.chat_draft_save_failed))
                    return@launch
                }
                if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@launch
                resultOf { load(generation) }.onError { _, error ->
                    Logger.w("ChatVM", "Could not change the displayed conversation", error)
                    if (reportSwitchFailure && !switchGuard.isStale(token)) {
                        MuseToast.show(sessionDeps.appContext.getString(R.string.chat_open_session_failed))
                    }
                }
            } finally {
                if (!switchGuard.isStale(token)) {
                    val finished = modeSwitch?.takeIf { it.token == token }
                    if (finished != null) {
                        modeSwitch = null
                        val actual = accessor.snapshot.isAgentMode
                        if (reportSwitchFailure && actual != finished.toAgent) sessionDeps.onModeSwitchFailed(actual)
                    }
                    accessor.update { it.copy(isSwitchingSession = false) }
                }
            }
        }
    }

    private fun stopComposerSideEffects() {
        sessionDeps.onCancelTranslation()
        if (accessor.snapshot.isStreaming) bridge.detachStreaming()
        accessor.update {
            it.copy(
                streamState = ChatStreamState(),
                isStreaming = false,
                isWaitingFirstToken = false,
                toolProgressMessage = null,
                visionProgress = null,
                pendingToolCallCount = 0,
                visionAssistedMessageIds = emptySet(),
                isOcrProcessing = false,
            )
        }
        sessionDeps.onStopTts()
        sessionDeps.onDisposeAsr()
        sessionDeps.onNotifySessionEnd()
    }

    private fun transferSessionReference(previous: String?, next: String?) {
        if (previous == next) return
        next?.let(sessionDeps.sessionManager::acquire)
        previous?.let { sessionId ->
            sessionDeps.sessionManager.release(sessionId)
            io.zer0.muse.workspace.WorkspaceSessionTempFiles.invalidate(sessionDeps.appContext, sessionId)?.let { cleanup ->
                accessor.coroutineScope.launch(Dispatchers.IO) { cleanup() }
            }
        }
    }

    fun renameSession(sessionId: String, title: String) {
        accessor.coroutineScope.launch {
            resultOf { sessionRepository.renameSession(sessionId, title) }.onError { _, error ->
                Logger.w("ChatVM", "Could not rename the conversation", error)
                MuseToast.show(sessionDeps.appContext.getString(R.string.common_save_failed))
            }
        }
    }

    /** v0.45: 切换会话归档状态。归档当前会话时切换到剩余首个会话;无剩余会话时清空状态,不创建新会话。 */
    fun setSessionArchived(sessionId: String, archived: Boolean, onComplete: (Boolean) -> Unit = {}) {
        accessor.coroutineScope.launch {
            val applied = verifySessionChange(
                sessionId = sessionId,
                write = { writeArchivedStatus(sessionId, archived) },
                matches = { it.archived == archived && it.deletedAt == null },
            )
            if (applied && archived) refreshFocusAfterEdit(setOf(sessionId))
            onComplete(applied)
        }
    }

    fun deleteSession(sessionId: String) {
        accessor.coroutineScope.launch {
            softDeleteSessionAndClearArtifacts(sessionId)
            moveFocusAfterRemoving(setOf(sessionId))
        }
    }

    fun editTaskSessions(
        operation: ChatListEditOperation,
        sessionIds: Set<String>,
        onComplete: (Set<String>) -> Unit,
    ) {
        accessor.coroutineScope.launch {
            onComplete(applyTaskSessionEdit(operation, sessionIds))
        }
    }

    internal suspend fun applyTaskSessionEdit(operation: ChatListEditOperation, sessionIds: Set<String>): Set<String> {
        val completed = sessionIds.filterTo(mutableSetOf()) { id ->
            when (operation) {
                ChatListEditOperation.Archive -> verifySessionChange(id, { writeArchivedStatus(id, true) }) {
                    it.archived && it.deletedAt == null
                }
                ChatListEditOperation.Delete -> verifySessionChange(id, { softDeleteSessionAndClearArtifacts(id) }) {
                    it.deletedAt != null
                }
            }
        }
        refreshFocusAfterEdit(completed)
        return completed
    }

    private suspend fun verifySessionChange(
        sessionId: String,
        write: suspend () -> Unit,
        matches: (SessionEntity) -> Boolean,
    ): Boolean {
        resultOf { write() }.onError { _, error -> Logger.w("ChatVM", "会话更新未正常结束", error) }
        // 清理失败也可能发生在会话已经写入新状态之后。
        return resultOf { sessionRepository.getSessionById(sessionId)?.let(matches) == true }
            .onError { _, error -> Logger.w("ChatVM", "无法核对会话更新后的状态", error) }
            .getOrNull() == true
    }

    private suspend fun refreshFocusAfterEdit(completed: Set<String>) {
        resultOf { moveFocusAfterRemoving(completed) }
            .onError { _, error -> Logger.w("ChatVM", "会话更新后无法刷新当前会话", error) }
    }

    private suspend fun writeArchivedStatus(sessionId: String, archived: Boolean) {
        if (archived) {
            val displayed = accessor.snapshot
            if (effectiveChatSessionId(displayed) == sessionId) {
                check(sessionDeps.flushComposerDraft(displayed)?.await() != false) { "Could not save the draft before archiving" }
            }
            // 先阻止仍在生成的内容写回归档会话。
            bridge.stopGenerationForSession(sessionId)
            bridge.suppressSessionWrites(sessionId)
        }
        sessionRepository.setArchived(sessionId, archived)
    }

    private suspend fun softDeleteSessionAndClearArtifacts(sessionId: String) {
        // 先阻止仍在生成的内容写回已删除会话。
        bridge.stopGenerationForSession(sessionId)
        bridge.suppressSessionWrites(sessionId)
        sessionRepository.softDeleteSession(sessionId)
        accessor.update { state -> state.copy(sendQueue = state.sendQueue.filterNot { it.sessionId == sessionId }) }
        browserManagerRegistry?.let { registry ->
            resultOf { registry.closeSession(sessionId) }
                .onError { msg, _ -> Logger.w("ChatVM", "closeSession browser 失败: $msg") }
        }
        sessionMemoryCache.remove(sessionId)
        SessionArtifactCleanup.purge(
            sessionIds = listOf(sessionId),
            snapshotStore = sessionDeps.treeSnapshotStore,
            reason = "删除会话",
        )
    }

    private suspend fun moveFocusAfterRemoving(removed: Set<String>) {
        val previousId = accessor.snapshot.currentSessionId ?: return
        if (previousId !in removed) return
        val focusToken = switchGuard.currentToken()
        val target = sessionRepository.observeSessions().first().firstOrNull()
        if (switchGuard.isStale(focusToken) || accessor.snapshot.currentSessionId != previousId) return
        val enteringAgent = modeSwitch?.let { it.toAgent && !switchGuard.isStale(it.token) } == true
        if (accessor.snapshot.isAgentMode || enteringAgent) {
            // 返回任务页时再加载替代会话，避免覆盖 Agent 正在显示的消息。
            accessor.update { it.copy(currentSessionId = target?.id) }
        } else if (target != null) {
            switchSession(target.id)
        } else {
            stopComposerSideEffects()
            sessionDeps.onClearDelegation()
            sessionDeps.onCancelPendingApprovals(previousId)
            transferSessionReference(previousId, null)
            accessor.updateMessages { emptyList() }
            accessor.update {
                it.withRestoredComposer(RestoredComposer(ChatInputDraft(), emptyList())).copy(
                    currentSessionId = null,
                    isSessionLocked = false,
                    isStreaming = false,
                    isWaitingFirstToken = false,
                    isSwitchingSession = false,
                    agentPlans = emptyMap(),
                    taskCards = emptyMap(),
                    toolCallHistory = emptyList(),
                    selectionMode = false,
                    selectedMessageIds = emptySet(),
                )
            }
            sessionDeps.messageController.rebuildConversationTree()
        }
    }

    fun setSessionIgnoreMemory(ignore: Boolean, expectedSessionId: String? = null) {
        val snapshot = accessor.snapshot
        val sessionId = effectiveChatSessionId(snapshot) ?: return
        if (snapshot.isSwitchingSession || (expectedSessionId != null && sessionId != expectedSessionId)) return
        accessor.coroutineScope.launch {
            if (!sessionRepository.setSessionIgnoreMemory(sessionId, ignore)) {
                if (effectiveChatSessionId(accessor.snapshot) == sessionId) {
                    MuseToast.show(sessionDeps.appContext.getString(R.string.common_save_failed))
                }
                return@launch
            }
            accessor.update { state ->
                state.copy(
                    sessions = state.sessions.map { if (it.id == sessionId) it.copy(ignoreMemory = ignore) else it },
                    archivedSessions = state.archivedSessions.map { if (it.id == sessionId) it.copy(ignoreMemory = ignore) else it },
                )
            }
            if (effectiveChatSessionId(accessor.snapshot) == sessionId) bridge.refreshContext()
        }
    }

    /**
     * v1.58: 从指定消息处分叉对话 — 在 repository 创建分叉会话,成功后切换到新会话。
     */
    @Suppress("TooGenericExceptionCaught")
    fun forkSessionFromMessage(messageId: Uuid) {
        val snapshot = accessor.snapshot
        val sourceSessionId =
            (if (snapshot.isAgentMode) snapshot.agentSessionId else snapshot.currentSessionId) ?: return
        if (snapshot.isSwitchingSession) return
        val sourceToken = switchGuard.currentToken()
        if (snapshot.isStreaming) bridge.detachStreaming()
        fun isCurrentSource(): Boolean = !switchGuard.isStale(sourceToken) &&
            effectiveChatSessionId(accessor.snapshot) == sourceSessionId && !accessor.snapshot.isSwitchingSession
        accessor.coroutineScope.launch {
            try {
                val newId = sessionRepository.forkSession(sourceSessionId, messageId.toString())
                if (newId == null) {
                    if (isCurrentSource()) {
                        MuseToast.show(sessionDeps.appContext.getString(R.string.chat_fork_source_unavailable))
                    }
                    return@launch
                }
                sessionDeps.settings.copySessionSelectionForFork(sourceSessionId, newId)
                if (!isCurrentSource()) return@launch
                switchSession(newId)
                MuseToast.show(sessionDeps.appContext.getString(R.string.chat_fork_success))
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Logger.w("ChatViewModel", "forkSession failed: ${e.message}")
                if (isCurrentSource()) bridge.onForkError(e)
            }
        }
    }

    /**
     * H32：从选中的一句发起子对话。
     *
     * 未选内容不会调用；发起前重新核对会话、消息、读取权限与回复版本，确认后在分支会话里
     * 预填这句原文，原会话保持不变。
     */
    fun forkSelectionFollowup(
        messageId: Uuid,
        startOffset: Int,
        endOffset: Int,
        selectionText: String,
    ) {
        val snapshot = accessor.snapshot
        val sourceSessionId =
            (if (snapshot.isAgentMode) snapshot.agentSessionId else snapshot.currentSessionId) ?: return
        if (snapshot.isSwitchingSession || ProcessWriteGate.restoring) return
        val generation = ProcessWriteGate.generation
        val sourceToken = switchGuard.currentToken()
        fun isCurrentSource(): Boolean = !switchGuard.isStale(sourceToken) &&
            !ProcessWriteGate.restoring && generation == ProcessWriteGate.generation &&
            effectiveChatSessionId(accessor.snapshot) == sourceSessionId && !accessor.snapshot.isSwitchingSession
        accessor.coroutineScope.launch {
            try {
                val appContext = sessionDeps.appContext
                val strings = ChatStrings { id, args -> appContext.getString(id, *args) }
                val session = sessionRepository.getSearchConversation(sourceSessionId)
                if (session == null || session.deletedAt != null) {
                    if (isCurrentSource()) MuseToast.show(appContext.getString(R.string.chat_open_session_failed))
                    return@launch
                }
                val messages = resultOf { sessionRepository.getAllMessagesForWarmup(sourceSessionId) }
                    .onError { _, error -> Logger.w("ChatVM", "Could not read messages for the selection follow-up", error) }
                    .getOrNull()
                val target = messages?.firstOrNull { it.id == messageId }
                val rawId = target?.storedKey?.id ?: messageId.toString()
                val prepared = SelectionFollowup.prepare(
                    sessionId = sourceSessionId,
                    messageId = rawId,
                    variantGroupId = target?.variantGroupId,
                    variantIndex = target?.variantIndex ?: 0,
                    fullText = selectionText,
                    startOffset = startOffset,
                    endOffset = endOffset,
                )
                if (target == null || prepared == null) {
                    if (isCurrentSource()) MuseToast.show(appContext.getString(R.string.audit05_selection_empty))
                    return@launch
                }
                val variantIndices = target.variantGroupId?.let { group ->
                    messages.orEmpty().filter { it.variantGroupId == group }.mapTo(mutableSetOf()) { it.variantIndex }
                }.orEmpty()
                val check = SelectionFollowup.revalidate(
                    anchor = prepared.anchor,
                    state = AnchorJumpTargetState(
                        sessionExists = true,
                        sessionDeleted = false,
                        messageExists = true,
                        messageDeleted = false,
                        hasReadPermission = session.deletedAt == null && !session.externalA2aSession,
                        expectedFolderId = session.folderId,
                        currentFolderId = session.folderId,
                        availableVariantIndices = variantIndices,
                        currentMessageText = target.content,
                    ),
                    strings = strings,
                )
                if (!check.allowed) {
                    if (isCurrentSource()) MuseToast.show(check.detail.orEmpty())
                    return@launch
                }
                if (!isCurrentSource()) return@launch
                if (VerificationPrivacy.refuseInput(prepared.draftText) || VerificationPrivacy.sensitive(prepared.excerpt)) {
                    MuseToast.show(VerificationPrivacy.USER_ONLY)
                    return@launch
                }
                val newId = sessionRepository.forkSession(sourceSessionId, rawId)
                if (newId == null) {
                    if (isCurrentSource()) MuseToast.show(appContext.getString(R.string.chat_fork_source_unavailable))
                    return@launch
                }
                // 子对话只带这句原文；原会话与已执行动作不重放。
                if (!isCurrentSource()) return@launch
                sessionRepository.saveOutboxCopyIfEmpty(newId, generation, emptyList(), ::isCurrentSource) {
                    ChatInputDraft(text = prepared.draftText).withRevision().encode()
                }
                if (!isCurrentSource()) return@launch
                // 记下选段锚点与节选：结论回原文时只认这句当初的节选。
                withContext(Dispatchers.IO) {
                    SelectionFollowup.saveOrigin(followupOriginDir(appContext), newId, prepared.anchor, prepared.excerpt)
                }
                sessionDeps.settings.copySessionSelectionForFork(sourceSessionId, newId)
                if (!isCurrentSource()) return@launch
                switchSession(newId)
                MuseToast.show(appContext.getString(R.string.chat_fork_success))
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Logger.w("ChatViewModel", "forkSelectionFollowup failed: ${e.message}")
                if (isCurrentSource()) bridge.onForkError(e)
            }
        }
    }

    /**
     * H32：把子对话的结论只附在原文草稿里。
     *
     * 先核对会话/消息仍在、有读取权限，再读取原文当前草稿：已有草稿原样保留，不覆盖；
     * 结论只引用选段当时的节选，上游之后编辑过原文也不重新截取。
     */
    fun returnFollowupConclusionToSource(childSessionId: String, conclusion: String) {
        val generation = ProcessWriteGate.generation
        val token = switchGuard.currentToken()
        fun current() = !switchGuard.isStale(token) && !accessor.snapshot.isSwitchingSession &&
            effectiveChatSessionId(accessor.snapshot) == childSessionId && !ProcessWriteGate.restoring &&
            ProcessWriteGate.generation == generation
        if (!current()) return
        val appContext = sessionDeps.appContext
        val strings = ChatStrings { id, args -> appContext.getString(id, *args) }
        accessor.coroutineScope.launch {
            resultOf {
                val origin = checkNotNull(withContext(Dispatchers.IO) {
                    SelectionFollowup.readOrigin(followupOriginDir(appContext), childSessionId)
                })
                val anchor = origin.anchor
                val raw = sessionRepository.readComposerDraft(anchor.sessionId)
                val existing = ChatInputDraft.decode(raw)
                val result = SelectionFollowup.buildConclusionReturn(existing.text, origin.excerpt, conclusion.trim(), strings)
                if (!current()) return@launch
                if (existing.hasContent || result is SelectionFollowup.ConclusionReturn.KeepExistingDraft) {
                    MuseToast.show(strings.get(R.string.audit05_finish_g_draft_kept))
                } else if (result is SelectionFollowup.ConclusionReturn.Ready) {
                    if (VerificationPrivacy.refuseInput(result.draftText)) {
                        MuseToast.show(VerificationPrivacy.USER_ONLY)
                        return@launch
                    }
                    val saved = sessionRepository.returnSelectionDraft(
                        childSessionId, anchor.sessionId, anchor.messageId, raw,
                        existing.copy(text = result.draftText).withRevision().encode(), generation, ::current,
                    )
                    if (current()) {
                        if (saved) switchSession(anchor.sessionId)
                        MuseToast.show(strings.get(if (saved) R.string.audit05_finish_g_returned else R.string.audit05_finish_g_draft_kept))
                    }
                } else MuseToast.show(strings.get(R.string.audit05_finish_g_conclusion_empty))
            }.onError { _, error ->
                Logger.w("ChatViewModel", "Followup return failed: " + error?.javaClass?.simpleName)
                if (current()) MuseToast.show(strings.get(R.string.chat_fork_source_unavailable))
            }
        }
    }

    /**
     * H32：用户明确确认后，把选句子对话改成独立会话（只清除父子关系，不删消息、不改内容）。
     */
    fun detachFollowupFromParent(childSessionId: String, parentId: String) {
        if (effectiveChatSessionId(accessor.snapshot) != childSessionId || ProcessWriteGate.restoring) return
        val generation = ProcessWriteGate.generation
        accessor.coroutineScope.launch {
            resultOf {
                val context = sessionDeps.appContext
                if (sessionRepository.detachSelection(childSessionId, parentId, generation)) {
                    withContext(Dispatchers.IO) {
                        val file = SelectionFollowup.originFile(followupOriginDir(context), childSessionId)
                        if (file.exists() && !file.delete()) Logger.w("ChatVM", "Followup cleanup failed")
                    }
                }
            }.onError { _, error -> Logger.w("ChatViewModel", "Detach failed: " + error?.javaClass?.simpleName) }
        }
    }

    /** 新建会话:释放旧会话 → 按默认助手创建 → 重置 UI 状态 → 刷新上下文。
     *  v2.x: [assistantIdOverride] 非空时以指定助手创建(伙伴横排快捷开聊用)。 */
    @Suppress("CyclomaticComplexMethod")
    fun createNewSession(
        onReady: (() -> Unit)? = null,
        assistantIdOverride: String? = null,
        folderId: String? = null,
        initialDraft: ChatInputDraft? = null,
        initialImages: List<String> = emptyList(),
        prepareSharedDraft: (suspend (() -> Boolean) -> ChatInputDraft)? = null,
        onRequiredAssistantUnavailable: ((String?) -> Unit)? = null,
        authorizeNewSession: (suspend (String) -> Boolean)? = null,
    ): Job {
        val switchToken = switchGuard.begin()
        val source = accessor.snapshot
        modeSwitch = null
        return loadAfterSavingDraft(switchToken, source) { generation ->
            val assistant = if (onRequiredAssistantUnavailable != null) {
                requiredShortcutAssistant(
                    assistantIdOverride,
                    sessionDeps.settings::getDefaultAssistantId,
                    sessionDeps.assistantRepository::getById,
                )
            } else {
                assistantForNewSession(assistantIdOverride)
            }
            if (switchGuard.isStale(switchToken)) return@loadAfterSavingDraft
            if (assistant?.enabled != true) {
                accessor.update { it.copy(isSwitchingSession = false) }
                if (onRequiredAssistantUnavailable != null) {
                    onRequiredAssistantUnavailable(assistant?.name?.takeIf(String::isNotBlank))
                } else {
                    MuseToast.show(sessionDeps.appContext.getString(R.string.chat_switch_assistant_empty))
                }
                return@loadAfterSavingDraft
            }
            val currentAssistantId = assistant.id
            val canReceiveShare = {
                !switchGuard.isStale(switchToken) && !ProcessWriteGate.restoring &&
                    ProcessWriteGate.generation == generation
            }
            val draft = if (prepareSharedDraft == null) {
                initialDraft
            } else {
                if (!canReceiveShare()) return@loadAfterSavingDraft
                prepareSharedDraft(canReceiveShare).takeIf { it.hasContent } ?: return@loadAfterSavingDraft
            }
            if (draft?.refusesSubmission() == true) {
                MuseToast.show(VerificationPrivacy.USER_ONLY)
                return@loadAfterSavingDraft
            }
            if (prepareSharedDraft != null && !canReceiveShare()) return@loadAfterSavingDraft
            // 2026-11-20(P2-3):先进已有空会话,没有再新建。
            // 真机反馈「每次进对话页首页就多一条新会话」—— 新建即落库,而空会话用户往往
            // 一句话都没发。只有在「新建到指定文件夹」时才强制新建(那是明确的一次创建意图)。
            val reusableId = if (folderId == null && draft == null && authorizeNewSession == null) {
                sessionRepository.findReusableEmptySession(currentAssistantId)
            } else {
                null
            }
            val id = reusableId ?: if (folderId == null) {
                sessionRepository.createSession(
                    assistantId = currentAssistantId, awaitingWorkspaceFile = authorizeNewSession != null,
                )
            } else {
                resultOf {
                    sessionRepository.createSession(
                        assistantId = currentAssistantId, folderId = folderId, awaitingWorkspaceFile = authorizeNewSession != null,
                    )
                }
                    .onError { _, failure ->
                        Logger.w("ChatVM", "新建文件夹会话失败", failure)
                        MuseToast.show(sessionDeps.appContext.getString(R.string.folder_detail_create_failed))
                    }.getOrNull() ?: return@loadAfterSavingDraft
            }
            if (authorizeNewSession != null) {
                var authorized = false
                try {
                    authorized = canReceiveShare() && authorizeNewSession(id) && canReceiveShare()
                } finally {
                    if (!authorized) withContext(NonCancellable) {
                        if (!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation) {
                            sessionRepository.deleteSession(id)
                        }
                    }
                }
                if (!authorized) return@loadAfterSavingDraft
            }
            if (draft != null) {
                val savedDraft = draft.withRevision()
                if (prepareSharedDraft != null) {
                    if (!canReceiveShare()) return@loadAfterSavingDraft
                    val encoded = savedDraft.encode()
                    var verified: Boolean
                    try {
                        resultOf { sessionRepository.saveInputDraft(id, encoded) }
                            .onError { _, error -> Logger.w("ChatVM", "Shared draft write needs reconciliation", error) }
                    } finally {
                        // A cancelled write may already have committed. Keep the copies and verify the stored revision.
                        verified = withContext(NonCancellable) {
                            !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation &&
                                resultOf { sessionRepository.readComposerDraft(id) == encoded }
                                    .onError { _, error -> Logger.w("ChatVM", "Could not reconcile shared draft", error) }
                                    .getOrNull() == true
                        }
                    }
                    check(verified) { "Could not verify the shared draft" }
                } else if (initialImages.isEmpty()) {
                    sessionRepository.saveInputDraft(id, savedDraft.encode())
                } else {
                    sessionRepository.saveComposerDraft(id, initialImages) { refs -> savedDraft.copy(imageRefs = refs).encode() }
                }
            }
            // v1.x: 新会话权限模式跟随全局默认
            val permissionMode =
                sessionDeps.sessionPermissionStore.getMode(
                    id,
                    sessionDeps.settings.defaultSessionPermissionModeFlow.first(),
                )
            if (switchGuard.isStale(switchToken)) {
                Logger.i("ChatVM", "createNewSession 结果过期,丢弃: $id")
                return@loadAfterSavingDraft
            }
            stopComposerSideEffects()
            val previous = effectiveChatSessionId(source)
            previous?.let { sessionDeps.sessionPermissionStore.clearSession(it) }
            transferSessionReference(previous, id)
            sessionDeps.stateStore.messages.value = emptyList()
            sessionDeps.stateStore.conversationTree.value = ConversationTree()
            accessor.update {
                it.copy(
                    currentSessionId = id,
                    selectionMode = false,
                    selectedMessageIds = emptySet(),
                    hasMoreHistory = false,
                    isLoadingMore = false,
                    lastHistoryLoadCount = 0,
                    pendingToolApprovals = emptyList(),
                    resolvedToolApprovals = emptyList(),
                    isAgentMode = false,
                    agentSessionId = null,
                    isSessionLocked = false,
                    isStreaming = false,
                    isWaitingFirstToken = false,
                    isSwitchingSession = false,
                    activeProviderId = sessionDeps.globalActiveProviderId(),
                    selectedModelId = sessionDeps.globalSelectedModelId(),
                    input = draft?.text.orEmpty(),
                    hasDraft = draft?.hasContent == true || initialImages.isNotEmpty(),
                    pendingImages = initialImages,
                    pendingDocuments = draft?.documents.orEmpty(),
                    replyingTo = null,
                    replyQuoteOverride = null,
                    pinnedMessageContent = null,
                    pendingToolCallCount = 0,
                    errors = emptyList(),
                    isDrawerOpen = false,
                    currentAssistant = assistant,
                    deepThinkingEnabled = it.chatPreferences.defaultDeepThinking,
                    taskCards = emptyMap(),
                    toolCallHistory = emptyList(),
                    agentPlans = emptyMap(),
                    inputHistory = emptyList(),
                    inputHistoryIndex = null,
                    visionAssistedMessageIds = emptySet(),
                    visionProgress = null,
                    sessionPermissionMode = permissionMode,
                )
            }
            if (assistantIdOverride != null && assistantIdOverride != currentAssistantId) {
                val context = sessionDeps.appContext
                val name = assistant.name.ifBlank { context.getString(R.string.chat_delegate_unnamed_assistant) }
                MuseToast.show(context.getString(R.string.chat_requested_assistant_unavailable, name))
            }
            onReady?.invoke()
            // v0.45: 刷新上下文 token 占用(新会话 messages 为空,只加载 contextWindow)
            bridge.refreshContext()
            if (switchGuard.isStale(switchToken)) return@loadAfterSavingDraft
            // R-UI-02: 新建会话后同步持久化查看焦点。
            resultOf { sessionDeps.settings.saveViewedSessionId(id) }
                .onError { msg, _ -> Logger.w("ChatVM", "saveViewedSessionId 失败: $msg") }
        }
    }

    private suspend fun assistantForNewSession(requestedId: String?): AssistantEntity? {
        val repository = sessionDeps.assistantRepository
        if (requestedId != null) repository.getById(requestedId)?.takeIf { it.enabled }?.let { return it }
        val defaultId = sessionDeps.settings.defaultAssistantIdFlow.first().ifBlank { "default" }
        if (defaultId != requestedId) repository.getById(defaultId)?.takeIf { it.enabled }?.let { return it }
        if (defaultId != "default" && requestedId != "default") {
            repository.getById("default")?.takeIf { it.enabled }?.let { return it }
        }
        return repository.getAll().firstOrNull { it.enabled }
    }

    /** Starts an empty conversation with the same assistant while keeping the old draft. */
    fun restartContext() {
        val token = switchGuard.begin()
        val source = accessor.snapshot
        modeSwitch = null
        loadAfterSavingDraft(token, source) {
            val assistant = assistantForNewSession(source.currentAssistant?.id)
            if (switchGuard.isStale(token)) return@loadAfterSavingDraft
            if (assistant == null) {
                MuseToast.show(sessionDeps.appContext.getString(R.string.chat_switch_assistant_empty))
                return@loadAfterSavingDraft
            }
            val id = if (source.isAgentMode) sessionRepository.createAgentSession(assistant.id)
                else sessionRepository.createSession(assistant.id)
            if (switchGuard.isStale(token)) return@loadAfterSavingDraft
            stopComposerSideEffects()
            val previous = effectiveChatSessionId(source)
            previous?.let { sessionDeps.sessionPermissionStore.clearSession(it) }
            transferSessionReference(previous, id)
            if (source.isAgentMode) lastAgentRoom = id
            sessionDeps.stateStore.messages.value = emptyList()
            accessor.update {
                it.withRestoredComposer(RestoredComposer(ChatInputDraft(), emptyList())).copy(
                    agentSessionId = id.takeIf { _ -> source.isAgentMode },
                    currentSessionId = if (source.isAgentMode) source.currentSessionId else id,
                    isSwitchingSession = false,
                    isStreaming = false,
                    isWaitingFirstToken = false,
                    errors = emptyList(),
                    isDrawerOpen = false,
                    currentAssistant = assistant,
                    taskCards = emptyMap(),
                    toolCallHistory = emptyList(),
                    agentPlans = emptyMap(),
                    visionAssistedMessageIds = emptySet(),
                    visionProgress = null,
                    pendingToolApprovals = emptyList(),
                    resolvedToolApprovals = emptyList(),
                    pendingToolCallCount = 0,
                    hasMoreHistory = false,
                )
            }
            sessionDeps.messageController.rebuildConversationTree()
            bridge.refreshContext()
            if (switchGuard.isStale(token)) return@loadAfterSavingDraft
            accessor.update { it.copy(toast = sessionDeps.appContext.getString(R.string.err_chat_context_restarted_toast)) }
            if (!source.isAgentMode) {
                resultOf { sessionDeps.settings.saveViewedSessionId(id) }
                    .onError { _, cause -> Logger.w("ChatVM", "Could not save the conversation focus", cause) }
            }
        }
    }

    /** v1.97 gap8: 将文本发送到新会话(原子创建新会话 + 填充输入 + 触发发送)。 */
    fun sendToNewChat(text: String, onReady: (() -> Unit)? = null): Job {
        val switchToken = switchGuard.begin()
        val source = accessor.snapshot
        modeSwitch = null
        return loadAfterSavingDraft(switchToken, source) { generation ->
            val assistant = assistantForNewSession(null)
            if (switchGuard.isStale(switchToken)) return@loadAfterSavingDraft
            if (assistant == null) {
                MuseToast.show(sessionDeps.appContext.getString(R.string.chat_switch_assistant_empty))
                return@loadAfterSavingDraft
            }
            val id = sessionRepository.createSession(assistantId = assistant.id)
            val permissionMode =
                sessionDeps.sessionPermissionStore.getMode(
                    id,
                    sessionDeps.settings.defaultSessionPermissionModeFlow.first(),
                )
            if (switchGuard.isStale(switchToken) || ProcessWriteGate.restoring || generation != ProcessWriteGate.generation) {
                Logger.i("ChatVM", "sendToNewChat 结果过期,丢弃: $id")
                return@loadAfterSavingDraft
            }
            stopComposerSideEffects()
            val previous = effectiveChatSessionId(source)
            previous?.let { sessionDeps.sessionPermissionStore.clearSession(it) }
            transferSessionReference(previous, id)
            sessionDeps.stateStore.messages.value = emptyList()
            sessionDeps.stateStore.conversationTree.value = ConversationTree()
            accessor.update {
                it.copy(
                    currentSessionId = id,
                    selectionMode = false,
                    selectedMessageIds = emptySet(),
                    hasMoreHistory = false,
                    isLoadingMore = false,
                    lastHistoryLoadCount = 0,
                    pendingToolApprovals = emptyList(),
                    resolvedToolApprovals = emptyList(),
                    agentSessionId = null,
                    isAgentMode = false,
                    isSessionLocked = false,
                    isSwitchingSession = false,
                    isStreaming = false,
                    isWaitingFirstToken = false,
                    activeProviderId = sessionDeps.globalActiveProviderId(),
                    selectedModelId = sessionDeps.globalSelectedModelId(),
                    input = text,
                    inputHistory = emptyList(),
                    inputHistoryIndex = null,
                    hasDraft = false,
                    pendingImages = emptyList(),
                    pendingDocuments = emptyList(),
                    replyingTo = null,
                    replyQuoteOverride = null,
                    pinnedMessageContent = null,
                    pendingToolCallCount = 0,
                    errors = emptyList(),
                    isDrawerOpen = false,
                    currentAssistant = assistant,
                    deepThinkingEnabled = it.chatPreferences.defaultDeepThinking,
                    taskCards = emptyMap(),
                    toolCallHistory = emptyList(),
                    agentPlans = emptyMap(),
                    visionAssistedMessageIds = emptySet(),
                    visionProgress = null,
                    sessionPermissionMode = permissionMode,
                )
            }
            bridge.refreshContext()
            if (switchGuard.isStale(switchToken) || ProcessWriteGate.restoring || generation != ProcessWriteGate.generation) return@loadAfterSavingDraft
            onReady?.invoke()
            if (switchGuard.isStale(switchToken) || ProcessWriteGate.restoring || generation != ProcessWriteGate.generation) return@loadAfterSavingDraft
            if (sessionDeps.assistantRepository.getById(assistant.id)?.enabled != true) {
                MuseToast.show(sessionDeps.appContext.getString(R.string.daily_briefing_assistant_unavailable))
                return@loadAfterSavingDraft
            }
            if (switchGuard.isStale(switchToken) || ProcessWriteGate.restoring || generation != ProcessWriteGate.generation) return@loadAfterSavingDraft
            sessionDeps.onSend()
            // R-UI-02: 新建会话并发送时同步持久化查看焦点。
            resultOf { sessionDeps.settings.saveViewedSessionId(id) }
                .onError { msg, _ -> Logger.w("ChatVM", "saveViewedSessionId 失败: $msg") }
        }
    }

    // 来源失效时只撤下当前投影，不能经普通切换把旧库或专聊的输入再写一遍。
    internal fun detachHandoff() {
        switchGuard.begin()
        modeSwitch = null
        stopComposerSideEffects()
        sessionDeps.onClearDelegation()
        transferSessionReference(effectiveChatSessionId(accessor.snapshot), null)
        sessionDeps.stateStore.messages.value = emptyList()
        accessor.update {
            it.withRestoredComposer(RestoredComposer(ChatInputDraft(), emptyList())).copy(
                currentSessionId = null,
                currentAssistant = null,
                isAgentMode = false,
                agentSessionId = null,
                pendingToolApprovals = emptyList(),
                resolvedToolApprovals = emptyList(),
                isSessionLocked = false,
                isStreaming = false,
                isWaitingFirstToken = false,
                agentPlans = emptyMap(),
                taskCards = emptyMap(),
                toolCallHistory = emptyList(),
                isSwitchingSession = false,
                inputHistoryDraft = null,
                errors = emptyList(),
                hasMoreHistory = false,
                isLoadingMore = false,
            )
        }
        sessionDeps.messageController.rebuildConversationTree()
    }

    /** Mode changes and explicit Agent room selections use the same session-owned composer. */
    fun setAgentMode(
        enabled: Boolean,
        requestedSessionId: String? = null,
        onReady: (() -> Unit)? = null,
        requestedAssistantId: String? = null,
    ): Job? {
        val source = accessor.snapshot
        val pending = modeSwitch?.takeUnless { switchGuard.isStale(it.token) }
        val explicit = !requestedSessionId.isNullOrBlank() || requestedAssistantId != null
        if (!explicit && enabled == (pending?.toAgent ?: source.isAgentMode)) return null
        if (!explicit && enabled == source.isAgentMode) {
            switchGuard.begin()
            modeSwitch = null
            accessor.update { it.copy(isSwitchingSession = false) }
            return null
        }
        if (!enabled) {
            val taskId = source.currentSessionId
            return if (taskId != null) {
                startSessionSwitch(taskId, onReady = onReady, restoreScrollPosition = true, modeChange = true)
            } else {
                val token = switchGuard.begin()
                modeSwitch = ModeSwitch(token, toAgent = false)
                loadAfterSavingDraft(token, source) {
                    stopComposerSideEffects()
                    transferSessionReference(source.agentSessionId, null)
                    sessionDeps.stateStore.messages.value = emptyList()
                    accessor.update {
                        it.withRestoredComposer(RestoredComposer(ChatInputDraft(), emptyList())).copy(
                            isAgentMode = false,
                            agentSessionId = null,
                            pendingToolApprovals = emptyList(),
                            resolvedToolApprovals = emptyList(),
                            isSessionLocked = false,
                            isStreaming = false,
                            isWaitingFirstToken = false,
                            agentPlans = emptyMap(),
                            taskCards = emptyMap(),
                            toolCallHistory = emptyList(),
                            isSwitchingSession = false,
                        )
                    }
                    sessionDeps.messageController.rebuildConversationTree()
                    onReady?.invoke()
                }
            }
        }

        val token = switchGuard.begin()
        modeSwitch = ModeSwitch(token, toAgent = true)
        return loadAfterSavingDraft(token, source) { generation ->
            val config = sessionDeps.settings.proactiveMessageConfigFlow.first()
            val assistantId = requestedAssistantId ?: config.agentId.ifBlank { "default" }
            if (requestedAssistantId != null && sessionDeps.assistantRepository.getById(assistantId)?.enabled != true) {
                return@loadAfterSavingDraft
            }
            val requested = requestedSessionId?.takeIf(String::isNotBlank)
            val recentRoom = if (!explicit && lastAgentPreference == config.agentId) {
                lastAgentRoom?.let { sessionRepository.getSessionById(it) }
                    ?.takeIf { it.isAgentSession && it.deletedAt == null && !it.archived && !it.externalA2aSession }
            } else {
                null
            }
            val existingId = if (requested != null) {
                val target = sessionRepository.getSessionById(requested)
                if (target?.isAgentSession != true || target.deletedAt != null || target.externalA2aSession) {
                    MuseToast.show(sessionDeps.appContext.getString(R.string.chat_open_session_failed))
                    return@loadAfterSavingDraft
                }
                target.id
            } else {
                recentRoom?.id ?: sessionRepository.getRecentAgentByAssistant(assistantId, 1).firstOrNull()?.id
            }
            if (switchGuard.isStale(token)) return@loadAfterSavingDraft
            val sessionId = existingId ?: sessionRepository.createAgentSession(assistantId)
            if (switchGuard.isStale(token)) return@loadAfterSavingDraft
            val resolveTarget = if (requestedAssistantId == null) null else suspend {
                sessionRepository.getSearchConversation(sessionId)?.takeIf {
                    it.isAgentSession && !it.archived && it.assistantId == assistantId &&
                        sessionDeps.assistantRepository.getById(assistantId)?.enabled == true
                }
            }
            openAgentSession(token, source, sessionId, generation, resolveTarget) {
                lastAgentRoom = sessionId
                lastAgentPreference = requestedAssistantId ?: config.agentId
                onReady?.invoke()
            }
        }
    }

    private suspend fun historySelection(sessionId: String, windowed: Boolean): ConversationTree? {
        val store = sessionDeps.treeSnapshotStore ?: return null
        return if (windowed) store.loadForWindow(sessionId, sessionDeps.messageController.messagePageSize)
        else store.load(sessionId)
    }

    private suspend fun openAgentSession(
        token: Int,
        source: ChatUiState,
        sessionId: String,
        generation: Long,
        resolveTarget: (suspend () -> SessionEntity?)? = null,
        expectedAssistantId: String? = null,
        onReady: (() -> Unit)?,
    ) {
        val activeAtRead = sessionDeps.chatGenerationManager.isStreaming(sessionId)
        val tree = historySelection(sessionId, source.chatPreferences.performanceMode && source.agentScrollOwnerSessionId != sessionId)
        val page = sessionDeps.messageController.loadMessagesPaged(sessionId, tree)
        val composer = loadComposer(sessionId, page.messages, tree)
        val assistantId = expectedAssistantId ?: sessionRepository.getAssistantId(sessionId)
        val assistant = sessionDeps.assistantRepository.getById(assistantId)
            ?: sessionDeps.assistantRepository.getById("default")
        if (expectedAssistantId != null && (assistant?.id != expectedAssistantId || !assistant.enabled)) return
        val permission = sessionDeps.sessionPermissionStore.getMode(sessionId, sessionDeps.settings.defaultSessionPermissionModeFlow.first())
        val weakHint = WeakToolUseDetector.getWeakToolHint(resultOf { sessionDeps.settings.getSelectedModel() }.getOrNull())
        var transcript = finishReadingTranscript(sessionId, page, activeAtRead)
        val running = isReplyRunning(sessionId)
        if (!canCommitSessionSwitch(token, generation, resolveTarget)) return
        if (running && !isReplyRunning(sessionId)) {
            transcript = finishReadingTranscript(sessionId, page, activeAtRead = true)
            if (!canCommitSessionSwitch(token, generation, resolveTarget)) return
        }
        val live = sessionDeps.stateStore.liveReplies[sessionId]?.takeIf {
            it.storageGeneration == generation && it.stream.isStreaming && sessionDeps.chatGenerationManager.isStreaming(sessionId)
        }
        val messages = live?.merge(transcript.page.messages) ?: transcript.page.messages
        val older = transcript.page.older
        stopComposerSideEffects()
        transferSessionReference(effectiveChatSessionId(source), sessionId)
        sessionDeps.stateStore.messages.value = messages
        accessor.update {
            val progress = live?.stream
            val streaming = progress?.isStreaming ?: isReplyRunning(sessionId)
            it.withRestoredComposer(composer, sessionId).copy(
                isAgentMode = true,
                agentSessionId = sessionId,
                currentAssistant = assistant,
                activeProviderId = sessionDeps.activeProviderForSession(sessionId),
                selectedModelId = sessionDeps.selectedModelForSession(sessionId),
                isSwitchingSession = false,
                isStreaming = streaming,
                streamState = progress ?: ChatStreamState(),
                isWaitingFirstToken = streaming && (progress?.isWaitingFirstToken ?: (messages.lastOrNull()
                    ?.let { message -> message.content.isBlank() && message.toolCalls.isNullOrEmpty() } == true)),
                errors = emptyList(),
                hasMoreHistory = older != null,
                isLoadingMore = false,
                lastHistoryLoadCount = 0,
                taskCards = emptyMap(),
                toolCallHistory = emptyList(),
                agentPlans = transcript.plans,
                visionAssistedMessageIds = emptySet(),
                visionProgress = null,
                sessionPermissionMode = permission,
                agentListFirstVisibleItemIndex = if (it.agentScrollOwnerSessionId == sessionId) {
                    it.agentListFirstVisibleItemIndex.takeIf { index -> index >= 0 } ?: messages.lastIndex.coerceAtLeast(0)
                } else {
                    messages.lastIndex.coerceAtLeast(0)
                },
                agentListFirstVisibleItemScrollOffset = it.agentListFirstVisibleItemScrollOffset.takeIf {
                    _ -> it.agentScrollOwnerSessionId == sessionId
                } ?: 0,
                agentScrollOwnerSessionId = sessionId,
                isSessionLocked = true,
                isWeakToolModel = weakHint != null,
                weakToolHint = weakHint,
                selectionMode = false,
                selectedMessageIds = emptySet(),
                pendingToolApprovals = emptyList(),
                resolvedToolApprovals = emptyList(),
                pendingToolCallCount = 0,
            )
        }
        sessionDeps.messageController.adoptHistoryPage(sessionId, transcript.page.copy(messages = messages))
        sessionDeps.messageController.rebuildConversationTree(previousOverride = tree)
        onReady?.invoke()
        if (switchGuard.isStale(token)) return
        warmSessionTodos(sessionId, token)
        bridge.refreshContext()
        restoreSessionWork(sessionId, token)
    }

    private fun warmSessionTodos(sessionId: String, token: Int) {
        accessor.coroutineScope.launch {
            resultOf {
                val repo = org.koin.core.context.GlobalContext.get().get<io.zer0.muse.data.todo.SessionTodoRepository>()
                val list = repo.load(sessionId)
                if (!switchGuard.isStale(token)) io.zer0.muse.tools.TodoTool.syncFromDatabase(sessionId, list)
            }.onError { _, cause -> Logger.w("ChatVM", "Could not load the conversation checklist", cause) }
        }
    }

    /** Switches the message list, input and generation controls to one resolved conversation. */
    fun switchSession(
        sessionId: String,
        onReady: (() -> Unit)? = null,
        restoreScrollPosition: Boolean = false,
        modeChange: Boolean = false,
        recordProactiveOpen: Boolean = true,
    ) {
        startSessionSwitch(sessionId, onReady, restoreScrollPosition, modeChange, recordProactiveOpen = recordProactiveOpen)
    }

    internal suspend fun switchToFavoriteSource(source: FavoriteMessageSource): Int? =
        awaitSessionSwitch(source.sessionId) {
            if (sessionRepository.resolveFavoriteMessageSource(source.messageId) == source) {
                sessionRepository.getSessionById(source.sessionId)
            } else {
                null
            }
        }

    internal suspend fun switchToArchivedSession(sessionId: String): Int? {
        var expectedAssistantId: String? = null
        return awaitSessionSwitch(sessionId) {
            val target = sessionRepository.getArchivedConversation(sessionId) ?: return@awaitSessionSwitch null
            val ownerId = expectedAssistantId ?: target.assistantId.also { expectedAssistantId = it }
            target.takeIf {
                it.assistantId == ownerId && sessionDeps.assistantRepository.getById(ownerId) != null
            }
        }
    }

    internal suspend fun switchToFolderSession(sessionId: String, folderId: String): Int? =
        awaitSessionSwitch(sessionId) { sessionRepository.getFolderConversation(sessionId, folderId) }

    internal suspend fun switchToWidgetSession(assistantId: String, sessionId: String, messageId: String?): Int? =
        awaitReadySession { onReady ->
            startSessionSwitch(sessionId, onReady = onReady, expectedAssistantId = assistantId) {
                io.zer0.muse.data.session.MuseDb.get(sessionDeps.appContext).messageDao()
                    .getWidgetConversation(assistantId, sessionId, messageId)
            }
        }

    internal suspend fun switchToTaskSession(sessionId: String): Int? =
        awaitSessionSwitch(sessionId) { sessionRepository.getTaskConversation(sessionId) }

    internal suspend fun switchToSearchSession(
        sessionId: String,
        messageId: String?,
        recordProactiveOpen: Boolean = true,
    ): Int? = awaitSessionSwitch(sessionId, recordProactiveOpen) {
        sessionRepository.getSearchConversation(sessionId, messageId)
    }

    // 日报追问只可预填空编辑器。解析和提交前都核目标，避免先切换再拒绝。
    internal suspend fun switchToBriefingSession(sessionId: String, authorized: suspend () -> Boolean): Int? {
        if (accessor.snapshot.isSwitchingSession || !accessor.snapshot.canAcceptBriefingDraft()) return null
        return awaitReadySession { ready ->
            startSessionSwitch(sessionId, onReady = ready, requireEmptyComposer = true) {
                if (!authorized()) return@startSessionSwitch null
                val target = sessionRepository.getSearchConversation(sessionId) ?: return@startSessionSwitch null
                if (target.isAgentSession) return@startSessionSwitch null
                val saved = ChatInputDraft.decode(target.inputDraft)
                target.takeIf {
                    !saved.hasContent && saved.text.isEmpty() && !sessionDeps.chatGenerationManager.isStreaming(sessionId)
                }
            }
        }
    }

    internal suspend fun switchToProactiveSession(
        sessionId: String,
        assistantId: String,
        resolveTarget: suspend () -> SessionEntity?,
    ): Int? = awaitReadySession { onReady ->
        startSessionSwitch(
            sessionId,
            onReady = onReady,
            expectedAssistantId = assistantId,
            recordProactiveOpen = false,
            resolveTarget = resolveTarget,
        )
    }

    internal suspend fun switchToAgentAssistant(assistantId: String, requestedSessionId: String? = null): Int? = awaitReadySession {
        setAgentMode(enabled = true, requestedAssistantId = assistantId, requestedSessionId = requestedSessionId, onReady = it)
    }

    internal suspend fun switchToAgentTaskSource(sessionId: String): Int? =
        awaitSessionSwitch(sessionId) {
            sessionRepository.getSearchConversation(sessionId)?.takeIf { it.isAgentSession && !it.archived && !it.externalA2aSession }
        }

    private suspend fun awaitSessionSwitch(
        sessionId: String,
        recordProactiveOpen: Boolean = true,
        resolveTarget: suspend () -> SessionEntity?,
    ): Int? = awaitReadySession { onReady ->
        startSessionSwitch(
            sessionId,
            onReady = onReady,
            recordProactiveOpen = recordProactiveOpen,
            resolveTarget = resolveTarget,
        )
    }

    private suspend fun awaitReadySession(start: (() -> Unit) -> Job?): Int? {
        val ready = CompletableDeferred<Int?>()
        val job = start { ready.complete(switchGuard.currentToken()) } ?: return null
        val completion = job.invokeOnCompletion { ready.complete(null) }
        return try {
            ready.await()
        } catch (cancelled: CancellationException) {
            job.cancel()
            throw cancelled
        } finally {
            completion.dispose()
        }
    }

    private fun startSessionSwitch(
        sessionId: String,
        onReady: (() -> Unit)?,
        restoreScrollPosition: Boolean = false,
        modeChange: Boolean = false,
        expectedAssistantId: String? = null,
        recordProactiveOpen: Boolean = true,
        requireEmptyComposer: Boolean = false,
        resolveTarget: (suspend () -> SessionEntity?)? = null,
    ): Job {
        val source = accessor.snapshot
        val origin = effectiveChatSessionId(source)
        val token = switchGuard.begin()
        modeSwitch = if (modeChange || source.isAgentMode) ModeSwitch(token, toAgent = false) else null
        return loadAfterSavingDraft(token, source, reportSwitchFailure = resolveTarget == null) { generation ->
            val target = if (resolveTarget == null) sessionRepository.getSessionById(sessionId) else resolveTarget()
            if (switchGuard.isStale(token)) return@loadAfterSavingDraft
            if (resolveTarget != null && target == null) return@loadAfterSavingDraft
            if (target?.deletedAt != null || (target == null && source.sessions.none { it.id == sessionId })) {
                MuseToast.show(sessionDeps.appContext.getString(R.string.chat_open_session_failed))
                return@loadAfterSavingDraft
            }
            if (target?.isAgentSession == true) {
                modeSwitch = ModeSwitch(token, toAgent = true)
                openAgentSession(token, source, sessionId, generation, resolveTarget, expectedAssistantId, onReady)
                return@loadAfterSavingDraft
            }

            val activeAtRead = sessionDeps.chatGenerationManager.isStreaming(sessionId)
            val cached = if (activeAtRead || origin == sessionId) null else sessionMemoryCache.get(sessionId)
            val tree = historySelection(sessionId, source.chatPreferences.performanceMode && !restoreScrollPosition && cached == null)
            val page = cached ?: sessionDeps.messageController.loadMessagesPaged(sessionId, tree)
            val permission = sessionDeps.sessionPermissionStore.getMode(sessionId, sessionDeps.settings.defaultSessionPermissionModeFlow.first())
            val assistantId = expectedAssistantId ?: sessionRepository.getAssistantId(sessionId)
            val assistant = sessionDeps.assistantRepository.getById(assistantId)
                ?: sessionDeps.assistantRepository.getById("default")
            if (expectedAssistantId != null && (assistant?.id != expectedAssistantId || !assistant.enabled)) return@loadAfterSavingDraft
            val composer = loadComposer(sessionId, page.messages, tree)
            val scroll = if (restoreScrollPosition) resultOf { sessionDeps.settings.getChatScrollPosition(sessionId) }.getOrNull()
                else null // Opening a different chat starts at the newest message.
            var transcript = finishReadingTranscript(sessionId, page, activeAtRead)
            val running = isReplyRunning(sessionId)
            if (!canCommitSessionSwitch(token, generation, resolveTarget)) return@loadAfterSavingDraft
            if (running && !isReplyRunning(sessionId)) {
                transcript = finishReadingTranscript(sessionId, page, activeAtRead = true)
                if (!canCommitSessionSwitch(token, generation, resolveTarget)) return@loadAfterSavingDraft
            }
            if (requireEmptyComposer && !composer.isVacantForBriefing()) return@loadAfterSavingDraft
            val live = sessionDeps.stateStore.liveReplies[sessionId]?.takeIf {
                it.storageGeneration == generation && it.stream.isStreaming && sessionDeps.chatGenerationManager.isStreaming(sessionId)
            }
            val messages = live?.merge(transcript.page.messages) ?: transcript.page.messages
            val older = transcript.page.older

            if (!source.isAgentMode && !source.isStreaming && origin != null && origin != sessionId &&
                !sessionDeps.chatGenerationManager.isStreaming(origin) && sessionDeps.stateStore.messages.value.isNotEmpty() &&
                sessionDeps.stateStore.conversationTree.value.userNodes.none {
                    it.variants.size > 1 || it.currentVariant?.assistantNodes?.any { assistantNode -> assistantNode.variants.size > 1 } == true
                }
            ) {
                sessionDeps.messageController.historyPageForCache(origin, sessionDeps.stateStore.messages.value)?.let {
                    sessionMemoryCache.put(origin, it)
                }
            }
            stopComposerSideEffects()
            sessionDeps.onClearDelegation()
            origin?.let { sessionDeps.sessionPermissionStore.clearSession(it) }
            // Pending approvals belong to the running turn. Only a stop or removal denies them.
            if (!source.isAgentMode && origin != sessionId && origin != null &&
                !sessionDeps.chatGenerationManager.isStreaming(origin)
            ) sessionDeps.onCancelPendingApprovals(origin)
            transferSessionReference(origin, sessionId)
            sessionDeps.stateStore.messages.value = messages
            accessor.update {
                val progress = live?.stream
                val streaming = progress?.isStreaming ?: isReplyRunning(sessionId)
                it.withRestoredComposer(composer, sessionId).copy(
                    currentSessionId = sessionId,
                    isAgentMode = false,
                    agentSessionId = null,
                    isSessionLocked = false,
                    isWeakToolModel = false,
                    weakToolHint = null,
                    agentModeHint = null,
                    activeProviderId = sessionDeps.activeProviderForSession(sessionId),
                    selectedModelId = sessionDeps.selectedModelForSession(sessionId),
                    errors = emptyList(),
                    isDrawerOpen = false,
                    currentAssistant = assistant,
                    memoryCacheHit = cached != null,
                    deepThinkingEnabled = it.chatPreferences.defaultDeepThinking,
                    hasMoreHistory = older != null,
                    isLoadingMore = false,
                    lastHistoryLoadCount = 0,
                    isStreaming = streaming,
                    isWaitingFirstToken = streaming && (progress?.isWaitingFirstToken ?: messages.lastOrNull()
                        ?.let { message -> message.role == MessageRole.USER ||
                            (message.content.isBlank() && message.reasoning.isNullOrBlank() && message.toolCalls.isNullOrEmpty())
                        } == true),
                    streamState = progress ?: ChatStreamState(),
                    isSwitchingSession = false,
                    taskCards = emptyMap(),
                    pendingToolApprovals = emptyList(),
                    resolvedToolApprovals = emptyList(),
                    pendingToolCallCount = 0,
                    pinnedMessageContent = null,
                    selectionMode = false,
                    selectedMessageIds = emptySet(),
                    toolCallHistory = emptyList(),
                    agentPlans = transcript.plans,
                    visionProgress = null,
                    sessionPermissionMode = permission,
                    listFirstVisibleItemIndex = scroll?.first?.takeIf { index -> index in messages.indices } ?: messages.lastIndex.coerceAtLeast(0),
                    listFirstVisibleItemScrollOffset = scroll?.second ?: 0,
                )
            }
            sessionDeps.messageController.adoptHistoryPage(sessionId, transcript.page.copy(messages = messages))
            sessionDeps.messageController.rebuildConversationTree(previousOverride = tree)
            sessionDeps.onSessionSwitched(sessionId)
            onReady?.invoke()
            if (switchGuard.isStale(token)) return@loadAfterSavingDraft
            if (activeAtRead) sessionMemoryCache.remove(sessionId)
            warmSessionTodos(sessionId, token)
            resultOf { sessionDeps.settings.recordSessionViewed(sessionId) }
                .onError { _, cause -> Logger.w("ChatVM", "Could not record the opened conversation", cause) }
            if (switchGuard.isStale(token)) return@loadAfterSavingDraft
            resultOf { sessionDeps.settings.saveViewedSessionId(sessionId) }
                .onError { _, cause -> Logger.w("ChatVM", "Could not save the conversation focus", cause) }
            if (switchGuard.isStale(token)) return@loadAfterSavingDraft
            bridge.refreshContext()
            restoreSessionWork(sessionId, token)
            if (recordProactiveOpen && !switchGuard.isStale(token) &&
                !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation
            ) {
                resultOf { GlobalContext.get().get<io.zer0.muse.proactive.ProactiveScheduler>() }.getOrNull()?.let { proactive ->
                    resultOf { proactive.onSessionOpened(sessionId) }
                        .onError { _, cause -> Logger.w("ChatVM", "Could not mark the proactive message read", cause) }
                }
            }
        }
    }

    private suspend fun canCommitSessionSwitch(
        token: Int,
        generation: Long,
        resolveTarget: (suspend () -> SessionEntity?)?,
    ): Boolean {
        if (switchGuard.isStale(token) || (resolveTarget != null && resolveTarget() == null)) return false
        return !switchGuard.isStale(token) && !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation
    }

    private fun isReplyRunning(sessionId: String): Boolean =
        sessionDeps.chatGenerationManager.isStreaming(sessionId) && sessionDeps.stateStore.liveReplies[sessionId]?.stream?.isStreaming != false

    private suspend fun finishReadingTranscript(
        sessionId: String,
        page: MessageHistoryPage,
        activeAtRead: Boolean,
    ): OpenedTranscript {
        val manager = sessionDeps.chatGenerationManager
        val history = sessionDeps.messageController
        val active = activeAtRead || manager.isStreaming(sessionId)
        val plans = history.restoreAgentPlansForSession(sessionId, page.messages, settleUnfinished = !active)
        if (!active || isReplyRunning(sessionId)) return OpenedTranscript(page, plans)

        // Generation can finish while history and the composer are loading. Its final reply is now durable.
        val completed = history.loadMessagesPaged(sessionId)
        val completedPlans = history.restoreAgentPlansForSession(
            sessionId, completed.messages, settleUnfinished = !manager.isStreaming(sessionId),
        )
        return OpenedTranscript(completed, completedPlans)
    }

    private fun RestoredComposer.isVacantForBriefing(): Boolean =
        !draft.hasContent && draft.text.isEmpty() && images.isEmpty() && accessor.snapshot.canAcceptBriefingDraft()

    private suspend fun restoreSessionWork(sessionId: String, token: Int) {
        if (switchGuard.isStale(token)) return
        sessionDeps.restorePendingApprovalsForSession(sessionId)
        refreshChatToolRecovery(accessor, sessionRepository, sessionId) { !switchGuard.isStale(token) }
        if (switchGuard.isStale(token)) return
        sessionDeps.requeueOutboxForSession(sessionId)
    }

    private suspend fun loadComposer(sessionId: String, messages: List<UIMessage>, selection: ConversationTree?): RestoredComposer {
        val tree = ConversationTree.build(messages, selection)
        val draft = restoreInputDraft(sessionId, tree)
        val images = if (draft.imageRefs.isEmpty()) emptyList() else sessionRepository.readDraftImages(draft.imageRefs)
        val generation = ProcessWriteGate.generation
        val queue = resultOf {
            sessionRepository.getComposerQueue(sessionId).mapNotNull { row ->
                resultOf { row.toPendingComposerMessage(sessionRepository, generation) }
                    .onError { _, cause -> Logger.w("ChatVM", "Could not read one queued message", cause) }
                    .getOrNull()
            }
        }.onError { _, cause -> Logger.w("ChatVM", "Could not restore the pending send queue", cause) }.getOrNull()
        return RestoredComposer(draft, images, queue)
    }

    private fun ChatUiState.withRestoredComposer(composer: RestoredComposer, sessionId: String? = null): ChatUiState = copy(
        pinnedMessageContent = null,
        selectionMode = false,
        selectedMessageIds = emptySet(),
        pendingToolCallCount = 0,
        input = composer.draft.text,
        hasDraft = composer.draft.hasContent,
        pendingImages = composer.images,
        pendingDocuments = composer.draft.documents,
        replyingTo = composer.draft.reply?.toSourceMessage(),
        replyQuoteOverride = composer.draft.reply?.customText,
        inputHistory = emptyList(),
        inputHistoryIndex = null,
        sendQueue = if (sessionId == null || composer.queue == null) sendQueue else {
            val generation = ProcessWriteGate.generation
            val live = sendQueue.filter { it.sessionId == sessionId && it.storageGeneration == generation }.associateBy { it.id }
            val restored = composer.queue
                .filter { it.storageGeneration == generation && !sessionDeps.isQueuedSendInFlight(sessionId, it.id) }
                .map { entry ->
                    val current = live[entry.id]
                    if (current != null && current.replySource?.id == entry.replySource?.id) current else entry
                }
            sendQueue.filterNot { it.sessionId == sessionId } + restored
        },
    )

    private suspend fun restoreInputDraft(sessionId: String, tree: ConversationTree): ChatInputDraft {
        val saved = ChatInputDraft.decode(sessionRepository.readComposerDraft(sessionId))
        val branch = tree.draftBranchId
        val active = if (saved.branchId == null || saved.branchId == branch) saved else {
            val raw = resultOf { sessionDeps.treeSnapshotStore?.readBranchDraft(sessionId, branch) }
                .onError { _, error -> Logger.w("ChatVM", "Could not read branch draft", error) }.getOrNull()
            ChatInputDraft.decode(raw.orEmpty())
        }
        val messages = tree.displayMessages
        val draft = active.copy(reply = active.reply?.takeIf { quote -> messages.any { it.id == quote.sourceId } })
        if (draft.revision != null || !draft.hasContent) return draft
        val pendingTexts = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val rows = resultOf { sessionRepository.getPendingOutbox(sessionId) }
                .onError { _, cause -> Logger.w("ChatVM", "Could not load pending sends for draft restore", cause) }
                .getOrNull().orEmpty()
            rows.filter { it.sessionId == sessionId }.map { it.text }
        }
        // 发送可能先落库，随后才清空草稿。恢复时同时检查待发队列和最近已写入的消息。
        val lastSent = messages.takeLast(RECENT_SENT_SCAN).lastOrNull { it.role == MessageRole.USER }?.content
        return draft.forRestore(pendingTexts, lastSent)
    }

    companion object {
        /** 找回「刚发出去却没清掉的草稿」时往回看几条；再多就可能在用户重打同样一句话时误删。 */
        private const val RECENT_SENT_SCAN = 4

        /** H32：选句追问的来源旁路目录，不改变会话/消息表结构。 */
        private fun followupOriginDir(context: android.content.Context): java.io.File =
            java.io.File(context.filesDir, "selection-followup")
    }
}

/**
 * 崩溃正好落在「outbox 已落库」与「草稿已清空」之间时，库里那条草稿就是已经发出去的那句话；
 * 恢复回去等于邀请用户再发一次，所以按 outbox 里待发的原文认出来并丢弃。
 */
internal fun dropAlreadySentDraft(draft: String, pendingOutboxTexts: List<String>, lastSentUserText: String? = null): String {
    if (draft.isBlank()) return ""
    if (draft in pendingOutboxTexts) return ""
    if (lastSentUserText != null && lastSentUserText == draft) return ""
    return draft
}

internal suspend fun requiredShortcutAssistant(
    requestedId: String?,
    readDefaultId: suspend () -> String,
    findById: suspend (String) -> AssistantEntity?,
): AssistantEntity? {
    val id = requestedId ?: readDefaultId().ifBlank { AssistantRepository.BUILT_IN_ASSISTANT_ID }
    return findById(id)
}

internal fun ChatUiState.canAcceptBriefingDraft(): Boolean =
    !hasDraft && input.isEmpty() && inputHistoryDraft == null && pendingDocuments.isEmpty() && pendingImages.isEmpty() &&
        replyingTo == null && replyQuoteOverride == null && !isStreaming
