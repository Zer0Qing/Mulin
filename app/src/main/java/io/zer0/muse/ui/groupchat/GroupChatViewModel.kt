package io.zer0.muse.ui.groupchat

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.zer0.ai.core.ModelReference
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.AgentTeam
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.SpeechProviderResolver
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.groupchat.GroupArchiveResult
import io.zer0.muse.data.groupchat.GroupAttachmentTooLarge
import io.zer0.muse.data.groupchat.GroupChatEntity
import io.zer0.muse.data.groupchat.GroupChatListEntry
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.data.groupchat.GroupMessageContext
import io.zer0.muse.data.groupchat.groupChatModels
import io.zer0.muse.data.withResolvedEndpoint
import io.zer0.muse.schedule.GroupChatScheduler
import io.zer0.muse.schedule.GroupMeetingAction
import io.zer0.muse.schedule.GroupMeetingIssue
import io.zer0.muse.schedule.GroupReplyRevisionIssue
import io.zer0.muse.schedule.GroupRoundPhase
import io.zer0.muse.schedule.GroupWhisperIssue
import io.zer0.muse.ui.chat.ChatDraftSplitPreview
import io.zer0.muse.ui.chat.ComposerDraftActions
import io.zer0.muse.ui.chat.OrderedVisualAttachmentImports
import io.zer0.muse.ui.chat.MAX_PENDING_SEND_QUEUE
import io.zer0.muse.ui.chat.SavedTextBubble
import io.zer0.muse.ui.chat.edit
import io.zer0.muse.ui.chat.movePendingImage
import io.zer0.muse.ui.chat.outgoingBody
import io.zer0.muse.ui.chat.readImageContentBase64
import io.zer0.muse.ui.chat.select
import io.zer0.muse.ui.chat.textDraftSplitPreview
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.theme.MuseDateFormats
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 群聊 UI 状态。
 *
 * @param currentChat 当前选中的群聊实体(null 表示未选中)
 * @param currentMessages 当前群聊的消息列表(按时间升序)
 * @param inputText 输入框文本
 * @param isAgentResponding 是否正在等待 Agent 轮转回复
 * @param assistants 全部助手列表(新建群聊成员选择用)
 * @param teams 全部协作团队(新建群聊关联团队用)
 */
/**
 * 群聊消息展开状态 — 用于切页后保持 mood / reasoning 折叠状态。
 */
data class GroupChatMessageExpandedState(
    val isMoodExpanded: Boolean? = null,
    val isReasoningExpanded: Boolean? = null,
)

data class GroupChatUiState(
    val currentChat: GroupChatEntity? = null,
    val currentMessages: List<GroupChatMessageEntity> = emptyList(),
    val inputText: String = "",
    val pendingImages: List<String> = emptyList(),
    internal val pendingImageMessageId: String? = null,
    val pendingFileAttachments: List<FileAttachment> = emptyList(),
    val readingAttachment: Boolean = false,
    val sendingMessage: Boolean = false,
    val composerReady: Boolean = false,
    val sendFailed: Boolean = false,
    val savedText: List<SavedTextBubble> = emptyList(),
    val isAgentResponding: Boolean = false,
    val activeGenerationIds: Set<String> = emptySet(),
    val stoppingGeneration: Boolean = false,
    val meetingAction: GroupMeetingAction? = null,
    val isWhispering: Boolean = false,
    val roundId: String? = null,
    val roundPhase: GroupRoundPhase? = null,
    val currentSpeakerId: String? = null,
    internal val currentTurnStartedAt: Long? = null,
    /** v2.x: 本轮剩余待发言成员名(队列可视化,导演条展示)。 */
    val upcomingSpeakers: List<String> = emptyList(),
    /** v1.104: 当前正在发言的 Agent(用于"谁在思考"指示),null=无人在发言 */
    val currentSpeaker: AssistantEntity? = null,
    val assistants: List<AssistantEntity> = emptyList(),
    val assistantsLoaded: Boolean = false,
    val teams: List<AgentTeam> = emptyList(),
    val teamsLoaded: Boolean = false,
    /** v1.45: 聊天偏好(控制 mood/reasoning 显示与默认展开)。 */
    val chatPreferences: ChatPreferences = ChatPreferences(),
    /** v1.45: 消息级展开状态缓存(mood/reasoning 折叠状态不因切页丢失)。 */
    val messageExpandedStates: Map<String, GroupChatMessageExpandedState> = emptyMap(),
    /** M7: 群聊删除标志,详情页据此自动返回。 */
    val chatDeleted: Boolean = false,
    /** v1.126: 操作错误提示(null=无错误) */
    val errorMessage: String? = null,
    /** v1.53-GC: 是否还有更早的历史消息可加载(上滑加载更多用)。 */
    val hasMoreHistory: Boolean = false,
    /** v1.53-GC: 是否正在加载更多历史消息(防止重复触发 + UI 顶部加载指示器)。 */
    val isLoadingMore: Boolean = false,
    val historyChatId: String? = null,
    val historyReady: Boolean = false,
    val historyLoadFailed: Boolean = false,
    /** v1.x: 多选模式选中的消息 id 集合(非空 = 多选模式)。 */
    val selectedMessageIds: Set<String> = emptySet(),
    /** v1.x: 当前群聊正在流式生成的助手回复内容(null=无流式输出)。 */
    val streamingContent: String? = null,
    /** 当前群聊正在流式生成的实时思考过程(null=无实时思考)。 */
    val streamingReasoning: GroupChatActivityHub.StreamingReasoning? = null,
    /** v1.0.72: 群聊搜索状态。 */
    val searchResults: List<GroupChatMessageEntity> = emptyList(),
    val isSearching: Boolean = false,
    val searchFailed: Boolean = false,
    /** 本次翻页新增的消息数，用于在列表更新后恢复阅读位置。 */
    val lastHistoryLoadCount: Int = 0,
    /** 当前群聊的成员活动，用于识别已结束的发言和保留成员错误。 */
    val activities: List<AgentActivity> = emptyList(),
)

internal data class GroupChatListState(
    val entries: List<GroupChatListEntry> = emptyList(),
    val loading: Boolean = true,
    val failed: Boolean = false,
)

internal enum class GroupReplySubmission { SENT, UNAVAILABLE, FAILED }

internal data class GroupMessageJump(val messageId: String, val sequence: Long)

private data class GroupHistoryAnchor(val timestamp: Long, val id: String) {
    fun isAfter(message: GroupChatMessageEntity): Boolean =
        message.timestamp < timestamp || (message.timestamp == timestamp && message.id < id)
}

internal data class GroupReadingPosition(val messageId: String, val offset: Int)

/**
 * 群聊 ViewModel — 管理群聊列表 / 消息流 / Agent 轮转调度。
 *
 * 职责:
 *  - 观察群聊列表(observeChats)与助手列表(AssistantRepository.observeAll)
 *  - 分页观察当前群聊的已加载历史，向上翻页时扩大观察范围
 *  - 用户发消息后调用 [GroupChatScheduler.launchRoundRobin] 串行触发各 Agent 发言
 *  - 创建 / 删除群聊
 *
 * @param groupChatRepository 群聊仓库
 * @param scheduler 群聊调度器(触发 Agent 轮转)
 * @param assistantRepository 助手仓库(加载成员候选列表)
 * @param settings 设置仓库(读取团队配置 + 用户名)
 * @param activityHub 群聊活动状态管理器,
 *        订阅其 [GroupChatActivityHub.activities] 派生当前群聊的活动列表到 UI state。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupChatViewModel internal constructor(
    private val groupChatRepository: GroupChatRepository,
    private val scheduler: GroupChatScheduler,
    private val assistantRepository: AssistantRepository,
    private val settings: SettingsRepository,
    private val activityHub: GroupChatActivityHub,
    private val appContext: Context,
    private val composer: GroupChatComposerStore,
    private val cardLibrary: io.zer0.muse.ui.markdown.CardLibrary? = null,
) : ViewModel() {

    companion object {
        private const val TAG = "GroupChatViewModel"

        /** v1.53-GC: 群聊消息分页 — 首屏页大小(初始加载条数)。 */
        private const val INITIAL_PAGE_SIZE = GroupChatRepository.INITIAL_PAGE_SIZE

        /** v1.53-GC: 群聊消息分页 — 上滑加载更多页大小。 */
        private const val LOAD_MORE_PAGE_SIZE = GroupChatRepository.LOAD_MORE_PAGE_SIZE
    }

    private fun auditGroupString(@androidx.annotation.StringRes resourceId: Int): String {
        val locale = io.zer0.muse.util.AppLocales.parse(settings.getLanguageSync())
        val context = if (locale == null) {
            appContext
        } else {
            val configuration = android.content.res.Configuration(appContext.resources.configuration)
            configuration.setLocale(locale)
            appContext.createConfigurationContext(configuration)
        }
        return context.getString(resourceId)
    }

    private val _state = MutableStateFlow(GroupChatUiState())
    val state: StateFlow<GroupChatUiState> = _state.asStateFlow()
    internal val activeTeamRuns get() = scheduler.teamRuns
    internal fun observeComposerAsrConfig() = combine(settings.asrConfigFlow, settings.providersFlow) { config, providers ->
        config.withResolvedEndpoint(SpeechProviderResolver.resolveAsr(config, providers))
    }

    private val listRefresh = MutableStateFlow(0)
    private val archiveRefresh = MutableStateFlow(0)
    internal val activeList = observeGroupList(archived = false, refresh = listRefresh)
    internal val archivedList = observeGroupList(archived = true, refresh = archiveRefresh)

    private fun observeGroupList(archived: Boolean, refresh: StateFlow<Int>): StateFlow<GroupChatListState> = refresh.flatMapLatest {
        flow { emitAll(groupChatRepository.observeListEntries(archived)) }
            .map { entries -> GroupChatListState(entries, loading = false) }
            .onStart { emit(GroupChatListState()) }
            .catch { error ->
                if (error is CancellationException) throw error
                Logger.w(TAG, "Could not load group list (archived=$archived)", error)
                emit(GroupChatListState(loading = false, failed = true))
            }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000, replayExpirationMillis = 0), GroupChatListState())

    internal fun retryGroupList(archived: Boolean) {
        val refresh = if (archived) archiveRefresh else listRefresh
        refresh.update { it + 1 }
    }

    /** 当前选中的群聊 id(用于 flatMapLatest 切换消息流)。 */
    private val currentChatId = MutableStateFlow<String?>(null)

    @Volatile private var historyRequest = 0L
    private var historyJob: Job? = null
    private var historyFloor: GroupHistoryAnchor? = null
    private var historyWindowSize = INITIAL_PAGE_SIZE
    private val readingPositions = mutableMapOf<String, GroupReadingPosition>()

    /**
     * 把一条 UI 状态流的收集整体收敛进日志(不向上抛,但绝不静默)。
     *
     * 为什么需要它:init 里这些 `viewModelScope.launch { flow.collect { } }` 此前对异常完全
     * 没有防线。上游(Room / DataStore 仓储流)发射时抛错、或下游 collect 块自身抛错,都会变成
     * 协程的未捕获异常:轻则这条 UI 流静默死亡(界面从此不再刷新且无任何日志),重则交给
     * 默认 UncaughtExceptionHandler 崩进程。测试里则会泄漏到下一个用例
     * (`UncaughtExceptionsBeforeTest`),让无关用例 flaky。
     *
     * 覆盖两层异常:
     *  1. 上游 —— `this@guardUpstream.collect` 里的发射异常;
     *  2. 下游 —— collect 块自身抛出的异常(它从 `emit` 里冒出来,同样落在本 try 内)。
     * 只做上游 `Flow.catch` 收不到第 2 类,所以这里用 `flow {}` 包一层。
     *
     * **为什么可以吞**:本方法只用于只读的 UI 状态流(群聊列表 / 消息窗口 / 助手列表 /
     * 活动广播 / 生成状态 / 偏好)。它们不参与写入一致性,异常时最坏结果是"这块 UI 不再刷新",
     * 数据本身仍在 DB 里,用户重新进入页面即恢复。写路径(发送/删除/归档/共享文档等)的
     * 异常一律走各自的 try/catch 并置 errorMessage,不经本方法。
     *
     * CancellationException 必须原样重抛:viewModelScope 清理与 flatMapLatest 切换上游都会
     * 用它做正常取消信号,吞掉会把取消变成"流程正常结束",后续清理逻辑失效。
     */
    private fun <T> Flow<T>.guardUpstream(tag: String): Flow<T> = flow {
        try {
            this@guardUpstream.collect { emit(it) }
        } catch (ce: kotlin.coroutines.cancellation.CancellationException) {
            throw ce
        } catch (e: Exception) {
            Logger.w(TAG, "群聊 UI 状态流中断($tag): ${e.message}", e)
        }
    }

    init {
        val repository = groupChatRepository
        composer.configureStorage(appContext.filesDir.resolve("group_composer_drafts")) { chatId, messageId ->
            repository.readMessageInGroup(chatId, messageId)?.senderType == "user"
        }
        viewModelScope.launch {
            currentChatId.flatMapLatest { chatId ->
                if (chatId == null) emptyFlow() else composer.observe(chatId).map { chatId to it }
            }.guardUpstream("composer").collect { (chatId, draft) ->
                _state.update { state ->
                    if (state.historyChatId == chatId) state.withComposer(draft).copy(composerReady = true) else state
                }
            }
        }
        viewModelScope.launch {
            assistantRepository.observeAll.guardUpstream("observeAll").collect { assistants ->
                _state.update { state ->
                    state.copy(
                        assistants = assistants,
                        assistantsLoaded = true,
                        currentSpeaker = assistants.find { it.id == state.currentSpeakerId },
                    )
                }
            }
        }
        // 观察当前群聊元数据(标题刷新用)
        viewModelScope.launch {
            currentChatId.flatMapLatest { chatId ->
                if (chatId != null) groupChatRepository.observeChat(chatId) else flowOf(null)
            }.guardUpstream("observeChat").collect { chat ->
                _state.update { it.copy(currentChat = chat) }
            }
        }
        // 加载团队列表(从内存缓存读,零阻塞)
        viewModelScope.launch {
            settings.multiAgentConfigFlow.guardUpstream("multiAgentConfig").collect { config ->
                _state.update { it.copy(teams = config.teams, teamsLoaded = true) }
            }
        }
        // 加载聊天偏好
        viewModelScope.launch {
            settings.chatPreferencesFlow.guardUpstream("chatPreferences").collect { prefs ->
                _state.update { it.copy(chatPreferences = prefs) }
            }
        }
        viewModelScope.launch {
            var draftChatId: String? = null
            var blockedContent: String? = null
            var blockedReasoning: GroupChatActivityHub.StreamingReasoning? = null
            combine(
                currentChatId,
                scheduler.generationProgress,
                activityHub.streamingContent,
                activityHub.streamingReasoning,
                activityHub.activities,
            ) { _, _, _, _, _ -> Unit }.guardUpstream("generationProgress").collect {
                // Read fresh snapshots together so a speaker change cannot reuse a queued update from the previous draft.
                val id = currentChatId.value
                val runs = scheduler.generationProgress.value.filterValues { it.chatId == id }
                val content = id?.let(activityHub.streamingContent.value::get)
                val reasoning = id?.let(activityHub.streamingReasoning.value::get)
                val activities = id?.let(activityHub.activities.value::get).orEmpty()
                val previous = _state.value
                if (previous.historyChatId != id) return@collect
                if (draftChatId != id) {
                    draftChatId = id
                    blockedContent = null
                    blockedReasoning = null
                }
                val activeRuns = runs.values.filterNot { it.stopping }
                val whisper = activeRuns.lastOrNull { it.whisper }
                val speakerId = (whisper ?: activeRuns.lastOrNull { it.currentSpeakerId != null })?.currentSpeakerId
                val round = runs.entries.lastOrNull { !it.value.stopping && it.value.roundPhase != null }
                val draftHasUnclearOwner = runs.size > 1 || previous.activeGenerationIds.size > 1 ||
                    (previous.isWhispering && whisper == null && runs.isNotEmpty())
                if (draftHasUnclearOwner) {
                    // The stream has chat-level scope. Never attach a draft from overlapping runs to another speaker.
                    blockedContent = content
                    blockedReasoning = reasoning
                } else {
                    if (content != blockedContent) blockedContent = null
                    if (reasoning != blockedReasoning) blockedReasoning = null
                }
                _state.update { state ->
                    if (state.historyChatId != id) return@update state
                    val sameTurn = state.currentSpeakerId == speakerId && state.activeGenerationIds == runs.keys
                    val stopping = runs.isNotEmpty() && runs.values.all { it.stopping }
                    val retainDraft = sameTurn && runs.isNotEmpty() && !stopping && !draftHasUnclearOwner &&
                        round?.value?.roundPhase != GroupRoundPhase.PAUSED
                    state.copy(
                        isAgentResponding = runs.isNotEmpty(),
                        activeGenerationIds = runs.keys,
                        stoppingGeneration = stopping,
                        meetingAction = activeRuns.lastOrNull { it.meetingAction != null }?.meetingAction,
                        isWhispering = whisper != null,
                        currentSpeakerId = speakerId,
                        currentSpeaker = state.assistants.find { it.id == speakerId },
                        currentTurnStartedAt = when {
                            runs.isEmpty() -> null
                            sameTurn -> state.currentTurnStartedAt
                            else -> System.currentTimeMillis()
                        },
                        roundId = round?.key,
                        roundPhase = round?.value?.roundPhase,
                        upcomingSpeakers = round?.value?.upcomingSpeakerNames.orEmpty(),
                        // Room and the stream clear arrive independently after a write. Keep the draft until
                        // the saved reply replaces it or the speaker changes, so the dots do not flash back.
                        streamingContent = content?.takeUnless { it == blockedContent }
                            ?: state.streamingContent.takeIf { retainDraft },
                        streamingReasoning = reasoning?.takeUnless { it == blockedReasoning }
                            ?: state.streamingReasoning.takeIf { retainDraft },
                        activities = activities,
                    )
                }
            }
        }
    }

    internal fun readingPosition(chatId: String): GroupReadingPosition? = readingPositions[chatId]

    internal fun rememberReadingPosition(chatId: String, position: GroupReadingPosition?) {
        if (currentChatId.value != chatId) return
        if (position == null) readingPositions.remove(chatId) else readingPositions[chatId] = position
    }

    /**
     * v1.45: 切换指定消息 mood 块的展开/折叠状态。
     */
    fun toggleMessageMoodExpanded(messageId: String) {
        _state.update { current ->
            val currentState = current.messageExpandedStates[messageId] ?: GroupChatMessageExpandedState()
            val default = current.chatPreferences.moodExpandedByDefault
            val newExpanded = !(currentState.isMoodExpanded ?: default)
            current.copy(
                messageExpandedStates = current.messageExpandedStates +
                    (messageId to currentState.copy(isMoodExpanded = newExpanded)),
            )
        }
    }

    /**
     * v1.45: 切换指定消息 reasoning 块的展开/折叠状态。
     */
    fun toggleMessageReasoningExpanded(messageId: String) {
        _state.update { current ->
            val currentState = current.messageExpandedStates[messageId] ?: GroupChatMessageExpandedState()
            val default = current.chatPreferences.reasoningExpandedByDefault
            val newExpanded = !(currentState.isReasoningExpanded ?: default)
            current.copy(
                messageExpandedStates = current.messageExpandedStates +
                    (messageId to currentState.copy(isReasoningExpanded = newExpanded)),
            )
        }
    }

    /**
     * 切群时丢弃上一个群聊的分页边界，首屏和后续变更都由同一个消息观察流提供。
     */
    fun selectChat(chatId: String) {
        val previous = currentChatId.value
        if (previous == chatId) return
        historyJob?.cancel()
        historyRequest += 1
        historyFloor = null
        historyWindowSize = INITIAL_PAGE_SIZE
        val draft = composer.read(chatId)
        visualDraftGeneration += 1
        readingAttachmentRecipient = null
        clearSearch()
        _messageJump.value = null
        // 立即清空旧消息 + 分页状态,避免新群聊首屏加载完成前残留旧群聊内容
        // ActivityHub: 同时清空活动列表,避免旧群聊的 chip 残留(新群聊的活动由 subscriber 重新派生)
        _state.update {
            it.copy(
                currentMessages = emptyList(),
                hasMoreHistory = false,
                isLoadingMore = false,
                historyChatId = chatId,
                historyReady = false,
                historyLoadFailed = false,
                lastHistoryLoadCount = 0,
                currentChat = null,
                isAgentResponding = false,
                activeGenerationIds = emptySet(),
                meetingAction = null,
                isWhispering = false,
                stoppingGeneration = false,
                currentSpeakerId = null,
                currentTurnStartedAt = null,
                currentSpeaker = null,
                roundId = null,
                roundPhase = null,
                upcomingSpeakers = emptyList(),
                streamingContent = null,
                streamingReasoning = null,
                activities = emptyList(),
                readingAttachment = false,
                composerReady = false,
                selectedMessageIds = emptySet(),
                chatDeleted = false,
                errorMessage = null,
            ).withComposer(draft)
        }
        currentChatId.value = chatId
        observeHistory(chatId)
    }

    internal fun retryInitialHistory() {
        val chatId = currentChatId.value ?: return
        if (!_state.value.historyLoadFailed || historyJob?.isActive == true) return
        _state.update { it.copy(historyReady = false, historyLoadFailed = false) }
        observeHistory(chatId)
    }

    private fun observeHistory(chatId: String, loadOlder: Boolean = false) {
        historyJob?.cancel()
        val request = historyRequest
        historyJob = viewModelScope.launch {
            var windowSize = historyWindowSize + if (loadOlder) LOAD_MORE_PAGE_SIZE else 0
            var revealOlder = if (loadOlder) LOAD_MORE_PAGE_SIZE else 0
            try {
                while (true) {
                    var needsWiderWindow = false
                    groupChatRepository.getPagedMessages(chatId, windowSize + 1).takeWhile { stored ->
                        currentCoroutineContext().ensureActive()
                        if (historyRequest != request || currentChatId.value != chatId) return@takeWhile false

                        val floor = historyFloor
                        val olderCount = if (floor == null) {
                            (stored.size - INITIAL_PAGE_SIZE).coerceAtLeast(0)
                        } else {
                            stored.indexOfFirst { !floor.isAfter(it) }.takeIf { it >= 0 } ?: stored.size
                        }
                        // A full query needs a row beyond the display boundary to distinguish deletion from displacement.
                        if (floor != null && stored.size > windowSize && olderCount <= revealOlder) {
                            needsWiderWindow = true
                            return@takeWhile false
                        }

                        val revealCount = if (floor != null && olderCount == stored.size && revealOlder == 0) {
                            // If every displayed row was deleted, start at the latest surviving page.
                            INITIAL_PAGE_SIZE
                        } else {
                            revealOlder
                        }
                        val revealed = minOf(olderCount, revealCount)
                        val visible = stored.drop(olderCount - revealed)
                        historyWindowSize = windowSize
                        if (floor == null || revealed > 0 || visible.isEmpty()) {
                            historyFloor = visible.firstOrNull()?.let { GroupHistoryAnchor(it.timestamp, it.id) }
                        }
                        _state.update { current ->
                            val selected = current.selectedMessageIds
                            val visibleSelection = if (selected.isEmpty()) {
                                selected
                            } else {
                                visible.mapNotNullTo(hashSetOf()) {
                                    it.id.takeIf(selected::contains)
                                }
                            }
                            current.copy(
                                currentMessages = visible,
                                hasMoreHistory = olderCount > revealed,
                                isLoadingMore = false,
                                historyReady = true,
                                historyLoadFailed = false,
                                lastHistoryLoadCount = if (current.isLoadingMore) revealed else current.lastHistoryLoadCount,
                                selectedMessageIds = visibleSelection,
                            )
                        }
                        revealOlder = 0
                        true
                    }.collect {}
                    if (!needsWiderWindow) return@launch
                    windowSize += LOAD_MORE_PAGE_SIZE
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w(TAG, "群聊历史观察失败", error)
                if (historyRequest == request && currentChatId.value == chatId) {
                    _state.update { it.copy(isLoadingMore = false, historyReady = true, historyLoadFailed = true) }
                }
            }
        }
    }

    fun loadMoreHistory() {
        val state = _state.value
        if (state.isLoadingMore || !state.historyReady || !state.hasMoreHistory) return
        val chatId = currentChatId.value ?: return
        if (state.currentMessages.isEmpty()) return
        _state.update { it.copy(isLoadingMore = true, historyLoadFailed = false) }
        observeHistory(chatId, loadOlder = true)
    }

    fun clearHistoryLoadCount() {
        if (_state.value.lastHistoryLoadCount != 0) {
            _state.update { it.copy(lastHistoryLoadCount = 0) }
        }
    }

    /**
     * 更新输入框文本。
     */
    fun updateInput(chatId: String, text: String) {
        if (chatId != currentChatId.value) return
        composer.update(chatId) { it.copy(text = text, sendFailed = false) }
    }

    internal fun applyPromptTemplateDraft(chatId: String, content: String, replaceInput: String?): Boolean {
        if (currentChatId.value != chatId || ProcessWriteGate.restoring || content.isBlank()) return false
        return composer.update(chatId) { draft ->
            if (replaceInput != null && draft.text != replaceInput) return@update null
            val text = if (replaceInput != null || draft.text.isBlank()) content else draft.text + "\n\n" + content
            draft.copy(text = text, sendFailed = false)
        }
    }

    internal suspend fun addKnowledgeDocument(chatId: String, documentId: String): Boolean =
        applyKnowledgeDocuments(chatId, listOf(documentId), emptySet())

    internal suspend fun applyKnowledgeDocuments(
        chatId: String,
        documentIds: List<String>,
        removedIds: Set<String>,
    ): Boolean {
        val recipient = visualAttachmentRecipient(chatId) ?: return false
        val ids = documentIds.distinct()
        val documents = io.zer0.common.resultOf {
            ids.chunked(800).flatMap { groupChatRepository.visibleKnowledgeDocuments(it, assistantUse = true) }.associateBy { it.id }
        }.onError { _, error -> Logger.w(TAG, "Could not resolve the chosen knowledge documents", error) }
            .getOrNull() ?: return false
        if (documents.size != ids.size || recipient != visualAttachmentRecipient(chatId)) return false
        return composer.update(chatId) { draft ->
            val remaining = draft.files.filterNot { it.knowledgeDocumentId?.let(removedIds::contains) == true }
            val existing = remaining.mapNotNullTo(hashSetOf()) { it.knowledgeDocumentId }
            val attachments = ids.filter(existing::add).map { id ->
                FileAttachment(documents.getValue(id).title, "text/plain", knowledgeDocumentId = id)
            }
            draft.copy(files = remaining + attachments)
        }
    }

    internal suspend fun canOpenKnowledgeDocument(chatId: String, documentId: String): Boolean {
        val generation = ProcessWriteGate.generation
        if (currentChatId.value != chatId || ProcessWriteGate.restoring) return false
        val visible = io.zer0.common.resultOf { groupChatRepository.visibleKnowledgeDocuments(listOf(documentId)).isNotEmpty() }
            .onError { _, error -> Logger.w(TAG, "Could not open the group knowledge document", error) }
            .getOrNull() == true
        return visible && currentChatId.value == chatId && !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation
    }

    private fun GroupChatUiState.withComposer(draft: GroupComposerDraft) = copy(
        inputText = draft.text,
        pendingImages = draft.images,
        pendingImageMessageId = draft.pendingMessageId.takeIf { draft.sending && draft.images.isNotEmpty() },
        pendingFileAttachments = draft.files,
        sendingMessage = draft.sending,
        sendFailed = draft.sendFailed,
        savedText = draft.savedText,
    )

    private val visualOwner = java.util.UUID.randomUUID().toString()

    @Volatile private var visualDraftGeneration = 0L
    private var readingAttachmentRecipient: String? = null
    private val visualAttachmentImports = OrderedVisualAttachmentImports()
    private val pendingAttachmentUris = mutableMapOf<String, MutableSet<Uri>>()

    internal fun visualAttachmentRecipient(expectedChatId: String? = null): String? {
        val chatId = currentChatId.value ?: return null
        if ((expectedChatId != null && chatId != expectedChatId) ||
            ProcessWriteGate.restoring || !_state.value.composerReady || composer.read(chatId).sending
        ) {
            return null
        }
        return "$visualOwner/$visualDraftGeneration/${ProcessWriteGate.generation}/$chatId"
    }

    internal fun addSelectedMedia(recipient: String, uris: List<Uri>): Job? =
        importAttachments(recipient, uris, fromMediaPicker = true)

    internal fun addSelectedFile(recipient: String, uri: Uri) {
        importAttachments(recipient, listOf(uri), fromMediaPicker = false)
    }

    private fun importAttachments(recipient: String, uris: List<Uri>, fromMediaPicker: Boolean): Job? {
        val chatId = currentChatId.value ?: return null
        if (uris.isEmpty() || recipient != visualAttachmentRecipient(chatId)) return null
        val queuedUris = pendingAttachmentUris.getOrPut(recipient) { mutableSetOf() }
        val accepted = uris.filter(queuedUris::add)
        if (accepted.isEmpty()) return null

        readingAttachmentRecipient = recipient
        _state.update { it.copy(readingAttachment = true) }
        return visualAttachmentImports.launch(viewModelScope, recipient) {
            var unreadableImages = false
            for (uri in accepted) {
                if (recipient != visualAttachmentRecipient(chatId)) break
                try {
                    val isImage = fromMediaPicker && withContext(Dispatchers.IO) {
                        appContext.contentResolver.getType(uri)?.startsWith("video/") != true
                    }
                    if (recipient != visualAttachmentRecipient(chatId)) break
                    if (isImage) {
                        if (!importImage(chatId, recipient, uri)) unreadableImages = true
                    } else {
                        importFile(chatId, recipient, uri)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Logger.w(TAG, "Unable to read a group attachment: " + error.javaClass.simpleName)
                    if (recipient == visualAttachmentRecipient(chatId)) {
                        val label = if (error is GroupAttachmentTooLarge) {
                            R.string.err_group_chat_attachment_too_large
                        } else {
                            R.string.err_group_chat_attachment_read_failed
                        }
                        MuseToast.show(auditGroupString(label))
                    }
                }
            }
            if (unreadableImages && recipient == visualAttachmentRecipient(chatId)) {
                MuseToast.show(auditGroupString(R.string.err_group_chat_attachment_read_failed))
            }
        }.also { job ->
            job.invokeOnCompletion {
                viewModelScope.launch {
                    accepted.forEach { uri -> queuedUris.remove(uri) }
                    if (queuedUris.isNotEmpty()) return@launch
                    pendingAttachmentUris.remove(recipient)
                    if (readingAttachmentRecipient == recipient) {
                        readingAttachmentRecipient = null
                        _state.update { it.copy(readingAttachment = false) }
                    }
                }
            }
        }
    }

    private suspend fun importImage(chatId: String, recipient: String, uri: Uri): Boolean {
        val image = readImageContentBase64(uri, appContext)
        if (image.isEmpty() || recipient != visualAttachmentRecipient(chatId)) return false
        val dataUri = "data:image/jpeg;base64,$image"
        return composer.update(chatId) { draft ->
            if (dataUri in draft.images) draft else draft.copy(images = draft.images + dataUri)
        }
    }

    private suspend fun importFile(chatId: String, recipient: String, uri: Uri) {
        if (composer.read(chatId).files.groupFileExcerptCount() >= GROUP_FILE_EXCERPT_LIMIT) {
            MuseToast.show(appContext.getString(R.string.groupchat_file_count_limit, GROUP_FILE_EXCERPT_LIMIT))
            return
        }
        val attachment = groupChatRepository.importAttachment(chatId, uri) {
            if (recipient != visualAttachmentRecipient(chatId)) throw CancellationException("Attachment destination changed")
        }
        val added = recipient == visualAttachmentRecipient(chatId) &&
            composer.update(chatId) { it.copy(files = it.files + attachment) }
        if (!added) groupChatRepository.removeDraftAttachment(chatId, attachment)
    }

    fun removePendingImage(chatId: String, base64Image: String) {
        if (chatId != currentChatId.value) return
        composer.update(chatId) { it.copy(images = it.images - base64Image, sendFailed = false) }
    }

    internal fun movePendingImage(chatId: String, expected: List<String>, from: Int, to: Int): Boolean {
        if (visualAttachmentRecipient(chatId) == null) return false
        val reordered = expected.movePendingImage(from, to) ?: return false
        return composer.update(chatId) { draft ->
            draft.takeIf { it.images == expected }?.copy(images = reordered, sendFailed = false)
        }
    }

    fun removePendingFileAttachment(chatId: String, index: Int) {
        if (chatId != currentChatId.value) return
        val draft = composer.read(chatId)
        val attachment = draft.files.getOrNull(index) ?: return
        if (composer.update(chatId) { current ->
                current.takeIf { it == draft }?.copy(
                    files = draft.files.filterIndexed { position, _ -> position != index },
                    sendFailed = false,
                )
            }
        ) {
            viewModelScope.launch { groupChatRepository.removeDraftAttachment(chatId, attachment) }
        }
    }

    internal suspend fun readGroupAttachment(
        chatId: String,
        messageId: String,
        index: Int,
        generation: Long,
    ): Pair<FileAttachment, java.io.File>? {
        if (currentChatId.value != chatId || ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return null
        return io.zer0.common.resultOf { groupChatRepository.readAttachment(chatId, messageId, index) }
            .onError { _, error -> Logger.w(TAG, "Unable to open the group attachment", error) }
            .getOrNull()
            ?.takeIf { currentChatId.value == chatId && !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation }
    }

    fun pauseRound(chatId: String, runId: String) {
        if (currentChatId.value == chatId) scheduler.pauseRound(chatId, runId)
    }

    fun resumeRound(chatId: String, runId: String) {
        if (currentChatId.value == chatId) scheduler.resumeRound(chatId, runId)
    }

    fun skipRoundRemaining(chatId: String, runId: String) {
        if (currentChatId.value == chatId) scheduler.skipRoundRemaining(chatId, runId)
    }

    internal suspend fun saveSummaryAsSharedDoc(chatId: String, messageId: String): Boolean = writeGroupContext(chatId) { generation ->
        val message = groupChatRepository.readMessageInGroup(chatId, messageId)
            ?: return@writeGroupContext false
        if (message.messageType != "summary" || message.whisperTargetId != null) return@writeGroupContext false
        val body = groupMessageText(message)
        val stamp = MuseDateFormats.dateTimeShort().format(java.util.Date(message.timestamp))
        val title = appContext.getString(R.string.groupchat_summary_doc_title, stamp)
        groupChatRepository.addSharedDoc(chatId, title, body, "summary:$messageId", generation)
    }

    fun sendMessage(chatId: String) = sendMessage(chatId, standaloneText = null)

    internal fun sendWithPhotoHandoff(chatId: String, onPhotoQueued: (String, List<String>) -> Unit): Boolean =
        sendMessage(chatId, standaloneText = null, onPhotoQueued = onPhotoQueued)

    private fun supportsPlainTextBubbles(chatId: String, draft: GroupComposerDraft): Boolean {
        val state = _state.value
        val group = state.currentChat ?: return false
        return group.id == chatId && state.meetingAction == null && !state.isWhispering &&
            !state.readingAttachment && draft.images.isEmpty() && draft.files.isEmpty() &&
            state.teams.none { it.id == group.teamId && it.workflow != null }
    }

    internal fun groupDraftActions(chatId: String) = ComposerDraftActions(
        store = { viewModelScope.launch { storeGroupTextDraft(chatId, null) } },
        prepareSplit = prepare@{
            val recipient = visualAttachmentRecipient(chatId) ?: return@prepare null
            val draft = composer.read(chatId)
            if (!supportsPlainTextBubbles(chatId, draft)) {
                reportGroupIssue(chatId, R.string.chat_draft_text_only)
                return@prepare null
            }
            textDraftSplitPreview(recipient, draft.text).also {
                if (it == null) reportGroupIssue(chatId, R.string.chat_draft_split_unavailable)
            }
        },
        saveSplit = { preview -> viewModelScope.async { storeGroupTextDraft(chatId, preview) }.await() },
    )

    private suspend fun storeGroupTextDraft(chatId: String, preview: ChatDraftSplitPreview?): Boolean {
        val recipient = visualAttachmentRecipient(chatId) ?: return false
        val draft = composer.read(chatId)
        if (!supportsPlainTextBubbles(chatId, draft)) {
            reportGroupIssue(chatId, R.string.chat_draft_text_only)
            return false
        }
        if (draft.text.isBlank()) return false
        if (preview != null && (preview.recipient != recipient || preview.composer.input != draft.text)) {
            reportGroupIssue(chatId, R.string.chat_draft_split_changed)
            return false
        }
        val texts = preview?.bubbles ?: listOf(draft.text.trim())
        if (draft.savedText.size + texts.size > MAX_PENDING_SEND_QUEUE) {
            MuseToast.show(appContext.getString(R.string.chat_draft_full, MAX_PENDING_SEND_QUEUE))
            return false
        }
        val saved = composer.changeSavedText(chatId) { current ->
            if (current != draft) return@changeSavedText null
            current.copy(
                text = "",
                sendFailed = false,
                pendingMessageId = null,
                savedText = current.savedText + texts.map { SavedTextBubble(it) },
            )
        }
        if (saved && currentChatId.value == chatId) visualDraftGeneration += 1
        if (!saved) reportGroupIssue(chatId, R.string.chat_queue_save_failed)
        return saved
    }

    internal suspend fun editGroupTextDrafts(chatId: String, ids: List<kotlin.uuid.Uuid>, replacement: String? = null): Boolean {
        if (visualAttachmentRecipient(chatId) == null) return false
        if (replacement != null && (ids.size != 1 || replacement.isBlank())) return false
        val saved = composer.changeSavedText(chatId) { draft ->
            if (draft.savedText.select(ids).isEmpty()) return@changeSavedText null
            val next = if (replacement == null) {
                draft.savedText.filterNot { it.id in ids }
            } else {
                draft.savedText.edit(ids.single(), replacement)
            }
            val keepsClaim = draft.submittedText.all { it in next }
            draft.copy(
                savedText = next,
                pendingSavedTextId = draft.pendingSavedTextId.takeIf { keepsClaim },
                submittedText = draft.submittedText.takeIf { keepsClaim }.orEmpty(),
            )
        }
        if (!saved) reportGroupIssue(chatId, R.string.chat_queue_save_failed)
        return saved
    }

    internal fun sendGroupTextDrafts(chatId: String, ids: List<kotlin.uuid.Uuid>) {
        if (visualAttachmentRecipient(chatId) == null || scheduler.hasActiveGeneration(chatId)) return
        val draft = composer.read(chatId)
        if (!supportsPlainTextBubbles(chatId, draft)) {
            reportGroupIssue(chatId, R.string.chat_draft_text_only)
            return
        }
        val selected = draft.savedText.select(ids)
        if (selected.isEmpty()) return
        composer.send(chatId, draft, clearOnSuccess = false, selectedText = selected) { generation, messageId ->
            if (scheduler.hasActiveGeneration(chatId)) return@send false
            scheduler.submitUserMessage(
                chatId,
                selected.outgoingBody(),
                emptyList(),
                emptyList(),
                messageId,
                generation,
                userBubbleLengths = selected.map { it.text.length },
            )
        }
    }

    internal fun storeCard(messageId: String, action: io.zer0.muse.ui.markdown.CardAction) {
        viewModelScope.launch {
            if (cardLibrary != null) {
                cardLibrary.store(messageId, action)
            } else {
                MuseToast.show(appContext.getString(R.string.common_save_failed))
            }
        }
    }

    internal fun sendCardMessage(chatId: String, text: String): Boolean = text.isNotBlank() && sendMessage(chatId, standaloneText = text)

    private val cardAnswerGate = io.zer0.muse.ui.markdown.CardAnswerGate()

    private fun cardDataStoreOrNull(): io.zer0.muse.data.card.CardDataStore? = runCatching {
        org.koin.core.context.GlobalContext.getOrNull()?.getOrNull<io.zer0.muse.data.card.CardDataStore>()
    }.getOrNull()

    /**
     * 群聊卡片回传：点击时冻结的来源（卡片身份、数据版本、来源群聊、一次性事件号）
     * 必须在真正发出群聊消息前核对通过。多选只读、恢复中、已切到别的群聊一律拒绝，
     * 拒绝时不消耗事件号也不发出消息。
     */
    internal fun sendCardAnswer(chatId: String, action: io.zer0.muse.ui.markdown.CardAction.Send): Boolean {
        val trimmed = action.text.trim()
        val payload = action.data?.trim()?.takeIf { it.isNotEmpty() }
        if (trimmed.isEmpty() && payload == null) return false
        val origin = action.origin ?: return false
        val state = _state.value
        // 版本读不到就不能确认来源仍是点击时那张卡：宁可不发，不把旧回答当新卡。
        val liveRevision = cardDataStoreOrNull()?.snapshot(origin.cardId)?.revision
        if (liveRevision == null) {
            Logger.w(TAG, "群聊卡片回答被拦截: 卡片数据存储不可用")
            return false
        }
        val verdict = io.zer0.muse.ui.markdown.admitCardAnswerDelivery(
            gate = cardAnswerGate,
            origin = origin,
            targetCardId = action.cardId,
            liveRevision = liveRevision,
            sessionId = chatId,
            readOnly = state.selectedMessageIds.isNotEmpty(),
            disabled = ProcessWriteGate.restoring || state.readingAttachment || currentChatId.value != chatId,
        )
        if (verdict != io.zer0.muse.ui.markdown.CardAnswerVerdict.Deliver) {
            Logger.w(TAG, "群聊卡片回答被拦截: $verdict")
            io.zer0.muse.ui.markdown.cardAnswerRejectMessageRes(verdict)
                .takeIf { it != 0 }
                ?.let { MuseToast.show(auditGroupString(it)) }
            return false
        }
        val body = if (payload == null) {
            trimmed
        } else {
            io.zer0.muse.ui.markdown.appendCardStateToMessage(
                text = trimmed.ifEmpty { auditGroupString(R.string.chat_card_state_only) },
                cardId = action.cardId,
                data = payload,
            )
        }
        return sendCardMessage(chatId, body)
    }

    internal fun composerSpeechRecipient(chatId: String): String? {
        val state = _state.value
        if (state.currentChat?.id != chatId || !state.historyReady || state.isAgentResponding ||
            state.readingAttachment || state.meetingAction != null || state.isWhispering
        ) {
            return null
        }
        return visualAttachmentRecipient(chatId)
    }

    internal fun sendComposerSpeech(chatId: String, recipient: String, transcript: String): Boolean {
        val spoken = transcript.trim()
        return spoken.isNotEmpty() && composerSpeechRecipient(chatId) == recipient &&
            sendMessage(chatId, standaloneText = spoken)
    }

    private fun sendMessage(
        chatId: String,
        standaloneText: String?,
        onPhotoQueued: ((String, List<String>) -> Unit)? = null,
    ): Boolean {
        if (chatId != currentChatId.value || _state.value.readingAttachment) return false
        if (ProcessWriteGate.restoring) {
            reportGroupIssue(chatId, R.string.groupchat_meeting_restoring)
            return false
        }
        val draft = composer.read(chatId)
        val images = if (standaloneText == null) draft.images else emptyList()
        val files = if (standaloneText == null) draft.files else emptyList()
        if (files.groupFileExcerptCount() > GROUP_FILE_EXCERPT_LIMIT) return false
        val state = _state.value
        val teamId = state.currentChat?.teamId
        if (teamId != null && (images.isNotEmpty() || files.isNotEmpty()) &&
            state.teams.any { it.id == teamId && it.workflow != null }
        ) {
            reportGroupIssue(chatId, R.string.groupchat_workflow_text_only)
            return false
        }
        val body = when {
            standaloneText != null -> standaloneText
            draft.text.isNotBlank() -> draft.text
            images.isNotEmpty() -> auditGroupString(R.string.audit_group_attachment_image)
            files.isNotEmpty() -> auditGroupString(R.string.audit_group_attachment_file)
            else -> return false
        }
        val groupScheduler = scheduler
        val queued = composer.send(
            chatId,
            draft,
            clearOnSuccess = standaloneText == null,
            onNewMessageQueued = onPhotoQueued?.takeIf { images.isNotEmpty() }?.let { queued -> { id -> queued(id, images) } },
        ) { writeGeneration, messageId ->
            if (groupScheduler.hasActiveGeneration(chatId)) groupScheduler.stopAndAwaitGroup(chatId)
            groupScheduler.submitUserMessage(chatId, body, images, files, messageId, writeGeneration)
        }
        if (queued) visualDraftGeneration += 1
        return queued
    }

    internal suspend fun readGroupReplySource(chatId: String, sourceId: String): GroupChatMessageEntity? {
        if (currentChatId.value != chatId) return null
        return io.zer0.common.resultOf { groupChatRepository.getReplySources(chatId, listOf(sourceId)).singleOrNull() }
            .onError { _, error -> Logger.w(TAG, "读取引用消息失败", error) }
            .getOrNull()
            ?.takeIf { currentChatId.value == chatId }
    }

    internal suspend fun sendQuotedReply(chatId: String, sourceId: String, text: String, messageId: String): GroupReplySubmission =
        viewModelScope.async {
            composer.operations.runExclusive(chatId) {
                if (text.isBlank() || currentChatId.value != chatId || ProcessWriteGate.restoring) {
                    return@runExclusive GroupReplySubmission.FAILED
                }
                val existing = readGroupReplySource(chatId, messageId)
                if (existing != null) {
                    return@runExclusive if (existing.replyToId == sourceId && existing.body == text) {
                        GroupReplySubmission.SENT
                    } else {
                        GroupReplySubmission.FAILED
                    }
                }
                if (readGroupReplySource(chatId, sourceId) == null) return@runExclusive GroupReplySubmission.UNAVAILABLE
                if (scheduler.hasActiveGeneration(chatId)) scheduler.stopAndAwaitGroup(chatId)
                if (currentChatId.value != chatId || ProcessWriteGate.restoring) {
                    return@runExclusive GroupReplySubmission.FAILED
                }
                if (scheduler.submitQuotedReply(chatId, sourceId, text, messageId)) {
                    GroupReplySubmission.SENT
                } else if (readGroupReplySource(chatId, sourceId) == null) {
                    GroupReplySubmission.UNAVAILABLE
                } else {
                    GroupReplySubmission.FAILED
                }
            }
        }.await()

    /**
     * v1.111: 手动停止当前群聊生成。
     */
    fun stopGeneration(chatId: String, runIds: Set<String>) {
        if (currentChatId.value == chatId) scheduler.stopVisibleGenerations(chatId, runIds)
    }

    internal fun reviseReply(chatId: String, sourceId: String) {
        if (currentChatId.value != chatId) return
        if (_state.value.sendingMessage) {
            reportGroupIssue(chatId, GroupReplyRevisionIssue.BUSY.messageRes)
            return
        }
        clearError()
        scheduler.launchReplyRevision(
            chatId,
            sourceId,
            onIssue = { issue -> reportGroupIssue(chatId, issue.messageRes) },
            onSaved = { savedId ->
                viewModelScope.launch {
                    val visible = withTimeoutOrNull(5_000) {
                        state.first { current ->
                            current.historyChatId == chatId && current.currentMessages.any { it.id == savedId }
                        }
                    }
                    if (visible != null && currentChatId.value == chatId) jumpToMessage(savedId)
                }
            },
        )?.let { issue -> reportGroupIssue(chatId, issue.messageRes) }
    }

    internal fun retryMissingReply(chatId: String, statusId: String, whisper: Boolean, screenIsActive: () -> Boolean) {
        val request = historyRequest
        val isVisible = {
            screenIsActive() && historyRequest == request && currentChatId.value == chatId && _state.value.currentChat?.id == chatId
        }
        if (!isVisible()) return
        if (_state.value.sendingMessage) {
            reportGroupIssue(chatId, R.string.groupchat_meeting_busy)
            return
        }
        clearError()
        scheduler.retryMissingReply(chatId, statusId, whisper, isVisible) { issue ->
            reportGroupIssue(chatId, issue)
        }?.let { reportGroupIssue(chatId, it) }
    }

    internal fun launchVote(chatId: String, topic: String): GroupMeetingIssue? =
        submitMeetingAction(chatId) { onIssue -> scheduler.launchVote(chatId, topic, onIssue) }

    internal fun launchSummary(chatId: String, summarizerId: String): GroupMeetingIssue? =
        submitMeetingAction(chatId) { onIssue -> scheduler.launchSummary(chatId, summarizerId, onIssue) }

    private fun submitMeetingAction(chatId: String, submit: ((GroupMeetingIssue) -> Unit) -> GroupMeetingIssue?): GroupMeetingIssue? {
        if (currentChatId.value != chatId || _state.value.currentChat?.id != chatId) return GroupMeetingIssue.UNAVAILABLE
        if (_state.value.sendingMessage) return GroupMeetingIssue.BUSY
        clearError()
        return submit { issue -> reportGroupIssue(chatId, issue.messageRes()) }
    }

    internal suspend fun sendWhisper(chatId: String, targetId: String, text: String, messageId: String): GroupWhisperIssue? {
        if (currentChatId.value != chatId || _state.value.currentChat?.id != chatId) {
            return GroupWhisperIssue.RECIPIENT_UNAVAILABLE
        }
        if (_state.value.sendingMessage) return GroupWhisperIssue.BUSY
        clearError()
        return scheduler.sendWhisper(chatId, targetId, text, messageId) { issue -> reportGroupIssue(chatId, issue.messageRes) }
    }

    private fun reportGroupIssue(chatId: String, @androidx.annotation.StringRes issue: Int) {
        val message = auditGroupString(issue)
        _state.update { state ->
            if (state.currentChat?.id == chatId && currentChatId.value == chatId) {
                state.copy(errorMessage = message)
            } else {
                state
            }
        }
    }

    internal suspend fun addSharedDoc(chatId: String, title: String, content: String, docId: String): Boolean =
        writeGroupContext(chatId) { generation ->
            groupChatRepository.addSharedDoc(chatId, title, content, docId, generation)
        }

    internal suspend fun removeSharedDoc(chatId: String, docId: String): Boolean = writeGroupContext(chatId) { generation ->
        groupChatRepository.removeSharedDoc(chatId, docId, generation)
    }

    internal suspend fun setMemberPrivateContext(chatId: String, assistantId: String, text: String): Boolean =
        writeGroupContext(chatId) { generation ->
            groupChatRepository.setMemberPrivateContext(chatId, assistantId, text, generation)
        }

    internal suspend fun clearFormerMemberContext(chatId: String, assistantId: String): Boolean = writeGroupContext(chatId) { generation ->
        groupChatRepository.clearFormerMemberContext(chatId, assistantId, generation)
    }

    private suspend fun writeGroupContext(chatId: String, write: suspend (Long) -> Boolean): Boolean {
        val generation = ProcessWriteGate.generation
        if (currentChatId.value != chatId || ProcessWriteGate.restoring) return false
        return viewModelScope.async {
            composer.operations.runExclusive(chatId) {
                if (currentChatId.value != chatId || ProcessWriteGate.restoring ||
                    ProcessWriteGate.generation != generation
                ) {
                    return@runExclusive false
                }
                try {
                    write(generation)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Logger.w(TAG, "Could not save group context: ${error.javaClass.simpleName}")
                    false
                }
            }
        }.await()
    }

    /**
     * 创建新群聊。
     *
     * @param name 群聊名称
     * @param memberIds 成员助手 id 列表
     * @param teamId 可选关联团队 id
     * @return 新创建的群聊 id
     */
    internal suspend fun createChat(
        name: String,
        memberIds: List<String>,
        teamId: String?,
        mode: String,
        length: String,
        creationId: String,
    ): String? = viewModelScope.async {
        try {
            groupChatRepository.createChat(name, memberIds, teamId, mode, length, creationId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w(TAG, "Could not create group chat", error)
            null
        }
    }.await()

    /**
     * v1.126: 清空错误提示。
     */
    fun clearError() {
        _state.update { it.copy(errorMessage = null) }
    }

    internal suspend fun deleteChat(chatId: String): Boolean = modifyGroup(chatId, false) { generation ->
        scheduler.stopAndAwaitGroup(chatId)
        if (!groupChatRepository.deleteChat(chatId, generation)) return@modifyGroup false
        val draft = composer.remove(chatId)
        draft.files.forEach { groupChatRepository.removeDraftAttachment(chatId, it) }
        readingPositions.remove(chatId)

        if (currentChatId.value == chatId) {
            historyJob?.cancel()
            historyRequest += 1
            currentChatId.value = null
            _state.update {
                it.copy(
                    chatDeleted = true,
                    currentMessages = emptyList(),
                    hasMoreHistory = false,
                    isLoadingMore = false,
                    historyChatId = null,
                    historyReady = false,
                    historyLoadFailed = false,
                    lastHistoryLoadCount = 0,
                ).withComposer(GroupComposerDraft())
            }
        }
        true
    }

    internal suspend fun setChatMemoryEnabled(chatId: String, enabled: Boolean): Boolean =
        modifyGroup(chatId, false) { generation -> groupChatRepository.setMemoryEnabled(chatId, enabled, generation) }

    internal suspend fun clearChatMemory(chatId: String): Boolean = modifyGroup(chatId, false) { generation ->
        scheduler.stopAndAwaitGroup(chatId)
        groupChatRepository.clearMemory(chatId, generation)
    }

    internal fun observeParticipation(chat: GroupChatEntity) = groupChatRepository.participation.observe(chat)

    internal suspend fun setMessageMute(chatId: String, muted: Boolean): Boolean =
        modifyGroup(chatId, false) { generation ->
            currentChatId.value == chatId && groupChatRepository.setMessageMute(chatId, muted, generation)
        }

    internal suspend fun setMemberParticipation(
        chatId: String,
        member: AssistantEntity,
        assignment: String?,
        paused: Boolean?,
    ): Boolean = modifyGroup(chatId, false) { generation ->
        currentChatId.value == chatId &&
            groupChatRepository.setMemberParticipation(chatId, member.id, member.createdAt, assignment, paused, generation)
    }

    private suspend fun <T> modifyGroup(chatId: String, failure: T, change: suspend (Long) -> T): T {
        val generation = ProcessWriteGate.generation
        if (ProcessWriteGate.restoring) return failure
        return viewModelScope.async {
            composer.operations.runExclusive(chatId) {
                if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@runExclusive failure
                try {
                    change(generation)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Logger.w(TAG, "Could not complete group edit", error)
                    failure
                }
            }
        }.await()
    }

    /**
     * v1.0.72: 群聊内搜索消息(关键词匹配正文,按时间倒序)。
     *
     * @param query 搜索关键词,空白时清空结果
     */
    private var searchJob: Job? = null
    private var searchSequence = 0L

    fun clearSearch() {
        searchSequence += 1
        searchJob?.cancel()
        _state.update { it.copy(searchResults = emptyList(), isSearching = false, searchFailed = false) }
    }

    fun searchMessages(query: String) {
        clearSearch()
        val chatId = currentChatId.value ?: return
        val term = query.trim()
        if (term.isEmpty()) return
        val sequence = searchSequence
        _state.update { it.copy(isSearching = true) }
        searchJob = viewModelScope.launch {
            delay(250)
            try {
                val results = groupChatRepository.searchMessages(chatId, term)
                if (searchSequence == sequence && currentChatId.value == chatId) {
                    _state.update { it.copy(searchResults = results, isSearching = false) }
                }
            } catch (e: Exception) {
                if (e is kotlin.coroutines.cancellation.CancellationException) throw e
                Logger.e(TAG, "群聊搜索失败", e)
                if (searchSequence == sequence && currentChatId.value == chatId) {
                    _state.update { it.copy(isSearching = false, searchFailed = true) }
                }
            }
        }
    }

    internal suspend fun readSearchContext(chatId: String, messageId: String): GroupMessageContext? {
        if (chatId != currentChatId.value) return null
        return io.zer0.common.resultOf { groupChatRepository.readMessageContext(chatId, messageId) }
            .onError { _, error -> Logger.w(TAG, "读取群聊搜索结果失败", error) }
            .getOrNull()
            ?.takeIf { chatId == currentChatId.value }
    }

    internal suspend fun searchResultExists(chatId: String, messageId: String): Boolean {
        if (chatId != currentChatId.value) return false
        val result = io.zer0.common.resultOf { groupChatRepository.readMessageInGroup(chatId, messageId) }
            .onError { _, error -> Logger.w(TAG, "群聊搜索结果校验失败", error) }
            .getOrNull()
        return result != null && chatId == currentChatId.value
    }

    internal suspend fun updateAssistantModel(chatId: String, assistantId: String, route: ModelReference?): Boolean =
        modifyGroup(chatId, false) { generation ->
            if (currentChatId.value != chatId) return@modifyGroup false
            if (route != null) {
                val provider = settings.getProviderById(route.providerId) ?: return@modifyGroup false
                if (provider.groupChatModels().none { it.id == route.modelId }) return@modifyGroup false
            }
            groupChatRepository.setMemberModel(chatId, assistantId, route, generation)
        }

    internal suspend fun deleteMessages(chatId: String, ids: Set<String>): Boolean = modifyGroup(chatId, false) { generation ->
        if (currentChatId.value != chatId || !groupChatRepository.deleteMessages(chatId, ids, generation)) {
            return@modifyGroup false
        }
        _state.update { state ->
            if (state.historyChatId == chatId) {
                state.copy(
                    currentMessages = state.currentMessages.filterNot { it.id in ids },
                    selectedMessageIds = state.selectedMessageIds - ids,
                )
            } else {
                state
            }
        }
        true
    }

    // ══════════════════════════════════════════════════════════════════
    // v1.x: 多选模式(长按菜单"选择"进入,支持批量删除)
    // ══════════════════════════════════════════════════════════════════

    /** 进入多选模式并选中当前消息。 */
    fun startSelection(messageId: String) {
        _state.update { it.copy(selectedMessageIds = setOf(messageId)) }
    }

    /** 切换单条消息选中状态。 */
    fun toggleMessageSelection(messageId: String) {
        _state.update { state ->
            val current = state.selectedMessageIds
            if (current.isEmpty()) {
                // 未在多选模式时点击视为进入并选中
                state.copy(selectedMessageIds = setOf(messageId))
            } else {
                val next = if (messageId in current) current - messageId else current + messageId
                state.copy(selectedMessageIds = next)
            }
        }
    }

    private val _messageJump = MutableStateFlow<GroupMessageJump?>(null)
    internal val messageJump = _messageJump.asStateFlow()
    private var jumpSequence = 0L

    fun jumpToMessage(messageId: String) {
        val jump = GroupMessageJump(messageId, ++jumpSequence)
        _messageJump.value = jump
        viewModelScope.launch {
            delay(3000)
            if (_messageJump.value == jump) _messageJump.value = null
        }
    }

    internal fun cancelMessageJump(chatId: String) {
        if (currentChatId.value == chatId) _messageJump.value = null
    }

    /** 全选界面当前呈现的已加载消息。 */
    fun selectVisibleMessages(messageIds: Collection<String>) {
        val visibleIds = messageIds.toSet()
        val chatId = currentChatId.value
        _state.update { state ->
            val selected = state.currentMessages
                .filter { it.chatId == chatId && it.id in visibleIds }
                .mapTo(mutableSetOf(), GroupChatMessageEntity::id)
            state.copy(selectedMessageIds = selected)
        }
    }

    /** 退出多选模式。 */
    fun clearSelection() {
        _state.update { it.copy(selectedMessageIds = emptySet()) }
    }

    internal suspend fun setPinned(chatId: String, pinned: Boolean): Boolean = modifyGroup(chatId, false) { generation ->
        groupChatRepository.setPinned(chatId, pinned, generation)
    }

    internal suspend fun setArchived(chatId: String, archived: Boolean): GroupArchiveResult =
        modifyGroup(chatId, GroupArchiveResult.FAILED) { generation ->
            groupChatRepository.setArchived(chatId, archived, generation)
        }

    /**
     * v2.x: 创建写作团队快速模板群聊。
     * 使用写作团队模板的团队成员，自动创建群聊并关联写作团队。
     */
    fun createWritingGroupChat() {
        viewModelScope.launch {
            try {
                val config = settings.multiAgentConfigCache
                val writingTeam = config.teams.find { it.name == appContext.getString(R.string.settings_multi_agent_writing_team_name) }
                if (writingTeam != null && writingTeam.memberIds.isNotEmpty()) {
                    val chatId = groupChatRepository.createChat(
                        name = appContext.getString(R.string.settings_multi_agent_writing_team_name),
                        memberIds = writingTeam.memberIds,
                        teamId = writingTeam.id,
                    )
                    // 打开创建的群聊
                    selectChat(chatId)
                }
            } catch (e: Exception) {
                Logger.e(TAG, "创建写作群聊失败", e)
                _state.update {
                    it.copy(
                        errorMessage = appContext.getString(
                            R.string.err_group_chat_action_failed,
                            appContext.getString(R.string.group_chat_action_create),
                            e.localizedMessage ?: e::class.simpleName ?: "",
                        ),
                    )
                }
            }
        }
    }

    /**
     * v1.97: 更新群聊信息(名称/描述/成员)。
     *
     * @param chatId 群聊 id
     * @param name 新名称(null 表示不改)
     * @param description 新描述(null 表示不改)
     * @param memberIds 新成员列表(null 表示不改)
     */
    internal suspend fun updateChat(
        chatId: String,
        name: String,
        memberIds: List<String>,
        discussionMode: String,
        autoMaxRounds: Int,
        hostId: String?,
        replyLengthMode: String,
        observerIds: List<String>,
    ): Boolean = modifyGroup(chatId, false) { generation ->
        groupChatRepository.updateChat(
            chatId = chatId,
            name = name,
            memberIds = memberIds,
            discussionMode = discussionMode,
            autoMaxRounds = autoMaxRounds,
            hostId = hostId.orEmpty(),
            replyLengthMode = replyLengthMode,
            observerIds = observerIds,
            expectedWriteGeneration = generation,
        )
    }

    /**
     * 解析群聊成员 id 列表。
     */
    fun parseMemberIds(chat: GroupChatEntity): List<String> = groupChatRepository.parseMemberIds(chat)

    internal fun observeAssistantReactions(chatId: String) = groupChatRepository.observeAssistantReactions(chatId)

    /** v2.x: 解析群聊观察者成员 id 列表(编辑对话框预选用)。 */
    fun parseObserverIds(chat: GroupChatEntity): List<String> = groupChatRepository.parseObserverIds(chat)

    /**
     * v2.x: 解析群聊的共享文档列表(供 UI 渲染)。
     */
    fun parseSharedDocs(chat: GroupChatEntity): List<io.zer0.muse.data.groupchat.GroupSharedDoc> = groupChatRepository.parseSharedDocs(chat)

    /**
     * v2.x: 解析群聊成员的专属上下文 Map(供 UI 渲染)。
     */
    fun parseMemberPrivateContext(chat: GroupChatEntity): Map<String, String> = groupChatRepository.parseMemberPrivateContext(chat)

    internal fun parseMemberIds(entry: GroupChatListEntry): List<String> = groupChatRepository.parseMemberIds(entry.memberIdsJson)
}
