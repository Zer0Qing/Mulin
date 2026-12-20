package io.zer0.muse.ui.chat

import io.zer0.common.VerificationPrivacy
import io.zer0.muse.ui.common.chat.TaskInquiry
import io.zer0.muse.ui.common.chat.taskFeedback
import io.zer0.muse.data.chat.asDelegationReceipt

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.zer0.ai.ChatService
import io.zer0.ai.core.CallOutput
import io.zer0.ai.core.CallReceipt
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderError
import io.zer0.ai.core.ProviderException
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.reasoningReplayIdentity
import io.zer0.ai.core.UIMessage
import io.zer0.ai.core.inferFromMessage
import io.zer0.ai.image.ImageService
import io.zer0.common.AppDispatchers
import io.zer0.ai.core.ModelReference
import io.zer0.common.Logger
import io.zer0.muse.ui.agentbot.HandoffDraftMirror
import io.zer0.muse.ui.agentbot.HandoffSession
import io.zer0.muse.ui.agentbot.HandoffReturnSource
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.memory.summary.SessionSummaryManager
import io.zer0.memory.ticker.MemoryTicker
import io.zer0.muse.R
import io.zer0.muse.asr.ASRState
import io.zer0.muse.automation.core.AutonomousAccessibilityRuntime
import io.zer0.muse.automation.core.PersistentAutonomousAccessibilityRuntime
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.data.AutomationSettingsStore
import io.zer0.muse.data.MultiAgentConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.SpeechProviderResolver
import io.zer0.muse.data.artifact.ArtifactChecklist
import io.zer0.muse.data.artifact.ArtifactChecklistItem
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.artifact.ArtifactRepository
import io.zer0.muse.data.artifact.PresentationDeck
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.roleVoiceSettings
import io.zer0.muse.data.audit.AuditLogger
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.data.chat.ConversationTreeSnapshotStore
import io.zer0.muse.data.chat.rewrite.ConversationEventDraft
import io.zer0.muse.data.chat.rewrite.ConversationService
import io.zer0.muse.data.chat.rewrite.MessageCommit
import io.zer0.muse.data.lorebook.LorebookRepository
import io.zer0.muse.data.milestone.MilestoneChecker
import io.zer0.muse.data.promptinjection.PromptInjectionRepository
import io.zer0.muse.data.quickmsg.QuickMessageEntity
import io.zer0.muse.data.quickmsg.QuickMessageRepository
import io.zer0.muse.data.quickmsg.QuickMessagePins
import io.zer0.muse.data.quickmsg.isInQuickMessageScope
import io.zer0.muse.data.quickmsg.quickMessageUsesClipboard
import io.zer0.muse.data.quickmsg.withQuickMessagePins
import io.zer0.muse.data.session.SearchResult
import io.zer0.muse.data.session.MessageMarkers
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.FavoriteSourceLookup
import io.zer0.muse.data.session.FavoriteSourceOpenResult
import io.zer0.muse.data.session.ForwardMessageResult
import io.zer0.muse.data.session.MessageFavoriteChange
import io.zer0.muse.data.session.FavoriteAddress
import io.zer0.muse.data.session.MessageFavoriteResult
import io.zer0.muse.data.session.RetainedFavorite
import io.zer0.muse.data.session.hasRemovableTranscript
import io.zer0.muse.data.session.callReceiptRemovalVersionMatches
import io.zer0.muse.data.session.toHistoryMessage
import io.zer0.muse.data.session.toCardContent
import io.zer0.muse.data.session.withoutTranscript
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.data.withResolvedEndpoint
import io.zer0.muse.doc.DocumentParser
import io.zer0.muse.network.NetworkMonitor
import io.zer0.muse.notification.MuseNotificationManager
import io.zer0.muse.schedule.ChatGenerationManager
import io.zer0.muse.schedule.ChatGenerationService
import io.zer0.muse.schedule.UserActivityProfile
import io.zer0.muse.terminal.TerminalChatOrigin
import io.zer0.muse.terminal.TerminalChatTarget
import io.zer0.muse.tools.AgentRouter
import io.zer0.muse.tools.DelegationContextBuilder
import io.zer0.muse.tools.DelegationContract
import io.zer0.muse.tools.memberReceipts
import io.zer0.muse.tools.DenySource
import io.zer0.muse.tools.SessionPermissionMode
import io.zer0.muse.tools.SessionPermissionStore
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolApprovalScope
import io.zer0.muse.tools.ToolApprovalScopeFactory
import io.zer0.muse.tools.ToolApprovalState
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolPermissionResolver
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRiskLevel
import io.zer0.muse.transformer.CompressionDiagnostics
import io.zer0.muse.transformer.ContextCompressTransformer
import io.zer0.muse.transformer.ConversationMemoryInjectionTransformer
import io.zer0.muse.transformer.LorebookTransformer
import io.zer0.muse.transformer.PromptInjectionTransformer
import io.zer0.muse.transformer.TemplateTransformer
import io.zer0.muse.transformer.ThinkTagTransformer
import io.zer0.muse.transformer.TransformContext
import io.zer0.muse.transformer.TransformerPipeline
import io.zer0.muse.transformer.splitThinkTagsForStreaming
import io.zer0.muse.ui.common.ManualCompressionPhase
import io.zer0.muse.ui.common.chat.ReplyProcessExpansion
import io.zer0.muse.ui.assist.AssistDraftInput
import io.zer0.muse.ui.assist.AssistInbox
import io.zer0.muse.ui.assist.AssistTaskDraft
import io.zer0.muse.ui.assist.AssistTaskInsertResult
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.memory.SessionMemoryCache
import io.zer0.muse.ui.speech.PlaybackState
import io.zer0.muse.ui.speech.TtsManager
import io.zer0.muse.ui.speech.VoiceConversationOrigin
import io.zer0.muse.ui.speech.VoiceConversationState
import io.zer0.muse.ui.taskcard.AgentPlan
import io.zer0.ai.core.hasProviderCredentials
import io.zer0.muse.data.routing.UtilityModelBinding
import io.zer0.muse.ui.model.ChatModelApplyResult
import io.zer0.muse.ui.model.ChatModelScope
import io.zer0.muse.ui.model.ModelPickerHistoryStore
import io.zer0.muse.ui.model.affectsSession
import io.zer0.muse.ui.model.selectableChatModel
import io.zer0.muse.ui.onboarding.FirstChatModelSetup
import io.zer0.muse.ui.onboarding.FirstChatModelStatus
import io.zer0.muse.ui.onboarding.resolveFirstChatModelSetup
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.util.ErrorMessages
import io.zer0.muse.util.retryOnNetworkError
import io.zer0.muse.web.WebSearchConfig
import io.zer0.muse.web.WebSearchService
import io.zer0.muse.tools.DeferredResultStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.uuid.Uuid

/**
 * v0.49: 聊天错误信息(支持多错误并存)。
 *
 * @param id 错误唯一 id(用于 dismiss)
 * @param type 错误类型
 * @param message 错误消息
 * @param timestamp 发生时间
 * @param isRecoverable 是否可恢复(如网络错误可重试,API key 错误需用户处理)
 */
data class ChatError(
    val id: String = java.util.UUID.randomUUID().toString(),
    val type: ChatErrorType,
    val message: String,
    val timestamp: Long = System.currentTimeMillis(),
    val isRecoverable: Boolean = true,
    val mcpServerId: String? = null,
    val retryTarget: ChatRetryTarget? = null,
    val showMessageAsSummary: Boolean = false,
)

/** v0.49: 错误类型枚举,用于分类展示与处理策略。 */
enum class ChatErrorType {
    NETWORK, // 网络错误
    API_KEY, // API key 无效
    RateLimit, // 限流
    MODEL_ERROR, // 模型返回错误
    TOOL_ERROR, // 工具执行错误
    MCP_UNAVAILABLE,
    UNKNOWN, // 未知错误
}

/**
 * 聊天页状态。
 *
 * # v1.0.20: 字段分组说明(渐进式拆分,控制风险)
 *
 * 当前 [ChatUiState] 含数十个字段,任一变化都触发 state 新值,引发意外重组。
 * 完整拆分(把字段挪到子状态 data class)改动面极大,所有访问点都要改,风险高。
 * 故采用渐进式:保持顶层结构不变,按变化频率分组注释,UI 层用 derivedStateOf 收窄重组范围。
 *
 * ## 高频变化字段(UI 重组敏感,建议用 derivedStateOf 包裹读取)
 *  - [input]:用户每次按键都变化
 *  - [isStreaming]:流式开始/结束变化
 *  - [isWaitingFirstToken]:首 token 到达前后变化
 *  - [visionProgress]:视觉分析每完成一张图变化
 *  - [isOcrProcessing] / [toolProgressMessage]:短暂等待阶段变化
 *  - [isSpeaking] / [speakingMessageId]:TTS 朗读状态变化
 *  - [asrState]:ASR 流式状态变化
 *  - [messages]:流式过程中每个 delta 都更新(已被 StreamController 节流)
 *
 * ## 低频变化字段(配置/会话/列表等,重组影响小)
 *  - [sessions] / [archivedSessions] / [folders]:会话列表变化
 *  - [assistants] / [currentAssistant]:助手配置变化
 *  - [providers] / [activeProviderId] / [selectedModelId]:Provider 配置变化
 *  - [chatPreferences] / [mediaConfig] / [webSearchConfig]:设置变化
 *  - [favoriteMessages] / [quickMessages]:列表数据变化
 *
 * ## 派生/瞬态字段(由其他字段推导,不直接驱动重组)
 *  - [isConfigured]:由 providers 派生
 *  - [error]:由 errors.firstOrNull() 派生
 *  - [toast]:一次性 Toast,UI 消费后清空
 *
 * 后续完整拆分路线图(本次不做,标注 TODO):
 *  - TODO(state-split): 把高频字段抽到 `ChatUIState`(input/isStreaming/isWaitingFirstToken/visionProgress)
 *  - TODO(state-split): 把工具相关抽到 `ToolsState`(toolCallHistory/pendingToolApprovals/taskCards)
 *  - TODO(state-split): 把 Agent 相关抽到 `ChatAgentState`(isAgentMode/agentSessionId/delegationChain)
 *
 * @param messages 完整消息列表(含占位的 assistant 流式消息)
 * @param input 当前输入框文本
 * @param isStreaming 是否正在流式输出
 * @param errors v0.49: 错误信息列表(支持多错误并存),空表示无错误
 * @param isConfigured 是否已配置 Provider(决定显示"去设置"引导)
 * @param currentSessionId 当前会话 id(null 表示未初始化)
 * @param sessions 全部会话列表(侧栏用,按 updatedAt 降序)
 * @param isDrawerOpen 侧栏是否展开
 * @param searchQuery 搜索框文本
 * @param searchResults 搜索结果列表(空列表表示无搜索或无结果)
 * @param isSearching 是否正在搜索
 * @param isDrawMode 绘图模式(P5-G):开启后 send 调用 ImageService 而非 ChatService
 * @param isGeneratingImage 是否正在生成图片(P5-G)
 * @param isTranslating 是否正在翻译(P5-F)
 * @param translatingMessageId 正在翻译的消息 id(null 表示无)
 * @param assistants 全部 Assistant 列表(Phase 8.2 侧栏选择器用)
 * @param currentAssistant 当前会话绑定的 Assistant(Phase 8.2,影响 systemPrompt/模型/工具/记忆)
 * @param favoriteMessages 跨会话收藏的消息列表(Phase 8.3,收藏面板用)
 */

/**
 * F-10: 流式生成阶段状态机(单一状态源)。
 *
 *  - [IDLE]: 无生成;
 *  - [CONNECTING]: 已发送,等待首个 token;
 *  - [STREAMING]: 正文流式输出中;
 *  - [TOOLING]: 工具调用执行阶段;
 *  - [INTERRUPTED]: 被用户停止/会话切换中断,内容保留;
 *  - [FINISHED]: 正常完成;
 *  - [FAILED]: 出错终止。
 *
 * UI/通知/统计统一从 [ChatStreamState.phase] 派生, 不各自判断分散布尔。
 */
enum class ChatStreamPhase { IDLE, CONNECTING, STREAMING, TOOLING, INTERRUPTED, FINISHED, FAILED }

data class ChatStreamState(
    /** F-10: 生成阶段(单一状态源;isStreaming 等布尔保持兼容派生)。 */
    val phase: ChatStreamPhase = ChatStreamPhase.IDLE,
    val failedEditedQuestionId: Uuid? = null,
    val isStreaming: Boolean = false,
    /**
     * v1.0.3: 流式启动后是否仍在等待首个 token(含 ContentDelta / ReasoningDelta)。
     *
     * - true: 处于"思考中"阶段,UI 显示 ThinkingBubble 骨架屏 + "思考中"文字
     * - false: 已收到首 token,进入"正在写"阶段,UI 显示 StreamingCursor 光标 + 流式文本
     *
     * 与 [isStreaming] 的关系:
     *  - 发送时:isStreaming=true, isWaitingFirstToken=true
     *  - 首 token 到达:isStreaming=true, isWaitingFirstToken=false
     *  - 流式结束/出错/停止:isStreaming=false, isWaitingFirstToken=false
     *
     * 区分两阶段的好处:
     *  1. 首 token 到达后立即让 ThinkingBubble 消失,避免"loading → 突然大量文字"的视觉断层
     *  2. UI 可以分别给两阶段不同的视觉反馈(骨架屏 vs 流式光标)
     *  3. reasoning-only 阶段(模型只输出思考链,content 仍空)不会被误判为"还在等待"
     */
    val isWaitingFirstToken: Boolean = false,
    /** 当前是否处于思考流式阶段（首个 ReasoningDelta 至首个正文/工具调用/结束）。 */
    val isThinkingActive: Boolean = false,
    /** 当前思考阶段开始时间戳（epoch ms），用于实时秒表。 */
    val reasoningStartedAtMs: Long? = null,
    /** 本轮已冻结的思考阶段耗时（ms），在正文或工具调用到来时锁定。 */
    val reasoningDurationMs: Long? = null,
    val replyElapsedOriginMs: Long? = null,
    val replyProcessOwnerId: Uuid? = null,
    val replyProcessGenerationId: String? = null,
    /**
     * v1.0.4: 视觉辅助分析进度(null=未在分析)。
     *
     * 当纯文本模型需要通过视觉辅助分析图片时,UI 可据此显示"正在分析图片 2/4…"。
     * 与 [isWaitingFirstToken] 配合:视觉分析期间 ThinkingBubble 显示视觉进度文字。
     */
    val visionProgress: io.zer0.muse.vision.VisionProgress? = null,
    /**
     * v1.138: 已视觉辅助处理过的用户消息 ID 集合。
     *
     * 当主模型不支持视觉、通过 VisionBridge 分析图片后,将用户消息 ID 加入此集合。
     * UI 层据此在图片下方显示"辅助视觉 · 已分析"标签,让用户知道图片经过了视觉辅助处理。
     */
    val visionAssistedMessageIds: Set<String> = emptySet(),
    /**
     * v1.0.4 (P0): OCR 识别进度标志。
     *
     * 用户从相册选图并以 OCR 模式识别文字时,识别期间(1-3s)设置 true,
     * ThinkingBubble 显示"正在识别图片文字…"。
     */
    val isOcrProcessing: Boolean = false,
    /**
     * v1.0.4 (P0): 工具调用恢复时的进度文本(断点续传路径用)。
     *
     * 当用户进入有未完成工具调用的会话并点击恢复时,ThinkingBubble 显示此文本。
     * 流式工具调用路径已通过 TaskCard 显示进度,无需此字段。
     */
    val toolProgressMessage: String? = null,
    /**
     * 断点续传:当前会话未完成的工具调用数量。
     *
     * 大于 0 时 ChatScreen 顶部展示恢复 Banner(恢复执行 / 丢弃)。
     * 由 [ChatViewModel.switchSession] / [ChatViewModel.resumePendingToolCalls] /
     * [ChatViewModel.discardPendingToolCalls] 维护。
     */
    val pendingToolCallCount: Int = 0,
    val toolRecovery: List<ChatToolRecoverySummary> = emptyList(),
)

data class ChatToolsState(
    val isCompressing: Boolean = false,
    val compressionPhase: ManualCompressionPhase = ManualCompressionPhase.IDLE,
    val taskCards: Map<String, io.zer0.muse.ui.taskcard.TaskCardData> = emptyMap(),
    val toolCallHistory: List<ToolCallRecord> = emptyList(),
    val pendingToolApprovals: List<PendingToolApproval> = emptyList(),
    val resolvedToolApprovals: List<ResolvedToolApproval> = emptyList(),
)

private val pendingMessageOrder = java.util.concurrent.atomic.AtomicLong()

internal fun reservePendingQueueOrder(order: Long) {
    pendingMessageOrder.accumulateAndGet(order, ::maxOf)
}

/** v1.205 B2: 待发送队列条目(入队时快照文本与图片,单独发送时恢复)。 */
data class PendingMessage(
    val text: String,
    val images: List<String> = emptyList(),
    /**
     * 入队时所在的会话 id。
     *
     * 插话通道靠它判定「这条排队消息属于哪一段对话」:取走一条属于别的会话的消息,
     * 就是在那段对话里塞进用户没说过的话,而它会成为模型后续推理的依据。
     * null 表示入队时拿不到会话(旧数据/无会话),按最保守方式处理 —— 不参与插话。
     */
    val sessionId: String? = null,
    val replySource: UIMessage? = null,
    val replyOverride: String? = null,
    val documents: List<PendingDocument> = emptyList(),
    val id: Uuid = Uuid.random(),
    val autoSteer: Boolean = true,
    val storageGeneration: Long = ProcessWriteGate.generation,
    internal val queueOrder: Long = pendingMessageOrder.incrementAndGet(),
) {
    internal val hasContent: Boolean get() = text.isNotBlank() || images.isNotEmpty() || documents.isNotEmpty()
    internal fun outgoingText(): String = composeReplyText(replySource, replyOverride, buildSendText(text, documents.map { it.content }))
}

/**
 * 从待发送队列里挑出可以作为插话注入下一轮的条目。
 *
 * 只认「本轮会话 + 纯文本」的条目:
 *  - [PendingMessage.sessionId] 与本轮会话不一致 → 属于别的会话,取走就是跨会话污染;
 *  - [PendingMessage.sessionId] 为 null(旧数据/入队时无会话) → 无法确认归属,留在队列里走原有发送路径;
 *  - 带图片 → 要过发送管道的媒体落盘与挂载链路,这里二次实现会丢附件。
 *
 * 宁可漏取:漏取的后果是消息晚一步发出,错取的后果是对话里出现用户没说过的话。
 */
internal fun selectSteeringMessages(queue: List<PendingMessage>, sessionId: String): List<PendingMessage> =
    queue.filter {
        it.sessionId == sessionId && it.storageGeneration == ProcessWriteGate.generation && it.autoSteer &&
            it.images.isEmpty() && it.documents.isEmpty() && it.text.isNotBlank()
    }

data class ChatInputState(
    val input: String = "",
    /** Phase 8.6: 待发送的本地图片 base64 列表(无 data: 前缀)。 */
    val pendingImages: List<String> = emptyList(),
    /** v1.136 T10: 待发送的文档列表(已解析为纯文本,发送时合并到消息内容)。 */
    val pendingDocuments: List<io.zer0.muse.ui.chat.PendingDocument> = emptyList(),
    /** v1.91: ASR 状态机(流式模式)。 */
    val asrState: ASRState = ASRState(),
    /** 引用回复:当前正在回复的目标消息(仅 UI 层,发送后清空)。 */
    val replyingTo: UIMessage? = null,
    /** v1.57: 引用回复的自定义引用文本(用户可在引用卡片编辑裁剪,null 时用 replyingTo.content)。 */
    val replyQuoteOverride: String? = null,
    /**
     * v1.0.47 P5: 输入历史(本会话内已发送的消息文本,用于输入框上箭头回调)。
     *
     * 最近 N 条(默认 50),上箭头按时间倒序遍历,下箭头正向遍历。
     * 仅存内存,不持久化(会话结束清空)。
     */
    val inputHistory: List<String> = emptyList(),
    /** v1.0.47 P5: 输入历史导航索引(null=不在历史导航中,0=最近一条)。 */
    val inputHistoryIndex: Int? = null,
    val inputHistoryDraft: String? = null,
    /** 功能2: 当前输入是否为从 DataStore 恢复的草稿。 */
    val hasDraft: Boolean = false,
    /** v1.205 B2: 待发送消息队列(生成期间排队,逐条预览/编辑/删除/单独发送)。 */
    val sendQueue: List<PendingMessage> = emptyList(),
)

data class ChatSessionState(
    val currentSessionId: String? = null,
    val sessions: List<SessionEntity> = emptyList(),
    /** v1.72: 会话列表首次加载标志(避免闪空状态,DB 首次 emit 前显示 loading) */
    val isSessionsLoading: Boolean = true,
    /** v1.0.62: 会话列表加载失败信息(null=正常)。 */
    val sessionsError: String? = null,
    /** v0.45: 已归档会话列表(归档 FilterCard 用)。 */
    val archivedSessions: List<SessionEntity> = emptyList(),
    val isArchivedSessionsLoading: Boolean = true,
    /** ST-01: 归档会话列表加载失败信息(null=正常)。 */
    val archivedSessionsError: String? = null,
    /** Phase 9.1 (M13): 全部文件夹(Drawer 按 folderId 分组渲染会话)。 */
    val folders: List<io.zer0.muse.data.session.FolderEntity> = emptyList(),
)

data class ChatAgentState(
    /** v1.28: 是否为 Agent Tab 模式(决定 send 用 agentSessionId 还是 currentSessionId)。 */
    val isAgentMode: Boolean = false,
    /** v1.28: Agent Tab 专用会话 id(独立于任务的 currentSessionId)。 */
    val agentSessionId: String? = null,
    val assistants: List<AssistantEntity> = emptyList(),
    /** v1.72: 助手列表首次加载标志(避免闪空状态) */
    val isAssistantsLoading: Boolean = true,
    val currentAssistant: AssistantEntity? = null,
    /** v1.201: 委派链路根节点(空列表表示无委派)。 */
    val delegationChain: List<io.zer0.muse.tools.DelegationChainTracker.ChainNode> = emptyList(),
    /** v1.201: 当前活跃的委派暂停请求(null 表示无待确认)。 */
    val activePauseRequest: io.zer0.muse.tools.DelegationPauseManager.PauseRequest? = null,
    /** v1.202: 当前会话活跃的后台子 agent 线程(SubagentTaskListCard 渲染用,空列表表示无)。 */
    val activeSubagentThreads: List<io.zer0.muse.data.subagent.SubagentThreadStore.ThreadEntry> = emptyList(),
    /** v1.202: 当前会话待处理(PENDING)的后台子 agent 任务(SubagentTaskListCard 渲染用)。 */
    val pendingSubagentTasks: List<io.zer0.muse.tools.DeferredResultStore.DeferredTask> = emptyList(),
    // ── P6: Agent Mode 增强 ──────────────────────────────────────────
    /** v1.0.47 P6-2: 当前模型是否为弱工具调用模型(Agent Mode 下显示降级提示)。 */
    val isWeakToolModel: Boolean = false,
    /** v1.0.47 P6-2: 弱工具模型降级提示文案(null = 非弱工具模型,不显示)。 */
    val weakToolHint: String? = null,
    /** v1.0.47 P6-3: 会话锁定(Agent Mode ON 时锁定,禁止切换助手/清空消息)。 */
    val isSessionLocked: Boolean = false,
    /** v1.0.47 P6-4: Agent Mode 提示卡片文案(null = 不显示卡片)。 */
    val agentModeHint: String? = null,
)

/**
 * 聊天页 UI 状态。
 *
 * ⚠️ [asrConfig] 可能已被供应商配置覆盖:开启「跟随供应商配置」时,baseUrl / apiKey / model
 * 来自 [io.zer0.muse.data.SpeechProviderResolver] 的解析结果(见本类订阅 combine 的收集块)。
 * **禁止把它直接传给 `saveAsrConfig` 落盘**;落盘必须取 `settings.asrConfigFlow` 的原始值。
 */
class ChatUiState(
    val streamState: ChatStreamState = ChatStreamState(),
    val inputState: ChatInputState = ChatInputState(),
    val sessionState: ChatSessionState = ChatSessionState(),
    val agentState: ChatAgentState = ChatAgentState(),
    val toolsState: ChatToolsState = ChatToolsState(),
    /** B7-01: 消息多选模式。 */
    val selectionMode: Boolean = false,
    /** B7-01: 已选消息 id 集合。 */
    val selectedMessageIds: Set<String> = emptySet(),
    /** v1.137 B2: 会话切换中标志 — true 时 UI 保持上一帧消息(不显示空列表),消除切换闪烁。 */
    val isSwitchingSession: Boolean = false,
    val errors: List<ChatError> = emptyList(),
    val isConfigured: Boolean = false,
    /** 是否正在拉取上游模型列表(底部模型切换面板用)。 */
    val isFetchingModels: Boolean = false,
    /** 拉取上游模型错误信息。 */
    val fetchModelsError: String? = null,
    /**
     * v1.93+: 本次 switchSession 是否命中内存 LRU 缓存(调试用)。
     *
     * - true: 命中 [SessionMemoryCache],跳过了 DB 查询,直接复用内存消息快照
     * - false: 未命中(或后台正在生成需走 DB),从 DB 分页加载
     *
     * 仅用于性能追踪与调试,不影响业务逻辑。
     */
    val memoryCacheHit: Boolean = false,
    val isDrawerOpen: Boolean = false,
    val searchQuery: String = "",
    val searchResults: List<SearchResult> = emptyList(),
    val isSearching: Boolean = false,
    /**
     * v2.x: 搜索页 Tab 当前选中索引(0=会话, 1=消息内容)。
     *
     * Tab=0 沿用原有"会话标题/预览匹配 + 设置项匹配"逻辑(展示 [searchResults] + matchedSessions);
     * Tab=1 展示 [messageResults](消息内容搜索,FTS4 snippet + 点击跳转传 messageId)。
     * U-19: 默认进入消息内容 Tab(全文搜索会话+消息),会话 Tab 仍可手动切换。
     */
    val searchTab: Int = 1,
    /** v2.x: 消息内容搜索结果(仅在 searchTab=1 时展示,由 FTS4 + snippet 生成)。 */
    val messageResults: List<SearchResult> = emptyList(),
    /** v2.x: 是否正在执行消息内容搜索(独立于 [isSearching],避免两个 Tab 互相干扰)。 */
    val isSearchingMessages: Boolean = false,
    /** v1.0.62: 搜索失败信息(null=正常),会话/消息内容 Tab 共用。 */
    val searchError: String? = null,
    val messageSearchError: String? = null,
    /**
     * v2.x: 从搜索结果点击消息跳转时,目标消息 id。
     *
     * ChatScreen 进入会话后会读取此字段滚动到该消息并触发高亮,完成后由
     * [ChatViewModel.consumeTargetMessage] 清空(避免重复触发)。
     */
    val targetMessageId: String? = null,
    /**
     * v2.x: 搜索高亮关键词(从搜索结果跳转时携带,用于 MessageBubble 内文本高亮)。
     *
     * 仅当 [highlightedMessageId] 非空时有效;高亮结束后清空。
     */
    val searchHighlightQuery: String? = null,
    /**
     * v2.x: 当前正在短暂高亮的消息 id(从搜索结果跳转滚动定位后设置,几秒后清空)。
     *
     * ChatScreen 据此为对应 MessageBubble 传 highlightText,实现"进入会话高亮目标消息"。
     */
    val highlightedMessageId: String? = null,
    val isDrawMode: Boolean = false,
    /** v0.34: 当前绘图参数(可临时覆盖设置中的默认值)。 */
    val imageGenParams: io.zer0.ai.image.ImageGenParams = io.zer0.ai.image.ImageGenParams(),
    val isGeneratingImage: Boolean = false,
    /**
     * v1.0.4 (P1): 视频生成中标志。
     *
     * LLM 调用 generate_video 工具时设为 true,完成/失败/取消时设为 false。
     * ChatScreen 显示 VideoGenerationPlaceholder 占位卡片,与 ImageGenerationPlaceholder 对称。
     * 注:execGenerateVideo 还会通过 updateAssistant(content="正在生成视频...") 在助手消息气泡
     * 内同步进度,本字段是补充占位卡片反馈,不是替代。
     */
    val isGeneratingVideo: Boolean = false,
    val isGeneratingVoice: Boolean = false,
    val synthesizingVoiceMessageIds: Set<Uuid> = emptySet(),
    val isTranslating: Boolean = false,
    val translatingMessageId: Uuid? = null,
    val favoriteMessages: List<UIMessage> = emptyList(),
    val staleFavoriteIds: Set<Uuid> = emptySet(),
    val favoriteStorageIds: Map<String, FavoriteAddress> = emptyMap(),
    /** v1.77: 收藏列表首次加载标志(避免闪空状态) */
    val isFavoritesLoading: Boolean = true,
    /** ST-01: 收藏列表加载失败信息(null=正常)。 */
    val favoritesError: String? = null,
    /**
     * v1.104 U7: 已命名的收藏分组标签列表(去重升序,不含 NULL 未分组)。
     *
     * 从同一份收藏快照生成分组，筛选项与列表保持一致。
     */
    val favoriteTags: List<String> = emptyList(),
    val favoriteTagFilter: FavoriteTagFilter = FavoriteTagFilter.All,
    /** Phase 8.4: 是否启用联网搜索(InputBar 上的开关,运行时切换)。 */
    val webSearchEnabled: Boolean = false,
    /**
     * v0.45: 当前上下文 token 占用估算(含 system prompt + 全部消息文本)。
     *
     * 由 [ChatViewModel.updateContextTokenCount] 实时更新,UI 据此渲染占用圆环。
     * 流式过程中每 50 字符更新一次(避免过于频繁),非流式时立即更新。
     */
    val contextTokenCount: Int = 0,
    /**
     * v0.45: 当前模型的上下文窗口大小(token 数)。
     *
     * 0 表示未知(模型未声明 contextWindow),UI 不显示占用圆环。
     * 切换会话 / 选择模型时由 [ChatViewModel.refreshContextMaxTokens] 刷新。
     */
    val contextMaxTokens: Int = 0,
    /**
     * v2.x: 上下文检查点的边界消息 id（null = 本会话还没有检查点）。
     *
     * 界面据此在对话流里画一条"上下文已压缩"分隔线，并把该消息及更早的老消息默认收起。
     * 这是**仅界面**的展示锚点：发给模型的历史由 [io.zer0.muse.transformer.ContextCheckpointMerge]
     * 在组装阶段过滤，两者不共用同一份数据，避免互相污染。
     */
    val contextCheckpointBoundaryId: String? = null,
    /** v2.x: 累计并入摘要的消息条数（0 = 未知/旧检查点，分隔线不显示条数）。 */
    val contextCheckpointTotalCovered: Int = 0,
    /**
     * v1.0.47: Token 估算开关(默认关闭)。
     *
     * 用户开启后，输入区可打开上下文估算，助手回复下方显示本条回复的用量。
     */
    val tokenEstimateEnabled: Boolean = false,
    /** v1.0.47 P5-2: 长文本粘贴转文件开关(默认开启)。 */
    val pasteAsFileEnabled: Boolean = true,
    /** v1.0.47 P5-2: 长文本粘贴转文件阈值(字符数)。 */
    val pasteAsFileThreshold: Int = 2000,
    // v0.45: 是否正在执行"更新记忆并压缩"。
    // 手动压缩按钮点击后置 true,完成后置 false。UI 据此显示转圈 + 禁用按钮。
    /** v0.39: 深度思考开关(聊天时临时启用 HIGH 推理,覆盖助手默认 reasoningLevel)。 */
    val deepThinkingEnabled: Boolean = false,
    /**
     * v1.0.47 P5-6: 深度思考级别(仅在 [deepThinkingEnabled]=true 时生效)。
     *
     * 默认 HIGH(向后兼容 v0.39 行为)。用户可点击输入栏级别胶囊在
     * LOW → MEDIUM → HIGH → XHIGH 之间循环。
     * 不支持推理的模型在 [ChatStreamCoordinator] 内自动降级为 AUTO,不会报错。
     */
    val deepThinkingLevel: ReasoningLevel = ReasoningLevel.HIGH,
    val reasoningSelections: Map<String, ReasoningLevel> = emptyMap(),
    /** Phase 8.4: Web 搜索配置(用于 Settings 页编辑)。 */
    val webSearchConfig: WebSearchConfig = WebSearchConfig(),
    /** Phase 8.5: 当前会话绑定的快捷消息列表(InputBar 上方 chip 行用)。 */
    val quickMessages: List<QuickMessageEntity> = emptyList(),
    /** v1.58: Prompt 模板列表(预置场景提示词,从 plus 菜单进入模板库选择)。 */
    val promptTemplates: List<io.zer0.muse.data.prompttemplate.PromptTemplate> = emptyList(),
    /** Phase 8.7: TTS 是否正在朗读(用于 InputBar 禁用/MessageBubble 高亮)。 */
    val isSpeaking: Boolean = false,
    /** Phase 8.7: 正在朗读的消息 id(null 表示无)。 */
    val speakingMessageId: Uuid? = null,
    // Phase 8.8: 任务卡映射(assistant 消息 id → TaskCardData),工具调用计划展示。
    /** v1.55: Agent 工作流计划映射(planId → AgentPlan),结构化任务规划展示。 */
    val agentPlans: Map<String, io.zer0.muse.ui.taskcard.AgentPlan> = emptyMap(),
    /** Phase 9.3 (M2): ASR 配置(provider/apiKey/model)。 */
    val asrConfig: io.zer0.muse.asr.AsrConfig = io.zer0.muse.asr.AsrConfig(),
    /** 阶段 5: 全部已配置 Provider(底部模型切换面板用)。 */
    val providers: List<io.zer0.ai.core.ProviderConfig> = emptyList(),
    /** 阶段 5: 当前激活 Provider id。 */
    val activeProviderId: String? = null,
    /** 阶段 5: 当前选中模型 id(null 表示回退到激活 Provider 的首个模型)。 */
    val selectedModelId: String? = null,
    val defaultChatBinding: io.zer0.muse.data.routing.UtilityModelBinding? = null,
    /** v1.60-A: 工具模型 id(工具调用轮次使用,null 表示沿用主对话模型)。 */
    val toolModelId: String? = null,
    /** v0.31: 聊天行为偏好(从设置读取,UI 据此控制渲染与交互)。 */
    val chatPreferences: io.zer0.muse.data.ChatPreferences = io.zer0.muse.data.ChatPreferences(),
    /** v0.32: 分享模板(从设置读取,exportSessionAsMarkdown 据此过滤内容)。 */
    val shareTemplate: io.zer0.muse.data.ShareTemplateConfig = io.zer0.muse.data.ShareTemplateConfig(),
    /** v0.33: 媒体配置(从设置读取,录音/TTS 据此控制采样率/语速/音高/语言/输出方式)。 */
    val mediaConfig: io.zer0.muse.data.MediaConfig = io.zer0.muse.data.MediaConfig(),
    /**
     * v2.3: 流式结束后填充的本次回复性能摘要,UI 可以在 MessageBubble 底部显示。
     *
     * 格式:"模型:xxx | 耗时:xxms | TTFT:xxms | 速率:xx tok/s | 字符:xx | 工具调用:N | 轮次:N"。
     * 仅 debugMode=true 时填充,否则为 null。每次 launchStream 启动时重置。
     */
    val debugInfo: ChatReplyDebugInfo? = null,
    /**
     * v0.51: 一次性 Toast 提示(模型切换等场景)。
     *
     * 用 Toast 而非 Snackbar:Snackbar 通道已被 [errors] 占用,模型切换提示不应被错误
     * 消息挤掉,所以走独立 Toast 通道。UI 用 LaunchedEffect 观察本字段,非空时弹 Toast
     * 并立即调 [ChatViewModel.clearToast] 清空(避免重组时重复弹)。
     */
    val toast: String? = null,
    /** v1.25: 多 Agent 协作配置(团队列表与总开关)。 */
    val multiAgentConfig: MultiAgentConfig = MultiAgentConfig(),
    /** v1.43: 当前选中的产物卡片(用于 ArtifactViewerDialog 弹窗)。 */
    val selectedArtifact: io.zer0.muse.data.artifact.ArtifactEntity? = null,
    /** v1.45: 列表滚动位置缓存(切页/后台后恢复,避免回到顶端)。 */
    val listFirstVisibleItemIndex: Int = 0,
    val listFirstVisibleItemScrollOffset: Int = 0,
    /**
     * v2.2.1: Agent 页面(agent 模式)独立的滚动位置缓存。
     *
     * 普通会话维持"跟随最后一条消息";Agent 页面返回时恢复用户离开前停留的位置。
     * agentListFirstVisibleItemIndex < 0 表示"未记录",进入时回落到列表底部。
     */
    val agentListFirstVisibleItemIndex: Int = -1,
    val agentListFirstVisibleItemScrollOffset: Int = 0,
    /** v2.2.1: agent 滚动缓存归属的会话 id(会话变化时缓存失效,回落到列表底部)。 */
    val agentScrollOwnerSessionId: String? = null,
    /** v1.45: 消息级展开状态缓存(mood/reasoning 折叠状态不因切页丢失)。 */
    val messageExpandedStates: Map<String, MessageExpandedState> = emptyMap(),
    /** v1.53-A1: 是否还有更早的历史消息可加载(上滑加载更多用)。 */
    val hasMoreHistory: Boolean = false,
    /** v1.53-A1: 是否正在加载更多历史消息(防止重复触发)。 */
    val isLoadingMore: Boolean = false,
    /**
     * v1.53-A1: 最近一次"加载更多"插入的历史条数。
     *
     * UI 监听该字段变化(>0)后,通过 [listState.scrollToItem] 跳过新插入的条数,
     * 保持用户视觉位置不跳动(原来在顶部的消息现在在该 index),然后调
     * [ChatViewModel.clearHistoryLoadCount] 清空。
     */
    val lastHistoryLoadCount: Int = 0,
    // v1.94: 当前会话的工具调用记录(用于 InputBar 动态胶囊展示)。
    /** v2.3: 任务模型路由开关(开启后根据输入内容自动推荐模型)。 */
    val taskRoutingEnabled: Boolean = false,
    // 待审批的工具调用列表(ToolApprovalCard 用)。
    /** P3: 当前会话的工具权限模式(TRUSTED/ASK/STRICT),默认 ASK。 */
    val sessionPermissionMode: SessionPermissionMode = SessionPermissionMode.ASK,
    /**
     * v1.0.16: 本次应用开启期间批准全部工具调用(内存态,不持久化)。
     *
     * 用户在 ToolApprovalCard 勾选"本次开启期间批准全部工具"后置 true,
     * 之后所有工具调用直接 Auto 执行,不再弹审批卡片。
     * 应用冷启动后 ChatUiState 重建,自动回到 false。
     */
    val appRunAllowAllTools: Boolean = false,
    /**
     * F-4: /pin 置顶的消息文本(内存态,不持久化)。
     *
     * null = 未置顶。值为最后一条用户消息的正文,渲染为消息列表顶部的置顶横幅;
     * /pin 再次置顶同一条消息时清空(取消置顶)。切换会话后由 switchSession 清空。
     */
    val pinnedMessageContent: String? = null,
    val pinnedMessageId: Uuid? = null,
) {
    val isStreaming: Boolean get() = streamState.isStreaming
    val isWaitingFirstToken: Boolean get() = streamState.isWaitingFirstToken
    val visionProgress: io.zer0.muse.vision.VisionProgress? get() = streamState.visionProgress
    val visionAssistedMessageIds: Set<String> get() = streamState.visionAssistedMessageIds
    val isOcrProcessing: Boolean get() = streamState.isOcrProcessing
    val toolProgressMessage: String? get() = streamState.toolProgressMessage
    val pendingToolCallCount: Int get() = streamState.pendingToolCallCount
    val isCompressing: Boolean get() = toolsState.isCompressing
    val compressionPhase: ManualCompressionPhase get() = toolsState.compressionPhase
    val taskCards: Map<String, io.zer0.muse.ui.taskcard.TaskCardData> get() = toolsState.taskCards
    val toolCallHistory: List<ToolCallRecord> get() = toolsState.toolCallHistory
    val pendingToolApprovals: List<PendingToolApproval> get() = toolsState.pendingToolApprovals
    val resolvedToolApprovals: List<ResolvedToolApproval> get() = toolsState.resolvedToolApprovals
    val input: String get() = inputState.input
    val hasDraft: Boolean get() = inputState.hasDraft
    val inputHistory: List<String> get() = inputState.inputHistory
    val inputHistoryIndex: Int? get() = inputState.inputHistoryIndex
    val inputHistoryDraft: String? get() = inputState.inputHistoryDraft
    val pendingImages: List<String> get() = inputState.pendingImages
    val pendingDocuments: List<io.zer0.muse.ui.chat.PendingDocument> get() = inputState.pendingDocuments
    val replyingTo: UIMessage? get() = inputState.replyingTo
    val replyQuoteOverride: String? get() = inputState.replyQuoteOverride
    val asrState: ASRState get() = inputState.asrState
    val sendQueue: List<PendingMessage> get() = inputState.sendQueue
    val sessions: List<SessionEntity> get() = sessionState.sessions
    val currentSessionId: String? get() = sessionState.currentSessionId
    val archivedSessions: List<SessionEntity> get() = sessionState.archivedSessions
    val isArchivedSessionsLoading: Boolean get() = sessionState.isArchivedSessionsLoading
    val folders: List<io.zer0.muse.data.session.FolderEntity> get() = sessionState.folders
    val isSessionsLoading: Boolean get() = sessionState.isSessionsLoading
    val sessionsError: String? get() = sessionState.sessionsError
    val archivedSessionsError: String? get() = sessionState.archivedSessionsError
    val isAgentMode: Boolean get() = agentState.isAgentMode
    val agentSessionId: String? get() = agentState.agentSessionId
    val assistants: List<AssistantEntity> get() = agentState.assistants
    val isAssistantsLoading: Boolean get() = agentState.isAssistantsLoading
    val currentAssistant: AssistantEntity? get() = agentState.currentAssistant
    val delegationChain: List<io.zer0.muse.tools.DelegationChainTracker.ChainNode> get() = agentState.delegationChain
    val activePauseRequest: io.zer0.muse.tools.DelegationPauseManager.PauseRequest? get() = agentState.activePauseRequest
    val activeSubagentThreads: List<io.zer0.muse.data.subagent.SubagentThreadStore.ThreadEntry> get() = agentState.activeSubagentThreads
    val pendingSubagentTasks: List<io.zer0.muse.tools.DeferredResultStore.DeferredTask> get() = agentState.pendingSubagentTasks
    val isWeakToolModel: Boolean get() = agentState.isWeakToolModel
    val weakToolHint: String? get() = agentState.weakToolHint
    val isSessionLocked: Boolean get() = agentState.isSessionLocked
    val agentModeHint: String? get() = agentState.agentModeHint

    /** v0.49: 向后兼容 — 现有读 state.error 的地方取第一条错误消息。 */
    val error: String? get() = errors.firstOrNull()?.message

    fun copy(
        streamState: ChatStreamState = this.streamState,
        inputState: ChatInputState = this.inputState,
        sessionState: ChatSessionState = this.sessionState,
        agentState: ChatAgentState = this.agentState,
        toolsState: ChatToolsState = this.toolsState,
        isSwitchingSession: Boolean = this.isSwitchingSession,
        selectionMode: Boolean = this.selectionMode,
        selectedMessageIds: Set<String> = this.selectedMessageIds,
        errors: List<ChatError> = this.errors,
        isConfigured: Boolean = this.isConfigured,
        isFetchingModels: Boolean = this.isFetchingModels,
        fetchModelsError: String? = this.fetchModelsError,
        memoryCacheHit: Boolean = this.memoryCacheHit,
        isDrawerOpen: Boolean = this.isDrawerOpen,
        searchQuery: String = this.searchQuery,
        searchResults: List<SearchResult> = this.searchResults,
        isSearching: Boolean = this.isSearching,
        searchTab: Int = this.searchTab,
        messageResults: List<SearchResult> = this.messageResults,
        isSearchingMessages: Boolean = this.isSearchingMessages,
        searchError: String? = this.searchError,
        messageSearchError: String? = this.messageSearchError,
        targetMessageId: String? = this.targetMessageId,
        searchHighlightQuery: String? = this.searchHighlightQuery,
        highlightedMessageId: String? = this.highlightedMessageId,
        isDrawMode: Boolean = this.isDrawMode,
        imageGenParams: io.zer0.ai.image.ImageGenParams = this.imageGenParams,
        isGeneratingImage: Boolean = this.isGeneratingImage,
        isGeneratingVideo: Boolean = this.isGeneratingVideo,
        isGeneratingVoice: Boolean = this.isGeneratingVoice,
        synthesizingVoiceMessageIds: Set<Uuid> = this.synthesizingVoiceMessageIds,
        isTranslating: Boolean = this.isTranslating,
        translatingMessageId: Uuid? = this.translatingMessageId,
        favoriteMessages: List<UIMessage> = this.favoriteMessages,
        staleFavoriteIds: Set<Uuid> = this.staleFavoriteIds,
        favoriteStorageIds: Map<String, FavoriteAddress> = this.favoriteStorageIds,
        isFavoritesLoading: Boolean = this.isFavoritesLoading,
        favoritesError: String? = this.favoritesError,
        favoriteTags: List<String> = this.favoriteTags,
        favoriteTagFilter: FavoriteTagFilter = this.favoriteTagFilter,
        webSearchEnabled: Boolean = this.webSearchEnabled,
        contextTokenCount: Int = this.contextTokenCount,
        contextMaxTokens: Int = this.contextMaxTokens,
        contextCheckpointBoundaryId: String? = this.contextCheckpointBoundaryId,
        contextCheckpointTotalCovered: Int = this.contextCheckpointTotalCovered,
        tokenEstimateEnabled: Boolean = this.tokenEstimateEnabled,
        pasteAsFileEnabled: Boolean = this.pasteAsFileEnabled,
        pasteAsFileThreshold: Int = this.pasteAsFileThreshold,
        deepThinkingEnabled: Boolean = this.deepThinkingEnabled,
        deepThinkingLevel: ReasoningLevel = this.deepThinkingLevel,
        reasoningSelections: Map<String, ReasoningLevel> = this.reasoningSelections,
        webSearchConfig: WebSearchConfig = this.webSearchConfig,
        quickMessages: List<QuickMessageEntity> = this.quickMessages,
        promptTemplates: List<io.zer0.muse.data.prompttemplate.PromptTemplate> = this.promptTemplates,
        isSpeaking: Boolean = this.isSpeaking,
        speakingMessageId: Uuid? = this.speakingMessageId,
        taskCards: Map<String, io.zer0.muse.ui.taskcard.TaskCardData> = this.taskCards,
        agentPlans: Map<String, io.zer0.muse.ui.taskcard.AgentPlan> = this.agentPlans,
        asrConfig: io.zer0.muse.asr.AsrConfig = this.asrConfig,
        providers: List<io.zer0.ai.core.ProviderConfig> = this.providers,
        activeProviderId: String? = this.activeProviderId,
        selectedModelId: String? = this.selectedModelId,
        defaultChatBinding: io.zer0.muse.data.routing.UtilityModelBinding? = this.defaultChatBinding,
        toolModelId: String? = this.toolModelId,
        chatPreferences: io.zer0.muse.data.ChatPreferences = this.chatPreferences,
        shareTemplate: io.zer0.muse.data.ShareTemplateConfig = this.shareTemplate,
        mediaConfig: io.zer0.muse.data.MediaConfig = this.mediaConfig,
        debugInfo: ChatReplyDebugInfo? = this.debugInfo,
        toast: String? = this.toast,
        multiAgentConfig: MultiAgentConfig = this.multiAgentConfig,
        selectedArtifact: io.zer0.muse.data.artifact.ArtifactEntity? = this.selectedArtifact,
        listFirstVisibleItemIndex: Int = this.listFirstVisibleItemIndex,
        listFirstVisibleItemScrollOffset: Int = this.listFirstVisibleItemScrollOffset,
        agentListFirstVisibleItemIndex: Int = this.agentListFirstVisibleItemIndex,
        agentListFirstVisibleItemScrollOffset: Int = this.agentListFirstVisibleItemScrollOffset,
        agentScrollOwnerSessionId: String? = this.agentScrollOwnerSessionId,
        messageExpandedStates: Map<String, MessageExpandedState> = this.messageExpandedStates,
        hasMoreHistory: Boolean = this.hasMoreHistory,
        isLoadingMore: Boolean = this.isLoadingMore,
        lastHistoryLoadCount: Int = this.lastHistoryLoadCount,
        toolCallHistory: List<ToolCallRecord> = this.toolCallHistory,
        taskRoutingEnabled: Boolean = this.taskRoutingEnabled,
        pendingToolApprovals: List<PendingToolApproval> = this.pendingToolApprovals,
        resolvedToolApprovals: List<ResolvedToolApproval> = this.resolvedToolApprovals,
        sessionPermissionMode: SessionPermissionMode = this.sessionPermissionMode,
        appRunAllowAllTools: Boolean = this.appRunAllowAllTools,
        pinnedMessageContent: String? = this.pinnedMessageContent,
        pinnedMessageId: Uuid? = this.pinnedMessageId.takeIf { pinnedMessageContent != null },
        isStreaming: Boolean = this.isStreaming,
        isWaitingFirstToken: Boolean = this.isWaitingFirstToken,
        visionProgress: io.zer0.muse.vision.VisionProgress? = this.visionProgress,
        visionAssistedMessageIds: Set<String> = this.visionAssistedMessageIds,
        isOcrProcessing: Boolean = this.isOcrProcessing,
        toolProgressMessage: String? = this.toolProgressMessage,
        pendingToolCallCount: Int = this.pendingToolCallCount,
        input: String = this.input,
        hasDraft: Boolean = this.hasDraft,
        inputHistory: List<String> = this.inputHistory,
        inputHistoryIndex: Int? = this.inputHistoryIndex,
        inputHistoryDraft: String? = this.inputHistoryDraft.takeIf { inputHistoryIndex != null },
        pendingImages: List<String> = this.pendingImages,
        pendingDocuments: List<io.zer0.muse.ui.chat.PendingDocument> = this.pendingDocuments,
        replyingTo: UIMessage? = this.replyingTo,
        replyQuoteOverride: String? = this.replyQuoteOverride,
        sendQueue: List<PendingMessage> = this.sendQueue,
        asrState: ASRState = this.asrState,
        sessions: List<SessionEntity> = this.sessions,
        currentSessionId: String? = this.currentSessionId,
        archivedSessions: List<SessionEntity> = this.archivedSessions,
        isArchivedSessionsLoading: Boolean = this.isArchivedSessionsLoading,
        archivedSessionsError: String? = this.archivedSessionsError,
        folders: List<io.zer0.muse.data.session.FolderEntity> = this.folders,
        isSessionsLoading: Boolean = this.isSessionsLoading,
        sessionsError: String? = this.sessionsError,
        isAgentMode: Boolean = this.isAgentMode,
        agentSessionId: String? = this.agentSessionId,
        assistants: List<AssistantEntity> = this.assistants,
        isAssistantsLoading: Boolean = this.isAssistantsLoading,
        currentAssistant: AssistantEntity? = this.currentAssistant,
        delegationChain: List<io.zer0.muse.tools.DelegationChainTracker.ChainNode> = this.delegationChain,
        activePauseRequest: io.zer0.muse.tools.DelegationPauseManager.PauseRequest? = this.activePauseRequest,
        activeSubagentThreads: List<io.zer0.muse.data.subagent.SubagentThreadStore.ThreadEntry> = this.activeSubagentThreads,
        pendingSubagentTasks: List<io.zer0.muse.tools.DeferredResultStore.DeferredTask> = this.pendingSubagentTasks,
        isWeakToolModel: Boolean = this.isWeakToolModel,
        weakToolHint: String? = this.weakToolHint,
        isSessionLocked: Boolean = this.isSessionLocked,
        agentModeHint: String? = this.agentModeHint,
    ): ChatUiState {
        val newStreamState =
            if (isStreaming == streamState.isStreaming &&
                isWaitingFirstToken == streamState.isWaitingFirstToken &&
                visionProgress == streamState.visionProgress &&
                visionAssistedMessageIds == streamState.visionAssistedMessageIds &&
                isOcrProcessing == streamState.isOcrProcessing &&
                toolProgressMessage == streamState.toolProgressMessage &&
                pendingToolCallCount == streamState.pendingToolCallCount
            ) {
                streamState
            } else {
                streamState.copy(
                    isStreaming = isStreaming,
                    isWaitingFirstToken = isWaitingFirstToken,
                    visionProgress = visionProgress,
                    visionAssistedMessageIds = visionAssistedMessageIds,
                    isOcrProcessing = isOcrProcessing,
                    toolProgressMessage = toolProgressMessage,
                    pendingToolCallCount = pendingToolCallCount,
                    toolRecovery = streamState.toolRecovery.takeIf { pendingToolCallCount > 0 }.orEmpty(),
                )
            }
        val newInputState =
            if (input == inputState.input &&
                hasDraft == inputState.hasDraft &&
                inputHistory == inputState.inputHistory &&
                inputHistoryIndex == inputState.inputHistoryIndex &&
                inputHistoryDraft == inputState.inputHistoryDraft &&
                pendingImages == inputState.pendingImages &&
                pendingDocuments == inputState.pendingDocuments &&
                replyingTo == inputState.replyingTo &&
                replyQuoteOverride == inputState.replyQuoteOverride &&
                asrState == inputState.asrState &&
                sendQueue == inputState.sendQueue
            ) {
                inputState
            } else {
                inputState.copy(
                    input = input,
                    hasDraft = hasDraft,
                    inputHistory = inputHistory,
                    inputHistoryIndex = inputHistoryIndex,
                    inputHistoryDraft = inputHistoryDraft,
                    pendingImages = pendingImages,
                    pendingDocuments = pendingDocuments,
                    replyingTo = replyingTo,
                    replyQuoteOverride = replyQuoteOverride,
                    asrState = asrState,
                    sendQueue = sendQueue,
                )
            }
        val newSessionState =
            if (sessions == sessionState.sessions &&
                currentSessionId == sessionState.currentSessionId &&
                archivedSessions == sessionState.archivedSessions &&
                isArchivedSessionsLoading == sessionState.isArchivedSessionsLoading &&
                archivedSessionsError == sessionState.archivedSessionsError &&
                folders == sessionState.folders &&
                isSessionsLoading == sessionState.isSessionsLoading &&
                sessionsError == sessionState.sessionsError
            ) {
                sessionState
            } else {
                sessionState.copy(
                    sessions = sessions,
                    currentSessionId = currentSessionId,
                    archivedSessions = archivedSessions,
                    isArchivedSessionsLoading = isArchivedSessionsLoading,
                    archivedSessionsError = archivedSessionsError,
                    folders = folders,
                    isSessionsLoading = isSessionsLoading,
                    sessionsError = sessionsError,
                )
            }
        val newAgentState =
            if (isAgentMode == agentState.isAgentMode &&
                agentSessionId == agentState.agentSessionId &&
                assistants == agentState.assistants &&
                isAssistantsLoading == agentState.isAssistantsLoading &&
                currentAssistant == agentState.currentAssistant &&
                delegationChain == agentState.delegationChain &&
                activePauseRequest == agentState.activePauseRequest &&
                activeSubagentThreads == agentState.activeSubagentThreads &&
                pendingSubagentTasks == agentState.pendingSubagentTasks &&
                isWeakToolModel == agentState.isWeakToolModel &&
                weakToolHint == agentState.weakToolHint &&
                isSessionLocked == agentState.isSessionLocked &&
                agentModeHint == agentState.agentModeHint
            ) {
                agentState
            } else {
                agentState.copy(
                    isAgentMode = isAgentMode,
                    agentSessionId = agentSessionId,
                    assistants = assistants,
                    isAssistantsLoading = isAssistantsLoading,
                    currentAssistant = currentAssistant,
                    delegationChain = delegationChain,
                    activePauseRequest = activePauseRequest,
                    activeSubagentThreads = activeSubagentThreads,
                    pendingSubagentTasks = pendingSubagentTasks,
                    isWeakToolModel = isWeakToolModel,
                    weakToolHint = weakToolHint,
                    isSessionLocked = isSessionLocked,
                    agentModeHint = agentModeHint,
                )
            }
        val newToolsState =
            if (taskCards == toolsState.taskCards &&
                toolCallHistory == toolsState.toolCallHistory &&
                pendingToolApprovals == toolsState.pendingToolApprovals &&
                resolvedToolApprovals == toolsState.resolvedToolApprovals
            ) {
                toolsState
            } else {
                toolsState.copy(
                    taskCards = taskCards,
                    toolCallHistory = toolCallHistory,
                    pendingToolApprovals = pendingToolApprovals,
                    resolvedToolApprovals = resolvedToolApprovals,
                )
            }
        val changedOwner = isAgentMode != this.isAgentMode ||
            (if (isAgentMode) agentSessionId else currentSessionId) != effectiveChatSessionId(this)
        return ChatUiState(
            streamState = newStreamState,
            inputState = newInputState,
            sessionState = newSessionState,
            agentState = newAgentState,
            isSwitchingSession = isSwitchingSession,
            selectionMode = selectionMode,
            selectedMessageIds = selectedMessageIds,
            errors = errors,
            isConfigured = isConfigured,
            isFetchingModels = isFetchingModels,
            fetchModelsError = fetchModelsError,
            memoryCacheHit = memoryCacheHit,
            isDrawerOpen = isDrawerOpen,
            searchQuery = searchQuery,
            searchResults = searchResults,
            isSearching = isSearching,
            searchTab = searchTab,
            messageResults = messageResults,
            isSearchingMessages = isSearchingMessages,
            searchError = searchError,
            messageSearchError = messageSearchError,
            targetMessageId = targetMessageId,
            searchHighlightQuery = searchHighlightQuery,
            highlightedMessageId = highlightedMessageId,
            isDrawMode = !changedOwner && isDrawMode,
            imageGenParams = if (changedOwner) io.zer0.ai.image.ImageGenParams() else imageGenParams,
            isGeneratingImage = !changedOwner && isGeneratingImage,
            isGeneratingVideo = isGeneratingVideo,
            isGeneratingVoice = isGeneratingVoice,
            synthesizingVoiceMessageIds = synthesizingVoiceMessageIds,
            isTranslating = isTranslating,
            translatingMessageId = translatingMessageId,
            favoriteMessages = favoriteMessages,
            staleFavoriteIds = staleFavoriteIds,
            favoriteStorageIds = favoriteStorageIds,
            isFavoritesLoading = isFavoritesLoading,
            favoritesError = favoritesError,
            favoriteTags = favoriteTags,
            favoriteTagFilter = favoriteTagFilter,
            webSearchEnabled = webSearchEnabled,
            contextTokenCount = contextTokenCount,
            contextMaxTokens = contextMaxTokens,
            contextCheckpointBoundaryId = contextCheckpointBoundaryId,
            contextCheckpointTotalCovered = contextCheckpointTotalCovered,
            tokenEstimateEnabled = tokenEstimateEnabled,
            pasteAsFileEnabled = pasteAsFileEnabled,
            pasteAsFileThreshold = pasteAsFileThreshold,
            toolsState = newToolsState,
            deepThinkingEnabled = deepThinkingEnabled,
            deepThinkingLevel = deepThinkingLevel,
            reasoningSelections = reasoningSelections,
            webSearchConfig = webSearchConfig,
            quickMessages = quickMessages,
            promptTemplates = promptTemplates,
            isSpeaking = isSpeaking,
            speakingMessageId = speakingMessageId,
            agentPlans = agentPlans,
            asrConfig = asrConfig,
            providers = providers,
            activeProviderId = activeProviderId,
            selectedModelId = selectedModelId,
            defaultChatBinding = defaultChatBinding,
            toolModelId = toolModelId,
            chatPreferences = chatPreferences,
            shareTemplate = shareTemplate,
            mediaConfig = mediaConfig,
            debugInfo = debugInfo,
            toast = toast,
            multiAgentConfig = multiAgentConfig,
            selectedArtifact = selectedArtifact,
            listFirstVisibleItemIndex = listFirstVisibleItemIndex,
            listFirstVisibleItemScrollOffset = listFirstVisibleItemScrollOffset,
            agentListFirstVisibleItemIndex = agentListFirstVisibleItemIndex,
            agentListFirstVisibleItemScrollOffset = agentListFirstVisibleItemScrollOffset,
            agentScrollOwnerSessionId = agentScrollOwnerSessionId,
            messageExpandedStates = messageExpandedStates,
            hasMoreHistory = hasMoreHistory,
            isLoadingMore = isLoadingMore,
            lastHistoryLoadCount = lastHistoryLoadCount,
            taskRoutingEnabled = taskRoutingEnabled,
            sessionPermissionMode = sessionPermissionMode,
            appRunAllowAllTools = appRunAllowAllTools,
            pinnedMessageContent = pinnedMessageContent,
            pinnedMessageId = pinnedMessageId,
        )
    }

    /** Compares all state except typed text and input-history index so keystrokes stay scoped to the input bar. */
    fun equalsExcludingInput(other: ChatUiState): Boolean {
        if (this === other) return true
        val inputMinusTextEqual =
            inputState.pendingImages == other.inputState.pendingImages &&
                inputState.pendingDocuments == other.inputState.pendingDocuments &&
                inputState.asrState == other.inputState.asrState &&
                inputState.replyingTo == other.inputState.replyingTo &&
                inputState.replyQuoteOverride == other.inputState.replyQuoteOverride &&
                inputState.inputHistory == other.inputState.inputHistory &&
                inputState.hasDraft == other.inputState.hasDraft &&
                inputState.sendQueue == other.inputState.sendQueue
        return inputMinusTextEqual && equalsNonInputFields(other)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ChatUiState) return false
        return inputState == other.inputState && equalsNonInputFields(other)
    }

    private fun equalsNonInputFields(other: ChatUiState): Boolean =
        streamState == other.streamState &&
            sessionState == other.sessionState &&
            agentState == other.agentState &&
            toolsState == other.toolsState &&
            equalsSessionViewState(other) &&
            equalsSearchState(other) &&
            equalsMediaState(other) &&
            equalsPromptState(other) &&
            equalsUiState(other)

    private fun equalsSessionViewState(other: ChatUiState): Boolean =
        selectionMode == other.selectionMode &&
            selectedMessageIds == other.selectedMessageIds &&
            isSwitchingSession == other.isSwitchingSession &&
            errors == other.errors &&
            isConfigured == other.isConfigured &&
            isFetchingModels == other.isFetchingModels &&
            fetchModelsError == other.fetchModelsError &&
            memoryCacheHit == other.memoryCacheHit &&
            isDrawerOpen == other.isDrawerOpen

    private fun equalsSearchState(other: ChatUiState): Boolean =
        searchQuery == other.searchQuery &&
            searchResults == other.searchResults &&
            isSearching == other.isSearching &&
            searchTab == other.searchTab &&
            messageResults == other.messageResults &&
            isSearchingMessages == other.isSearchingMessages &&
            searchError == other.searchError &&
            messageSearchError == other.messageSearchError &&
            targetMessageId == other.targetMessageId &&
            searchHighlightQuery == other.searchHighlightQuery &&
            highlightedMessageId == other.highlightedMessageId

    private fun equalsMediaState(other: ChatUiState): Boolean =
        isDrawMode == other.isDrawMode &&
            imageGenParams == other.imageGenParams &&
            isGeneratingImage == other.isGeneratingImage &&
            isGeneratingVideo == other.isGeneratingVideo &&
            isGeneratingVoice == other.isGeneratingVoice &&
            synthesizingVoiceMessageIds == other.synthesizingVoiceMessageIds &&
            isTranslating == other.isTranslating &&
            translatingMessageId == other.translatingMessageId &&
            favoriteMessages == other.favoriteMessages &&
            isFavoritesLoading == other.isFavoritesLoading &&
            favoritesError == other.favoritesError &&
            favoriteStorageIds == other.favoriteStorageIds &&
            staleFavoriteIds == other.staleFavoriteIds && favoriteTags == other.favoriteTags &&
            favoriteTagFilter == other.favoriteTagFilter

    private fun equalsPromptState(other: ChatUiState): Boolean =
        webSearchEnabled == other.webSearchEnabled &&
            contextTokenCount == other.contextTokenCount &&
            contextMaxTokens == other.contextMaxTokens &&
            contextCheckpointBoundaryId == other.contextCheckpointBoundaryId &&
            contextCheckpointTotalCovered == other.contextCheckpointTotalCovered &&
            tokenEstimateEnabled == other.tokenEstimateEnabled &&
            pasteAsFileEnabled == other.pasteAsFileEnabled &&
            pasteAsFileThreshold == other.pasteAsFileThreshold &&
            deepThinkingEnabled == other.deepThinkingEnabled &&
            deepThinkingLevel == other.deepThinkingLevel &&
            reasoningSelections == other.reasoningSelections &&
            webSearchConfig == other.webSearchConfig &&
            quickMessages == other.quickMessages &&
            promptTemplates == other.promptTemplates

    private fun equalsUiState(other: ChatUiState): Boolean =
        isSpeaking == other.isSpeaking &&
            speakingMessageId == other.speakingMessageId &&
            agentPlans == other.agentPlans &&
            asrConfig == other.asrConfig &&
            providers == other.providers &&
            activeProviderId == other.activeProviderId &&
            selectedModelId == other.selectedModelId &&
            defaultChatBinding == other.defaultChatBinding &&
            toolModelId == other.toolModelId &&
            chatPreferences == other.chatPreferences &&
            shareTemplate == other.shareTemplate &&
            mediaConfig == other.mediaConfig &&
            debugInfo == other.debugInfo &&
            toast == other.toast &&
            multiAgentConfig == other.multiAgentConfig &&
            selectedArtifact == other.selectedArtifact &&
            listFirstVisibleItemIndex == other.listFirstVisibleItemIndex &&
            listFirstVisibleItemScrollOffset == other.listFirstVisibleItemScrollOffset &&
            agentListFirstVisibleItemIndex == other.agentListFirstVisibleItemIndex &&
            agentListFirstVisibleItemScrollOffset == other.agentListFirstVisibleItemScrollOffset &&
            agentScrollOwnerSessionId == other.agentScrollOwnerSessionId &&
            messageExpandedStates == other.messageExpandedStates &&
            hasMoreHistory == other.hasMoreHistory &&
            isLoadingMore == other.isLoadingMore &&
            lastHistoryLoadCount == other.lastHistoryLoadCount &&
            taskRoutingEnabled == other.taskRoutingEnabled &&
            sessionPermissionMode == other.sessionPermissionMode &&
            appRunAllowAllTools == other.appRunAllowAllTools &&
            pinnedMessageContent == other.pinnedMessageContent && pinnedMessageId == other.pinnedMessageId

    override fun hashCode(): Int {
        var result = streamState.hashCode()
        result = 31 * result + inputState.hashCode()
        result = 31 * result + sessionState.hashCode()
        result = 31 * result + agentState.hashCode()
        result = 31 * result + toolsState.hashCode()
        result = 31 * result + selectionMode.hashCode()
        result = 31 * result + selectedMessageIds.hashCode()
        result = 31 * result + isSwitchingSession.hashCode()
        result = 31 * result + errors.hashCode()
        result = 31 * result + isConfigured.hashCode()
        result = 31 * result + isFetchingModels.hashCode()
        result = 31 * result + fetchModelsError.hashCode()
        result = 31 * result + memoryCacheHit.hashCode()
        result = 31 * result + isDrawerOpen.hashCode()
        result = 31 * result + searchQuery.hashCode()
        result = 31 * result + searchResults.hashCode()
        result = 31 * result + isSearching.hashCode()
        result = 31 * result + searchTab
        result = 31 * result + messageResults.hashCode()
        result = 31 * result + isSearchingMessages.hashCode()
        result = 31 * result + searchError.hashCode()
        result = 31 * result + messageSearchError.hashCode()
        result = 31 * result + targetMessageId.hashCode()
        result = 31 * result + searchHighlightQuery.hashCode()
        result = 31 * result + highlightedMessageId.hashCode()
        result = 31 * result + isDrawMode.hashCode()
        result = 31 * result + imageGenParams.hashCode()
        result = 31 * result + isGeneratingImage.hashCode()
        result = 31 * result + isGeneratingVideo.hashCode()
        result = 31 * result + isGeneratingVoice.hashCode()
        result = 31 * result + synthesizingVoiceMessageIds.hashCode()
        result = 31 * result + isTranslating.hashCode()
        result = 31 * result + translatingMessageId.hashCode()
        result = 31 * result + favoriteMessages.hashCode()
        result = 31 * result + isFavoritesLoading.hashCode()
        result = 31 * result + favoritesError.hashCode()
        result = 31 * result + staleFavoriteIds.hashCode()
        result = 31 * result + favoriteStorageIds.hashCode()
        result = 31 * result + favoriteTags.hashCode()
        result = 31 * result + favoriteTagFilter.hashCode()
        result = 31 * result + webSearchEnabled.hashCode()
        result = 31 * result + contextTokenCount
        result = 31 * result + contextMaxTokens
        result = 31 * result + contextCheckpointBoundaryId.hashCode()
        result = 31 * result + contextCheckpointTotalCovered
        result = 31 * result + tokenEstimateEnabled.hashCode()
        result = 31 * result + pasteAsFileEnabled.hashCode()
        result = 31 * result + pasteAsFileThreshold
        result = 31 * result + deepThinkingEnabled.hashCode()
        result = 31 * result + deepThinkingLevel.hashCode()
        result = 31 * result + reasoningSelections.hashCode()
        result = 31 * result + webSearchConfig.hashCode()
        result = 31 * result + quickMessages.hashCode()
        result = 31 * result + promptTemplates.hashCode()
        result = 31 * result + isSpeaking.hashCode()
        result = 31 * result + speakingMessageId.hashCode()
        result = 31 * result + agentPlans.hashCode()
        result = 31 * result + asrConfig.hashCode()
        result = 31 * result + providers.hashCode()
        result = 31 * result + activeProviderId.hashCode()
        result = 31 * result + selectedModelId.hashCode()
        result = 31 * result + defaultChatBinding.hashCode()
        result = 31 * result + toolModelId.hashCode()
        result = 31 * result + chatPreferences.hashCode()
        result = 31 * result + shareTemplate.hashCode()
        result = 31 * result + mediaConfig.hashCode()
        result = 31 * result + debugInfo.hashCode()
        result = 31 * result + toast.hashCode()
        result = 31 * result + multiAgentConfig.hashCode()
        result = 31 * result + selectedArtifact.hashCode()
        result = 31 * result + listFirstVisibleItemIndex
        result = 31 * result + listFirstVisibleItemScrollOffset
        result = 31 * result + agentListFirstVisibleItemIndex
        result = 31 * result + agentListFirstVisibleItemScrollOffset
        result = 31 * result + agentScrollOwnerSessionId.hashCode()
        result = 31 * result + messageExpandedStates.hashCode()
        result = 31 * result + hasMoreHistory.hashCode()
        result = 31 * result + isLoadingMore.hashCode()
        result = 31 * result + lastHistoryLoadCount
        result = 31 * result + taskRoutingEnabled.hashCode()
        result = 31 * result + sessionPermissionMode.hashCode()
        result = 31 * result + appRunAllowAllTools.hashCode()
        result = 31 * result + pinnedMessageContent.hashCode()
        result = 31 * result + pinnedMessageId.hashCode()
        return result
    }
}
data class ToolCallRecord(
    val toolName: String,
    val arguments: String,
    val result: String,
    val isSuccess: Boolean,
    val timestamp: Long,
    /** Stable execution identity; legacy records default to empty. */
    val traceId: String = "",
    val sessionId: String = "",
    val turnId: String = "",
    val generationId: String = "",
    val roundIndex: Int = -1,
    val toolCallId: String = "",
    val executionId: String = "",
    val startedAt: Long? = null,
    val finishedAt: Long? = null,
    val status: String = if (isSuccess) "COMPLETED" else "FAILED",
    val terminationReason: String? = null,
)

/** 待审批的工具调用(ToolApprovalCard 用)。 */

data class PendingToolApproval(
    val toolCallId: String,
    val toolName: String,
    val argumentsPreview: String,
    /** 完整参数（已解析），供审批卡片展开查看，不截断。 */
    val argumentsFull: Map<String, Any?> = emptyMap(),
    val alwaysAllow: Boolean = false,
    /** v1.0.16: 本次开启期间批准全部工具(内存态,不持久化) */
    val appRunAllowAll: Boolean = false,
    /**
     * v1.x: 用户在审批卡片中选择的参考图(data URI 格式,如 "data:image/jpeg;base64,...")。
     *
     * 仅对 generate_image 等支持参考图的工具有效;批准后通过
     * [ToolApprovalState.Approved.argOverrides] 注入工具执行参数(reference_image 键)。
     * LLM 自身无法访问用户本地相册,故本字段是图生图参考图的主要来源。
     */
    val referenceImageOverride: String? = null,
    val pluginInstallPreview: io.zer0.muse.data.plugin.PluginSecurityGate.InstallPreview? = null,
    val delegation: io.zer0.ai.core.DelegationCallReceipt? = null,
    val sessionId: String? = null,
    val requestId: String = toolCallId,
    val secondsLeft: kotlinx.coroutines.flow.StateFlow<Int>? = null,
    val focusFromNotification: Boolean = false,
    val assistantId: String? = null,
)

/**
 * v1.45: 单条消息的 UI 展开状态缓存。
 *
 * 用 null 表示"尚未被用户手动切换过,使用 chatPreferences 中的默认值"。
 */
data class MessageExpandedState(
    val isMoodExpanded: Boolean? = null,
    val isReasoningExpanded: Boolean? = null,
    val isReflectionExpanded: Boolean? = null,
    /** v2.4.6: 译文块展开状态。 */
    val isTranslationExpanded: Boolean? = null,
    /** 过程时间线内各思考块/工具组/单步操作的展开状态（流式切正式消息不丢失）。 */
    val processExpansion: ReplyProcessExpansion = ReplyProcessExpansion(),
)

@OptIn(ExperimentalCoroutinesApi::class)
/**
 * 聊天页 ViewModel — 整个 App 的核心业务中枢。
 *
 * 职责:
 *  - 会话/消息的加载、发送、流式接收、停止、重试、编辑、删除
 *  - 多模态:文本 + 图片(用户拍照/相册 + AI 生成图)+ 附件(文档 OCR 解析)
 *  - 工具调用:Skill 系统(9 个内置实现 + 用户导入 .skill.json)+ MCP 动态工具
 *  - 上下文管道:6 步 Transformer 顺序处理(Memory → Time → Lorebook → PromptInjection → Template → ThinkTag/MoodTag → 压缩)
 *  - 系统提示组装:SystemPromptAssembler 把 Assistant 配置 + 用户画像 + 记忆组合成最终 system prompt
 *  - Web 搜索:深思考开关开启时,LLM 自主决定何时调用 web_search/web_fetch
 *  - 深思考:开关切换 ReasoningLevel.HIGH(8000 tokens 预算)
 *  - TTS:流式生成完成后可触发系统 TTS 播报
 *  - 通知:流式启动/进度/完成/错误/停止处调用 MuseNotificationManager
 *
 * 状态管理:单一 [state] StateFlow,UI 通过 collectAsStateWithLifecycle 订阅。
 * 协程:所有网络/DB 操作用 viewModelScope,工具调用有 2 分钟超时([TOOL_TIMEOUT_MS])。
 */
// i18n 后续提取路线图(整体迁移时统一处理,本处暂缓)— 本 ViewModel 已注入
// appContext(见下方构造函数),后续可用 appContext.getString(R.string.xxx) 或
// ErrorMessage.toLocalizedString(appContext) 替换以下区域的中文字符串:
// MuseToast.show / reportError / addError / errors.emit / toast /
// fetchModelsError / 各 ChatError.message / 通知文本 / 步骤进度文案 / 导出 markdown 标签等。
// Logger 日志/TAG/LLM 提示词不提取。
// @REFACTOR: 建议拆分的子组件
//   - ChatSessionManager: 会话创建/切换/归档逻辑
//   - ChatStreamOrchestrator: 流式请求/重连/超时
//   - ChatToolDispatcher: ToolCall 路由与执行
//   - ChatContextController: 上下文管理与压缩
//   - ChatAudioController: TTS/ASR 状态管理
//   - ChatErrorHandler: 错误分类与用户提示

// 渐进式拆分阶段仍需平铺注入依赖；保持 Koin 参数顺序稳定，避免大范围行为变更。
internal fun boundPauseRequestForDecision(
    active: Map<String, io.zer0.muse.tools.DelegationPauseManager.PauseRequest>,
    candidate: io.zer0.muse.tools.DelegationPauseManager.PauseRequest,
): io.zer0.muse.tools.DelegationPauseManager.PauseRequest? {
    val stored = active[candidate.requestId] ?: return null
    val origin = stored.origin ?: return null
    return stored.takeIf { it == candidate && candidate.origin == origin }
}

@Suppress("LongParameterList")
class ChatViewModel(
    private val chatService: ChatService,
    private val settings: SettingsRepository,
    private val memoryTicker: MemoryTicker,
    private val sessionRepository: SessionRepository,
    // v2.x: 会话检查点读取器 —— 上下文组装时据此把"已压缩边界之前"的内容换成摘要
    private val checkpointReader: io.zer0.memory.summary.ContextCheckpointReader,
    private val imageService: ImageService,
    private val videoGenerationService: io.zer0.ai.video.VideoGenerationService,
    private val documentParser: DocumentParser,
    private val toolRegistry: ToolRegistry,
    private val assistantRepository: AssistantRepository,
    private val webSearchService: WebSearchService,
    private val lorebookRepository: LorebookRepository,
    private val quickMessageRepository: QuickMessageRepository,
    private val promptInjectionRepository: PromptInjectionRepository,
    private val ocrManager: io.zer0.muse.doc.OcrManager,
    private val ttsManager: TtsManager,
    private val skillRepository: io.zer0.muse.data.skill.SkillRepository,
    private val skillExecutor: io.zer0.muse.tools.SkillExecutor,
    // v1.201: 委派暂停管理器 + 链路追踪器(与 SkillExecutor 共享同一 Koin single 实例)
    private val delegationPauseManager: io.zer0.muse.tools.DelegationPauseManager,
    private val delegationChainTracker: io.zer0.muse.tools.DelegationChainTracker,
    private val agentRouter: AgentRouter,
    private val folderRepository: io.zer0.muse.data.session.FolderRepository,
    private val notificationManager: MuseNotificationManager,
    // v0.30-a: 系统提示组装器(6 步工作流第 1 步)
    private val systemPromptAssembler: io.zer0.muse.transformer.SystemPromptAssembler,
    // v1.43: 应用级生成管理器(切页/后台保持生成)
    private val chatGenerationManager: ChatGenerationManager,
    // v1.43: 产物仓库(会话内嵌产物卡片)
    private val artifactRepository: ArtifactRepository,
    // v1.43: 应用 Context,用于启动前台服务
    private val appContext: Context,
    // v1.54: RAG 服务(知识库自动注入)
    private val ragService: io.zer0.muse.rag.RagService,
    // v1.25: 视觉辅助桥接器(让纯文本模型通过视觉模型"看到"图片)
    private val visionBridge: io.zer0.muse.vision.VisionBridge,
    // P2-4: 审计日志记录器(在消息发送入口记录用户发消息事件)
    private val auditLogger: AuditLogger,
    // P3: 会话级工具权限模式持久化
    private val sessionPermissionStore: SessionPermissionStore,
    // v1.0.15: 网络状态监听器(StreamInterrupted 后等待网络恢复自动重连)
    private val networkMonitor: NetworkMonitor,
    // v2.1: 用户活跃度画像,用户发消息时记录活动 + 更新对话结束类型,驱动自适应主动消息调度
    private val activityProfile: UserActivityProfile,
    // v1.202: 异步委派结果回灌(订阅 completedTasks,把后台完成的子 agent 结果作为 interlude 注入主对话)
    private val deferredResultStore: io.zer0.muse.tools.DeferredResultStore,
    // v1.202: 子 agent 线程管理器(暴露活跃子 agent 线程给 UI 展示)
    private val subagentThreadStore: io.zer0.muse.data.subagent.SubagentThreadStore,
    // v1.x: 会话级资源管理器(引用计数 + idle 清理)
    private val sessionManager: io.zer0.muse.session.ConversationSessionManager,
    // P1-1: Hook 注册表(注入 ToolOrchestrator + 消息处理 Hook)
    private val hookRegistry: io.zer0.muse.hook.HookRegistry? = null,
    // v1.0.52 P2-3: AI 记忆自动保存(对话中实时提取实体/关系/合并/分类)
    private val memoryAutoSaveScheduler: io.zer0.memory.ai.MemoryAutoSaveScheduler? = null,
    // B0-08: 里程碑检查器(生成结束后检查是否触发里程碑)
    private val milestoneChecker: MilestoneChecker? = null,
    // B2-04: 统一由 Koin 注入 ToolOrchestrator(主会话/子代理共享审批链路)
    private val toolOrchestrator: io.zer0.muse.tools.ToolOrchestrator,
    // B2-04: 子代理审批路由(注册本实例为 delegate,子代理需审批时弹主会话审批卡)
    private val toolApprovalRouter: io.zer0.muse.tools.ToolApprovalRouter,
    /** P0 对话树选择快照存储(可为 null,测试环境不注入)。 */
    private val treeSnapshotStore: ConversationTreeSnapshotStore? = null,
    // v1.x: 会话级浏览器实例注册表(每个会话独立 WebView,删除会话时释放)
    private val browserManagerRegistry: io.zer0.muse.tools.BrowserManagerRegistry? = null,
    // v1.x: 工具配置存储(审批策略持久化) — Koin 注入单例,
    // 消除直接 new 导致的 DataStore 同文件多实例崩溃
    private val toolConfigStore: io.zer0.muse.tools.ToolConfigStore? = null,
    /** MCP 注册表,用于在首条消息前等待助手绑定的 server 完成 tools/list。 */
    private val mcpRegistry: io.zer0.muse.mcp.McpRegistry? = null,
    /** 统一生成/工具执行资源注册表,用于按 session 取消和 late-result 诊断。 */
    private val executionRegistry: io.zer0.muse.session.SessionExecutionRegistry? = null,
    /**
     * P2-23: 媒体生成工具实现(Koin single,与 ToolRegistrarBootstrapper 注册工具的是同一实例)。
     *
     * 工具本体已在 App 启动时注册进 [ToolRegistry],本类只负责在初始化时安装会话投递宿主
     * ([ChatMediaGenHost]),让 generate_image / generate_video / generate_qr_code 的结果
     * 能写回"当前正在生成的助手消息"。测试环境不注入时为 null(宿主不安装,工具退化为
     * 返回文件路径/URL)。
     */
    private val mediaGenTools: io.zer0.muse.tools.MediaGenToolsImpl? = null,
    // v2.x: 委员会 — 从主对话随时召唤临时群聊讨论并把结论回灌(与群聊页共享同一调度器实例)
    private val groupChatScheduler: io.zer0.muse.schedule.GroupChatScheduler? = null,
    private val groupChatRepository: io.zer0.muse.data.groupchat.GroupChatRepository? = null,
    private val conversationSummaryManager: SessionSummaryManager? = null,
    private val memoryRuntime: io.zer0.memory.runtime.MemoryRuntime? = null,
    /**
     * v2.6.7: 关系仓库 —— 用户发消息时记录一次真实互动。
     *
     * 之前 recordInteraction 只在小手机“AI 主动发私信”时调用一次，
     * 用户在正常聊天里说的每句话都不更新亲密度与最后互动时间，
     * 导致关系系统只在朋友圈那条路上活着。
     *
     * 放在参数表末尾（而非 activityProfile 旁边）：Koin 装配用位置传参，
     * 中间插参数会让后续几十个 get() 整体错位。
     */
    private val relationshipRepository: io.zer0.muse.data.relationship.AssistantRelationshipRepository? = null,
    /**
     * Existing user text is the only task-level confirmation source. A settings
     * window alone never grants accessibility execution.
     */
    private val autonomousAccessibilityRuntime: AutonomousAccessibilityRuntime? =
        PersistentAutonomousAccessibilityRuntime(
            store = AutomationSettingsStore(appContext),
            foregroundPackage = {
                runCatching {
                    org.koin.core.context.GlobalContext.get()
                        .get<io.zer0.muse.tools.system.AccessibilityClient>()
                        .currentActivityName()
                        .substringBefore('/')
                        .takeIf { it.isNotBlank() && it != io.zer0.muse.tools.system.AccessibilityClient.SERVICE_CLASS_NAME }
                }.getOrNull()
            },
            latestUserMessage = { sessionId ->
                sessionRepository
                    .getRecentMessages(sessionId, 40)
                    .lastOrNull { it.role == io.zer0.ai.core.MessageRole.USER }
                    ?.content
            },
            auditLogger = auditLogger,
        ),
    private val voiceMessageStore: io.zer0.muse.ui.speech.VoiceMessageStore? = null,
    private val voicePlaybackController: io.zer0.muse.ui.speech.VoicePlaybackController? = null,
    private val proactiveThoughtRepository: io.zer0.muse.data.proactive.ProactiveThoughtRepository? = null,
    private val mediaGenerationManager: io.zer0.muse.data.media.MediaGenerationManager? = null,
    private val deviceContextFacts: suspend (String) -> String? = { null },
    private val approvalTerminalJournal: io.zer0.muse.tools.WorkflowJournal? = null,
) : ViewModel(), ChatStateAccessor, io.zer0.muse.tools.ToolApprovalBridge {
    // v1.0.54: autoSave 去重状态(30 秒内同会话只跑一次,防堆积)
    // v1.0.54: autoSave 去重状态(30 秒内同会话只跑一次,防堆积)

    /** 新旧链路适配层；默认仅在显式打开 shadow 开关时写入事件。 */
    private val conversationService = ConversationService(sessionRepository)
    private val messageCommit = MessageCommit(sessionRepository)

    /**
     * 记录不影响用户行为的 shadow 事件。
     * CancellationException 必须继续上抛，避免诊断写入吞掉用户停止生成。
     */
    private suspend fun recordConversationShadow(event: ConversationEventDraft) = generationController.recordConversationShadow(event)

    companion object {
        internal const val RECENT_CONVERSATIONS = -1

        private val deferredReceiptWrites = Mutex()
        /** 输入草稿落盘防抖窗口：太短会频繁写库，太长则杀进程前可能来不及写。 */
        private const val DRAFT_PERSIST_DEBOUNCE_MS = 500L

        /** v0.47: 工具调用超时阈值(2 分钟),超时则终止,避免阻塞流式输出。 */

        /** 审批卡不能无限期阻塞后台生成；超时按拒绝处理。 */

        /** v2.x 工具瘦身阶段1:粘性工具扫描的历史消息上限(从后往前)。 */
        private const val STICKY_HISTORY_SCAN_MESSAGES = 50

        /** v1.53-A1: 消息分页页大小(初始加载 + 上滑加载更多的窗口大小)。 */
        private const val MESSAGE_PAGE_SIZE = 50

        /**
         * v2.5.3 (P3-3): 流式期间落盘节流阀值。
         *
         * 每个生成流对应一个会话，因此这两项即“按 session 批量 flush”的粒度：
         * 累计新增内容少于 [PERSIST_CHAR_THRESHOLD] 字符、且距上次落盘不足
         * [PERSIST_TIME_THRESHOLD_MS] 时跳过写盘，避免逐 chunk 放大写盘量。
         */

        /** 自动压缩安全尾部：系统保留最近少量消息和完整工具轮次,用户无需选择条数。 */

        /** v1.79 (L-CV1): 工具轮次上限读取失败时的回退值(正常路径由设置决定,0=无限制)。 */

        /**
         * v1.134 P1-1: 流式自动重试最大次数(NETWORK/RateLimit 错误)。
         * v1.0.16: 从 2 提到 3,退避 3s/10s/30s,覆盖典型切后台时长(5-15s)。
         */

        /**
         * v1.0.17: StreamInterrupted 智能续传等待网络恢复的超时时间(毫秒)。
         *
         * 网络中断后轮询 [NetworkMonitor.isOnline],最多等待 30s;
         * 超时未恢复则降级为手动重试(保留部分内容 + isRecoverable)。
         * 30s 覆盖典型切后台 / 网络切换时长(5-15s),避免无限等待。
         */

        /** v1.0.17: 等待网络恢复时的轮询间隔(毫秒)。 */
        private const val NETWORK_POLL_INTERVAL_MS = 2_000L

        /** v1.200: 自动路由置信度阈值，低于此值仍走当前助手。 */
        // v1.80 (L-CV1): 流式/绘图/压缩相关魔法数字提取为常量
        /**
         * 自动压缩的兜底触发比例（窗口未知或极小时的退化口径）。
         *
         * v2.x: 主口径改为"按窗口比例预留"（见 [shouldAutoCompress]，与
         * [AUTO_COMPRESS_MIN_RESERVE_TOKENS] / [AUTO_COMPRESS_RESERVE_RATIO] 配套）。
         * 固定 80% 对 200K 以上窗口的模型触发过晚：等占用到 80% 时，一轮工具循环
         * 就可能在生成中途把窗口撞爆。
         */
        private const val AUTO_COMPRESS_TOKEN_RATIO = 0.8f

        /** 自动压缩预留量的下限：窗口再小也要留出这么多 token 给输出与后续工具结果。 */
        private const val AUTO_COMPRESS_MIN_RESERVE_TOKENS = 16_384

        /** 自动压缩预留量占窗口的比例（大窗口下按比例留，避免固定值相对窗口太小）。 */
        private const val AUTO_COMPRESS_RESERVE_RATIO = 0.1

        /**
         * 是否需要触发自动压缩（纯函数，便于单测锁定口径）。
         *
         * 口径 = "占用越过 窗口 − 预留量"，预留量取 `max(16K, 10% 窗口)`：
         *  - 窗口 ≤ 0（未知）或占用 ≤ 0（还没算出来）→ 不触发；
         *  - 窗口小到连预留量都装不下（≤ 预留量）→ 退回固定 80% 比例，避免永远触发或永不触发。
         *
         * 为什么不用固定 80%：200K 窗口下 80% 意味着已经塞进 160K，留给"本轮输出 + 后续工具结果"
         * 的空间只剩 40K，一轮工具循环就可能在中途撞爆窗口 —— 而中途没有压缩机会。
         */
        internal fun shouldAutoCompress(currentTokens: Int, maxTokens: Int): Boolean {
            if (maxTokens <= 0 || currentTokens <= 0) return false
            val reserve = maxOf(AUTO_COMPRESS_MIN_RESERVE_TOKENS, (maxTokens * AUTO_COMPRESS_RESERVE_RATIO).toInt())
            return if (maxTokens > reserve) {
                currentTokens > maxTokens - reserve
            } else {
                currentTokens.toFloat() / maxTokens > AUTO_COMPRESS_TOKEN_RATIO
            }
        }

        /**
         * v0.49 错误分类（纯函数，B4 补测提为 internal）。
         * 优先走类型路径 (Provider 已抛 ProviderException)，否则字符串推断
         * （inferFromMessage，Deprecated 兼容路径），都不命中 → UNKNOWN。
         */
        internal fun classifyErrorTypeStatic(message: String, throwable: Throwable? = null): ChatErrorType {
            val providerError =
                (throwable as? ProviderException)?.providerError
                    ?: inferFromMessage(message, throwable)
            return when (providerError) {
                is ProviderError.Network -> ChatErrorType.NETWORK
                is ProviderError.RateLimit -> ChatErrorType.RateLimit
                // v1.0.1 (P4): 5xx 纳入 NETWORK(可重试),原落入 UNKNOWN 不重试
                is ProviderError.ServerError -> ChatErrorType.NETWORK
                is ProviderError.AuthError -> ChatErrorType.API_KEY
                // v2.6.8: 余额不足归到 API_KEY（凭证层面的问题，不是参数），
                // 避免被当成 InvalidRequest 引导用户去调参数。
                is ProviderError.InsufficientQuota -> ChatErrorType.API_KEY
                is ProviderError.InvalidRequest -> ChatErrorType.UNKNOWN
                is ProviderError.Cancelled -> ChatErrorType.UNKNOWN
                is ProviderError.Unknown -> ChatErrorType.UNKNOWN
                null -> ChatErrorType.UNKNOWN
            }
        }

        /**
         * v2.x: 数出"本次新并入摘要"的消息条数（纯函数，B3 补测提为 internal）。
         *
         * 用**有序的消息列表**来数（而不是对覆盖 id 集合排序）：消息 id 是随机 UUID，
         * 集合本身无序，任何基于 id 比较的推断都会在真实数据上算错。
         */
        internal fun newlyCoveredCountStatic(messages: List<UIMessage>, coveredIds: Set<String>, previousBoundaryId: String?): Int {
            if (coveredIds.isEmpty()) return 0
            val startIndex =
                if (previousBoundaryId == null) {
                    0
                } else {
                    messages.indexOfFirst { it.id.toString() == previousBoundaryId }
                        .let { if (it < 0) 0 else it + 1 }
                }
            return messages.drop(startIndex).count { it.id.toString() in coveredIds }
        }
        // v1.105 阶段 4: IMAGE_SCALE_TARGET / IMAGE_JPEG_QUALITY / DOC_MAX_CHARS 已下沉到对应 Coordinator
        /**
         * v1.0.3: 流式 UI 更新字符阈值(节流)。
         *
         * 从 40 降到 12,让内容更平滑地流入,避免"一段一段"的视觉断层。
         * 首 token 会绕过此阈值立即刷新(见 [launchStream] 内 isFirstToken 分支)。
         */

        /**
         * v1.0.3: 流式 UI 更新时间阈值(毫秒,节流)。
         *
         * 从 80ms 降到 50ms,配合更小的字符阈值让流式更连贯。
         * 50ms ≈ 20fps,人眼感知为"连续流动"而非"一段一段"。
         */
        // v1.0.4: 流式 UI 自适应切片(50ms 节流 + 自适应切片)。
        // 把"字符数 OR 时间"双条件改为"固定 50ms 节流 + 自适应切片大小":
        // - delta 先累积到 pendingBuilder,50ms 定时器触发时按切片大小取前 N 个字符输出
        // - 切片大小根据流式速率(最近 10 个 chunk 间隔滑动平均)动态调整:
        //   慢速流(Reasoning)间隔大 → rate 小 → 切片小(细粒度,2-40)
        //   快速流(纯文本)间隔小 → rate 大 → 切片大(批量,40-240)
        /** 固定节流间隔(毫秒),时间到就触发一次切片输出。 */

        private const val STREAM_THROTTLE_MS = 50L

        /**
         * v2.0: 长正文流式节拍自适应。
         *
         * 文本越长,Markdown 块解析/重排与气泡重组成本越高。短文本保持 50ms 的
         * "打字机"节拍;超过阈值后放宽刷新间隔,配合更大的切片(见 [computeAdaptiveSlice] 的
         * flushScale),减少长回复时的重绘次数,同时保持逐字流入的观感。
         */
        fun streamFlushIntervalMs(builderLength: Int): Long = when {
            builderLength < 2_000 -> STREAM_THROTTLE_MS
            builderLength < 6_000 -> 90L
            else -> 130L
        }

        /** 自适应切片下限:慢速流也至少输出 2 字符,避免空刷新。 */

        /** 自适应切片基准:rate=1.0 时的切片大小,对应 avgInterval≈50ms 的中速流。 */

        /** 自适应切片上限:快速流单次最多输出 420 字符(长文本节拍变慢后同步放大)。 */

        /** chunk 间隔滑动窗口大小(最近 N 个 chunk 的间隔用于计算平均速率)。 */
        // v1.117: 删除 6 个孤儿常量(STREAM_NOTIF_*/STREAM_TOKEN_*/STREAM_PERSIST_*),
        // 实际节流逻辑在 launchStream 内用字面量实现,这些常量从未被引用。

        // v1.116 (C1-2): 工具调用循环内 conversationHistory 的工具链部分最大消息条数。
        // 超过时丢弃较早的工具调用轮次(保留初始上下文 + 最近工具链)。

        // P0-6: 断点恢复时审批卡展示的工具参数预览最大字符数。
        private const val MAX_TOOL_APPROVAL_ARGS_CHARS = 20_000 // v2.0.1: 500→20000，审批卡需完整 JSON 生成人话摘要

        // v1.116: 表情包相关工具 ID 集合,用于概率控制时过滤
        private val STICKER_TOOL_IDS = setOf("list_stickers", "send_sticker")

        // 历史遗留的预设分组内部 token(v2.0 落库的存量值,只读不写)
        const val FAVORITE_GROUP_INSPIRATION = "__group_inspiration__"
        const val FAVORITE_GROUP_CODE = "__group_code__"
        const val FAVORITE_GROUP_LEARNING = "__group_learning__"
        const val FAVORITE_GROUP_CUSTOM = "__group_custom__"
    }

    // ── v2.x 重构 S1: 暴露给 ChatToolLoopRunner 的成员(原 runToolLoop 直接引用)──
    /** 用户在本进程内亲手关掉的子 agent 线程。只影响显示，不改数据。 */
    private val closedSubagentThreads: MutableSet<String> =
        java.util.Collections.synchronizedSet(mutableSetOf())

    private val stateStore = ChatStateStore()
    internal val runningToolReplies = chatGenerationManager.activeGenerations.map { generations ->
        generations.values.mapNotNull { generation ->
            generation.runningToolReplyRequestId?.let { generation.sessionId to (generation.generationId to it) }
        }.toMap()
    }.distinctUntilChanged()
    private val quickMessagePins = QuickMessagePins(appContext)
    private val _state get() = stateStore.state

    // v1.100: StateFlow 本身已是 conflated(只保留最新值),流式高频更新时
    // collectAsStateWithLifecycle 只会拿到最新值。实际瓶颈在重组范围(P1-P3 已
    // 通过 @Immutable + derivedStateOf 收窄),无需额外 sample。
    val state: StateFlow<ChatUiState> = _state.asStateFlow()

    /** B2-01: 消息列表独立 StateFlow,不再放进 ChatUiState。 */
    private val _messages get() = stateStore.messages
    val messages: StateFlow<List<UIMessage>> = _messages.asStateFlow()

    /** 引用来源预览（打开知识库引用时展示定位/失效状态；null = 关闭）。 */
    private var citationJob: Job? = null
    private val _citationPreview = MutableStateFlow<CitationPreview?>(null)
    val citationPreview: StateFlow<CitationPreview?> = _citationPreview.asStateFlow()

    /**
     * §11-4: 收藏列表里属于"旧版本"的消息 id 集合。
     *
     * 重新生成只新建变体行,旧行的收藏位不动,所以收藏夹可能留着第 1 版,
     * 而会话里展示的是第 3 版。这里存"比组内最新版旧"的 id,卡片上标一行提示。
     *
     * 单独开一条 Flow 而不放进 [ChatUiState]:那个 data class 已经 124 个参数,
     * 再增一个会把 detekt 的签名基线整条打废(基线按签名全文匹配,不是按行号)。
     * 这个值只被收藏页读,与聊天主链路的任何渲染无关,正好适合独立流。
     */
    private var favoriteObserverJob: Job? = null
    private var archivedObserverJob: Job? = null

    // v1.93+: 会话消息内存 LRU 缓存。
    // ChatViewModel 改为 Koin single 后会话消息列表永不释放,长时间使用内存累积明显。
    // 此处以 LRU 策略保留最近 SessionMemoryCache.MAX_CACHE_SIZE 个会话的内存副本,
    // 超出后自动驱逐最久未访问的会话,切回时从 DB 重新加载。
    // 注:无外部依赖,直接实例化,不走 Koin(避免改动 single{} 注册的位置参数列表)。
    // v2.x: 上限热读设置(聊天设置→高级,默认 5)
    @Volatile
    private var sessionCacheLimit = settings.sessionCacheSizeCache
    private val sessionMemoryCache = SessionMemoryCache { sessionCacheLimit }

    // ── 语音对话模式(录音 → 识别 → 思考 → 播报循环)──────────
    // 状态机:IDLE → LISTENING → THINKING → SPEAKING → LISTENING(循环)
    // IDLE:等待用户点击主按钮
    // LISTENING:ASR 录音中,实时回调写入 transcript
    // THINKING:用户消息已发送,等待 AI 流式回复完成
    // SPEAKING:TTS 朗读 AI 回复,朗读完恢复 LISTENING(连续对话)
    private val voiceState = ChatVoiceState()
    private val _voiceConversationState get() = voiceState.state
    val voiceConversationState: StateFlow<VoiceConversationState> = _voiceConversationState.asStateFlow()

    /**
     * 语音对话模式的本轮累积识别文本(从开始录音到点「结束」之间,跨多个 ASR 会话累积)。
     * UI 据此显示转写,点「结束」时整段提交。
     */
    private val _voiceConversationTranscript get() = voiceState.transcript
    val voiceConversationTranscript: StateFlow<String> = _voiceConversationTranscript.asStateFlow()

    /** 语音对话模式当前 AI 回复文本(SPEAKING 时填充,UI 据此显示朗读内容)。 */
    private val _voiceConversationAiReply get() = voiceState.aiReply
    val voiceConversationAiReply: StateFlow<String> = _voiceConversationAiReply.asStateFlow()

    /** 语音对话轻提示(如「没听清，再说一次」)；录音重新开始时清空。 */
    val voiceConversationHint: StateFlow<String?> = voiceState.hint.asStateFlow()

    /** TTS 播放状态(透传 TtsManager.playbackState,供语音对话 UI 显示进度)。 */
    val ttsPlaybackStateFlow: StateFlow<PlaybackState> get() = ttsManager.playbackState

    /** 语音对话循环观察协程(已迁至 ChatMediaController)。 */

    // 消息分支管理器
    // P0 对话树: 两级结构(用户提问组 → 助手回复组)的事实源,
    // _messages 在流式期间保持扁平列表,稳定点(发送/重试/编辑/切会话/流结束)重建树并同步显示。
    private val _conversationTree get() = stateStore.conversationTree
    val conversationTree: StateFlow<ConversationTree> = _conversationTree.asStateFlow()

    // P0 对话树: 树重建/分支切换已迁出到 ChatMessageController(treeSessionId),此处 _conversationTree 仍在宿主共享。
    // P0 对话树: 待编辑的用户消息 id(用户点击编辑后回填输入框,发送时应用为新的用户变体)
    // v1.0.30: 回话跟踪 — onAppForeground 用
    @Volatile private var lastSessionSwitchAt: Long = 0L

    @Volatile private var lastSessionSwitchIdValue: String? = null
    // 工具配置存储(审批策略持久化) — 见构造参数 toolConfigStore

    // v1.135: 当前工具调用轮次对应的助手消息 id(收口到 ChatGenerationState)
    private var toolAssistantId
        get() = generationState.toolAssistantId
        set(value) {
            generationState.toolAssistantId = value
        }

    // 审计修复 (S-01): toolAssistantId 对应的生成会话 id(收口到 ChatGenerationState)。
    private var activeToolSessionId
        get() = generationState.activeToolSessionId
        set(value) {
            generationState.activeToolSessionId = value
        }

    // 审计修复 (A-13): 生成代际令牌 — 每次 runToolLoop 启动/结束自增。
    // exec* 工具执行(图片生成可达数十秒)期间若用户发送新消息/切会话,全局
    // toolAssistantId 会被新一轮生成覆盖,旧工具结果会写进错误消息(跨会话媒体污染)。
    // exec* 入口捕获当前令牌,写媒体前校验令牌未变且目标会话仍是当前显示会话。
    // 生成/发送共享状态容器(见 ChatGenerationState)
    private val generationState = ChatGenerationState()
    private var toolGenerationToken
        get() = generationState.toolGenerationToken
        set(value) {
            generationState.toolGenerationToken = value
        }

    /** 原子递增代际令牌；并发递增也不会丢更新。 */
    private fun nextToolGenerationToken(): Long = generationState.nextToolGenerationToken()

    // 审查修复 (2.0 C-17): 本代生成中已附加媒体的工具轮消息 id(并发安全)。
    // exec* 成功附加媒体后登记;runToolLoop 收尾对全部登记消息做一次兜底落盘,
    // 缩小"内存已写媒体 → 立即落盘"之间进程被杀/落盘失败的丢失窗口。
    private val toolMediaMessages: MutableSet<Uuid> get() = generationState.toolMediaMessages

    // B-24: 流式生成序号 — 每次 launchStream 自增并写入 StreamRunState.generationSerial。
    // 收尾/错误路径清零 isStreaming 前校验"自己仍是最新生成",防止快速连发时
    // gen-1 收尾把 gen-2 的流式状态清掉(UI 表现为"还在生成却显示已停止")。
    private var streamGenerationSerial
        get() = generationState.streamGenerationSerial
        set(value) {
            generationState.streamGenerationSerial = value
        }

    /** 全局默认与会话覆盖分开保存；聊天页切换只改当前 session 的覆盖，不反写全局设置。 */
    private var globalSelectedModelId
        get() = generationState.globalSelectedModelId
        set(value) {
            generationState.globalSelectedModelId = value
        }
    private var globalActiveProviderId
        get() = generationState.globalActiveProviderId
        set(value) {
            generationState.globalActiveProviderId = value
        }
    private var sessionModelOverrides
        get() = generationState.sessionModelOverrides
        set(value) {
            generationState.sessionModelOverrides = value
        }
    private var sessionProviderOverrides
        get() = generationState.sessionProviderOverrides
        set(value) {
            generationState.sessionProviderOverrides = value
        }

    private fun displayedSessionId(state: ChatUiState = _state.value): String? = effectiveChatSessionId(state)

    /**
     * v2.5.3 (P3-2): 会话级配置快照的惰性内存缓存。
     *
     * 会话首次加载/生成时从 DB 读出快照放入此 map，供 [selectedModelForSession] /
     * [activeProviderForSession] 在没有显式 override 时回退到“当时配置”。
     */
    private val sessionConfigSnapshots = java.util.concurrent.ConcurrentHashMap<String, io.zer0.muse.data.session.SessionConfigSnapshot>()

    /** v2.5.3 (P3-2): 预加载会话快照入内存（会话切换/首次生成时调用）。 */
    internal fun cacheSessionConfigSnapshot(sessionId: String, snapshot: io.zer0.muse.data.session.SessionConfigSnapshot?) {
        if (snapshot == null) sessionConfigSnapshots.remove(sessionId) else sessionConfigSnapshots[sessionId] = snapshot
    }

    private fun selectedModelForSession(sessionId: String?): String? =
        sessionId?.let { sessionModelOverrides[it] ?: sessionConfigSnapshots[it]?.modelId } ?: globalSelectedModelId

    private fun activeProviderForSession(sessionId: String?): String? =
        sessionId?.let { sessionProviderOverrides[it] ?: sessionConfigSnapshots[it]?.providerId } ?: globalActiveProviderId

    /**
     * A-13: 校验本轮工具生成仍是"当前活跃生成"(代际令牌未变)。
     *
     * 审查修复 (2.0 A-04): 原实现把"令牌未变"与"目标会话仍是显示会话"耦合在一起,
     * 用户切会话(非新生成)时令牌未变但显示焦点已离开,exec* 直接早退导致已完成的
     * 媒体既不显示也不落库。现拆分为两个方法:
     * - [isCurrentToolGeneration]: 仅校验代际(新一轮生成才使旧结果失效);
     * - [isToolSessionDisplayed]: 仅校验显示焦点(决定媒体走 UI 合并还是直接落库)。
     *
     * @param capturedToken exec* 入口捕获的 [toolGenerationToken]
     */
    private fun isCurrentToolGeneration(capturedToken: Long): Boolean = capturedToken == toolGenerationToken

    /** 审查修复 (2.0 A-04): 当前显示会话是否仍是工具生成的目标会话。 */
    private fun isToolSessionDisplayed(): Boolean {
        val active = activeToolSessionId ?: return false
        val displayed = if (_state.value.isAgentMode) _state.value.agentSessionId else _state.value.currentSessionId
        return active == displayed
    }

    /**
     * B-24: 仅在"自己仍是最新生成"时清零流式状态。
     *
     * 快速连发/切会话后,旧生成的收尾(finalizeResponse/错误路径)不得清掉
     * 新生成的 isStreaming/isWaitingFirstToken — 否则 UI 显示"已停止"但后台仍在生成。
     *
     * @return 是否执行了清零
     */
    private fun clearStreamingStateIfLatest(
        state: StreamRunState,
        // F-10: 结束时的最终阶段(正常完成=FINISHED/出错=FAILED/中断=INTERRUPTED)
        finalPhase: ChatStreamPhase = ChatStreamPhase.IDLE,
    ): Boolean = generationController.clearStreamingStateIfLatest(state, finalPhase)

    /** 发送请求落库失败时移除当前页的乐观 user/assistant 消息。 */
    // v5: 消息发送队列 + outbox 恢复去重集(收口到 ChatGenerationState)
    private val sendChannel get() = generationState.sendChannel

    // Phase 8.5: 复用的 Json 实例(避免每次解析都新建)。
    private val idListJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    // v5: 乐观更新 — 用户消息立即显示到 UI,不等待 DB 写入(迁至 ChatGenerationController)
    private fun enqueueSend(text: String, images: List<String>, sessionId: String, replyToMessageId: String? = null): Boolean {
        if (sessionId in deletingChatSessions) return false
        if (generationController.enqueueSend(
                text, images, sessionId, replyToMessageId = replyToMessageId, preserveComposer = true,
            ) == null
        ) return false
        // v2.6.7: 记录一次真实互动（亲密度 + 最后互动时间）。
        // 之前只有小手机主动私信会调 recordInteraction，用户在正常对话里
        // 说再多话关系也不动，关系系统实际只活了一半。
        val assistantId = snapshot.currentAssistant?.id
        if (relationshipRepository != null && !assistantId.isNullOrBlank()) {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { relationshipRepository.recordInteraction(assistantId) }
                    .onFailure { Logger.w("ChatVM", "记录关系互动失败: ${it.message}") }
            }
        }
        return true
    }

    // v1.105 拆分: ChatStateAccessor 实现 — 供各 Coordinator 读写 state
    override val snapshot: ChatUiState get() = _state.value

    override fun update(transform: (ChatUiState) -> ChatUiState) = _state.update(transform)

    override val messagesSnapshot: List<UIMessage> get() = _messages.value

    override fun updateMessages(transform: (List<UIMessage>) -> List<UIMessage>) = _messages.update(transform)

    override val coroutineScope: kotlinx.coroutines.CoroutineScope get() = viewModelScope

    // v1.105 阶段 1 拆分: 各职责域 Coordinator(无 state,持有依赖,通过 accessor 读写)
    private val imageGenCoordinator =
        ImageGenCoordinator(
            accessor = this,
            imageService = imageService,
            settings = settings,
            sessionRepository = sessionRepository,
            ocrManager = ocrManager,
            chatService = chatService,
            appContext = appContext,
            mediaGenerationManager = mediaGenerationManager,
        )
    internal val activeDrawings get() = imageGenCoordinator.drawings
    private var drawingDefaults = io.zer0.muse.data.ImageGenConfig()
    private fun drawingOwner() = displayedSessionId()?.let { DrawingOwner(it, _conversationTree.value.draftBranchId) }

    private fun drawingParams() = with(drawingDefaults) {
        io.zer0.ai.image.ImageGenParams(
            model = modelId, size = size, quality = quality, style = style, responseFormat = responseFormat, n = n,
        )
    }

    private fun resolveAuditStateString(resourceId: Int, args: Array<out Any>): String {
        val locale = io.zer0.muse.util.AppLocales.parse(settings.getLanguageSync())
        val context = if (locale == null) {
            appContext
        } else {
            val configuration = android.content.res.Configuration(appContext.resources.configuration)
            configuration.setLocale(locale)
            appContext.createConfigurationContext(configuration)
        }
        return context.getString(resourceId, *args)
    }

    private val translationCoordinator: ChatTranslationCoordinator by lazy {
        ChatTranslationCoordinator(
            object : ChatTranslationCoordinator.Host {
                override val state get() = this@ChatViewModel._state
                override val messages get() = this@ChatViewModel._messages
                override val scope get() = viewModelScope
                override val appContext get() = this@ChatViewModel.appContext
                override val chatService get() = this@ChatViewModel.chatService
                override val sessionRepository get() = this@ChatViewModel.sessionRepository
                override fun displayedSessionId() = this@ChatViewModel.displayedSessionId()
                override fun updateMessages(transform: (List<UIMessage>) -> List<UIMessage>) = this@ChatViewModel.updateMessages(transform)
                override fun classifyErrorType(message: String, throwable: Throwable?) =
                    this@ChatViewModel.classifyErrorType(message, throwable)
                override fun invalidateSessionCache(sessionId: String) {
                    this@ChatViewModel.sessionMemoryCache.remove(sessionId)
                }
            },
        )
    }

    private val exportCoordinator =
        ChatExportCoordinator(
            accessor = this,
            settings = settings,
            sessionRepository = sessionRepository,
            auditLogger = auditLogger,
            localizeString = ::resolveAuditStateString,
        )
    private val audioCoordinator =
        ChatAudioCoordinator(
            accessor = this,
            ttsManager = ttsManager,
            settings = settings,
            context = appContext,
            sessionRepository = sessionRepository,
            voiceMessageStore = voiceMessageStore,
            voicePlaybackController = voicePlaybackController,
            onVoiceDraftChanged = { text -> persistDraftDebounced(text) },
        )

    // v1.x: 输入/草稿/待发送队列/输入历史 Controller
    private val inputController =
        ChatInputController(
            accessor = this,
            appContext = appContext,
            onEnqueueSend = { messages, sid -> generationController.sendQueuedMessages(messages, sid) },
            persistQueueChange = ::persistComposerQueueChange,
        )

    /** 输入草稿防抖落盘的 Job（每次输入取消上一次）。 */
    private val draftWrites = mutableMapOf<String, Deferred<Boolean>>()
    private val draftWriteMutex = Mutex()
    private val composerSubmissions = mutableMapOf<String, Deferred<Boolean>>()
    private data class ComposerQueueWrite(val sessionId: String, val finished: CompletableDeferred<Boolean>)

    private val composerQueueWrite = MutableStateFlow<ComposerQueueWrite?>(null)
    override val isComposerQueueChanging: Boolean get() = composerQueueWrite.value != null
    internal val composerQueueSaving = composerQueueWrite.map { it != null }.distinctUntilChanged()
    internal val busyOutboxSessions get() = generationState.busyOutboxSessions

    override suspend fun awaitComposerQueueChange(sessionId: String) {
        composerQueueWrite.value?.takeIf { it.sessionId == sessionId }?.finished?.join()
    }

    // v1.x: 消息加载 Controller(初始分页/加载更多/计划恢复)
    private val messageController =
        ChatMessageController(
            accessor = this,
            sessionRepository = sessionRepository,
            skillExecutor = skillExecutor,
            treeState = _conversationTree,
            treeSnapshotStore = treeSnapshotStore,
            messagePageSize = MESSAGE_PAGE_SIZE,
        )
            .apply {
                localizeString = ::resolveAuditStateString
                // v2.6.7 修复（杀后台后回不到原位置）: 把滚动位置随会话 id 落盘，
                // 进程被杀后重建时 CherSessionController 会读回该位置。
                scrollPersister =
                    ChatMessageController.ScrollPositionPersister { sid, index, offset ->
                        resultOf { settings.saveChatScrollPosition(sid, index, offset) }
                            .onError { msg, _ -> Logger.w("ChatVM", "saveChatScrollPosition 失败: $msg") }
                    }
            }

    /**
     * 切换序号守卫。
     *
     * 只排本界面内连续发起的切换；写成实例字段而不是全局单例，
     * 否则一个界面实例的迟到切换会把另一个实例的切换判成过期。
     */
    private val switchGuard = io.zer0.muse.ui.chat.SessionSwitchGuard()

    // v1.x: 会话 CRUD Controller(rename/archive/delete/ignore-memory/fork)
    private val sessionController =
        ChatSessionController(
            accessor = this,
            sessionRepository = sessionRepository,
            sessionMemoryCache = sessionMemoryCache,
            browserManagerRegistry = browserManagerRegistry,
            bridge =
            object : SessionFlowBridge {
                override suspend fun refreshContext() = refreshContextInfo()

                override fun detachStreaming() = this@ChatViewModel.detachStreaming()

                override fun onForkError(throwable: Throwable) =
                    reportError(appContext.getString(R.string.err_chat_fork_failed, throwable.message ?: ""))

                // P0-5: 删除/归档会话时停止在途生成 + 写抑制(委托生成控制器,防"复活")
                override fun stopGenerationForSession(sessionId: String?) = generationController.stopGenerationForSession(sessionId)

                override fun suppressSessionWrites(sessionId: String?) {
                    generationController.suppressSessionWrites(sessionId)
                    if (sessionId != null) failedCallReceipts.discardFromMemory(sessionId)
                }
            },
            sessionDeps =
            SessionDeps(
                stateStore = stateStore,
                settings = settings,
                assistantRepository = assistantRepository,
                sessionPermissionStore = sessionPermissionStore,
                sessionManager = sessionManager,
                appContext = appContext,
                onStopTts = { stopTts() },
                onDisposeAsr = { disposeAsr() },
                onNotifySessionEnd = { notifySessionEndForCurrent() },
                globalActiveProviderId = { globalActiveProviderId },
                globalSelectedModelId = { globalSelectedModelId },
                onSend = { send() },
                messageController = messageController,
                chatGenerationManager = chatGenerationManager,
                onClearDelegation = delegationChainTracker::clearUnscoped,
                onCancelPendingApprovals = { sid -> cancelPendingApprovalsForSession(sid) },
                treeSnapshotStore = treeSnapshotStore,
                restorePendingApprovalsForSession = { sid -> restorePendingApprovalsForSession(sid) },
                activeProviderForSession = { sid -> activeProviderForSession(sid) },
                selectedModelForSession = { sid -> selectedModelForSession(sid) },
                onSessionSwitched = { sid ->
                    lastSessionSwitchAt = System.currentTimeMillis()
                    lastSessionSwitchIdValue = sid
                    // v2.5.3 (P3-2): 切换会话时预加载配置快照，使旧会话回退到“当时配置”。
                    viewModelScope.launch {
                        val snapshot = sessionRepository.getConfigSnapshot(sid)
                        cacheSessionConfigSnapshot(sid, snapshot)
                    }
                },
                requeueOutboxForSession = { sid -> generationController.requeueOutboxForSession(sid) },
                flushComposerDraft = ::flushComposerDraft,
                isQueuedSendInFlight = { sessionId, id ->
                    generationState.activeOutboxRequests[sessionId]?.queuedMessages?.any { it.id == id } == true
                },
                onModeSwitchFailed = { agent -> _pendingHomeTab.value = if (agent) 1 else 0 },
                onCancelTranslation = { translationCoordinator.cancel() },
                awaitSendHandoff = { sessionId ->
                    val request = generationState.activeOutboxRequests[sessionId]
                    val routing = settings.multiAgentConfigCache
                    if (request?.delegation == null && !(routing.enabled && routing.autoRoutingEnabled)) {
                        request?.control?.handoff?.await()
                    }
                },
            ),
            switchGuard = switchGuard,
        )

    // v1.x: 聊天级设置 Controller(侧栏/绘图/工具模型/toast)
    private val settingsController =
        ChatSettingsController(
            accessor = this,
            settings = settings,
            appContext = appContext,
            selectionStore =
            object : SessionModelSelectionStore {
                override fun setProviderOverride(sessionId: String, providerId: String?) {
                    sessionProviderOverrides =
                        if (providerId == null) {
                            sessionProviderOverrides - sessionId
                        } else {
                            sessionProviderOverrides + (sessionId to providerId)
                        }
                }

                override fun setModelOverride(sessionId: String, modelId: String?) {
                    sessionModelOverrides =
                        if (modelId == null) {
                            sessionModelOverrides - sessionId
                        } else {
                            sessionModelOverrides + (sessionId to modelId)
                        }
                }
            },
        )

    /** 待审批调用所属会话,避免切换会话后审批结果串到当前会话。 */
    private val toolApprovalSessions = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** 后台等待中的审批记录,回到对应会话时恢复 UI 卡片。 */
    private val pendingToolApprovalRecords = java.util.concurrent.ConcurrentHashMap<String, PendingToolApproval>()

    // 独立请求 ID 防止不同会话的同名调用互相完成。
    private val toolApprovalResults =
        java.util.concurrent.ConcurrentHashMap<
            String,
            kotlinx.coroutines.CompletableDeferred<ToolApprovalState>,
            >()

    // v1.x: 工具审批/权限 Controller(参考图/始终允许/本次运行放行/会话权限模式)
    private val toolController =
        ChatToolController(
            accessor = this,
            sessionPermissionStore = sessionPermissionStore,
            approvalResults = toolApprovalResults,
            records = pendingToolApprovalRecords,
            settleInCoordinator = true,
            onPolicySaveFailed = { MuseToast.show(appContext.getString(R.string.tools_policy_save_failed)) },
            toolConfigStore = toolConfigStore,
        )

    // v1.x: 媒体/产物 Controller(artifact 选中/关闭/观察)
    // v1.x: system prompt / 上下文 token 缓存容器(buildSystemPromptForStream 迁移前移)
    private val systemPromptCache = SystemPromptCache()
    private val mediaController =
        ChatMediaController(
            accessor = this,
            artifactRepository = artifactRepository,
            voiceState = voiceState,
            stateStore = stateStore,
            audioCoordinator = audioCoordinator,
            ttsManager = ttsManager,
            appContext = appContext,
            onError = { type, msg, rec -> addError(type, msg, rec) },
            onSend = { send() },
            onStop = { stop() },
            onUpdateInput = { text -> updateInput(text) },
            settings = settings,
        )
    private val documentCoordinator =
        ChatDocumentCoordinator(
            accessor = this,
            documentParser = documentParser,
            settings = settings,
        )

    // v1.105 阶段 2 拆分: 杂项 Coordinator(文件夹 / 搜索 / 收藏 / 管理页 CRUD)
    private val miscCoordinator =
        ChatMiscCoordinator(
            accessor = this,
            sessionRepository = sessionRepository,
            folderRepository = folderRepository,
            assistantRepository = assistantRepository,
            appContext = appContext,
        )

    // v0.45: 提取为字段,manualCompress 直接调用 transform 做手动压缩
    // v1.0.17: 注入 ConversationCompressor,启用分块并行 + 独立便宜模型
    private val conversationCompressor = io.zer0.muse.transformer.ConversationCompressor(chatService, settings)
    private val contextCompressTransformer = ContextCompressTransformer(chatService, conversationCompressor)

    private val transformerPipeline: TransformerPipeline by lazy { buildTransformerPipeline() }

    // v1.105 阶段 3 拆分: 流式辅助 Coordinator(detach / updateAssistant / 持久化 / 标签提取)
    private val streamCoordinator =
        ChatStreamCoordinator(
            memoryAutoSaveScheduler = memoryAutoSaveScheduler,
            accessor = this,
            sessionRepository = sessionRepository,
            memoryTicker = memoryTicker,
            settings = settings,
            appContext = appContext,
            notificationManager = notificationManager,
            assistantRepository = assistantRepository,
            visionBridge = visionBridge,
            toolRegistry = toolRegistry,
            skillRepository = skillRepository,
            idListJson = idListJson,
            lorebookRepository = lorebookRepository,
            promptInjectionRepository = promptInjectionRepository,
            transformerPipeline = transformerPipeline,
            checkpointReader = checkpointReader,
            hookRegistry = hookRegistry,
            toolConfigStore = toolConfigStore,
        )

    private val briefingConversations = treeSnapshotStore?.let {
        io.zer0.muse.data.BriefingConversations(settings, sessionRepository, assistantRepository, it)
    }

    // v1.x: 生成控制 Controller(stop/launchStream/send/continue/retry)
    private val generationController =
        ChatGenerationController(
            deps =
            GenerationDeps(
                accessor = this,
                stateStore = stateStore,
                generationState = generationState,
                settings = settings,
                sessionRepository = sessionRepository,
                appContext = appContext,
                activityProfile = activityProfile,
                auditLogger = auditLogger,
                idListJson = idListJson,
                messageController = messageController,
                addError = { type, msg, recoverable -> addError(type, msg, recoverable) },
                scheduleAutoDismiss = ::scheduleAutoDismiss,
                updateMcpNotice = ::updateMcpNotice,
                generateImage = { prompt, sid -> generateImage(prompt, sid) },
                sessionMemoryCache = sessionMemoryCache,
                systemPromptCache = systemPromptCache,
                toolRegistry = toolRegistry,
                systemPromptAssembler = systemPromptAssembler,
                assistantRepository = assistantRepository,
                ragService = ragService,
                conversationService = conversationService,
                briefingConversations = briefingConversations,
                onFollowUpSource = { sessionId, messageId, spaceId ->
                    viewModelScope.launch(Dispatchers.IO) {
                        val koin = org.koin.core.context.GlobalContext.getOrNull() ?: return@launch
                        resultOf {
                            val wakeAt = koin.getOrNull<io.zer0.muse.proactive.ConversationFollowUpRecorder>()
                                ?.record(sessionId, messageId, spaceId)
                            if (wakeAt != null) {
                                koin.getOrNull<io.zer0.muse.proactive.ProactiveScheduler>()?.scheduleWakeUpForThought(wakeAt)
                            }
                        }.onError { _, error -> Logger.w("ChatVM", "Could not record a conversational follow-up", error) }
                    }
                },
                streamCoordinator = streamCoordinator,
                mcpRegistry = mcpRegistry,
                milestoneChecker = milestoneChecker,
                runToolLoop = { state -> runToolLoop(state) },
                persistInterruptedAssistant = { sid, msg, aid, dur -> persistInterruptedAssistant(sid, msg, aid, dur) },
                classifyErrorType = { msg, t -> classifyErrorType(msg, t) },
                transformerPipeline = transformerPipeline,
                memoryTicker = memoryTicker,
                refreshContextInfo = { refreshContextInfo() },
                triggerAutoCompress = { sid -> triggerAutoCompress(sid) },
                maybeAutoRoute = { text, assistantMessageId, sid ->
                    maybeAutoRoute(text, assistantMessageId, sid)
                },
                // v2.6.9: 主动消息反馈闭环 —— 用户一开口就告诉调度器，
                // 用于判断「这次回复是不是在回应某条主动消息」并回补额度。
                // 用 Koin 按需解析而不是构造参数：避免 ChatViewModel 与调度器互引，
                // 也避免未装配时不建。
                registerComposerSubmission = ::registerComposerSubmission,
                commitComposerSubmission = ::commitComposerSubmission,
                dispatchExplicitDelegation = ::dispatchExplicitDelegation,
                switchBranchComposer = ::switchBranchComposer,
                onUserSpoke = { sid ->
                    viewModelScope.launch {
                        runCatching {
                            org.koin.core.context.GlobalContext.get()
                                .get<io.zer0.muse.proactive.ProactiveScheduler>()
                                .onUserSpoke(sid)
                        }.onFailure { e ->
                            io.zer0.common.Logger.w("ChatViewModel", "主动消息反馈记录失败: ${e.message}")
                        }
                    }
                },
                onAutoVoiceBar = { assistantId, sid, messageId ->
                    maybeGenerateAutoVoiceBar(assistantId, sid, messageId)
                },
                onProactiveThoughtsExtracted = { memoryScope, sessionId, messageId, rawContent, authorized ->
                    persistExtractedProactiveThoughts(memoryScope, sessionId, messageId, rawContent, authorized)
                },
            ),
            accessor = this,
            chatGenerationManager = chatGenerationManager,
            sessionManager = sessionManager,
            settings = settings,
            notificationManager = notificationManager,
            onCancelAncillaryJobs = {
                drawingOwner()?.let { imageGenCoordinator.cancelImageGeneration(it) }
                translationCoordinator.cancel()
            },
            onCancelPendingApprovals = { sid -> cancelPendingApprovalsForSession(sid) },
            executionRegistry = executionRegistry,
        )

    // v1.134 P1-5: 任务卡 Coordinator(任务卡阶段/步骤/展开/重试/工具结果判定)
    private val taskCardCoordinator =
        ChatTaskCardCoordinator(
            accessor = this,
            toolRegistry = toolRegistry,
            localizeString = ::resolveAuditStateString,
            retryTimeoutMs = null,
            retry = ::retryTaskTool,
        )

    private suspend fun retryTaskTool(
        card: io.zer0.muse.ui.taskcard.TaskCardData,
        step: io.zer0.muse.ui.taskcard.TaskStep,
        coordinator: ChatTaskCardCoordinator,
    ) {
        val origin = card.retryOrigin
        if (origin == null || step.toolName.isBlank() || step.rawArgs.isBlank()) {
            coordinator.updateTaskCardStepForCall(card.id, step.toolCallId, -1) {
                it.copy(status = io.zer0.muse.ui.taskcard.TaskStepStatus.FAILED,
                    result = appContext.getString(R.string.tools_retry_missing), finishedAt = System.currentTimeMillis())
            }
            return
        }
        val host = ChatToolRetryHost(origin, settings, toolApprovalCoordinator, toolRegistry)
        toolOrchestrator.retryStep(card.id, step, origin, coordinator, host) {
            host.contextCurrent({ snapshot }, card.id)
        }
    }

    private val routeGuard = io.zer0.muse.tools.ToolRouteExecutionGuard(toolRegistry)

    /**
     * v2.x 重构 S1: 工具循环体(runToolLoop + 内嵌 ToolLoopHost,原 1392 行)。
     * 本类自身作为 [ChatToolLoopHostBridge] 实现注入 —— 纯抽取,行为不变。
     */
    /**
     * v2.x 重构 S1: 工具循环体的宿主桥实现。
     *
     * runner 在 ui.chat 包内,读不到本类的 private 成员,这里用匿名对象把
     * 原 runToolLoop 直接引用的成员转发给它 —— 全部是**直接转发**,无逻辑。
     */
    @Suppress("TooManyFunctions", "LongParameterList")
    private val toolLoopHostBridge = object : io.zer0.muse.ui.chat.ChatToolLoopHostBridge {
        override val stateStore get() = this@ChatViewModel.stateStore
        override val generationState get() = this@ChatViewModel.generationState
        override val appContext get() = this@ChatViewModel.appContext
        override val settings get() = this@ChatViewModel.settings
        override val sessionRepository get() = this@ChatViewModel.sessionRepository
        override val chatService get() = this@ChatViewModel.chatService

        // 上下文溢出恢复：压一轮历史再重发（详见 ChatToolLoopRunner 的 recovery 分支）
        override val contextCompressTransformer get() = this@ChatViewModel.contextCompressTransformer
        override val sessionManager get() = this@ChatViewModel.sessionManager
        override val autonomousAccessibilityRuntime get() = this@ChatViewModel.autonomousAccessibilityRuntime
        override val notificationManager get() = this@ChatViewModel.notificationManager
        override val conversationService get() = this@ChatViewModel.conversationService
        override val messageCommit get() = this@ChatViewModel.messageCommit
        override val artifactRepository get() = this@ChatViewModel.artifactRepository
        override val chatGenerationManager get() = this@ChatViewModel.chatGenerationManager
        override val sessionPermissionStore get() = this@ChatViewModel.sessionPermissionStore
        override val toolOrchestrator get() = this@ChatViewModel.toolOrchestrator
        override val generationController get() = this@ChatViewModel.generationController
        override val taskCardCoordinator get() = this@ChatViewModel.taskCardCoordinator
        override val messageController get() = this@ChatViewModel.messageController
        override val coroutineScope get() = this@ChatViewModel.viewModelScope
        override val accessor: io.zer0.muse.ui.chat.ChatStateAccessor get() = this@ChatViewModel

        override fun addError(type: ChatErrorType, message: String, isRecoverable: Boolean) =
            this@ChatViewModel.addError(type, message, isRecoverable)
        override fun classifyErrorType(message: String, throwable: Throwable?) = this@ChatViewModel.classifyErrorType(message, throwable)
        override fun clearStreamingStateIfLatest(state: StreamRunState, finalPhase: ChatStreamPhase?) =
            this@ChatViewModel.clearStreamingStateIfLatest(state, finalPhase ?: ChatStreamPhase.IDLE)
        override fun collectStickyToolNames(history: List<UIMessage>) = this@ChatViewModel.collectStickyToolNames(history)
        override fun currentSessionIdForApproval() = this@ChatViewModel.currentSessionIdForApproval()
        override fun sessionSwitchToken() = switchGuard.currentToken()
        override fun nextToolGenerationToken() = this@ChatViewModel.nextToolGenerationToken()
        override fun streamFlushIntervalMs(builderLength: Int) = ChatViewModel.streamFlushIntervalMs(builderLength)
        override fun canUseToolModelForRound(history: List<UIMessage>, toolModel: Model) =
            io.zer0.muse.ui.chat.canUseToolModelForRound(history, toolModel)
        override fun resumeOverlapToDrop(duplicateRemaining: String, delta: String) =
            io.zer0.muse.ui.chat.resumeOverlapToDrop(duplicateRemaining, delta)
        override fun shouldReplaceOnResumeRewrite(duplicateTotal: Int, consumedChars: Int, minOverlap: Int) =
            io.zer0.muse.ui.chat.shouldReplaceOnResumeRewrite(duplicateTotal, consumedChars, minOverlap)
        override fun shouldReplaceOnResumeSupersede(original: String?, attemptText: String?, currentContent: String) =
            io.zer0.muse.ui.chat.shouldReplaceOnResumeSupersede(original, attemptText, currentContent)
        override suspend fun persistCheckpointAndReleaseOutbox(
            state: StreamRunState,
            sessionId: String,
            userMessageId: String,
            assistantMessageId: String,
            content: String,
            createdAt: Long,
        ) = this@ChatViewModel.persistCheckpointAndReleaseOutbox(
            state,
            sessionId,
            userMessageId,
            assistantMessageId,
            content,
            createdAt,
        )
        override suspend fun persistCurrentAssistant(sessionId: String, assistantId: Uuid, msg: UIMessage?) =
            this@ChatViewModel.persistCurrentAssistant(sessionId, assistantId, msg)
        override suspend fun persistToolMessageMedia(sessionId: String?, assistantId: Uuid) =
            this@ChatViewModel.persistToolMessageMedia(sessionId, assistantId)
        override suspend fun recordConversationShadow(event: ConversationEventDraft) = this@ChatViewModel.recordConversationShadow(event)
        override suspend fun requestToolApprovalForSession(
            sessionId: String,
            toolName: String,
            toolCallId: String,
            argsPreview: String,
            args: Map<String, Any?>,
            onWaitingForUser: suspend () -> Unit,
        ) = this@ChatViewModel.requestToolApprovalForSession(
            sessionId,
            toolName,
            toolCallId,
            argsPreview,
            args,
            allowAutonomous = true,
            onWaitingForUser = onWaitingForUser,
        )
        override suspend fun mayDispatchDeviceTool(
            sessionId: String,
            toolName: String,
            args: Map<String, Any?>,
            approval: ToolApprovalState,
        ): Boolean = toolApprovalCoordinator.mayDispatchDeviceTool(sessionId, toolName, args, approval)
        override fun updateAssistant(
            id: Uuid,
            content: String,
            reasoning: String?,
            imageBase64List: List<String>?,
            imageUrls: List<String>?,
            isStreaming: Boolean,
        ) = this@ChatViewModel.updateAssistant(
            id = id,
            content = content,
            reasoning = reasoning,
            imageBase64List = imageBase64List,
            imageUrls = imageUrls,
            isStreaming = isStreaming,
        )
        override suspend fun updateAssistantWithVisualTransform(
            assistantId: Uuid,
            content: String,
            reasoning: String?,
            isStreaming: Boolean,
        ) = this@ChatViewModel.updateAssistantWithVisualTransform(assistantId, content, reasoning, isStreaming)
        override suspend fun updateContextTokenCount() = this@ChatViewModel.updateContextTokenCount()
        override suspend fun waitForNetworkRecovery(timeoutMs: Long) = this@ChatViewModel.waitForNetworkRecovery(timeoutMs)
    }

    private val toolLoopRunner = io.zer0.muse.ui.chat.ChatToolLoopRunner(
        host = toolLoopHostBridge,
        deviceContextFacts = deviceContextFacts,
    )

    /**
     * v2.x 重构 S2: 压缩编排的宿主桥实现 —— 把 VM 的私有成员转发给
     * ChatCompressionCoordinator,全部直接转发,无逻辑。
     */
    @Suppress("TooManyFunctions")
    private val compressionHostBridge = object : io.zer0.muse.ui.chat.ChatCompressionHostBridge {
        override val stateStore get() = this@ChatViewModel.stateStore
        override val appContext get() = this@ChatViewModel.appContext
        override val settings get() = this@ChatViewModel.settings
        override val sessionRepository get() = this@ChatViewModel.sessionRepository
        override val checkpointReader get() = this@ChatViewModel.checkpointReader
        override val contextCompressTransformer get() = this@ChatViewModel.contextCompressTransformer
        override val memoryTicker get() = this@ChatViewModel.memoryTicker
        override val coroutineScope get() = this@ChatViewModel.viewModelScope
        override var checkpointCoveredSessionId: String?
            get() = this@ChatViewModel.checkpointCoveredSessionId
            set(value) {
                this@ChatViewModel.checkpointCoveredSessionId = value
            }
        override var checkpointCoveredIds: Set<String>
            get() = this@ChatViewModel.checkpointCoveredIds
            set(value) {
                this@ChatViewModel.checkpointCoveredIds = value
            }

        override fun displayedSessionId() = this@ChatViewModel.displayedSessionId()
        override fun reportError(message: String) = this@ChatViewModel.reportError(message)
        override fun shouldAutoCompress(currentTokens: Int, maxTokens: Int) = ChatViewModel.shouldAutoCompress(currentTokens, maxTokens)
        override suspend fun updateContextTokenCount() = this@ChatViewModel.updateContextTokenCount()
        override suspend fun refreshCheckpointCoveredIds(sessionId: String) = this@ChatViewModel.refreshCheckpointCoveredIds(sessionId)
        override suspend fun refreshContextInfo() = this@ChatViewModel.refreshContextInfo()
        override fun newlyCoveredCount(messages: List<UIMessage>, coveredIds: Set<String>, previousBoundaryId: String?) =
            ChatViewModel.newlyCoveredCountStatic(messages, coveredIds, previousBoundaryId)
    }

    private val compressionCoordinator = io.zer0.muse.ui.chat.ChatCompressionCoordinator(host = compressionHostBridge)
    /**
     * v2.x 重构 S4: 工具审批的宿主桥实现 —— 转发 VM 的私有成员,无逻辑。
     */
    /**
     * v2.x 重构 S4/S5: 工具审批与恢复的宿主桥实现 —— 转发 VM 的私有成员,无逻辑。
     */
    private val toolApprovalHostBridge = object : io.zer0.muse.ui.chat.ChatToolApprovalHostBridge {
        override val stateStore get() = this@ChatViewModel.stateStore
        override val stateAccessor: io.zer0.muse.ui.chat.ChatStateAccessor get() = this@ChatViewModel
        override val appContext get() = this@ChatViewModel.appContext
        override val settings get() = this@ChatViewModel.settings
        override val sessionPermissionStore get() = this@ChatViewModel.sessionPermissionStore
        override val toolConfigStore get() = this@ChatViewModel.toolConfigStore
        override val toolRegistry get() = this@ChatViewModel.toolRegistry
        override val autonomousAccessibilityRuntime get() = this@ChatViewModel.autonomousAccessibilityRuntime
        override val notificationManager get() = this@ChatViewModel.notificationManager
        override val sessionManager get() = this@ChatViewModel.sessionManager
        override val coroutineScope get() = this@ChatViewModel.viewModelScope
        override val toolApprovalResults get() = this@ChatViewModel.toolApprovalResults
        override val toolApprovalSessions get() = this@ChatViewModel.toolApprovalSessions
        override val pendingToolApprovalRecords get() = this@ChatViewModel.pendingToolApprovalRecords
        override val approvalTimeoutPaused get() = this@ChatViewModel.approvalTimeoutPaused
        override val appInForeground get() = this@ChatViewModel.appForegroundFlow.value
        override fun addError(type: ChatErrorType, message: String, isRecoverable: Boolean) =
            this@ChatViewModel.addError(type, message, isRecoverable)
        override fun launchRecoveredToolReply(message: UIMessage, sessionId: String, recovery: RecoveredChatTools) =
            generationController.launchStream(
                message.id, sessionId, continueFrom = message, recoveredTools = recovery,
            ) != null
        override fun currentSessionIdForApproval() = this@ChatViewModel.currentSessionIdForApproval()
        override val routeGuard get() = this@ChatViewModel.routeGuard
        override val sessionRepository get() = this@ChatViewModel.sessionRepository
        override suspend fun recheckApprovalForResume(chatId: String, pending: PendingToolCallStore.PendingToolCall) =
            this@ChatViewModel.recheckApprovalForResume(chatId, pending)
    }

    private val toolApprovalCoordinator = io.zer0.muse.ui.chat.ChatToolApprovalCoordinator(
        host = toolApprovalHostBridge,
        assistantPolicy = ::readAssistantToolPolicy,
        terminalJournal = approvalTerminalJournal,
    ) {
        org.koin.java.KoinJavaComponent.getOrNull<io.zer0.muse.data.plugin.market.PluginMarketToolGateway>(
            io.zer0.muse.data.plugin.market.PluginMarketToolGateway::class.java,
        )
    }

    private suspend fun readAssistantToolPolicy(
        sessionId: String,
        toolName: String,
    ): io.zer0.muse.tools.AssistantToolPolicy {
        val store = toolConfigStore?.assistantPolicies ?: return io.zer0.muse.tools.AssistantToolPolicy.INHERIT
        val session = resultOf { sessionRepository.getSessionById(sessionId) }
            .onError { _, error -> Logger.w("ToolApproval", "Could not read the permission owner", error) }
            .getOrNull() ?: return io.zer0.muse.tools.AssistantToolPolicy.DENY
        if (session.deletedAt != null) return io.zer0.muse.tools.AssistantToolPolicy.DENY
        if (session.isMiniPhone || session.externalA2aSession) return io.zer0.muse.tools.AssistantToolPolicy.INHERIT
        return store.current(session.assistantId, toolName)
    }

    private val toolResumeCoordinator = io.zer0.muse.ui.chat.ChatToolResumeCoordinator(host = toolApprovalHostBridge)

    private val sessionList = ConversationListObserver()

    init {
        /**
         * A previous process may die after reserving a run but before the final
         * result callback. Release that stale reservation only if the persisted
         * task is no longer the confirmed one.
         */
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val sessionId = effectiveChatSessionId(_state.value) ?: return@launch
                (autonomousAccessibilityRuntime as? PersistentAutonomousAccessibilityRuntime)
                    ?.pruneGrantIfTaskChanged(sessionId)
            }.onFailure {
                Logger.w("ChatVM", "清理自主无障碍任务授权失败: ${it.message}")
            }
        }
    }

    /**
     * Transformer 管道。会话摘要在上下文压缩后加入,不会被二次压缩或写入历史消息。
     * - TemplateTransformer 接管 Assistant.messageTemplate 的 {{var}} 替换
     * - Assistant 配置通过 [TransformContext.extras] 注入,各 Transformer 自行读取
     * - Phase 8.5: LorebookTransformer(关键词触发) + PromptInjectionTransformer(模式开关)
     */
    private fun buildTransformerPipeline(): TransformerPipeline {
        val builder = TransformerPipeline.Builder()
            .add(LorebookTransformer(lorebookRepository))
            .add(PromptInjectionTransformer())
            .add(TemplateTransformer(appContext))
            .add(io.zer0.muse.transformer.RegexMessageTransformer())
            .add(ThinkTagTransformer())
            .add(io.zer0.muse.transformer.MoodTagTransformer())
            .add(contextCompressTransformer)
        conversationSummaryManager?.let { manager ->
            builder.add(ConversationMemoryInjectionTransformer(manager, memoryRuntime))
        }
        return builder.build()
    }

    /** Phase 8.5 修复: 首次会话初始化标记,防止 observeSessions 竞态重复创建会话。 */
    @Volatile
    private var initializing: Boolean = false

    init {
        // 上下文占用供 get_token_usage 自查：工具层看不到 ChatUiState，
        // 这里把读取入口绑到本 ViewModel 的实时 state（进程级单例，绑定一次即可）。
        io.zer0.muse.ui.chat.ContextOccupancyProbe.bind {
            val snapshot = _state.value
            snapshot.contextTokenCount to snapshot.contextMaxTokens
        }
        // B2-04: 子代理遇到需审批工具时,复用主会话的审批卡
        toolApprovalRouter.delegate = this
        // 监听配置变化,刷新 isConfigured 标志
        // v1.22: 本地不再硬编码模型列表,isConfigured 只要有激活 Provider 即为 true。
        // 若激活 Provider 没有模型,自动触发上游 /models 拉取。
        // 真正缺凭证时由 chatService 发送抛错,通过 state.error 提示用户。
        viewModelScope.launch {
            settings.providerConfigFlow.collect { config ->
                _state.update {
                    it.copy(
                        isConfigured = config != null,
                    )
                }
            }
        }
        // 阶段 5: 观察全部 Provider / 激活 Provider / 选中模型(底部切换面板用)
        viewModelScope.launch {
            val modelHistory = ModelPickerHistoryStore(appContext)
            settings.providerManagementFlow.collect { (providers, unreadable) ->
                _state.update { it.copy(providers = providers) }
                if (!unreadable && !ProcessWriteGate.restoring) {
                    val hiddenModels = providers.associate { it.id to it.hiddenModelIds }
                    resultOf { modelHistory.reconcileProviders(hiddenModels) }
                        .onError { _, error -> Logger.w("ChatVM", "Could not remove deleted models from picker history", error) }
                }
            }
        }
        viewModelScope.launch {
            settings.defaultChatBindingFlow.collect { binding ->
                _state.update { it.copy(defaultChatBinding = binding) }
            }
        }
        viewModelScope.launch {
            settings.activeProviderIdFlow.collect { id ->
                globalActiveProviderId = id
                _state.update { state ->
                    state.copy(activeProviderId = activeProviderForSession(displayedSessionId(state)))
                }
            }
        }
        viewModelScope.launch {
            settings.selectedModelIdFlow.collect { modelId ->
                globalSelectedModelId = modelId
                _state.update { state ->
                    state.copy(selectedModelId = selectedModelForSession(displayedSessionId(state)))
                }
            }
        }
        viewModelScope.launch {
            settings.sessionModelOverridesFlow.collect { overrides ->
                sessionModelOverrides = overrides
                _state.update { state ->
                    state.copy(selectedModelId = selectedModelForSession(displayedSessionId(state)))
                }
            }
        }
        viewModelScope.launch {
            settings.sessionProviderOverridesFlow.collect { overrides ->
                sessionProviderOverrides = overrides
                _state.update { state ->
                    state.copy(activeProviderId = activeProviderForSession(displayedSessionId(state)))
                }
            }
        }
        // v1.60-A: 收集工具模型 id(工具调用轮次使用)
        viewModelScope.launch {
            settings.toolModelIdFlow.collect { modelId ->
                _state.update { it.copy(toolModelId = modelId) }
            }
        }
        // v1.0.47: Token 估算开关
        viewModelScope.launch {
            settings.tokenEstimateEnabledFlow.collect { enabled ->
                _state.update { it.copy(tokenEstimateEnabled = enabled) }
            }
        }
        // v1.0.47 P5-2: 长文本粘贴转文件开关 + 阈值
        viewModelScope.launch {
            settings.pasteAsFileEnabledFlow.collect { enabled ->
                _state.update { it.copy(pasteAsFileEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            settings.pasteAsFileThresholdFlow.collect { threshold ->
                _state.update { it.copy(pasteAsFileThreshold = threshold) }
            }
        }
        viewModelScope.launch {
            settings.sessionCacheSizeFlow.collect { limit ->
                sessionCacheLimit = limit
                sessionMemoryCache.trimToSize()
            }
        }
        viewModelScope.launch {
            sessionList.collect(
                sessions = { sessionRepository.observeSessions() },
                onLoading = { _state.update { it.copy(isSessionsLoading = true, sessionsError = null) } },
                onNext = ::onSessionsLoaded,
                onError = ::onSessionsFailed,
            )
        }
        // v0.45: 观察已归档会话(归档 FilterCard 用)
        loadArchivedSessions()
        // Phase 8.2: 观察 Assistant 列表(侧栏选择器用)
        viewModelScope.launch {
            assistantRepository.observeAll.collect { list ->
                _state.update { state ->
                    val currentId = state.currentAssistant?.id
                    val refreshedCurrent =
                        currentId?.let { id ->
                            list.firstOrNull { assistant -> assistant.id == id }
                        }
                    state.copy(
                        assistants = list,
                        isAssistantsLoading = false,
                        // 助手详情页直接写 Room 后,同步刷新当前聊天快照;
                        // 否则 prompt、工具、Skill、KB、模型等改动要切换会话后才生效。
                        currentAssistant = refreshedCurrent,
                    )
                }
            }
        }
        // Phase 8.3: 观察跨会话收藏消息(收藏面板用)
        loadFavorites()
        // Phase 8.4: 观察 Web 搜索配置(同步 webSearchEnabled / webSearchConfig)
        viewModelScope.launch {
            settings.webSearchConfigFlow.collect { cfg ->
                _state.update {
                    it.copy(
                        webSearchConfig = cfg,
                        // 本地模式由 web_search 工具处理；原生模式由 Provider 原生工具处理，两者互斥。
                        webSearchEnabled = cfg.enabled && cfg.mode != io.zer0.muse.web.WebSearchMode.OFF,
                    )
                }
            }
        }
        // v0.34: 观察图片生成默认参数配置
        viewModelScope.launch {
            settings.imageGenConfigFlow.distinctUntilChanged().collect { cfg ->
                val previous = drawingDefaults
                drawingDefaults = cfg
                _state.update { state ->
                    if (state.isDrawMode && previous.providerId == cfg.providerId && previous.modelId == cfg.modelId) state
                    else state.copy(imageGenParams = drawingParams())
                }
            }
        }
        // Phase 8.5: 观察当前 Assistant 绑定的快捷消息
        // 用 flatMapLatest 在 currentAssistant 变化时自动切到新 Assistant 的快捷消息流
        viewModelScope.launch {
            _state
                .map { it.currentAssistant }
                .distinctUntilChanged()
                .flatMapLatest { assistant ->
                    val assistantId = assistant?.id ?: "default"
                    val boundIds = assistant?.let { parseIdList(it.quickMessageIdsJson) }.orEmpty()
                    val pins = quickMessagePins.pins.catch { error ->
                        Logger.w("ChatVM", "Could not load quick message pins; keep the stored shortcut order", error)
                        emit(emptySet())
                    }
                    quickMessageRepository.observeForAssistant(assistantId, boundIds).combine(pins) { entries, pinned ->
                        entries.withQuickMessagePins(pinned)
                    }
                }
                .collect { list ->
                    _state.update { it.copy(quickMessages = list) }
                }
        }

        // v1.58: 订阅 Prompt 模板列表
        viewModelScope.launch {
            settings.promptTemplatesFlow.collect { templates ->
                _state.update { it.copy(promptTemplates = templates) }
            }
        }
        // Phase 9.1 (M13): 观察文件夹列表(Drawer 分组渲染用)
        viewModelScope.launch {
            folderRepository.observeAll().collect { folders ->
                _state.update { it.copy(folders = folders) }
            }
        }
        // Phase 9.3 (M2): 观察 ASR 配置(SYSTEM/DashScope/Step)
        // 跟随供应商开启时在状态里落解析后的连接参数,是否可用校验与建连都读这一份
        viewModelScope.launch {
            combine(settings.asrConfigFlow, settings.providersFlow) { cfg, providers ->
                val resolved = SpeechProviderResolver.resolveAsr(cfg, providers)
                if (resolved.isProviderFallback) {
                    Logger.w(
                        "ChatViewModel",
                        "ASR 跟随供应商配置失败,回退手动配置: ${resolved.fallbackReason}" +
                            "(providerId=${cfg.providerId}, modelId=${cfg.modelId})",
                    )
                }
                cfg.withResolvedEndpoint(resolved)
            }.collect { cfg ->
                _state.update { it.copy(asrConfig = cfg) }
            }
        }
        // v0.31: 订阅聊天行为偏好(MessageBubble/ChatScreen/InputBar 据此控制渲染与交互)
        viewModelScope.launch {
            settings.chatPreferencesFlow.collect { prefs ->
                _state.update { it.copy(chatPreferences = prefs) }
            }
        }
        // v1.97 (P1-1): shareTemplate 改为 exportSessionAsMarkdown 内 first() 加载,
        // 不再常驻 Flow 收集器(只在导出时用一次)。
        // v0.33: 订阅媒体配置(TTS / 录音采样率等)
        viewModelScope.launch {
            settings.mediaConfigFlow.collect { cfg ->
                _state.update { it.copy(mediaConfig = cfg) }
            }
        }
        // v1.25: 订阅多 Agent 协作配置(团队列表与总开关)
        viewModelScope.launch {
            settings.multiAgentConfigFlow.collect { cfg ->
                _state.update { it.copy(multiAgentConfig = cfg) }
            }
        }
        // v1.43: 监听应用级生成状态。切页后新 ViewModel 创建时,若同一会话仍在后台生成,
        // 自动把 isStreaming 置 true,UI 会显示停止按钮并继续观察消息流。
        // 使用按 sessionId 的完整快照,避免另一个会话成为“最近任务”后遮蔽当前会话状态。
        viewModelScope.launch {
            chatGenerationManager.activeGenerations.collect { generations ->
                _state.update { current ->
                    val sessionId = effectiveGenerationSessionId(current) ?: return@update current
                    val control = generationState.activeOutboxRequests[sessionId]?.control
                    val streaming = observedChatStreaming(
                        generations[sessionId]?.generationId,
                        stateStore.liveReplies[sessionId],
                        ProcessWriteGate.generation,
                        acceptingSend = control != null && !control.stopped && !control.generationStarted,
                        current = current.isStreaming,
                    )
                    if (current.isStreaming == streaming) {
                        current
                    } else {
                        current.copy(
                            isStreaming = streaming,
                            isWaitingFirstToken = if (streaming) current.isWaitingFirstToken else false,
                        )
                    }
                }
            }
        }
        // v1.0.4: 收集视觉辅助分析进度,驱动 UI 显示"正在分析图片 2/4…"
        viewModelScope.launch {
            visionBridge.progressFlow.collect { progress ->
                _state.update {
                    val sessionId = effectiveGenerationSessionId(it)
                    // The turn-bound callback owns progress for running replies, including its idle transition.
                    if (sessionId != null && sessionId in stateStore.liveReplies.keys) return@update it
                    if (progress.isActive && _messages.value.none { message -> message.id.toString() == progress.messageId }) return@update it
                    it.copy(visionProgress = progress.takeIf { value -> value.isActive })
                }
            }
        }
        // Phase 8.7: 注册 TTS 状态回调,驱动 isSpeaking / speakingMessageId
        // 回调来自后台线程(UtteranceProgressListener),用 update 保证线程安全
        ttsManager.onStateChange = { utteranceId, isSpeaking ->
            _state.update {
                it.copy(
                    isSpeaking = isSpeaking,
                    speakingMessageId =
                    utteranceId?.let { id ->
                        runCatching { Uuid.parse(id) }.getOrNull()
                    },
                )
            }
        }
        // v2.3: 订阅任务模型路由配置
        viewModelScope.launch {
            settings.taskRoutingConfigFlow.collect { config ->
                _state.update { it.copy(taskRoutingEnabled = config.enabled) }
            }
        }
        // Phase 10.3: 启动时检查 FTS 索引一致性,不一致则后台 rebuild
        // - v8→v9 迁移后 messages_fts 为空,首次启动会全量索引历史消息
        // - ngram 转换是 CPU 密集,放 IO 线程;不阻塞 UI(万级消息约数百毫秒)
        // - 失败静默(只记日志),不影响主流程
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                // H-01 修复: ensureFtsIndexConsistent 是 suspend,改用 resultOf 避免吞没 CancellationException
                resultOf { sessionRepository.ensureFtsIndexConsistent() }
                    .onError { msg, t -> Logger.w("ChatVM", "FTS ensureFtsIndexConsistent failed: $msg") }
            }
        }
        // v5: 消息发送队列消费者 — 串行处理,支持自动重试
        // v1.136 修复:Agent 模式与任务模式会话完全隔离,消费者按 isAgentMode 取当前会话 id,
        // 避免 Agent 页面的消息因 currentSessionId 指向任务会话而被跳过(导致只显示输入中动画)。
        // 审计修复 (用户反馈): 消费者协程必须永不死亡。原实现 for 循环无外层 try/catch,
        // 任一轮处理抛未捕获异常(非 Exception 类型,或 launchStream/_state.update 抛出)
        // 都会杀死消费者 → sendChannel 再无消费者 → capacity=8 很快满 →
        // 所有发送报"队列已满"、消息发不出去(用户以为连不上)、切会话逻辑也卡死。
        // 修复: 外层 while 包 try/catch,异常时记录并重启消费(协程不退出);
        // 每轮处理再包 try/catch,单条消息失败不杀循环。
        viewModelScope.launch {
            while (isActive) {
                try {
                    for (req in sendChannel) {
                        try {
                            generationController.consumeSendRequest(req)
                        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Logger.e("ChatVM", "Could not consume the send request", e)
                            if (req.outboxReady != null && displayedSessionId() == req.sessionId) {
                                generationController.rollbackOptimisticSend(req)
                                _state.update { it.copy(isStreaming = false, isWaitingFirstToken = false) }
                            }
                        }
                    }
                } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // 消费者被非预期异常打断:记录后继续消费(循环重启)
                    Logger.e("ChatVM", "发送队列消费者异常,重启消费: ${e.message}", e)
                }
            }
        }

        // P2-23: 媒体生成工具(generate_image / generate_video / generate_qr_code)已在 App 启动时
        // 由 MediaGenToolsRegistrar 注册进 ToolRegistry(定时任务/群聊/子代理同样可调用),
        // 不再需要在这里注册。此处只安装"结果投递宿主" —— 把生成结果写回当前助手消息,
        // 等价于原 registerMediaTools() 之后 execGenerateImage/Video/QrCode 里与 UI 耦合的部分。
        // 每个 provider/回调与旧实现的对应关系见 ChatMediaGenHost 各构造参数注释。
        mediaGenTools?.installHost(
            ChatMediaGenHost(
                accessor = this,
                sessionRepository = sessionRepository,
                streamCoordinator = streamCoordinator,
                appContext = appContext,
                // 旧 exec* 锚定的 toolAssistantId(生成开始前确定目标助手消息;每轮 streamRound 同步更新)
                toolAssistantIdProvider = { toolAssistantId },
                // 旧 exec* 的 activeToolSessionId ?: currentSessionIdForApproval():
                // 既用于 isToolSessionDisplayed() 判断显示焦点,也用于媒体落库的会话 id
                toolSessionIdProvider = { activeToolSessionId ?: currentSessionIdForApproval() },
                // 旧 exec* 入口捕获、写媒体前校验的 toolGenerationToken(A-13 代际令牌)
                generationTokenProvider = { toolGenerationToken },
                // 旧 exec* 里的 updateAssistant(assistantId, content, isStreaming = true)
                updateAssistant = { id, content -> updateAssistant(id, content, isStreaming = true) },
                // 旧 exec* 的 persistToolMessageMedia(S-01: 含媒体消息立即落盘)
                persistMediaMessage = { sessionId, id -> persistToolMessageMedia(sessionId, id) },
                // 旧 exec* 的 toolMediaMessages.add(C-17: 登记本代媒体消息供收尾兜底落盘)
                registerMediaMessage = { id -> toolMediaMessages.add(id) },
            ),
        )
        // v1.201: 订阅委派链路 + 暂停请求,同步到 UiState
        viewModelScope.launch {
            delegationChainTracker.chains.collect { all ->
                val roots =
                    all.values
                        .filter { it.parentRequestId == null }
                        .sortedBy { it.startedAt }
                _state.update { it.copy(delegationChain = roots) }
            }
        }

        viewModelScope.launch {
            val visibleSession = _state.map { state ->
                displayedSessionId(state)?.takeUnless { state.isSwitchingSession }
            }.distinctUntilChanged()
            val readySession = combine(
                visibleSession, chatGenerationManager.activeGenerations, settings.currentSpaceIdFlow,
                _state.map { it.currentAssistant?.id to it.isStreaming }.distinctUntilChanged(),
                messages.map { rows -> rows.map { it.id } }.distinctUntilChanged(),
            ) { sessionId, running, _, assistant, _ ->
                sessionId?.takeUnless { assistant.second || it in running }
            }
            combine(deferredResultStore.completedTasks, readySession) { _, sessionId -> sessionId }
                .collect { sessionId ->
                    if (sessionId == null) return@collect
                    if (sessionId.isBlank()) return@collect
                    deferredReceiptWrites.withLock {
                        val tasks = deferredResultStore.pendingCompletions(sessionId)
                        for (task in tasks) {
                            if (displayedSessionId() != sessionId || _state.value.isSwitchingSession) break
                            resultOf { persistDeferredCompletion(sessionId, task) }
                                .onError { _, error -> Logger.w("ChatVM", "子任务回执写入或签收失败，保留待重投回执", error) }
                        }
                    }
                }
        }

        viewModelScope.launch {
            val visibleSession = _state.map { state ->
                displayedSessionId(state)?.takeUnless { it.isBlank() || state.isSwitchingSession }
            }.distinctUntilChanged()
            combine(
                deferredResultStore.tasks, visibleSession, settings.currentSpaceIdFlow,
                _state.map { it.currentAssistant?.id }.distinctUntilChanged(),
            ) { tasks, session, space, owner ->
                tasks.filterValues { task ->
                    val terminal = task.terminal
                    terminal == null || !task.waitCancelled && terminal.owns(task, session.orEmpty(), owner, space)
                } to session
            }
                .collect { (tasks, session) ->
                    val threads = if (session == null) emptyList() else resultOf { subagentThreadStore.listActiveThreads() }
                        .onError { _, cause -> Logger.w("ChatVM", "无法加载子会话", cause) }.getOrNull().orEmpty()
                    val activity = SubagentActivity.scoped(session, threads, tasks.values)
                    _state.update { state ->
                        val current = displayedSessionId(state)?.takeUnless { state.isSwitchingSession }
                        if (current != session && session != null) state else state.copy(
                            activeSubagentThreads = activity.threads.filterNot { it.threadId in closedSubagentThreads },
                            pendingSubagentTasks = activity.pending,
                        )
                    }
                }
        }
    }

    /** v1.201: 用户提交委派暂停决策。 */
    fun submitPauseDecision(requestId: String, response: io.zer0.muse.tools.DelegationPauseManager.PauseResponse) {
        delegationPauseManager.submitDecision(requestId, response)
    }

    /**
     * 产品界面只转发从活跃暂停流取得的原请求；可信身份仍由管理器保存的待决请求复核。
     * 先查持久终态再提交，重启后的旧请求只能得到拒绝，不能重新注册或恢复执行。
     */
    suspend fun submitPauseDecision(
        request: io.zer0.muse.tools.DelegationPauseManager.PauseRequest,
        response: io.zer0.muse.tools.DelegationPauseManager.PauseResponse,
    ): Boolean {
        val bound = boundPauseRequestForDecision(delegationPauseManager.activePauses.value, request) ?: return false
        val origin = bound.origin ?: return false
        return delegationPauseManager.submitDecisionAndRecord(request.requestId, response, origin)
    }

    /** v1.201: 用户取消进行中的委派。 */
    fun cancelDelegation(requestId: String) {
        delegationPauseManager.cancelDelegation(requestId)
    }

    /**
     * v1.202: 取消后台子 agent 任务。
     *
     * 通过 [DeferredResultStore.abort] 把任务标记为 ABORTED,
     * 后台 SkillExecutor 检查到状态变化后会停止推进。
     */
    fun cancelSubagentTask(taskId: String) {
        val state = _state.value
        val session = displayedSessionId(state)?.takeUnless { it.isBlank() || state.isSwitchingSession } ?: return
        if (state.pendingSubagentTasks.none { it.taskId == taskId && it.parentSessionId == session }) return
        val task = deferredResultStore.getTask(taskId)?.takeIf { it.parentSessionId == session } ?: return
        val terminal = task.terminal
        if (terminal == null) {
            deferredResultStore.abort(taskId)
            return
        }
        viewModelScope.launch {
            deferredReceiptWrites.withLock {
                if (displayedSessionId() != session || _state.value.isSwitchingSession ||
                    !terminal.owns(task, session, _state.value.currentAssistant?.id, settings.currentSpaceIdFlow.first())
                ) return@withLock
                resultOf {
                    withContext(Dispatchers.IO) { deferredResultStore.cancelWaiter(taskId, task.origin?.runId) }
                }.onError { _, _ -> Logger.w("ChatVM", "停止等待未保存，仍保留回信") }
            }
        }
    }

    fun closeSubagentThread(threadId: String) {
        val session = displayedSessionId()?.takeIf(String::isNotBlank) ?: return
        fun canClose(): Boolean = displayedSessionId() == session && !_state.value.isSwitchingSession &&
            _state.value.activeSubagentThreads.any { it.threadId == threadId && it.parentSessionId == session } &&
            deferredResultStore.tasks.value.values.none {
                it.threadId == threadId && it.status == io.zer0.muse.tools.DeferredResultStore.TaskStatus.PENDING
            }
        if (!canClose()) return
        viewModelScope.launch {
            val closed = resultOf {
                subagentThreadStore.getThread(threadId)?.parentSessionId == session && canClose() &&
                    subagentThreadStore.close(threadId)
            }.onError { _, error -> Logger.w("ChatVM", "关闭子会话失败", error) }.getOrNull()
            if (closed != true) {
                if (canClose()) MuseToast.show(appContext.getString(R.string.common_save_failed))
                return@launch
            }
            closedSubagentThreads.add(threadId)
            _state.update { st ->
                st.copy(activeSubagentThreads = st.activeSubagentThreads.filterNot { it.threadId == threadId })
            }
        }
    }

    /**
     * 审计修复 (用户反馈): 发送队列单条消息消费逻辑。
     * 从原消费者循环体内抽出,由外层永不死亡的 while 循环逐条调用。
     * 逻辑与原实现完全一致:会话切换跳过 + appendMessage 自动重试 + launchStream。
     */
    fun updateInput(text: String) = updateInput(text, imageBase64 = null)

    private fun updateInput(text: String, imageBase64: String?) {
        val current = _state.value
        if (current.isSwitchingSession || isComposerQueueChanging || ProcessWriteGate.restoring || mirrored(current)) return
        if (VerificationPrivacy.refuseInput(text)) {
            MuseToast.show(VerificationPrivacy.USER_ONLY)
            return
        }
        inputController.updateInput(text, imageBase64)
        persistDraftDebounced(text)
    }

    private fun registerComposerSubmission(sessionId: String, submission: Deferred<Boolean>) {
        draftWrites.remove(sessionId)?.cancel()
        composerSubmissions[sessionId] = submission
        submission.invokeOnCompletion {
            viewModelScope.launch {
                if (composerSubmissions[sessionId] === submission) composerSubmissions.remove(sessionId)
            }
        }
    }

    private suspend fun commitComposerSubmission(
        entity: io.zer0.muse.data.session.MessageOutboxEntity,
        generation: Long,
        composer: ComposerDraftSnapshot,
    ) {
        draftWriteMutex.withLock {
            val submittedDraft = sessionRepository.readComposerDraft(entity.sessionId)
            val accepted = resultOf { sessionRepository.acceptOutbox(entity, generation, submittedDraft) }
            if (accepted.isError) {
                val draft = composer.toDraft()
                resultOf {
                    sessionRepository.returnOutboxToDraft(
                        sessionId = entity.sessionId,
                        outboxId = entity.id,
                        userMessageId = entity.userMessageId,
                        buildDraft = { refs -> draft.copy(imageRefs = refs).encode() },
                        images = composer.images,
                        generation = generation,
                        allowMissingOutbox = true,
                        expectedDraft = submittedDraft,
                    )
                }.onError { _, error -> Logger.w("ChatVM", "Could not save the composer after a failed submission", error) }
                accepted.getOrThrow()
            }
        }
    }

    private fun persistDraftDebounced(text: String, immediate: Boolean = false): Deferred<Boolean>? {
        val st = _state.value
        val sessionId = displayedSessionId(st) ?: return null
        return enqueueComposerDraftWrite(sessionId, ChatInputDraft.capture(st, st.inputHistoryDraft ?: text), st.pendingImages, immediate)
    }

    private var handoffMirror: HandoffDraftMirror? = null

    private fun mirrored(state: ChatUiState): Boolean =
        handoffMirror?.covers(displayedSessionId(state), state.isAgentMode) == true

    internal fun handoffSession(state: ChatUiState = _state.value): HandoffSession? =
        if (state.isSwitchingSession || ProcessWriteGate.restoring) null else HandoffSession(
            displayedSessionId(state), state.currentAssistant?.id, state.isAgentMode, ProcessWriteGate.generation,
        )

    internal suspend fun handoffReturnSource(session: HandoffSession): HandoffReturnSource? {
        fun current() = !ProcessWriteGate.restoring && ProcessWriteGate.generation == session.generation
        if (!current()) return null
        val id = session.id ?: return null
        val owner = session.assistant ?: return null
        val space = settings.currentSpaceIdFlow.first()
        val row = sessionRepository.getSearchConversation(id) ?: return null
        if (row.archived || row.isAgentSession != session.agent || row.assistantId != owner ||
            assistantRepository.getById(owner)?.enabled != true || space.isBlank() || !current()
        ) return null
        return HandoffReturnSource(session, row.createdAt, space)
    }

    internal fun leaveHandoffForHome() {
        // 冷启首次会话列表可能晚到，不能再把搜索时查看的会话设为当前页。
        initializing = true
        sessionController.detachHandoff()
        openRecentConversations()
    }

    internal fun markHandoffMirror(
        session: HandoffSession,
        owner: String,
        awaitWriter: suspend () -> Boolean,
    ) {
        val source = _state.value
        if (session.agent && session == handoffSession(source)) {
            handoffMirror = HandoffDraftMirror(owner, session, awaitWriter)
        }
    }

    internal fun releaseHandoffMirror(owner: String) {
        if (handoffMirror?.owner == owner) handoffMirror = null
    }

    private fun flushComposerDraft(source: ChatUiState): Deferred<Boolean>? {
        val sessionId = displayedSessionId(source) ?: return null
        composerQueueWrite.value?.takeIf { it.sessionId == sessionId }?.let { return it.finished }
        // 过期的副本仍然不可写，不能在换库后把它当成刚编辑的新输入。
        if (mirrored(source) || ProcessWriteGate.restoring) return null
        if (source.isSwitchingSession || !source.hasPendingComposerDraft()) {
            return draftWrites[sessionId] ?: composerSubmissions[sessionId]
        }
        return enqueueComposerDraftWrite(sessionId, ChatInputDraft.capture(source), source.pendingImages, immediate = true)
    }

    private fun enqueueComposerDraftWrite(
        sessionId: String,
        draft: ChatInputDraft,
        images: List<String>,
        immediate: Boolean,
    ): Deferred<Boolean>? {
        if (ProcessWriteGate.restoring) return null
        val generation = ProcessWriteGate.generation
        if (mirrored(_state.value) && displayedSessionId() == sessionId) return null
        if (draft.refusesSubmission()) {
            // A restored private draft can be left untouched. A changed draft must never be reported as saved.
            if (!immediate) return CompletableDeferred(false)
            return viewModelScope.async(Dispatchers.IO) {
                val existing = ChatInputDraft.decode(sessionRepository.readComposerDraft(sessionId))
                existing.copy(revision = null, branchId = null, imageRefs = emptyList()) == draft &&
                    images == sessionRepository.readDraftImages(existing.imageRefs)
            }
        }
        draftWrites[sessionId]?.cancel()
        val submission = composerSubmissions[sessionId]
        val versionedDraft = draft.withRevision().copy(branchId = _conversationTree.value.draftBranchId)
        val write = viewModelScope.async(Dispatchers.IO) {
            // Edits made after Send must land after the submitted draft is cleared.
            submission?.join()
            if (!immediate && draft.text.isNotEmpty()) delay(DRAFT_PERSIST_DEBOUNCE_MS)
            draftWriteMutex.withLock {
                if (ProcessWriteGate.restoring || generation != ProcessWriteGate.generation) return@withLock false
                resultOf {
                    if (images.isEmpty()) {
                        sessionRepository.saveInputDraft(sessionId, if (versionedDraft.hasContent) versionedDraft.encode() else "")
                    } else {
                        sessionRepository.saveComposerDraft(sessionId, images) { refs -> versionedDraft.copy(imageRefs = refs).encode() }
                    }
                }
                    .onError { _, cause -> Logger.w("ChatVM", "保存输入草稿失败", cause) }
                    .isSuccess
            }
        }
        draftWrites[sessionId] = write
        write.invokeOnCompletion {
            viewModelScope.launch { if (draftWrites[sessionId] === write) draftWrites.remove(sessionId) }
        }
        return write
    }

    /** 核对弹窗里的“恢复为副本”入口：只在当前会话、分支、草稿与恢复世代均未变且输入为空时写入。 */
    internal val outboxCopyEntry: OutboxCopyEntry = object : OutboxCopyEntry {
        override suspend fun capture(sessionId: String): OutboxCopyTarget? = captureOutboxCopyTarget(sessionId)

        override suspend fun restore(guard: OutboxCopyTarget, outboxId: String): OutboxCopyOutcome =
            restoreOutboxCopyFor(guard, outboxId)
    }

    private suspend fun captureOutboxCopyTarget(sessionId: String): OutboxCopyTarget? {
        val state = _state.value
        if (ProcessWriteGate.restoring || isComposerQueueChanging || state.isSwitchingSession || mirrored(state)) return null
        if (displayedSessionId(state) != sessionId || sessionId in deletingChatSessions) return null
        if (sessionId in generationState.activeOutboxRequests || chatGenerationManager.isStreaming(sessionId)) return null
        val generation = ProcessWriteGate.generation
        val stored = resultOf { sessionRepository.readComposerDraft(sessionId) }
            .onError { _, error -> Logger.w("ChatVM", "Could not read the stored draft for outbox copy", error) }
            .getOrNull() ?: return null
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return null
        val live = _state.value
        if (live.isSwitchingSession || displayedSessionId(live) != sessionId || mirrored(live)) return null
        return OutboxCopyTarget(sessionId, _conversationTree.value.draftBranchId, stored, generation)
    }

    private fun outboxCopyInputEmpty(state: ChatUiState): Boolean =
        state.input.isEmpty() && state.inputHistoryDraft == null && state.pendingImages.isEmpty() &&
            state.pendingDocuments.isEmpty() && state.replyingTo == null && state.replyQuoteOverride == null

    private suspend fun restoreOutboxCopyFor(guard: OutboxCopyTarget, outboxId: String): OutboxCopyOutcome {
        val host = object : OutboxCopyHost {
            override suspend fun currentTarget(sessionId: String): OutboxCopyTarget? = captureOutboxCopyTarget(sessionId)

            override suspend fun readOutbox(sessionId: String): List<io.zer0.muse.data.session.MessageOutboxEntity> =
                resultOf { sessionRepository.getPendingOutbox(sessionId) }
                    .onError { _, error -> Logger.w("ChatVM", "Could not read pending sends for outbox copy", error) }
                    .getOrNull().orEmpty()

            override suspend fun recoverImages(send: RestoredSend): List<String>? = recoverOutboxCopyImages(send)

            override fun inputEmpty(): Boolean = outboxCopyInputEmpty(_state.value)

            override suspend fun writeCopy(guard: OutboxCopyTarget, images: List<String>, draft: ChatInputDraft): Boolean =
                writeOutboxCopy(guard, images, draft)
        }
        return restoreOutboxCopy(outboxId, guard, host)
    }

    private suspend fun recoverOutboxCopyImages(send: RestoredSend): List<String>? {
        val stored = send.images
        if (stored.isEmpty()) return emptyList()
        if (stored.none { it.startsWith("file://") }) return stored
        val images = resultOf { sessionRepository.readDraftImages(stored) }
            .onError { _, error -> Logger.w("ChatVM", "Could not read pending send images for outbox copy", error) }
            .getOrNull() ?: return null
        return images.takeIf { it.size == stored.size }
    }

    /** 只写草稿与输入栏，不删除也不重投发送箱里的原记录。 */
    private suspend fun writeOutboxCopy(guard: OutboxCopyTarget, images: List<String>, draft: ChatInputDraft): Boolean {
        val sessionId = guard.sessionId
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != guard.generation || isComposerQueueChanging ||
            sessionId in deletingChatSessions || mirrored(_state.value) ||
            sessionId in generationState.activeOutboxRequests || chatGenerationManager.isStreaming(sessionId)
        ) {
            return false
        }
        composerSubmissions[sessionId]?.join()
        draftWrites[sessionId]?.join()
        fun current(state: ChatUiState): Boolean =
            !state.isSwitchingSession && !mirrored(state) && displayedSessionId(state) == sessionId &&
                _conversationTree.value.draftBranchId == guard.branchId && outboxCopyInputEmpty(state) &&
                !ProcessWriteGate.restoring && ProcessWriteGate.generation == guard.generation
        val saved = draftWriteMutex.withLock {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != guard.generation) return@withLock false
            if (captureOutboxCopyTarget(sessionId) != guard) return@withLock false
            if (!outboxCopyInputEmpty(_state.value)) return@withLock false
            resultOf {
                if (draft.refusesSubmission()) return@resultOf false
                val copy = draft.copy(branchId = guard.branchId)
                sessionRepository.saveOutboxCopyIfEmpty(sessionId, guard.generation, images, { current(_state.value) }) { refs ->
                    copy.copy(imageRefs = refs).encode()
                }
                true
            }.onError { _, error -> Logger.w("ChatVM", "Could not save the outbox copy as draft", error) }
                .getOrNull() == true
        }
        if (!saved) return false
        val restoredDraft = draft.copy(imageRefs = images)
        var restored = false
        _state.updateAndGet { state ->
            restored = current(state)
            if (restored) {
                state.copy(
                    input = draft.text,
                    pendingImages = images,
                    pendingDocuments = draft.documents,
                    replyingTo = draft.reply?.toSourceMessage(),
                    replyQuoteOverride = draft.reply?.customText,
                    hasDraft = restoredDraft.hasContent || images.isNotEmpty(),
                    inputHistoryDraft = null,
                    inputHistoryIndex = null,
                )
            } else {
                state
            }
        }
        if (restored) composerDraftGeneration += 1
        return restored
    }

    /** Keep the editor unchanged until its replacement and the queue have both been stored. */
    private suspend fun persistComposerQueueChange(change: ComposerQueueChange): Boolean {
        if (change.composer?.toDraft()?.refusesSubmission() == true ||
            change.added.any { VerificationPrivacy.refuseInput(it.outgoingText()) }
        ) return false
        val sessionId = change.sessionId
        composerSubmissions[sessionId]?.join()
        draftWrites[sessionId]?.join()
        return draftWriteMutex.withLock {
            resultOf {
                val draft = change.composer?.let { composer ->
                    val stored = composer.toDraft().copy(imageRefs = sessionRepository.persistQueueImages(sessionId, composer.images))
                    if (stored.hasContent) stored.encode() else ""
                }
                sessionRepository.saveComposerQueueChange(
                    sessionId = sessionId,
                    generation = change.generation,
                    removeIds = change.removed.map(Uuid::toString),
                    draft = draft,
                    queued = change.added.map { it.toStoredQueueEntry(sessionRepository) },
                )
                if (draft != null) composerDraftGeneration += 1
            }.onError { _, cause ->
                Logger.w("ChatVM", "Could not save the pending send queue", cause)
                MuseToast.show(appContext.getString(R.string.chat_queue_save_failed))
            }.isSuccess
        }
    }

    private suspend fun applyComposerQueueChange(change: suspend () -> Boolean): Boolean {
        val sessionId = displayedSessionId() ?: return false
        if (isComposerQueueChanging || _state.value.isSwitchingSession || sessionId in deletingChatSessions) return false
        val finished = CompletableDeferred<Boolean>()
        composerQueueWrite.value = ComposerQueueWrite(sessionId, finished)
        var saved = false
        try {
            saved = change()
            return saved
        } finally {
            composerQueueWrite.value = null
            finished.complete(saved)
        }
    }

    fun enqueuePendingSend() {
        if (visualAttachmentsStillImporting() || inquiry(snapshot, displayedSessionId())) return
        viewModelScope.launch { applyComposerQueueChange { inputController.enqueuePendingSend() } }
    }

    internal fun prepareDraftSplit(): ChatDraftSplitPreview? {
        if (visualAttachmentsStillImporting()) return null
        val state = snapshot
        val recipient = composerRecipient() ?: return null
        if (state.isDrawMode || displayedSessionId(state) == null) return null
        val composer = state.currentComposerSnapshot()
        val split = splitChatBubbleText(composer.input)
        if (split.size < 2) {
            MuseToast.show(appContext.getString(R.string.chat_draft_split_unavailable))
            return null
        }
        val bubbles = if (split.size <= MAX_PENDING_SEND_QUEUE) split else {
            split.take(MAX_PENDING_SEND_QUEUE - 1) + split.drop(MAX_PENDING_SEND_QUEUE - 1).joinToString("\n\n")
        }
        return ChatDraftSplitPreview(recipient, composer, bubbles)
    }

    internal suspend fun saveDraftSplit(preview: ChatDraftSplitPreview): Boolean = viewModelScope.async {
        if (visualAttachmentsStillImporting()) return@async false
        if (preview.recipient != composerRecipient() || preview.composer != snapshot.currentComposerSnapshot()) {
            MuseToast.show(appContext.getString(R.string.chat_draft_split_changed))
            return@async false
        }
        applyComposerQueueChange { inputController.enqueuePendingSend(preview) }
    }.await()

    /** 移除当前会话中指定的待发送消息。 */
    fun removePendingSend(id: Uuid) {
        viewModelScope.launch { applyComposerQueueChange { inputController.removePendingSend(id) } }
    }

    /**
     * 单独发送当前会话中指定的待发送消息。
     *
     * 先出队再入发送管道,避免重入导致重复发送。
     */
    fun sendPendingSend(id: Uuid) {
        if (!isComposerQueueChanging && displayedSessionId() !in deletingChatSessions) inputController.sendPendingSend(id)
    }

    internal fun sendPendingGroup(ids: List<Uuid>) {
        if (!isComposerQueueChanging && displayedSessionId() !in deletingChatSessions) inputController.sendPendingGroup(ids)
    }

    suspend fun editPendingSend(id: Uuid, text: String): Boolean =
        viewModelScope.async { applyComposerQueueChange { inputController.editPendingSend(id, text) } }.await()

    /** 清空当前会话的待发送队列。 */
    fun clearPendingQueue(sessionId: String?) {
        viewModelScope.launch { applyComposerQueueChange { inputController.clearPendingQueue(sessionId) } }
    }

    /**
     * v1.0.47 P5: 输入框上/下箭头回调,遍历本会话输入历史。
     *
     * 约定:[ChatUiState.inputHistory] 按"新→旧"顺序存储(index 0 = 最近一条)。
     * - direction < 0(上箭头):向更旧的历史移动
     *   - 当前未在导航中(index==null):跳到 index 0(最近一条)
     *   - 当前在 index i:跳到 i+1(更旧);已到末尾则不动
     * - direction > 0(下箭头):向更新的历史移动
     *   - 当前在 index 0:退出导航,清空输入
     *   - 当前在 index i>0:跳到 i-1
     *   - 未在导航中:不动
     * - direction == 0:无操作
     * - 历史为空时直接返回
     *
     * 用户手动编辑输入(见 [updateInput])会重置 [ChatUiState.inputHistoryIndex] 为 null,
     * 再次按上箭头会从最近一条开始。
     */
    fun navigateInputHistory(direction: Int): Boolean =
        !isComposerQueueChanging && inputController.navigateInputHistory(direction)

    private fun modelBindingForSession(source: ChatUiState): GenerationModelBinding {
        val sessionId = displayedSessionId(source)
        return streamCoordinator.resolveModelBinding(
            snapshot = source,
            assistant = source.currentAssistant,
            modelOverride = sessionId?.let { sessionModelOverrides[it] },
            providerOverride = sessionId?.let { sessionProviderOverrides[it] },
            fallbackModelId = globalSelectedModelId,
            fallbackProviderId = globalActiveProviderId,
        )
    }

    internal fun missingFirstChatModelSetup(source: ChatUiState): FirstChatModelSetup? {
        val binding = modelBindingForSession(source)
        val model = binding.model
        val provider = binding.providerConfig
        val routeReady = model != null && provider != null && !model.catalogUnavailable &&
            model.id !in provider.hiddenModelIds && provider.hasProviderCredentials(model.id)
        return resolveFirstChatModelSetup(
            providers = source.providers,
            requestedProviderId = binding.requestedProviderId ?: source.activeProviderId,
            requestedModelId = binding.requestedModelId ?: source.selectedModelId,
            routeReady = routeReady,
        ).takeUnless { it.status == FirstChatModelStatus.READY }
    }

    internal fun cancelUnsubmittedModelSetupSend() = generationController.cancelUnsubmittedModelSetupSend()

    private fun contextModel(source: ChatUiState): Model? =
        modelBindingForSession(source).model?.let { io.zer0.ai.registry.ModelRegistry.enhanceModel(it) }

    internal fun modelPickerSelection(source: ChatUiState): io.zer0.muse.ui.assistant.ChatModelPickerSelection {
        val defaultModel = streamCoordinator.resolveModelBinding(
            snapshot = source.copy(activeProviderId = globalActiveProviderId, selectedModelId = globalSelectedModelId),
            assistant = null,
            modelOverride = null,
            providerOverride = null,
            fallbackModelId = globalSelectedModelId,
            fallbackProviderId = globalActiveProviderId,
        ).model?.reference()
        val sessionId = displayedSessionId(source)
        val hasOverride = sessionId != null &&
            (sessionModelOverrides.containsKey(sessionId) || sessionProviderOverrides.containsKey(sessionId))
        val current = modelBindingForSession(source).model?.reference()
        val assistant = source.currentAssistant?.takeIf { it.enabled }
        val assistantDefault = assistant?.let {
            streamCoordinator.resolveModelBinding(
                snapshot = source.copy(activeProviderId = globalActiveProviderId, selectedModelId = globalSelectedModelId),
                assistant = it,
                modelOverride = null,
                providerOverride = null,
                fallbackModelId = globalSelectedModelId,
                fallbackProviderId = globalActiveProviderId,
            ).model?.reference()
        }
        return io.zer0.muse.ui.assistant.ChatModelPickerSelection(defaultModel, current, hasOverride, assistantDefault)
    }

    internal suspend fun estimateContextUsage(): TokenCountSnapshot? {
        val source = _state.value
        if (source.isSwitchingSession || !source.tokenEstimateEnabled) return null
        val switchToken = switchGuard.currentToken()
        val sessionId = displayedSessionId(source)
        val assistant = source.currentAssistant
        val model = contextModel(source)
        val messages = _messages.value
        val prompt = systemPromptCache.contextPromptFor(sessionId, assistant?.id)
        val checkpoint = sessionId?.let { id ->
            val spaceId = settings.currentSpaceIdFlow.first()
            checkpointReader.get(id)?.takeIf {
                io.zer0.muse.data.assistant.AssistantMemoryAccessPolicy.canUseContextCheckpoint(
                    checkpointAssistantId = it.assistantId,
                    currentAssistantId = assistant?.id,
                    checkpointSpaceId = it.spaceId,
                    currentSpaceId = spaceId,
                )
            }
        }
        val draft = if (source.input.isNotBlank() || source.pendingImages.isNotEmpty()) {
            UIMessage(role = MessageRole.USER, content = source.input, imageBase64List = source.pendingImages)
        } else {
            null
        }
        val configuredSize = assistant?.contextMessageSize?.coerceAtLeast(1) ?: 20
        val contextSize = if (settings.experimentsCache.longMemoryCompression) (configuredSize / 2).coerceAtLeast(5) else configuredSize
        val snapshot = withContext(Dispatchers.Default) {
            val projected = io.zer0.muse.transformer.ContextCheckpointMerge.apply(messages, checkpoint).messages
            val target = model?.let { currentModel ->
                source.providers.firstOrNull { it.id == currentModel.providerId }?.reasoningReplayIdentity(currentModel.id)
            }
            val history = ModelSwitchHistoryPolicy.sanitize(projected, model?.id, target)
            val window = buildContextWindow(history + listOfNotNull(draft), contextSize)
            val definitions = if (sessionId != null && !source.chatPreferences.pauseToolExecution &&
                io.zer0.muse.data.plugin.ToolPkgPrompts.hasEstimateToolHooks()
            ) resultOf { streamCoordinator.estimateToolDefinitions(assistant) }.onError { _, error ->
                Logger.w("ChatVM", "Could not read candidate tools for prompt estimation", error)
            }.getOrNull().orEmpty() else emptyList()
            val base = io.zer0.muse.data.plugin.ToolPkgPrompt(composeSystemPromptMessages(prompt, "") + window, definitions)
            val prepared = io.zer0.muse.data.plugin.ToolPkgPrompts.prepare(base, sessionId, assistant?.id, estimate = true)
            val estimated = if (prepared === base) window else prepared.modelHistory()
            val estimatePrompt = if (prepared === base) prompt else ""
            val schemaTokens = if (prepared === base) 0 else io.zer0.muse.util.TokenEstimator.estimateToolDefinitions(prepared.modelTools())
            TokenCountSnapshot(
                inputTokens = estimated.firstOrNull { it.id == draft?.id }?.let {
                    ContextTokenUsage.estimateMessages(listOf(it))
                } ?: 0,
                contextTokens = ContextTokenUsage.estimateLocally(estimated.filterNot { it.id == draft?.id }, estimatePrompt) + schemaTokens,
                contextWindow = effectiveContextWindowTokens(model, fallbackTokens = 0).takeIf { it > 0 },
                modelName = model?.let { it.name.ifBlank { it.id } },
            )
        }
        val current = _state.value
        return snapshot.takeIf {
            !switchGuard.isStale(switchToken) && displayedSessionId(current) == sessionId &&
                current.isAgentMode == source.isAgentMode && current.currentAssistant?.id == assistant?.id &&
                current.selectedModelId == source.selectedModelId && current.activeProviderId == source.activeProviderId
        }
    }

    /**
     * v2.x: 委员会 — 从主对话随时召唤一组助手开临时群聊讨论,结论自动回灌本条会话。
     *
     * 流程:创建临时群聊 → 以议题触发轮转 → 自动总结 → 通过 DeferredResultStore
     * 把结论作为 interlude 注入当前会话(用户可在群聊页查看完整讨论过程)。
     *
     * @param memberIds 参与讨论的助手 id(≥2)
     * @param topic 讨论议题
     */
    fun launchCommittee(memberIds: List<String>, topic: String) {
        val scheduler = groupChatScheduler ?: return
        val repository = groupChatRepository ?: return
        val sessionId = displayedSessionId(state.value)?.takeIf(String::isNotBlank) ?: return
        if (state.value.isSwitchingSession || memberIds.distinct().size < 2 || topic.isBlank()) return
        val taskId = "committee-" + java.util.UUID.randomUUID().toString()
        val chatName =
            resolveAuditStateString(R.string.code_more_committee, arrayOf()) + " · " +
                MuseDateFormats.dateTimeShort()
                    .format(java.util.Date())
        deferredResultStore.defer(
            taskId,
            sessionId,
            null,
            resolveAuditStateString(R.string.code_more_committee, arrayOf()),
            topic.take(60),
        )
        val producer = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                val committeeChatId = repository.createChat(chatName, memberIds)
                if (!scheduler.discussCommittee(committeeChatId, topic)) {
                    deferredResultStore.fail(taskId, resolveAuditStateString(R.string.schedule_execution_failed, arrayOf()))
                    return@launch
                }
                val recent = repository.getRecentMessages(committeeChatId, 10)
                val summary = recent.lastOrNull { it.messageType == "summary" }?.body
                if (summary != null) {
                    deferredResultStore.resolve(
                        taskId,
                        resolveAuditStateString(R.string.code_more_committee_conclusion, arrayOf(chatName, summary)),
                    )
                } else {
                    deferredResultStore.resolve(
                        taskId,
                        resolveAuditStateString(R.string.code_more_committee_no_summary, arrayOf(chatName, topic)),
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("ChatVM", "委员会执行失败", e)
                deferredResultStore.fail(taskId, e.message ?: resolveAuditStateString(R.string.schedule_execution_failed, arrayOf()))
            }
        }
        producer.invokeOnCompletion { error ->
            if (error is kotlinx.coroutines.CancellationException) deferredResultStore.abort(taskId)
        }
        deferredResultStore.attachJob(taskId, producer)
        producer.start()
    }

    /** 清空全部错误(向后兼容入口,UI"关闭"按钮调用)。 */
    fun clearError() {
        clearErrors()
    }

    /** P5-D/E: UI 层报告错误(语音失败、文件解析失败等)。走 addError,可恢复类会自动消失。 */
    fun reportError(msg: String) {
        addError(ChatErrorType.UNKNOWN, msg)
    }

    // ── v0.49: 多错误管理 ──────────────────────────────────────────────────

    /**
     * v2.6.8: 应用是否处于前台(驱动错误横幅的“可见后才计时”)。
     *
     * 由 MuseApp 的 ProcessLifecycleOwner 观察者通过 [onAppBackground] / [onAppForeground]
     * 维护。默认 true —— 进程活着且没人通知过退后台时,假定用户在看着。
     *
     * 为什么计时需要它:切后台后“自动消失”等于用户根本没看到就被清掉。
     */
    private val appForegroundFlow = MutableStateFlow(true)

    /**
     * 追加一条错误到 [ChatUiState.errors]。
     *
     * 自动消失规则(v2.6.8 重写,原为固定 5 秒):
     *  1. 只对 [shouldAutoDismissError] 为 true 的错误计时 —— 可恢复 **且**
     *     不属于工具/模型/凭证这类需要用户决策的类别;
     *  2. 计时从“错误真的显示在顶部”那一刻开始,而不是从 addError 那一刻:
     *     监听 [ChatUiState] + 前台标记,等 [resolveErrorVisibility] 返回 VISIBLE 才跑表。
     *     这样压缩 Banner 占位的时间、切后台的时间都不占用阅读窗口;
     *  3. 读秒期间一旦不可见(退后台等)则暂停,回来继续用剩下的窗口;
     *  4. 最多等 [ERROR_VISIBLE_WAIT_MS] 仍未可见则放弃本次自动消失(留给用户手动关)。
     *
     * 旧实现直接 `delay(5000); dismissError(...)`,叠加“压缩 Banner 优先于错误”的
     * 旧策略后,压缩超过 5 秒时这条错误一次都不会出现在屏幕上。
     */
    private fun updateMcpNotice(unavailable: List<io.zer0.muse.mcp.McpServerConfig>) {
        val notice = unavailable.firstOrNull()?.let { server ->
            ChatError(
                type = ChatErrorType.MCP_UNAVAILABLE,
                message = appContext.getString(
                    R.string.mcp_chat_unavailable,
                    unavailable.joinToString(", ") { it.name },
                ),
                mcpServerId = server.id,
            )
        }
        _state.update { state ->
            val otherErrors = state.errors.filterNot { it.type == ChatErrorType.MCP_UNAVAILABLE }
            state.copy(errors = if (notice == null) otherErrors else otherErrors + notice)
        }
    }

    private fun addError(
        type: ChatErrorType,
        message: String,
        isRecoverable: Boolean = true,
        showMessageAsSummary: Boolean = false,
    ) {
        val error = ChatError(
            type = type,
            message = message,
            isRecoverable = isRecoverable,
            showMessageAsSummary = showMessageAsSummary,
        )
        _state.update { it.copy(errors = it.errors + error) }
        if (shouldAutoDismissError(type, isRecoverable)) {
            scheduleAutoDismiss(error.id)
        }
    }

    /**
     * 某条错误当前的可见性流(状态 + 前台标记的合成)。
     *
     * 可见性判定完全交给 [resolveErrorVisibility] —— 与 UI 用的是同一份优先级规则。
     */
    private fun errorVisibilityFlow(errorId: String): Flow<ErrorVisibility> = combine(_state, appForegroundFlow) { state, foreground ->
        resolveErrorVisibility(
            errorStillPresent = state.errors.any { it.id == errorId },
            appInForeground = foreground,
            isCompressing = state.isCompressing,
            showPendingResume = false,
            isConfigured = state.hasConfiguredChatRoute(),
        )
    }.distinctUntilChanged()

    /**
     * 为一条错误安排“可见后计时”的自动消失(规则见 [addError])。
     *
     * 外层等“可见”,内层读秒;读秒期间一旦不可见就回到外层重新等。
     * 不用固定 `delay(15_000)` 一刀切,是因为被压缩 Banner 或后台打断的那段
     * 时间用户看不到字,不应该算进阅读窗口。
     */
    private fun scheduleAutoDismiss(errorId: String) {
        viewModelScope.launch {
            while (true) {
                val firstSeen = withTimeoutOrNull(ERROR_VISIBLE_WAIT_MS) {
                    errorVisibilityFlow(errorId).first { it != ErrorVisibility.PENDING }
                }
                when (firstSeen) {
                    // 等到窗口耗尽仍不可见:不自作主张清掉,让用户自己关。
                    null -> {
                        Logger.w("ChatVM", "错误 ${ERROR_VISIBLE_WAIT_MS}ms 内未可见,放弃自动消失 id=$errorId")
                        return@launch
                    }
                    // 错误已被用户关掉 / 被 clearErrors 清空。
                    ErrorVisibility.GONE -> return@launch
                    else -> Unit
                }
                // 已可见:读满一个阅读窗口;中途不可见则回到外层重等(不消耗窗口)。
                val interrupted = withTimeoutOrNull(ERROR_AUTO_DISMISS_MS) {
                    errorVisibilityFlow(errorId).first { it != ErrorVisibility.VISIBLE }
                }
                when (interrupted) {
                    // 整段窗口内持续可见 → 到点自动消失。
                    null -> {
                        dismissError(errorId)
                        return@launch
                    }
                    ErrorVisibility.GONE -> return@launch
                    else -> Unit
                }
            }
        }
    }

    /** v0.49: 移除指定 id 的错误(用户手动 dismiss)。 */
    fun dismissError(errorId: String) {
        _state.update { it.copy(errors = it.errors.filter { er -> er.id != errorId }) }
    }

    /** v0.49: 清空全部错误。 */
    fun clearErrors() {
        _state.update { it.copy(errors = emptyList()) }
    }

    /**
     * v0.49: 根据异常消息分类错误类型(用于 launchStream 主要 catch 块)。
     *
     * v1.0.1 (P4): 改用 [ProviderError] 类型分类,替代原字符串 contains 匹配。
     * v1.0.27 Phase 5-B: 优先走类型路径 `(throwable as? ProviderException)?.providerError`,
     * 兜底才用 [inferFromMessage] 字符串推断 (向后兼容)。
     *
     *  - ProviderError.Network → NETWORK(IOException / timeout / 连接断开)
     *  - ProviderError.RateLimit → RateLimit(429 / RESOURCE_EXHAUSTED)
     *  - ProviderError.ServerError → NETWORK(5xx / 529 overloaded,可重试)
     *  - ProviderError.AuthError → API_KEY(401 / 403)
     *  - 其余 → UNKNOWN
     */
    private fun classifyErrorType(message: String, throwable: Throwable?): ChatErrorType = classifyErrorTypeStatic(message, throwable)

    /**
     * v1.0.17: 等待网络恢复(StreamInterrupted 智能续传用)。
     *
     * 优先使用 [NetworkMonitor.isOnline] StateFlow(实时反映网络状态);
     * 若 [NetworkMonitor] 不可用则回退到 [isNetworkAvailable] 同步轮询 ConnectivityManager。
     *
     * @param timeoutMs 最大等待时间(毫秒),超时返回 false
     * @return true 表示网络已恢复;false 表示超时未恢复
     */
    private suspend fun waitForNetworkRecovery(timeoutMs: Long): Boolean {
        // 当前已在线则立即返回(避免无谓等待)
        if (networkMonitor.isOnline.value) return true
        // withTimeoutOrNull 超时返回 null → false;轮询期间任一来源显示在线即返回 true
        return kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
            // 轮询网络状态(每 NETWORK_POLL_INTERVAL_MS 检查一次),兼容 NetworkMonitor callback 未触发的场景
            while (!networkMonitor.isOnline.value && !isNetworkAvailable()) {
                kotlinx.coroutines.delay(NETWORK_POLL_INTERVAL_MS)
            }
            true
        } ?: false
    }

    /**
     * v1.0.17: 同步检查网络是否可用(回退方案,当 [NetworkMonitor] 不可用时使用)。
     *
     * 基于 ConnectivityManager.activeNetwork + NET_CAPABILITY_INTERNET 判断,
     * 与 [NetworkMonitor] 的 checkOnline 逻辑一致(但不要求 VALIDATED,更宽松)。
     */
    private fun isNetworkAvailable(): Boolean {
        return try {
            val cm =
                appContext.getSystemService(android.content.Context.CONNECTIVITY_SERVICE)
                    as? android.net.ConnectivityManager ?: return false
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (e: Exception) {
            Logger.w("ChatVM", "isNetworkAvailable check failed: ${e.message}")
            false
        }
    }

    /**
     * 任务 3: 统一网络错误提示文案。
     * 按异常消息关键词分类,给用户更友好的中文提示。
     */
    private fun classifyNetworkError(e: Throwable): String = ErrorMessages.classifyNetworkError(appContext, e)

    // ── v0.45: 上下文 token 占用估算 ──────────────────────────────────────

    /**
     * v0.45: 刷新上下文信息(切换会话/发送/停止/压缩后调用)。
     *
     * 1. 读取当前选中模型的 contextWindow → 写入 contextMaxTokens
     * 2. 重建 system prompt 并缓存(SystemPromptAssembler.build)
     * 3. 立即更新 token 计数
     *
     * 这是 suspend 方法,在 viewModelScope.launch 中调用。
     */
    private suspend fun refreshContextInfo() {
        val source = _state.value
        val switchToken = switchGuard.currentToken()
        val effSessionId = displayedSessionId(source)
        val model = contextModel(source)
        val maxTokens = effectiveContextWindowTokens(model, fallbackTokens = 0)
        // 2. 重建 system prompt(6 步工作流第 1 步,含人格/记忆/工具等)
        // 拆分为静态快照 + 动态时间,静态部分在同一会话内复用。
        val assistant =
            source.currentAssistant
                ?: assistantRepository.getById("default")
        val memoryEnabled = assistant?.memoryEnabled ?: true
        val useGlobalMemory = assistant?.useGlobalMemory ?: false
        val timeReminderEnabled = assistant?.enableTimeReminder ?: true
        val effectiveMemoryEnabled = memoryEnabled && settings.isMemoryEnabled()
        // v1.0.72: 本会话不参考记忆标志
        val sessionIgnoreMemory =
            source.sessions
                .firstOrNull { it.id == effSessionId }?.ignoreMemory ?: false
        val memoryScope = assistant?.id?.takeIf { it.isNotBlank() && it != "default" } ?: "main"
        val memorySpaceId = settings.currentSpaceIdFlow.firstOrNull().orEmpty().ifBlank { "default" }
        // 2.1 重建并缓存静态快照
        val staticSnapshot =
            resultOf {
                systemPromptAssembler.buildStaticSnapshot(
                    assistant = assistant,
                    memoryEnabled = effectiveMemoryEnabled,
                    ignoreMemory = sessionIgnoreMemory,
                    useGlobalMemory = useGlobalMemory,
                    memoryScope = memoryScope,
                    memorySpaceId = memorySpaceId,
                    // 跨会话衔接需要知道当前会话，才能排除它、取「上一条」。
                    sessionId = effSessionId,
                )
            }.getOrNull() ?: ""
        val staticSnapshotKey = generationController.computeFullSnapshotKey(
            assistant = assistant,
            memoryEnabled = effectiveMemoryEnabled,
            useGlobalMemory = useGlobalMemory,
            memoryScope = memoryScope,
            memorySpaceId = memorySpaceId,
            sessionId = effSessionId,
            inputState = source,
        )
        // 2.2 组合完整 system prompt(静态快照 + 当前时间 + 表情包指南)
        val dynamicSection = if (timeReminderEnabled) systemPromptAssembler.buildDynamicSection() else ""
        // v2.x: 表情包使用指南(动态读取;库为空/开关关闭时为空串)
        val stickerGuide = resultOf { systemPromptAssembler.buildStickerGuideSection() }.getOrNull().orEmpty()
        val sysPromptSnapshot =
            buildString {
                if (staticSnapshot.isNotBlank()) append(staticSnapshot)
                if (dynamicSection.isNotBlank()) {
                    if (isNotEmpty()) append("\n\n---\n\n")
                    append(dynamicSection)
                }
                if (stickerGuide.isNotBlank()) {
                    if (isNotEmpty()) append("\n\n---\n\n")
                    append(stickerGuide)
                }
            }
        // 3. 更新 state(contextMaxTokens + contextTokenCount)
        // v1.97 性能修复: TokenEstimator.estimate 是 CPU 密集操作(jtokkit BPE 编码),
        // 对长历史消息列表(200 条 × 几百字符)单次可达 50-200ms。
        // 原先在主线程同步执行,流式期间每秒叠加一次,直接造成卡顿。
        // 现移到 Dispatchers.Default 后台线程执行,结果回主线程写 state。
        val current = _state.value
        if (switchGuard.isStale(switchToken) || displayedSessionId(current) != effSessionId ||
            current.currentAssistant?.id != source.currentAssistant?.id
        ) return
        systemPromptCache.storeStaticPrompt(staticSnapshotKey, staticSnapshot)
        systemPromptCache.storeContextPrompt(effSessionId, source.currentAssistant?.id, sysPromptSnapshot)
        val msgsSnapshot = _messages.value
        // v2.x: 占用口径与流式刷新路径同源（provider 实测优先 + 尾部估算，见 [ContextTokenUsage]），
        // 否则切会话/压缩后写回的是纯估算，会把刚采到的真实水位冲掉。
        val tokenCount =
            withContext(Dispatchers.Default) {
                ContextTokenUsage.estimate(msgsSnapshot, sysPromptSnapshot, model?.id)
            }
        _state.update {
            if (!switchGuard.isStale(switchToken) && displayedSessionId(it) == effSessionId &&
                it.currentAssistant?.id == source.currentAssistant?.id && it.selectedModelId == source.selectedModelId &&
                it.activeProviderId == source.activeProviderId
            ) {
                it.copy(contextMaxTokens = maxTokens, contextTokenCount = tokenCount)
            } else {
                it
            }
        }
    }

    /**
     * v2.x: 当前会话检查点覆盖的消息 id 缓存。
     *
     * 供占用率估算排除"已压缩、不会再发给模型"的消息。用缓存而不是每次查库，是因为
     * 流式过程中占用率会按节流频繁刷新（见 updateContextTokenCount 的调用点）。
     */
    @Volatile
    private var checkpointCoveredIds: Set<String> = emptySet()

    /** 上面那份缓存属于哪个会话（切会话后立刻失效，避免把 A 会话的覆盖集合用到 B 会话）。 */
    @Volatile
    private var checkpointCoveredSessionId: String? = null

    /**
     * 确保覆盖集合与当前显示的会话一致；不一致就重新读一次检查点。
     *
     * 用"惰性自愈"而不是在每个切会话/写检查点的位置都埋一次调用：只要状态对不上，
     * 下一次算占用率时就会自动纠正，不会出现"改了十个地方漏了一个"的长期漂移。
     */
    private suspend fun ensureCheckpointCoveredIds(sessionId: String) {
        if (checkpointCoveredSessionId == sessionId) return
        checkpointCoveredSessionId = sessionId
        refreshCheckpointCoveredIds(sessionId)
    }

    /** 重新读取当前会话的检查点并刷新覆盖集合（写检查点后 / 切换会话后调用）。 */
    private suspend fun refreshCheckpointCoveredIds(sessionId: String) {
        checkpointCoveredIds =
            try {
                val currentSpaceId = runCatching { settings.currentSpaceIdFlow.first() }.getOrDefault("default")
                val checkpoint = checkpointReader.get(sessionId)?.takeIf { candidate ->
                    io.zer0.muse.data.assistant.AssistantMemoryAccessPolicy.canUseContextCheckpoint(
                        checkpointAssistantId = candidate.assistantId,
                        currentAssistantId = _state.value.currentAssistant?.id,
                        checkpointSpaceId = candidate.spaceId,
                        currentSpaceId = currentSpaceId,
                    )
                }
                val covered =
                    if (checkpoint == null) {
                        io.zer0.muse.transformer.CompressionSummaryStore.clear(sessionId)
                        emptySet()
                    } else {
                        val ids =
                            io.zer0.muse.transformer.ContextCheckpointMerge.coveredMessageIds(
                                _messages.value,
                                checkpoint,
                            )
                        // A paged UI window may not contain the persisted boundary yet. In that
                        // case keep the checkpoint authoritative and let the full-history path
                        // hydrate the in-process watermark later.
                        if (ids.isNotEmpty() && checkpoint.summary.isNotBlank()) {
                            io.zer0.muse.transformer.CompressionSummaryStore.remember(
                                sessionId = sessionId,
                                coveredIds = ids,
                                summary = checkpoint.summary,
                            )
                        }
                        ids
                    }
                // 同步界面锚点：分隔线位置 + 累计条数（无检查点时清空，避免残留上一会话的分隔线）
                val boundaryId = checkpoint?.lastCoveredMessageId?.takeIf { it.isNotBlank() }
                // H45: 压缩前后可见范围与恢复点（原文仍可展开，降级本地摘录时标记）。
                ContextCompressionDisplay.update(
                    checkpoint?.let { entity ->
                        computeContextCompressionRange(
                            coveredCount = entity.totalCoveredCount.takeIf { it > 0 } ?: entity.coveredCount,
                            boundaryMessageId = boundaryId,
                            strategy = entity.strategy,
                            totalMessageCount = _messages.value.size,
                        )
                    },
                )
                _state.update {
                    it.copy(
                        contextCheckpointBoundaryId = boundaryId,
                        contextCheckpointTotalCovered = checkpoint?.totalCoveredCount ?: 0,
                    )
                }
                covered
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Logger.w("ChatVM", io.zer0.muse.transformer.CompressionDiagnostics.refreshCoveredIdsFailed(t.message))
                emptySet()
            }
    }

    /**
     * v0.45: 快速更新 token 计数(流式过程中每 200 字符或 1000ms 调用)。
     *
     * 使用已缓存的系统提示，避免流式过程中反复重建。
     * 非流式场景应调用 [refreshContextInfo](会重建 system prompt + 加载 contextWindow)。
     *
     * v1.97 性能修复: 改为 suspend,TokenEstimator.estimate(jtokkit BPE 编码,CPU 密集)
     * 移到 Dispatchers.Default 执行。原先在主线程同步,长历史下单次 50-200ms,
     * 流式期间每秒叠加一次,是卡顿的主要根因。
     */
    private suspend fun updateContextTokenCount() {
        displayedSessionId()?.let { ensureCheckpointCoveredIds(it) }
        generationController.updateContextTokenCount(checkpointCoveredIds)
    }

    /**
     * 退出对话时触发 AI 摘要命名。
     * 仅当标题仍为默认值"新会话"且有至少一轮完整对话时触发。
     */
    fun autoTitleOnExit(sessionId: String) {
        autoTitleSession(sessionId)
    }

    /**
     * 功能2: 对话自动命名。
     *
     * 流式完成后,若会话标题为默认值(如"新会话"或空),调用 LLM 用 6 字以内概括对话。
     * 只在至少有一条 user 消息时触发,避免空对话生成无意义标题。
     */
    private fun autoTitleSession(sessionId: String) {
        val state = _state.value
        val title = state.sessions.firstOrNull { it.id == sessionId }?.title ?: return
        val defaultTitle = appContext.getString(R.string.session_repo_default_title)
        // v2.5.2 fix: 历史遗留的无意义标题（"..." 等字面量）也算未命名，
        // 允许下次退出时重新自动命名，否则旧会话永远顶着省略号。
        val titleIsMeaningless = io.zer0.muse.data.session.isMeaninglessSessionTitle(title)
        if (title.isNotBlank() && title != defaultTitle && !titleIsMeaningless) return
        val messages = sessionRepository.historyForModel(sessionId, _messages.value)
            .filter { it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT }
        if (messages.size < 2) return
        val preview =
            messages.take(4).mapNotNull { msg ->
                val body = io.zer0.muse.transformer.InternalMarkupSanitizer.stripForDisplay(msg.content).take(120).trim()
                if (body.isBlank()) {
                    null
                } else {
                    val speaker = if (msg.role == MessageRole.USER) "[User]" else "[Assistant]"
                    "$speaker $body"
                }
            }.joinToString("\n")
        if (preview.isBlank()) return
        viewModelScope.launch(AppDispatchers.io) {
            // v1.0.52: 读取用户自定义对话命名 prompt(null/空串表示用默认)
            val customTitlePrompt =
                resultOf { settings.customTitlePromptFlow.first() }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
            val configuredLang = settings.getLanguageSync()
            val resolvedLocale = when (configuredLang) {
                "system", "" -> java.util.Locale.getDefault().language
                else -> configuredLang
            }
            val useChinese = io.zer0.muse.transformer.ConversationCompressor.detectChineseConversation(
                messages = messages.take(4),
                appLocale = resolvedLocale,
            )
            val systemPrompt =
                when {
                    customTitlePrompt != null -> customTitlePrompt
                    useChinese ->
                        "你是会话标题助手。请用 4 到 8 个字概括以下对话主题，使用与对话一致的语言，直接输出标题文字，不要加引号、书名号或句末标点。"
                    else ->
                        "You are a conversation title assistant. Summarize the conversation topic " +
                            "in 3 to 6 words in the same language as the conversation. Output only " +
                            "the title text with no quotes or trailing punctuation."
                }
            val titleMessages = listOf(
                UIMessage(role = MessageRole.SYSTEM, content = systemPrompt),
                UIMessage(role = MessageRole.USER, content = preview),
            )
            resultOf {
                val completion =
                    retryOnNetworkError {
                        // v2.x: 标题生成优先走辅助模型路由「小工具」档(留空回退主对话模型)
                        val routed = io.zer0.muse.data.routing.UtilityModelRouter(settings)
                            .resolve(io.zer0.muse.data.routing.UtilityTier.SMALL)
                        chatService.completeText(
                            messages = titleMessages,
                            model = routed?.second,
                            providerConfig = routed?.first,
                            temperature = 0.3f,
                            maxTokens = 64,
                            tools = null,
                            reasoningLevel = ReasoningLevel.OFF,
                            mode = io.zer0.ai.core.ChatRequestMode.UTILITY,
                            utilityPurpose = io.zer0.ai.core.UtilityPurpose.CHAT_TITLE,
                        )
                    }
                // v1.0.74 fix: 先剥离 <think> 推理标签再清洗。
                // 此前直接 trim+去引号+take(20),模型带思考输出(如中转站 R1)
                // 时标题会截进 `<think>...` 内容,用户看到的标题以 think 开头。
                val maxTitleLen = if (useChinese) 24 else 48
                io.zer0.muse.transformer.stripThinkTags(completion.text)
                    .lineSequence()
                    .firstOrNull { it.isNotBlank() }
                    .orEmpty()
                    .trim()
                    .removeSurrounding("\"")
                    .removeSurrounding("'")
                    .removeSurrounding("「", "」")
                    .removeSurrounding("《", "》")
                    .trimEnd('。', '.', '!', '！', '?', '？')
                    .trim()
                    .take(maxTitleLen)
            }.onSuccess { newTitle ->
                // v2.5.2 fix: 拦截无意义标题 —— 中转站/小模型偶尔偷懒输出 "..." / "." /
                // "。。。" 等字面量（用户实测多个会话标题全变成省略号，导出列表无法辨认），
                // 此类标题不写入，会话保持默认名，下次退出时重新自动命名。
                val meaningless = io.zer0.muse.data.session.isMeaninglessSessionTitle(newTitle)
                if (!meaningless) {
                    sessionRepository.renameSession(sessionId, newTitle)
                }
            }.onError { msg, err ->
                Logger.w("ChatVM", "autoTitleSession 失败(sessionId=$sessionId): $msg", err)
            }
        }
    }

    /**
     * v1.42: 自动上下文压缩触发器。
     *
     * 当 token 占用超过 80% 时,在后台 IO 线程压缩历史,不阻塞 UI。
     * 只压缩内存中的 messages,不持久化到 DB(DB 保留完整历史)。
     */
    /**
     * v2.x 重构 S2: 自动压缩链已提取到 [io.zer0.muse.ui.chat.ChatCompressionCoordinator]。
     * 原实现(3175-3433)原样搬入新类,此处保留委托 —— 纯抽取,行为不变。
     */
    private fun triggerAutoCompress(sessionId: String) = compressionCoordinator.triggerAutoCompress(sessionId)

    /**
     * v2.x 重构 S2: 手动压缩链已提取到 [io.zer0.muse.ui.chat.ChatCompressionCoordinator]。
     * 原实现(3435-3607)原样搬入新类,此处保留委托 —— 纯抽取,行为不变。
     */
    fun manualCompress(updateMemoryFirst: Boolean = true) = compressionCoordinator.manualCompress(updateMemoryFirst)

    /**
     * v1.97: 执行斜杠命令。
     *
     * 解析输入文本,若为斜杠命令则执行对应操作并返回 true(表示已处理,不应发送给 LLM)。
     * 非 / 开头或未知命令返回 false。
     *
     * @return true 表示已作为斜杠命令执行(不应发送),false 表示不是斜杠命令
     */
    internal fun executeSlashCommand(
        text: String,
        fromSearch: Boolean = false,
        onResetRequested: (ChatHistoryResetRequest) -> Unit,
    ): Boolean {
        val cmd = SlashCommand.parse(text) ?: return false
        val recipient = composerRecipient() ?: return !fromSearch
        val state = _state.value
        if (!fromSearch && state.input != text) return true
        val sessionId = displayedSessionId(state)
        if (fromSearch && (state.isAgentMode || state.isSwitchingSession || sessionId == null)) return false
        val clearComposer = { if (!fromSearch) updateInput("") }
        when (cmd) {
            SlashCommand.NEW -> {
                // 新建会话 — 复用现有 createNewSession(内部会创建 DB 会话并切换状态)
                clearComposer()
                createNewSession(onReady = { MuseToast.show(appContext.getString(R.string.slash_command_new_done)) })
                return true
            }
            SlashCommand.COMPACT -> {
                // 压缩会话历史 — 纯压缩,不先更新记忆
                // F-5: 两段式过程态反馈 — 开始前提示"正在压缩…",manualCompress 完成时再提示结果
                MuseToast.show(appContext.getString(R.string.slash_command_compact_starting))
                manualCompress(updateMemoryFirst = false)
            }
            SlashCommand.RESET -> {
                if (sessionId == null) return true
                if (canResetChatHistory(sessionId)) onResetRequested(ChatHistoryResetRequest(sessionId, recipient, text.takeUnless { fromSearch }))
                return true
            }
            SlashCommand.PIN -> {
                // F-4: /pin 改为置顶"当前(最后一条)用户消息",而非置顶会话。
                // 会话级置顶保留 togglePinned(setSessionPinned),由 UI 会话列表长按触发;
                // /pin 命令语义对齐文档:置顶消息,消息级文本存内存态 pinnedMessageContent,
                // 由 ChatScreen 渲染为消息列表顶部置顶横幅。
                val latestUser = _messages.value.lastOrNull { it.role == MessageRole.USER }
                if (latestUser == null) {
                    MuseToast.show(appContext.getString(R.string.slash_command_unknown, text))
                    return true
                }
                // 再次 /pin 同一条消息 = 取消置顶
                val currentlyPinned = _state.value.pinnedMessageId == latestUser.id
                _state.update {
                    it.copy(
                        pinnedMessageContent = latestUser.content.takeUnless { currentlyPinned },
                        pinnedMessageId = latestUser.id.takeUnless { currentlyPinned },
                    )
                }
                MuseToast.show(appContext.getString(R.string.slash_command_pin_message_done))
            }
            SlashCommand.ARCHIVE -> {
                // 归档当前会话 — 复用现有 setSessionArchived(内部会切换到剩余会话)
                val id =
                    sessionId ?: run {
                        MuseToast.show(appContext.getString(R.string.slash_command_unknown, text))
                        return true
                    }
                clearComposer()
                setSessionArchived(id, true) { archived ->
                    if (archived) MuseToast.show(appContext.getString(R.string.slash_command_archive_done))
                }
                return true
            }
        }
        // 清空输入框
        clearComposer()
        return true
    }

    private fun canResetChatHistory(sessionId: String): Boolean {
        if (_state.value.isStreaming || chatGenerationManager.isStreaming(sessionId) ||
            generationState.activeOutboxRequests.containsKey(sessionId)
        ) {
            MuseToast.show(appContext.getString(R.string.slash_command_reset_busy))
            return false
        }
        return sessionId !in deletingChatSessions
    }

    internal fun captureChatHistoryReset(): ChatHistoryResetRequest? {
        val sessionId = displayedSessionId() ?: return null
        val recipient = composerRecipient() ?: return null
        return if (!_state.value.isSwitchingSession && canResetChatHistory(sessionId)) {
            ChatHistoryResetRequest(sessionId, recipient, command = null)
        } else {
            null
        }
    }

    internal fun confirmChatHistoryReset(request: ChatHistoryResetRequest) {
        if (composerRecipient() != request.recipient || displayedSessionId() != request.sessionId ||
            (request.command != null && _state.value.input != request.command) || !canResetChatHistory(request.sessionId)
        ) return
        deleteChatMessages(emptySet(), expectedSessionId = request.sessionId, allHistory = true) {
            if (request.command != null && composerRecipient() == request.recipient && _state.value.input == request.command) {
                updateInput("")
            }
            MuseToast.show(appContext.getString(R.string.slash_command_reset_cleared))
        }
    }

    /**
     * F-4: 取消(/pin 置顶的消息横幅)。消息级置顶为内存态,切换会话时已由 switchSession 清空。
     */
    fun clearPinnedMessage() {
        _state.update { it.copy(pinnedMessageContent = null) }
    }

    internal fun prepareForwardMessage(message: UIMessage): ForwardMessageDraft? {
        val sessionId = displayedSessionId() ?: return null
        val state = _state.value
        if (state.isStreaming || state.isSwitchingSession || ProcessWriteGate.restoring) return null
        val visible = _messages.value.firstOrNull { it.id == message.id } ?: return null
        val text = chatShareBody(visible.content, visible.role == MessageRole.USER)
        if (!canForwardChatMessage(visible, text)) return null
        return ForwardMessageDraft(sessionId, visible.id, text, switchGuard.currentToken(), ProcessWriteGate.generation)
    }

    internal fun isForwardContextCurrent(draft: ForwardMessageDraft): Boolean =
        !_state.value.isSwitchingSession && isReplyArtifactContextCurrent(draft.sourceSessionId, draft.switchToken, draft.generation)

    internal suspend fun forwardMessageToSession(targetSessionId: String, draft: ForwardMessageDraft): ForwardMessageResult {
        if (draft.text.isBlank() || VerificationPrivacy.refuseInput(draft.text) || !isForwardContextCurrent(draft)) return ForwardMessageResult.SourceUnavailable
        val message = UIMessage(id = draft.idForTarget(targetSessionId), role = MessageRole.USER, content = draft.text)
        return withContext(NonCancellable) {
            val result = resultOf {
                sessionRepository.appendForwardedText(draft.sourceSessionId, draft.sourceMessageId, targetSessionId, message, draft.generation)
            }.onError { _, cause ->
                Logger.w("ChatVM", "Could not forward message: " + cause?.javaClass?.simpleName)
            }.getOrNull()
            if (result == ForwardMessageResult.Saved) {
                sessionMemoryCache.remove(targetSessionId)
                val state = _state.value
                if (displayedSessionId(state) == targetSessionId && !state.isSwitchingSession && !state.isStreaming &&
                    !ProcessWriteGate.restoring && ProcessWriteGate.generation == draft.generation
                ) refreshDisplayedSessionFromDatabase()
            }
            result ?: if (isForwardContextCurrent(draft)) ForwardMessageResult.Failed else ForwardMessageResult.SourceUnavailable
        }
    }

    /** 切换侧栏开合。 */
    fun toggleDrawer(open: Boolean) = settingsController.toggleDrawer(open)

    /** P5-G: 切换绘图模式。开启后输入栏 placeholder 变化,send 走 ImageService。 */
    fun toggleDrawMode() {
        if (snapshot.isSwitchingSession || snapshot.isStreaming) return
        if (!snapshot.isDrawMode && snapshot.imageGenParams == io.zer0.ai.image.ImageGenParams()) {
            _state.update { it.copy(imageGenParams = drawingParams()) }
        }
        settlingInterjection.changePurpose()
        settingsController.toggleDrawMode()
    }

    /** v0.34: 更新当前绘图参数(可临时覆盖设置默认值)。 */
    fun updateImageGenParams(params: io.zer0.ai.image.ImageGenParams) {
        val incoming = params.referenceImageUri
        if (incoming != null && snapshot.imageGenParams.referenceImageUri == null) {
            _state.update { state -> state.copy(imageGenParams = state.imageGenParams.withImportedReference(incoming)) }
        } else settingsController.updateImageGenParams(params)
    }

    /**
     * 阶段 5: 切换激活 Provider(底部模型切换面板调用)。
     *
     * v1.0.28 修复: 之前注释说"内部会清空 selectedModelId"但实际未清空,
     * 导致用户从 A Provider 切到 B Provider 后,旧 selectedModelId 仍指向 A 的模型,
     * resolveToolsAndModel 跨 Provider 查找命中 A 的模型 → 请求误发到 A。
     * 现显式调用 saveSelectedModel(null) 清空,对齐注释承诺。
     *
     * v1.22: 若目标 Provider 尚未拉取到模型,自动触发 /models 拉取。
     */
    fun setActiveProvider(providerId: String) = settingsController.setActiveProvider(providerId)

    /**
     * v1.22: 手动/自动拉取指定 Provider 的上游模型列表。
     * 拉取成功后更新 ProviderConfig.models 并持久化,失败则写入 fetchModelsError。
     *
     * v1.132: 拉取成功后同步写入 [ModelListCache],让 ProviderSection 编辑页能复用结果(5 分钟内)。
     */
    fun refreshModels(providerId: String) = settingsController.refreshModels(providerId)

    /**
     * 阶段 5: 选择当前 Provider 下的具体模型(底部模型切换面板调用)。
     * 传 null 清空选择,回退到 Provider 的首个模型。
     *
     * v0.51: 切换非空模型后,弹 Toast 提示"已切换模型,新消息将使用新模型生成(历史消息不变)"。
     * 走独立 toast 字段(非 Snackbar),避免被错误消息挤掉。
     */
    fun setSelectedModel(modelId: String?) = settingsController.setSelectedModel(modelId)

    internal fun inheritSessionModel() = settingsController.setSelectedModel(null, null)

    internal fun setSessionModel(providerId: String, modelId: String) =
        settingsController.setSelectedModel(modelId, providerId)

    internal fun modelPickerOrigin(source: ChatUiState): ChatModelPickerOrigin? {
        val sessionId = displayedSessionId(source) ?: return null
        return ChatModelPickerOrigin(
            sessionId = sessionId,
            isAgentMode = source.isAgentMode,
            assistantId = source.currentAssistant?.id ?: "default",
            assistantCreatedAt = source.currentAssistant?.createdAt,
            switchToken = switchGuard.currentToken(),
            restoreGeneration = ProcessWriteGate.generation,
        )
    }

    private val scopedModelWrites = Mutex()

    internal suspend fun applyScopedChatModel(
        origin: ChatModelPickerOrigin,
        scope: ChatModelScope,
        reference: ModelReference,
    ): ChatModelApplyResult = scopedModelWrites.withLock {
        resultOf {
            var outcome = validateScopedModel(origin, scope, reference)
            if (outcome != ChatModelApplyResult.SAVED) return@resultOf outcome
            when (scope) {
                ChatModelScope.SESSION -> {
                    val saved = settingsController.saveExactSessionModel(origin.sessionId, reference) {
                        outcome = validateScopedModel(origin, scope, reference)
                        outcome == ChatModelApplyResult.SAVED
                    }
                    if (saved) ChatModelApplyResult.SAVED else outcome
                }
                ChatModelScope.ASSISTANT -> {
                    val createdAt = origin.assistantCreatedAt ?: return@resultOf ChatModelApplyResult.STALE
                    if (assistantRepository.saveDefaultModel(origin.assistantId, createdAt, origin.restoreGeneration, reference)) {
                        _state.update { live ->
                            val assistant = live.currentAssistant
                            if (assistant?.id == origin.assistantId && assistant.createdAt == createdAt) {
                                live.copy(currentAssistant = assistant.copy(providerId = reference.providerId, modelId = reference.modelId))
                            } else {
                                live
                            }
                        }
                        ChatModelApplyResult.SAVED
                    } else {
                        ChatModelApplyResult.STALE
                    }
                }
                ChatModelScope.AGENT_FOREGROUND -> ChatModelApplyResult.UNAVAILABLE
                ChatModelScope.GLOBAL -> {
                    settings.saveDefaultChatModel(reference.providerId, reference.modelId)
                    val binding = UtilityModelBinding(reference.providerId, reference.modelId)
                    _state.update { it.copy(defaultChatBinding = binding) }
                    ChatModelApplyResult.SAVED
                }
            }
        }.onError { _, error -> Logger.w("ChatVM", "Could not save model scope", error) }
            .getOrNull() ?: ChatModelApplyResult.FAILED
    }

    private suspend fun validateScopedModel(
        origin: ChatModelPickerOrigin,
        scope: ChatModelScope,
        reference: ModelReference,
    ): ChatModelApplyResult {
        val session = sessionRepository.getSessionById(origin.sessionId)
        val owner = assistantRepository.getById(origin.assistantId)
        val model = settings.providersFlow.first().selectableChatModel(reference)
        val live = snapshot
        val activeChat = !ProcessWriteGate.restoring && modelPickerOrigin(live) == origin &&
            !live.isSwitchingSession && !live.isStreaming && origin.sessionId !in deletingChatSessions
        val liveSession = session != null && session.assistantId == origin.assistantId &&
            session.isAgentSession == origin.isAgentMode && !session.archived &&
            session.deletedAt == null && !session.externalA2aSession
        if (!activeChat || !liveSession || owner == null || !owner.enabled) return ChatModelApplyResult.STALE
        if (origin.assistantCreatedAt != null && owner.createdAt != origin.assistantCreatedAt) return ChatModelApplyResult.STALE
        if (model == null) return ChatModelApplyResult.UNAVAILABLE
        val selection = modelPickerSelection(live)
        val assistantHasBinding = !owner.providerId.isNullOrBlank() || !owner.modelId.isNullOrBlank()
        val changesDraftModel = scope.affectsSession(selection.hasSessionOverride, assistantHasBinding) && reference != selection.current
        if (changesDraftModel && !model.supportsVisionInput() && (live.pendingImages.isNotEmpty() || visualAttachmentsStillImporting())) {
            return ChatModelApplyResult.DRAFT_REQUIRES_VISION
        }
        return ChatModelApplyResult.SAVED
    }

    /** v1.60-A: 设置工具模型(null 清除,沿用主对话模型)。 */
    fun setToolModel(modelId: String?) = settingsController.setToolModel(modelId)

    /**
     * v0.51: 清空一次性 toast(Toast 弹出后由 UI 立即调用,避免重组时重复弹)。
     */
    fun clearToast() = settingsController.clearToast()

    data class AutonomousAccessibilityTaskPreview(
        val sessionId: String,
        val message: String,
    )

    /**
     * Reads the real user message that can serve as a task-level confirmation.
     * The settings page displays it but cannot synthesize or overwrite it.
     */
    suspend fun autonomousAccessibilityTaskPreview(): AutonomousAccessibilityTaskPreview? {
        val sessionId = effectiveChatSessionId(_state.value) ?: return null
        val message =
            sessionRepository.getRecentMessages(sessionId, 40)
                .lastOrNull { it.role == io.zer0.ai.core.MessageRole.USER }
                ?.content
                ?.takeIf(String::isNotBlank)
                ?: return null
        return AutonomousAccessibilityTaskPreview(sessionId, message)
    }

    /**
     * v1.0.72: 设置当前会话"不参考记忆"标志(空白对话页选项)。
     * 持久化到会话,切换会话/重启保持;开启后 system prompt 跳过记忆注入。
     */
    fun setSessionIgnoreMemory(ignore: Boolean, expectedSessionId: String? = null) =
        sessionController.setSessionIgnoreMemory(ignore, expectedSessionId)

    /** 设置/取消引用回复目标。 */
    fun setReplyingTo(message: UIMessage?) {
        if (isComposerQueueChanging || snapshot.isSwitchingSession || displayedSessionId() in deletingChatSessions) return
        val quote = message?.let {
            val excerpt = replyBody(it)
            if (excerpt.isBlank()) {
                MuseToast.show(appContext.getString(R.string.quote_no_text))
                return
            }
            UIMessage(id = it.id, role = it.role, content = excerpt)
        }
        _state.update { it.copy(replyingTo = quote, replyQuoteOverride = null) }
        persistDraftDebounced(_state.value.input, immediate = true)
    }

    /** v1.57: 设置自定义引用文本(用于引用卡片编辑裁剪,精准引用部分内容)。 */
    fun setReplyQuoteOverride(text: String?) {
        if (isComposerQueueChanging) return
        _state.update { state ->
            state.copy(replyQuoteOverride = text?.trim()?.takeIf { state.replyingTo != null && it.isNotBlank() })
        }
        persistDraftDebounced(_state.value.input, immediate = true)
    }

    private val _replySourcePreview = MutableStateFlow<ReplySourcePreview?>(null)
    internal val replySourcePreview = _replySourcePreview.asStateFlow()
    private var replySourceRequest: Job? = null

    internal fun openReplySource(messageId: String) {
        replySourceRequest?.cancel()
        _replySourcePreview.value = null
        replySourceRequest = viewModelScope.launch {
            val source = loadReplySourcePreview(messageId) ?: return@launch
            if (messages.value.any { it.id.toString() == messageId }) {
                setTargetMessage(messageId, query = null)
            } else {
                _replySourcePreview.value = source
            }
        }
    }

    internal suspend fun loadReplySourcePreview(messageId: String): ReplySourcePreview? {
        if (ProcessWriteGate.restoring || snapshot.isSwitchingSession) return null
        val sessionId = displayedSessionId() ?: return null
        val switchToken = switchGuard.currentToken()
        val generation = ProcessWriteGate.generation
        val lookup = resultOf { sessionRepository.getMessageById(messageId) }
            .onError { _, error -> Logger.w("ChatVM", "Could not load reply source", error) }
        if (!isReplyArtifactContextCurrent(sessionId, switchToken, generation)) return null
        if (lookup.isError) {
            MuseToast.show(appContext.getString(R.string.common_load_failed))
            return null
        }
        val source = lookup.getOrNull()
        if (source == null || source.sessionId != sessionId || source.superseded || source.deletedAt != null) {
            MuseToast.show(appContext.getString(R.string.quote_source_unavailable))
            return null
        }
        val body = chatShareBody(source.content, source.role.equals(MessageRole.USER.name, ignoreCase = true))
        return ReplySourcePreview(sessionId, switchToken, generation, messageId, body)
    }

    internal fun locateReplySource(preview: ReplySourcePreview) {
        if (!isReplySourcePreviewCurrent(preview)) return
        val outsideVisibleBranch = messages.value.none { it.id.toString() == preview.messageId }
        locateChatMessage(preview.messageId, showContext = outsideVisibleBranch)
    }

    private suspend fun revealMessageVersion(messageId: String): Boolean {
        if (_state.value.isStreaming) return false
        val id = Uuid.parseOrNull(messageId) ?: return false
        val before = _conversationTree.value
        val selected = before.selectMessageVersion(id) ?: return false
        val sessionId = displayedSessionId() ?: return false
        if (selected.displayMessages.none { it.id == id } || !switchBranchComposer(sessionId, before, selected)) return false
        messageController.publishTreeSelection(selected)
        return true
    }

    internal fun isReplySourcePreviewCurrent(preview: ReplySourcePreview): Boolean =
        isReplyArtifactContextCurrent(preview.sessionId, preview.switchToken, preview.generation)

    internal fun dismissReplySourcePreview(preview: ReplySourcePreview) {
        _replySourcePreview.compareAndSet(preview, null)
    }

    private val _messageLocation = MutableStateFlow<ChatMessageLocation?>(null)
    internal val messageLocation = _messageLocation.asStateFlow()
    private var messageLocationJob: Job? = null

    internal fun isMessageLocationCurrent(location: ChatMessageLocation): Boolean =
        !_state.value.isSwitchingSession && isReplyArtifactContextCurrent(location.sessionId, location.switchToken, location.generation)

    internal fun locateChatMessage(messageId: String, query: String? = null, showContext: Boolean = false) {
        val sessionId = displayedSessionId() ?: return
        val keyword = query?.takeIf(String::isNotBlank)
        val location = ChatMessageLocation(sessionId, switchGuard.currentToken(), ProcessWriteGate.generation, messageId, keyword)
        if (!isMessageLocationCurrent(location)) return
        messageLocationJob?.cancel()
        messageLocationJob = viewModelScope.launch {
            val exists = resultOf { sessionRepository.messageExistsInSession(sessionId, messageId) }
                .onError { _, error -> Logger.w("ChatVM", "Could not locate the message", error) }.getOrNull()
            if (!isMessageLocationCurrent(location)) return@launch
            if (exists != true) {
                _messageLocation.value = null
                val text = if (exists == false) R.string.quote_source_unavailable else R.string.common_load_failed
                MuseToast.show(appContext.getString(text))
            } else {
                placeMessageLocation(location, showContext)
            }
        }
    }

    private suspend fun placeMessageLocation(location: ChatMessageLocation, showContext: Boolean = false) {
        val id = location.messageId
        if (!showContext && (messages.value.any { it.id.toString() == id } || revealMessageVersion(id))) {
            _messageLocation.value = null
            setTargetMessage(id, location.query)
        } else {
            setTargetMessage(null, null)
            _messageLocation.value = location
        }
    }

    internal fun cancelMessageLocation() {
        messageLocationJob?.cancel()
        _messageLocation.value = null
        setTargetMessage(null, null)
    }

    internal fun dismissMessageLocation(location: ChatMessageLocation) {
        if (_messageLocation.compareAndSet(location, null)) messageLocationJob?.cancel()
    }

    internal fun openReplySourceContext(preview: ReplySourcePreview) {
        if (!isReplySourcePreviewCurrent(preview)) return
        dismissReplySourcePreview(preview)
        locateChatMessage(preview.messageId, showContext = true)
    }

    internal suspend fun findInChat(sessionId: String, query: String): List<String> = sessionRepository.findChatMessageIds(sessionId, query)

    /**
     * v1.58: 从指定消息处分叉对话 — 创建新会话并复制到该消息为止的历史,然后切换过去。
     * 用户可在新会话中探索不同方向,不影响原对话。
     */
    fun forkSessionFromMessage(messageId: kotlin.uuid.Uuid) = sessionController.forkSessionFromMessage(messageId)

    /** H32：从选中的一句发起子对话；未选内容时由调用方拦下，不会传到这里。 */
    internal fun returnFollowupConclusion(childId: String, text: String) =
        sessionController.returnFollowupConclusionToSource(childId, text)

    internal fun detachFollowup(childId: String, parentId: String) =
        sessionController.detachFollowupFromParent(childId, parentId)

    fun forkSelectionFollowup(
        messageId: kotlin.uuid.Uuid,
        startOffset: Int,
        endOffset: Int,
        selectionText: String,
    ) = sessionController.forkSelectionFollowup(messageId, startOffset, endOffset, selectionText)

    /** 新建会话。[assistantIdOverride] 非空时以指定助手创建(伙伴横排快捷开聊)。 */
    fun createNewSession(onReady: (() -> Unit)? = null, assistantIdOverride: String? = null, folderId: String? = null) =
        sessionController.createNewSession(onReady, assistantIdOverride, folderId)

    internal fun createShortcutChat(
        assistantId: String?,
        onAssistantUnavailable: ((String?) -> Unit)?,
        onReady: () -> Unit,
    ) = sessionController.createNewSession(
        onReady = onReady,
        assistantIdOverride = assistantId,
        onRequiredAssistantUnavailable = onAssistantUnavailable,
    )

    /** 快捷提问续写：只填回空白输入框且归属一致；已有新草稿或归属不符时返回 false，旧稿仍留在列表里。 */
    internal fun restoreQuickAskDraft(text: String, targetSessionId: String?): Boolean {
        if (text.isBlank()) return false
        val current = _state.value
        if (current.isAgentMode || current.input.isNotBlank()) return false
        val sessionId = displayedSessionId(current) ?: return false
        if (targetSessionId != null && targetSessionId != sessionId) return false
        return applyChatDraft(
            content = text,
            sessionId = sessionId,
            isAgentMode = false,
            replaceInput = "",
        )
    }

    fun createChatDraft(text: String, onReady: () -> Unit) = createChatDraft(ChatInputDraft(text), onReady = onReady)

    internal fun createChatDraft(input: ChatInputDraft, initialImages: List<String> = emptyList(), onReady: () -> Unit) =
        sessionController.createNewSession(
            onReady = onReady,
            initialDraft = input,
            initialImages = initialImages,
        )

    internal fun createWorkspaceFileDraft(
        draft: ChatInputDraft,
        authorize: suspend (String) -> Boolean,
        onReady: () -> Unit,
    ) = sessionController.createNewSession(
        onReady = onReady,
        initialDraft = draft,
        authorizeNewSession = authorize,
    )

    internal fun createAssistChatDraft(input: AssistDraftInput, onReady: () -> Unit) =
        createChatDraft(ChatInputDraft(input.text), listOfNotNull(input.imageBase64), onReady)

    internal fun currentAssistTask(): AssistTaskDraft? {
        val current = _state.value
        if (current.isAgentMode) return null
        val recipient = composerRecipient() ?: return null
        val task = current.sessions.firstOrNull {
            it.id == current.currentSessionId && it.deletedAt == null && !it.archived &&
                !it.isAgentSession && !it.isMiniPhone && !it.externalA2aSession
        } ?: return null
        return AssistTaskDraft(task.id, task.title, recipient)
    }

    internal fun insertScreenContentInTask(draft: AssistInbox.Draft, input: AssistDraftInput): AssistTaskInsertResult {
        val task = currentAssistTask() ?: return AssistTaskInsertResult.TASK_UNAVAILABLE
        if (!draft.matchesTask(task)) return AssistTaskInsertResult.TASK_UNAVAILABLE
        if (!AssistInbox.consumeForTask(draft, task)) return AssistTaskInsertResult.TASK_UNAVAILABLE
        val inserted = applyChatDraft(
            input.text,
            task.sessionId,
            isAgentMode = false,
            replaceInput = null,
            imageBase64 = input.imageBase64,
        )
        return if (inserted) AssistTaskInsertResult.INSERTED else AssistTaskInsertResult.TASK_UNAVAILABLE
    }

    internal suspend fun receiveExternalDraft(text: String, uris: List<Uri>): io.zer0.muse.intent.DraftDelivery {
        val generation = ProcessWriteGate.generation
        if (text.isBlank() && uris.isEmpty()) return io.zer0.muse.intent.DraftDelivery(null, 0)
        kotlinx.coroutines.withTimeoutOrNull(15_000L) {
            kotlinx.coroutines.flow.combine(state, composerQueueSaving) { current, saving ->
                !current.isSwitchingSession && !saving
            }.first { it }
        } ?: return io.zer0.muse.intent.DraftDelivery(null, 0)
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) {
            return io.zer0.muse.intent.DraftDelivery(null, 0)
        }
        var recipient: String? = null
        var failedFiles = 0
        val delivery = if (uris.isEmpty()) {
            createChatDraft(ChatInputDraft(text)) { recipient = composerRecipient() }
        } else {
            sessionController.createNewSession(
                onReady = { recipient = composerRecipient() },
                prepareSharedDraft = { isCurrent ->
                    documentCoordinator.importSharedDraft(text, uris, appContext, isCurrent).let {
                        failedFiles = it.failedFiles
                        it.input
                    }
                },
            )
        }
        try {
            delivery.join()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            delivery.cancel()
            throw cancelled
        }
        return io.zer0.muse.intent.DraftDelivery(recipient, failedFiles)
    }

    /**
     * v1.97 gap8: 将文本发送到新会话。
     *
     * 原子地创建新会话、填充输入并触发发送,避免调用方在异步 createNewSession
     * 完成前调用 send() 导致消息丢失。
     */
    fun sendToNewChat(text: String, onReady: (() -> Unit)? = null): Job = sessionController.sendToNewChat(text, onReady)

    /**
     * v1.24: Agent 重启上下文 — 保留当前助手,新建一个空会话,
     * 让长期陪伴的 Agent 从零开始继续对话,同时 Toast 提示用户。
     */
    fun restartContext() = sessionController.restartContext()

    /** 切换到指定会话。 */
    fun switchSession(sessionId: String) = sessionController.switchSession(sessionId)

    internal fun toolPkgChatAnchor(): io.zer0.muse.data.plugin.ToolPkgChatApproval.Anchor? {
        val live = state.value
        if (live.isSwitchingSession || live.isAgentMode) return null
        val id = effectiveChatSessionId(live) ?: return null
        val assistantId = live.currentAssistant?.id ?: "default" // An unassigned chat uses the built-in assistant.
        return io.zer0.muse.data.plugin.ToolPkgChatApproval.Anchor(id, assistantId, switchGuard.currentToken())
    }

    internal fun refreshToolPkgChat(sessionId: String) {
        if (displayedSessionId() == sessionId && !chatGenerationManager.isStreaming(sessionId)) {
            refreshDisplayedSessionFromDatabase()
        }
    }

    /** 切回会话时重新投递仍未启动生成的 outbox 请求。 */

    /**
     * v1.28: 设置 Agent Tab 模式。
     *
     * Agent Tab 进入时调用:恢复或创建独立的 Agent 会话,不依赖任务的 currentSessionId。
     * 退出 Agent Tab 时(isAgentMode=false)恢复任务会话的消息。
     */
    @Suppress("LongMethod")
    fun setAgentMode(enabled: Boolean, requestedSessionId: String? = null) {
        sessionController.setAgentMode(enabled, requestedSessionId)
    }

    /**
     * 打开通知指定的会话。
     *
     * 普通会话属于任务 Tab;Agent 会话不在任务列表中,必须切换到 Agent Tab
     * 并使用通知携带的精确会话 id,不能按默认助手重新猜测。
     */
    private val _pendingHomeTab = MutableStateFlow<Int?>(null)
    val pendingHomeTab: StateFlow<Int?> = _pendingHomeTab.asStateFlow()

    fun openRecentConversations() {
        _pendingHomeTab.value = RECENT_CONVERSATIONS
    }

    fun consumePendingHomeTab() {
        _pendingHomeTab.value = null
    }

    internal suspend fun activeSessionKind(sessionId: String): Boolean? =
        resultOf { sessionRepository.getSessionById(sessionId) }
            .onError { _, error -> Logger.w("ChatVM", "无法读取目标会话", error) }
            .getOrNull()?.takeIf { it.deletedAt == null }?.isAgentSession

    suspend fun isAgentSession(sessionId: String): Boolean = activeSessionKind(sessionId) == true

    internal suspend fun localWorkflowNotificationSession(sessionId: String): SessionEntity? =
        resultOf { sessionRepository.getSessionById(sessionId) }
            .onError { _, error -> Logger.w("ChatVM", "无法读取自动化的来源会话", error) }
            .getOrNull()?.takeIf { it.deletedAt == null && !it.externalA2aSession }
    internal enum class NotificationDestination { CHAT, AGENT, MISSING, EXPIRED_APPROVAL }

    internal data class ProactiveInboxTarget(
        val source: io.zer0.muse.proactive.ProactiveNotificationSource,
        val inboxMessageId: String,
        val generation: Long,
    )

    internal suspend fun resolveProactiveInboxNotification(
        outcomeId: String,
        generation: Long?,
    ): ProactiveInboxTarget? {
        val expectedGeneration = generation ?: return null
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != expectedGeneration) return null
        val source = sessionRepository.proactiveNotificationSources.findInbox(outcomeId, expectedGeneration)
            ?: return null
        val inboxMessageId = source.inboxMessageId ?: return null
        return ProactiveInboxTarget(source, inboxMessageId, expectedGeneration)
    }

    internal suspend fun markProactiveInboxNotificationOpened(target: ProactiveInboxTarget) {
        resultOf<Unit> {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != target.generation) return@resultOf
            val sources = sessionRepository.proactiveNotificationSources
            sources.markOpened(target.source, target.generation) {
                !ProcessWriteGate.restoring && ProcessWriteGate.generation == target.generation
            }
        }.onError { _, error -> Logger.w("ChatVM", "Could not mark the proactive inbox notification read", error) }
    }

    data class AgentTaskTarget(val sessionId: String, val taskId: String, val decisionOnly: Boolean)

    private val _pendingAgentTask = MutableStateFlow<AgentTaskTarget?>(null)
    val pendingAgentTask: StateFlow<AgentTaskTarget?> = _pendingAgentTask.asStateFlow()

    fun consumePendingAgentTask(target: AgentTaskTarget) {
        _pendingAgentTask.compareAndSet(target, null)
    }

    internal suspend fun openWidgetConversation(
        assistantId: String,
        sessionId: String,
        messageId: String?,
    ): NotificationDestination {
        val generation = ProcessWriteGate.generation
        if (ProcessWriteGate.restoring) return NotificationDestination.MISSING
        if (displayedSessionId() == null) {
            withTimeoutOrNull(5_000L) {
                state.first { displayedSessionId(it) != null || it.sessionsError != null }
            }
        }
        val token = sessionController.switchToWidgetSession(assistantId, sessionId, messageId)
            ?: return NotificationDestination.MISSING
        val current = _state.value
        if (current.isSwitchingSession || current.currentAssistant?.id != assistantId ||
            !isReplyArtifactContextCurrent(sessionId, token, generation)
        ) return NotificationDestination.MISSING
        if (current.isAgentMode) {
            _pendingHomeTab.value = 1
            return NotificationDestination.AGENT
        }
        return NotificationDestination.CHAT
    }

    private suspend fun openProactiveConversation(
        sessionId: String,
        assistantId: String,
        generation: Long,
    ): Int? {
        val token = if (displayedSessionId() == sessionId && !_state.value.isSwitchingSession) {
            val current = switchGuard.currentToken()
            val target = resultOf { sessionRepository.getSearchConversation(sessionId) }
                .onError { _, error -> Logger.w("ChatVM", "Could not verify the proactive notification target", error) }
                .getOrNull() ?: return null
            if (target.assistantId != assistantId || target.isAgentSession != _state.value.isAgentMode ||
                _state.value.currentAssistant?.id != assistantId
            ) return null
            current
        } else {
            sessionController.switchToProactiveSession(sessionId, assistantId) {
                sessionRepository.getSearchConversation(sessionId)?.takeIf { it.assistantId == assistantId }
            } ?: return null
        }
        if (_state.value.isSwitchingSession || !isReplyArtifactContextCurrent(sessionId, token, generation)) {
            return null
        }
        cancelMessageLocation()
        return token
    }

    internal suspend fun openSessionFromNotification(
        sessionId: String,
        proactiveOutcomeId: String? = null,
        agentDecisionTaskId: String? = null,
        agentTaskId: String? = null,
        agentTaskRunId: String? = null,
        approvalCallId: String? = null,
        liveProgressEventId: String? = null,
        approvalNotice: io.zer0.muse.notification.ApprovalNotificationIdentity? = null,
        proactiveGeneration: Long? = null,
    ): NotificationDestination {
        val liveProgress = if (liveProgressEventId != null) {
            org.koin.core.context.GlobalContext.getOrNull()
                ?.getOrNull<io.zer0.muse.data.agentbot.BotLiveProgressDelivery>()
                ?: return NotificationDestination.MISSING
        } else null
        val liveTask = if (liveProgressEventId != null) {
            liveProgress?.resolveNotification(sessionId, liveProgressEventId) ?: return NotificationDestination.MISSING
        } else null
        val approvalLookupId = approvalNotice?.approvalId ?: approvalCallId
        if (approvalNotice != null) {
            val click = io.zer0.muse.notification.ApprovalNotificationClickResolver(
                io.zer0.muse.notification.ApprovalNotificationStateSource { readApprovalNotificationState(it) },
            ).resolve(approvalNotice)
            when (click) {
                is io.zer0.muse.notification.ApprovalNotificationClick.OpenPending -> {
                    when (click.receipt) {
                        is io.zer0.muse.notification.ApprovalReceiptLocation.ChatMessage,
                        is io.zer0.muse.notification.ApprovalReceiptLocation.ChatConversation,
                        null -> Unit
                        is io.zer0.muse.notification.ApprovalReceiptLocation.AgentTask ->
                            return NotificationDestination.MISSING
                    }
                }
                is io.zer0.muse.notification.ApprovalNotificationClick.OpenClosed -> {
                    if (click.expiredReason.isNotBlank()) {
                        io.zer0.muse.ui.common.feedback.MuseToast.show(
                            appContext.getString(R.string.agent_history_approval_expired),
                        )
                    } else if (click.answeredDevice == io.zer0.muse.notification.ANSWERED_DEVICE_UNKNOWN) {
                        io.zer0.muse.ui.common.feedback.MuseToast.show(
                            appContext.getString(R.string.audit04_approval_answered_unknown),
                        )
                    } else if (click.answeredDevice.isNotBlank()) {
                        io.zer0.muse.ui.common.feedback.MuseToast.show(
                            appContext.getString(R.string.audit04_approval_answered_on, click.answeredDevice),
                        )
                    }
                    return when (val receipt = click.receipt) {
                        is io.zer0.muse.notification.ApprovalReceiptLocation.ChatMessage -> {
                            if (receipt.sessionId == approvalNotice.sessionId &&
                                openSearchResult(receipt.sessionId, receipt.messageId)
                            ) {
                                NotificationDestination.CHAT
                            } else {
                                NotificationDestination.MISSING
                            }
                        }
                        is io.zer0.muse.notification.ApprovalReceiptLocation.ChatConversation -> {
                            if (receipt.sessionId == approvalNotice.sessionId && openSearchResult(receipt.sessionId)) {
                                NotificationDestination.CHAT
                            } else {
                                NotificationDestination.MISSING
                            }
                        }
                        is io.zer0.muse.notification.ApprovalReceiptLocation.AgentTask,
                        null -> NotificationDestination.MISSING
                    }
                }
                is io.zer0.muse.notification.ApprovalNotificationClick.Unavailable ->
                    return NotificationDestination.MISSING
            }
        }
        fun waitingRequestId() = synchronized(toolApprovalResults) {
            if (approvalLookupId == null) return@synchronized null
            pendingToolApprovalRecords.values.singleOrNull { item ->
                (item.requestId == approvalLookupId || item.toolCallId == approvalLookupId) && item.sessionId == sessionId &&
                    toolApprovalResults[item.requestId]?.isActive == true
            }?.requestId
        }
        val waitingId = waitingRequestId()
        fun waitingForApproval() = waitingId != null && waitingId == waitingRequestId()
        if (approvalLookupId != null && !waitingForApproval()) return NotificationDestination.EXPIRED_APPROVAL
        val completedTask = completionNotificationTask(sessionId, agentTaskId, agentTaskRunId)
        // 首次恢复也会发起切换，等它结束后再让通知接管会话。
        if (displayedSessionId() == null) {
            withTimeoutOrNull(5_000L) {
                state.first { displayedSessionId(it) != null || it.sessionsError != null }
            }
        }
        val proactiveId = proactiveOutcomeId?.takeIf(String::isNotBlank)
        val expectedProactiveGeneration = proactiveGeneration?.takeIf {
            proactiveId != null && !ProcessWriteGate.restoring && ProcessWriteGate.generation == it
        }
        val proactiveSource = if (proactiveId != null && expectedProactiveGeneration != null) {
            sessionRepository.proactiveNotificationSources.findConversation(
                sessionId,
                proactiveId,
                expectedProactiveGeneration,
            )
        } else null
        val proactiveSwitchToken = if (proactiveSource != null && expectedProactiveGeneration != null) {
            openProactiveConversation(sessionId, proactiveSource.assistantId, expectedProactiveGeneration)
                ?: return NotificationDestination.MISSING
        } else {
            if (!openSearchResult(sessionId, recordProactiveOpen = proactiveId == null)) {
                return NotificationDestination.MISSING
            }
            null
        }
        if (proactiveSource != null && expectedProactiveGeneration != null && proactiveSwitchToken != null) {
            val source = proactiveSource
            val sourceGeneration = expectedProactiveGeneration
            val switchToken = proactiveSwitchToken
            resultOf<Unit> {
                sessionRepository.proactiveNotificationSources.markOpened(
                    source,
                    sourceGeneration,
                ) {
                    !_state.value.isSwitchingSession &&
                        _state.value.currentAssistant?.id == source.assistantId &&
                        isReplyArtifactContextCurrent(sessionId, switchToken, sourceGeneration)
                }
            }.onError { _, error -> Logger.w("ChatVM", "Could not mark the proactive notification read", error) }
        }
        val agent = state.value.isAgentMode
        _pendingAgentTask.value = null
        _pendingHomeTab.value = if (agent) 1 else 0
        if (approvalLookupId != null) {
            if (!waitingForApproval()) return NotificationDestination.EXPIRED_APPROVAL
            restorePendingApprovalsForSession(sessionId, waitingId)
            return NotificationDestination.CHAT
        }
        if (agent) {
            val currentLiveTask = if (liveProgressEventId != null) {
                liveProgress?.resolveNotification(sessionId, liveProgressEventId)?.takeIf { it == liveTask }
                    ?: return NotificationDestination.MISSING
            } else null
            _pendingAgentTask.value = currentLiveTask?.let { AgentTaskTarget(sessionId, it.taskId, decisionOnly = false) }
                ?: agentDecisionTaskId?.let { AgentTaskTarget(sessionId, it, decisionOnly = true) }
                ?: completedTask?.let { AgentTaskTarget(sessionId, it.taskId, decisionOnly = false) }
            return NotificationDestination.AGENT
        }
        if (liveTask != null) return NotificationDestination.MISSING
        if (completedTask != null && completedTask.requestMessageId.isNotBlank()) {
            locateChatMessage(completedTask.requestMessageId, showContext = false)
        }
        return NotificationDestination.CHAT
    }

    internal suspend fun readApprovalNotificationState(
        identity: io.zer0.muse.notification.ApprovalNotificationIdentity,
    ): io.zer0.muse.notification.ApprovalNotificationState {
        if (identity.taskId.isNotEmpty() || identity.actionId.isEmpty()) {
            return io.zer0.muse.notification.ApprovalNotificationState.ScopeChanged
        }
        return toolApprovalCoordinator.approvalNotificationStateSource().read(identity)
    }

    private suspend fun completionNotificationTask(
        sessionId: String,
        taskId: String?,
        runId: String?,
    ): io.zer0.muse.data.agentbot.BotTaskEntity? {
        if (taskId.isNullOrBlank() || runId.isNullOrBlank()) return null
        val repository = org.koin.core.context.GlobalContext.getOrNull()
            ?.getOrNull<io.zer0.muse.data.agentbot.AgentBotRepository>() ?: return null
        val task = repository.getTask(taskId)?.takeIf { it.originSessionId == sessionId } ?: return null
        val attempt = repository.listRuns(taskId).maxByOrNull { it.attempt }
        if (attempt == null || attempt.runId != runId || attempt.taskRevision != task.revision) return null
        return task
    }

    /**
     * v1.0.47 P6-4: 关闭 Agent Mode 提示卡片(用户点击"知道了"后调用)。
     */
    fun dismissAgentModeHint() {
        _state.update { it.copy(agentModeHint = null) }
    }

    /**
     * v1.0.47 P6-2: 关闭弱工具模型提示(用户点击关闭后调用)。
     */
    fun dismissWeakToolHint() {
        _state.update { it.copy(weakToolHint = null) }
    }

    /**
     * v1.53-A1: 上滑加载更多历史消息。
     *
     * 取当前 messages 列表最早一条消息的 createdAt 作为锚点,从 DB 取早于该时间点的
     * MESSAGE_PAGE_SIZE 条消息,前置插入到 messages。
     *
     * - 流式期间禁用(isStreaming=true 时不加载,避免列表抖动干扰流式输出)
     * - isLoadingMore=true 时跳过(防止重复触发)
     * - hasMoreHistory=false 时跳过(已加载完)
     * - 加载完成后设置 [ChatUiState.lastHistoryLoadCount],UI 监听后调整滚动位置保持视觉位置
     */
    fun loadMoreHistory(automatic: Boolean = false) {
        val sessionId = displayedSessionId() ?: return
        val token = switchGuard.currentToken()
        val generation = ProcessWriteGate.generation
        messageController.loadMoreHistory(
            automatic = automatic,
            isCurrentSession = {
                isReplyArtifactContextCurrent(sessionId, token, generation) && sessionId !in deletingChatSessions
            },
            onFailure = {
                addError(ChatErrorType.UNKNOWN, appContext.getString(R.string.common_load_failed), isRecoverable = false)
            },
        )
    }

    /**
     * v1.53-A1: 清空 [ChatUiState.lastHistoryLoadCount]。
     *
     * UI 在 [ChatScreen] 监听 lastHistoryLoadCount 变化(>0)后,调
     * [androidx.compose.foundation.lazy.LazyListState.scrollToItem] 跳过新插入的条数,
     * 保持视觉位置不跳动,然后调本方法清空(避免重组时重复跳转)。
     */
    fun clearHistoryLoadCount() = messageController.clearHistoryLoadCount()

    /** v1.28: 获取当前助手 id(用于创建 Agent 会话)。 */
    private fun currentAssistantId(): String = _state.value.currentAssistant?.id ?: "default"

    /** 软删除会话。删除当前会话时自动切换到剩余的第一个;无剩余会话时清空状态,不创建新会话。 */
    fun deleteSession(sessionId: String) = sessionController.deleteSession(sessionId)

    /** 重命名会话。 */
    fun renameSession(sessionId: String, title: String) = sessionController.renameSession(sessionId, title)

    /** v0.45: 切换会话归档状态。归档当前会话时切换到剩余首个会话;无剩余会话时清空状态,不创建新会话。 */
    fun setSessionArchived(sessionId: String, archived: Boolean, onComplete: (Boolean) -> Unit = {}) =
        sessionController.setSessionArchived(sessionId, archived, onComplete)

    internal fun editTaskSessions(
        operation: ChatListEditOperation,
        sessionIds: Set<String>,
        onComplete: (Set<String>) -> Unit,
    ) = sessionController.editTaskSessions(operation, sessionIds, onComplete)

    fun retryLoadSessions() = sessionList.retry()

    private suspend fun onSessionsLoaded(sessions: List<SessionEntity>) {
        _state.update { it.copy(sessions = sessions, isSessionsLoading = false, sessionsError = null) }
        // 会话缓存的自我纠正：会话表就是事实来源，
        // 表里已经没有的会话，缓存里那份消息副本必须一起丢。
        // 单靠删除路径各自记得 remove 是不够的——「清除全部聊天」这类
        // 不走 deleteSession 的路径以前就没记得（见 SessionArtifactCleanup）。
        val dropped = sessionMemoryCache.pruneAbsent(sessions.map { it.id })
        if (dropped > 0) {
            Logger.i("ChatVM", "会话缓存丢弃 $dropped 个已不存在的会话副本")
        }
        // 首次加载:无会话则新建,有则切换到最近一个
        // Phase 8.5 修复: 用 initializing flag 防止 observeSessions 在 createNewSession
        // 异步设置 currentSessionId 前再次发射时重复创建多个会话
        if (_state.value.currentSessionId == null && !initializing) {
            // R-UI-02: 进程恢复优先还原用户离开时查看的会话,而非最近活跃会话。
            val viewedId = resultOf { settings.getViewedSessionId() }.getOrNull()
            if (initializing || _state.value.currentSessionId != null || _state.value.isAgentMode || _state.value.isSwitchingSession) return
            initializing = true
            val target = sessions.firstOrNull { it.id == viewedId } ?: sessions.firstOrNull()
            if (target != null) {
                switchSession(target.id)
            } else {
                createNewSession()
            }
        }
    }

    private fun onSessionsFailed(t: Throwable) {
        Logger.e("ChatVM", "observeSessions failed", t)
        _state.update {
            it.copy(
                isSessionsLoading = false,
                sessionsError =
                appContext.getString(
                    R.string.err_chat_request_failed,
                    t.message ?: appContext.getString(R.string.err_chat_unknown),
                ),
            )
        }
    }

    /** 更新搜索框文本。空文本时清空结果。 */
    fun updateSearchQuery(query: String) = miscCoordinator.updateSearchQuery(query)

    /** 执行搜索。空查询忽略。 */
    fun search() = miscCoordinator.search()

    /** 清空搜索(返回会话列表)。 */
    fun clearSearch() = miscCoordinator.clearSearch()

    // ── v2.x: 消息内容搜索(Tab=1)+ 跳转滚动高亮 ──

    /** v2.x: 切换搜索页 Tab(0=会话, 1=消息内容)。 */
    fun switchSearchTab(tab: Int) = miscCoordinator.switchSearchTab(tab)

    /** v2.x: 执行消息内容搜索(FTS4 + snippet,失败回退 LIKE)。 */
    fun searchMessageContent() = miscCoordinator.searchMessageContent()

    /**
     * v2.x: 设置目标消息(从搜索结果点击跳转用)。
     *
     * 由 SearchScreen 点击消息项时调用,MainActivity 注入的跳转逻辑会先 switchSession,
     * 再调用本方法设置 targetMessageId / highlightedMessageId / searchHighlightQuery。
     */
    fun setTargetMessage(messageId: String?, query: String?) = miscCoordinator.setTargetMessage(messageId, query)

    fun openMessageFromSearch(sessionId: String, messageId: String, query: String) {
        viewModelScope.launch {
            if (!openSearchResult(sessionId, messageId, query)) {
                MuseToast.show(appContext.getString(R.string.chat_open_session_failed))
            }
        }
    }

    internal suspend fun openSearchResult(
        sessionId: String,
        messageId: String? = null,
        query: String? = null,
        recordProactiveOpen: Boolean = true,
    ): Boolean {
        val generation = ProcessWriteGate.generation
        if (ProcessWriteGate.restoring) return false
        if (_state.value.isSwitchingSession) return false
        val mirror = handoffMirror?.takeIf { mirrored(_state.value) }
        val sameSession = displayedSessionId() == sessionId
        if (sameSession && mirror != null) {
            val previous = switchGuard.currentToken()
            if (mirror.session != handoffSession() || !mirror.awaitWriter() ||
                mirror !== handoffMirror || mirror.session != handoffSession() || switchGuard.isStale(previous)
            ) return false
        }
        val token = if (sameSession && mirror == null) {
            val current = switchGuard.currentToken()
            val target = resultOf { sessionRepository.getSearchConversation(sessionId, messageId) }
                .onError { _, error -> Logger.w("ChatVM", "Could not check the selected search result", error) }
                .getOrNull() ?: return false
            if (target.isAgentSession != _state.value.isAgentMode) return false
            current
        } else {
            sessionController.switchToSearchSession(sessionId, messageId, recordProactiveOpen) ?: return false
        }
        if (_state.value.isSwitchingSession || !isReplyArtifactContextCurrent(sessionId, token, generation)) return false
        // 切换成功后共享编辑器才接管输入；失败时继续保留只读保护。
        if (mirror != null && mirror === handoffMirror) handoffMirror = null
        cancelMessageLocation()
        if (messageId != null) {
            placeMessageLocation(ChatMessageLocation(sessionId, token, generation, messageId, query?.takeIf(String::isNotBlank)))
        }
        return true
    }

    internal suspend fun briefingOwner(sessionId: String): AssistantEntity? {
        val session = sessionRepository.getSearchConversation(sessionId) ?: return null
        if (session.isAgentSession || ProcessWriteGate.restoring) return null
        return assistantRepository.getById(session.assistantId)?.takeIf { it.enabled }
    }

    internal suspend fun openBriefingSource(sessionId: String, authorized: suspend () -> Boolean): Boolean {
        if (!_state.value.canAcceptBriefingDraft() || composerRecipient() == null) return false
        if (displayedSessionId() == sessionId) return openSearchResult(sessionId)
        val generation = ProcessWriteGate.generation
        val token = sessionController.switchToBriefingSession(sessionId, authorized) ?: return false
        if (_state.value.isSwitchingSession || !isReplyArtifactContextCurrent(sessionId, token, generation)) return false
        cancelMessageLocation()
        return true
    }

    internal suspend fun prefillBriefingDraft(
        entry: io.zer0.muse.data.DailyBriefingRecord,
        sessionId: String,
        isRouteCurrent: () -> Boolean,
    ) {
        val conversations = briefingConversations ?: return
        val token = switchGuard.currentToken()
        val generation = ProcessWriteGate.generation
        val suggestion = conversations.suggestionFor(entry, sessionId) ?: return
        val current = _state.value
        if (!isRouteCurrent() || !isReplyArtifactContextCurrent(sessionId, token, generation) ||
            current.currentAssistant?.id != entry.assistantId || current.hasDraft || current.isSwitchingSession ||
            current.input.isNotEmpty() || current.inputHistoryDraft != null ||
            current.pendingDocuments.isNotEmpty() || current.pendingImages.isNotEmpty() || current.replyingTo != null
        ) return
        updateInput(suggestion)
    }

    fun openCitation(citation: io.zer0.ai.core.RagCitation) {
        val sessionId = displayedSessionId() ?: return
        val generation = ProcessWriteGate.generation
        citationJob?.cancel()
        _citationPreview.value = null
        citationJob = viewModelScope.launch {
            if (citation.sourceType == io.zer0.ai.core.RagCitation.SOURCE_MESSAGE) {
                val messageId = citation.messageId?.takeIf(String::isNotBlank)
                val exists = messageId != null && resultOf { sessionRepository.messageExistsInSession(sessionId, messageId) }
                    .onError { _, error -> Logger.w("ChatVM", "Could not verify the cited message", error) }
                    .getOrNull() == true
                if (!isCitationContextCurrent(sessionId, generation)) return@launch
                if (exists) {
                    locateChatMessage(requireNotNull(messageId))
                } else {
                    MuseToast.show(appContext.getString(R.string.chat_citation_source_deleted))
                }
            } else {
                val resolution = resolveCitation(citation)
                if (isCitationContextCurrent(sessionId, generation)) {
                    _citationPreview.value = CitationPreview(citation, resolution, sessionId)
                }
            }
        }
    }

    internal fun openCitationDocument(preview: CitationPreview, onOpenDocument: (String) -> Unit) {
        if (_citationPreview.value !== preview || !preview.resolution.canOpenDocument) return
        val generation = ProcessWriteGate.generation
        citationJob?.cancel()
        citationJob = viewModelScope.launch {
            val current = resolveCitation(preview.citation)
            if (_citationPreview.value !== preview || !isCitationContextCurrent(preview.sessionId, generation)) return@launch
            if (current.canOpenDocument) {
                _citationPreview.value = null
                onOpenDocument(current.docId)
            } else {
                _citationPreview.value = preview.copy(resolution = current)
            }
        }
    }

    fun dismissCitationPreview() {
        citationJob?.cancel()
        citationJob = null
        _citationPreview.value = null
    }

    private fun isCitationContextCurrent(sessionId: String, generation: Long): Boolean =
        displayedSessionId() == sessionId && !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation

    private suspend fun resolveCitation(citation: io.zer0.ai.core.RagCitation) =
        resultOf { ragService.resolveCitationSource(citation) }
            .onError { _, error -> Logger.w("ChatVM", "Could not verify the citation source", error) }
            .getOrNull()
            ?: io.zer0.muse.knowledge.integration.EvidenceSourceResolver.resolve(
                docId = citation.docId,
                docTitle = citation.docTitle,
                revisionId = citation.revisionId,
                locator = citation.locator,
                snapshotText = citation.snippet,
                docExists = false,
                revisionExists = false,
                hasRevisionInfo = false,
                error = "Source check failed",
            )

    /** v2.x: 消费目标消息 id(滚动定位完成后调用,避免重复触发)。 */
    fun consumeTargetMessage() = miscCoordinator.consumeTargetMessage()

    /** v2.x: 清空高亮消息 id(高亮窗口期结束后调用,停止高亮)。 */
    fun clearHighlightedMessage() = miscCoordinator.clearHighlightedMessage()

    /**
     * 发送当前输入。空文本(且无图片)或正在流式时忽略。
     * P5-G: 若 isDrawMode,走 [generateImage] 而非流式聊天。
     * Phase 8.6: 支持多模态 — 若 pendingImages 非空,把 base64 列表附在 USER 消息上。
     * v1.28: Agent 模式用 agentSessionId,无会话时自动创建(Agent 日常聊天不依赖任务)。
     */

    /** v1.0.92: 卡片回传 — 卡片脚本请求的文本作为用户消息发送。 */
    fun sendFromCard(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val sid = displayedSessionId(snapshot) ?: return
        enqueueSend(trimmed, emptyList(), sid)
    }

    /**
     * v2.6.7: 卡片回传（带结构化状态）—— 闭环的关键一步。
     *
     * 与 [sendFromCard] 的区别：卡片不再只把操作压成一句话，而是额外把内部状态
     * （拖动后的数值、选中的条目、计算结果）以 JSON 形式一并交回。宿主把它作为
     * 不可见的 `<card_state>` 尾巴附在用户消息末尾：
     *  - 模型读得到 → 下一轮能接着用这份状态，不用用户重述；
     *  - 气泡不显示 → [stripCardStateFromMessage] 在渲染层剔掉，不污染对话。
     *
     * 不新建消息表列的原因：消息表已是 DB 116，为一句话的元数据再升一版迁移，
     * 风险与收益不成比例；文本尾巴天然跟着消息一起备份、导出、参与上下文裁剪。
     *
     * [origin] 是点击时冻结的来源（身份/版本/来源会话/一次性事件号）：
     * 切会话后旧操作不写入当前会话，旧版本或重复事件号不放行。
     */
    fun sendFromCard(
        text: String,
        cardId: String?,
        data: String?,
        origin: io.zer0.muse.ui.markdown.CardAnswerOrigin? = null,
    ) {
        val trimmed = text.trim()
        val payload = data?.trim()?.takeIf { it.isNotEmpty() }
        if (trimmed.isEmpty() && payload == null) return
        val sid = displayedSessionId(snapshot) ?: return
        if (snapshot.isSwitchingSession || (origin != null && !admitCardAnswer(origin, cardId, sid))) return
        val body = if (payload == null) {
            trimmed
        } else {
            io.zer0.muse.ui.markdown.appendCardStateToMessage(
                text = trimmed.ifEmpty { appContext.getString(R.string.chat_card_state_only) },
                cardId = cardId,
                data = payload,
            )
        }
        enqueueSend(body, emptyList(), sid)
    }

    /** 卡片回答闸门：同一事件号只放行一次。 */
    private val cardAnswerGate = io.zer0.muse.ui.markdown.CardAnswerGate()

    private fun cardDataStoreOrNull(): io.zer0.muse.data.card.CardDataStore? = runCatching {
        org.koin.core.context.GlobalContext.getOrNull()?.getOrNull<io.zer0.muse.data.card.CardDataStore>()
    }.getOrNull()

    /**
     * 点击时冻结的来源与现场对比：只回到原会话、原卡片、原版本，且同号不重。
     * 切会话后旧操作只回原处（不回当前会话）；旧版本/重复事件号拒绝。
     */
    private fun admitCardAnswer(
        origin: io.zer0.muse.ui.markdown.CardAnswerOrigin,
        cardId: String?,
        currentSessionId: String,
    ): Boolean {
        val liveRevision = cardDataStoreOrNull()?.snapshot(origin.cardId)?.revision ?: return false
        val verdict = cardAnswerGate.admit(
            origin,
            io.zer0.muse.ui.markdown.CardAnswerTarget(
                cardId = cardId,
                cardRevision = liveRevision,
                sessionId = currentSessionId,
            ),
        )
        return when (verdict) {
            io.zer0.muse.ui.markdown.CardAnswerVerdict.Deliver -> true
            is io.zer0.muse.ui.markdown.CardAnswerVerdict.ReturnToOrigin -> {
                Logger.w("ChatVM", "卡片来源会话已变化，本次操作已取消")
                MuseToast.show(appContext.getString(R.string.card_answer_return_to_origin))
                false
            }
            is io.zer0.muse.ui.markdown.CardAnswerVerdict.Reject -> {
                Logger.w("ChatVM", "卡片回答被拦截: ${verdict.reason}")
                MuseToast.show(appContext.getString(R.string.card_answer_stale))
                false
            }
        }
    }

    internal fun captureTerminalChatTarget(): TerminalChatTarget? {
        val live = snapshot
        if (live.isSwitchingSession || ProcessWriteGate.restoring) return null
        val sessionId = displayedSessionId(live)?.takeIf(String::isNotBlank) ?: return null
        val origin = TerminalChatOrigin(sessionId, switchGuard.currentToken(), ProcessWriteGate.generation)
        val session = live.sessions.firstOrNull { it.id == sessionId } ?: live.archivedSessions.firstOrNull { it.id == sessionId }
        val fallback = live.currentAssistant?.name?.takeIf(String::isNotBlank)?.takeIf { live.isAgentMode }
            ?: appContext.getString(R.string.chat_new_session)
        val title = io.zer0.muse.data.session.displaySessionTitle(session?.title, fallback)
        return TerminalChatTarget(origin, title)
    }

    internal fun sendTerminalReceipt(target: TerminalChatTarget, text: String): Boolean {
        if (captureTerminalChatTarget() != target || text.isBlank()) return false
        return enqueueSend(text, emptyList(), target.origin.sessionId)
    }

    /** 卡片回传 — 富内容卡片保存为工件(保存后按消息关联展示在消息下方)。 */
    fun saveCardAsArtifact(messageId: String, language: String, content: String) {
        val sid = displayedSessionId(snapshot)
        if (sid == null || content.isBlank()) {
            MuseToast.show(appContext.getString(R.string.artifact_save_failed))
            return
        }
        viewModelScope.launch {
            resultOf {
                artifactRepository.upsert(
                    ArtifactEntity(
                        // 与流式收尾的自动入库共用同一幂等 id：同一张卡手动保存不会另存一份，
                        // 一条消息里多张同语言卡片也各自独立（id 含内容摘要）。
                        id = io.zer0.muse.ui.artifact.RichCardArtifacts.id(messageId, language, content),
                        sessionId = sid,
                        messageId = messageId,
                        title = io.zer0.muse.ui.artifact.RichCardArtifacts.deriveTitle(language, content, appContext),
                        type = "rich_card",
                        content = content,
                        language = language,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }.onSuccess {
                MuseToast.show(appContext.getString(R.string.artifact_saved_to_library))
            }.onError { _, error ->
                Logger.w("ChatVM", "卡片保存工件失败", error)
                MuseToast.show(appContext.getString(R.string.artifact_save_failed))
            }
        }
    }

    internal suspend fun inspectFavoriteSource(messageId: String): FavoriteSourceLookup =
        resultOf {
            sessionRepository.inspectVisibleFavoriteSource(messageId, _state.value.favoriteStorageIds[messageId])
        }
            .onError { _, error -> Logger.w("ChatVM", "Could not read the source of a favorite", error) }
            .getOrNull() ?: FavoriteSourceLookup.ReadFailed

    internal suspend fun openFavoriteSource(messageId: String): FavoriteSourceOpenResult {
        val generation = ProcessWriteGate.generation
        val originToken = switchGuard.currentToken()
        val source = when (val lookup = inspectFavoriteSource(messageId)) {
            is FavoriteSourceLookup.Available -> lookup.source
            FavoriteSourceLookup.ReadFailed -> return FavoriteSourceOpenResult.FAILED
            else -> return FavoriteSourceOpenResult.UNAVAILABLE
        }
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation || switchGuard.isStale(originToken)) {
            return FavoriteSourceOpenResult.FAILED
        }
        val origin = _state.value
        val alreadyOpen = displayedSessionId(origin) == source.sessionId &&
            origin.isAgentMode == source.isAgentSession && !origin.isSwitchingSession
        val openedToken = if (alreadyOpen) originToken else sessionController.switchToFavoriteSource(source)
        when (val latest = inspectFavoriteSource(messageId)) {
            is FavoriteSourceLookup.Available -> if (latest.source != source) return FavoriteSourceOpenResult.UNAVAILABLE
            FavoriteSourceLookup.ReadFailed -> return FavoriteSourceOpenResult.FAILED
            else -> return FavoriteSourceOpenResult.UNAVAILABLE
        }
        if (openedToken == null) return FavoriteSourceOpenResult.FAILED
        val location = ChatMessageLocation(
            source.sessionId, openedToken, generation, source.messageId, query = null, displayId = messageId,
            favoriteAddress = _state.value.favoriteStorageIds[messageId]?.takeUnless { source.superseded || source.isAgentSession },
        )
        if (!isMessageLocationCurrent(location)) return FavoriteSourceOpenResult.FAILED
        cancelMessageLocation()
        placeMessageLocation(location, showContext = source.superseded || source.messageId != messageId)
        if (origin.isAgentMode != source.isAgentSession) _pendingHomeTab.value = if (source.isAgentSession) 1 else 0
        return FavoriteSourceOpenResult.OPENED
    }

    internal suspend fun openArchivedConversation(sessionId: String): Boolean {
        val origin = _state.value
        val generation = ProcessWriteGate.generation
        val token = sessionController.switchToArchivedSession(sessionId) ?: return false
        val current = _state.value
        if (switchGuard.isStale(token) || current.isSwitchingSession || displayedSessionId(current) != sessionId ||
            ProcessWriteGate.restoring || ProcessWriteGate.generation != generation
        ) return false
        if (origin.isAgentMode != current.isAgentMode) _pendingHomeTab.value = if (current.isAgentMode) 1 else 0
        return true
    }

    internal suspend fun openFolderConversation(sessionId: String, folderId: String): Boolean {
        val generation = ProcessWriteGate.generation
        if (ProcessWriteGate.restoring) return false
        val token = sessionController.switchToFolderSession(sessionId, folderId) ?: return false
        val current = _state.value
        return !switchGuard.isStale(token) && !current.isSwitchingSession && !current.isAgentMode &&
            displayedSessionId(current) == sessionId && !ProcessWriteGate.restoring &&
            ProcessWriteGate.generation == generation
    }

    internal suspend fun openTaskConversation(sessionId: String): Boolean {
        val generation = ProcessWriteGate.generation
        if (ProcessWriteGate.restoring) return false
        val token = sessionController.switchToTaskSession(sessionId) ?: return false
        val current = _state.value
        return !current.isSwitchingSession && !current.isAgentMode && isReplyArtifactContextCurrent(sessionId, token, generation)
    }

    internal suspend fun openAgentTaskFromInbox(sessionId: String, taskId: String, sourceActive: () -> Boolean): Boolean {
        if (sessionId.isBlank() || taskId.isBlank() || ProcessWriteGate.restoring || !sourceActive()) return false
        val generation = ProcessWriteGate.generation
        val token = sessionController.switchToAgentTaskSource(sessionId) ?: return false
        val current = _state.value
        if (current.isSwitchingSession || !current.isAgentMode || !isReplyArtifactContextCurrent(sessionId, token, generation)) return false
        if (!sourceActive()) return false
        _pendingAgentTask.value = AgentTaskTarget(sessionId, taskId, decisionOnly = false)
        _pendingHomeTab.value = 1
        return true
    }

    /**
     * v2.6.13: 卡片收藏 —— 把卡片收进收藏夹。
     *
     * 卡片不是消息，而收藏页只读 messages 表；所以这里在「卡片收藏专用会话」里落一条
     * favorite=true 的消息（正文是围栏包住的卡片源码）。专用会话已归档，不进任务列表，
     * 也不会把卡片源码带进任何对话上下文。
     *
     * @param cardId 卡片身份（聊天场景为消息 id），用于判重
     */
    fun favoriteCard(cardId: String, language: String, content: String) {
        if (content.isBlank()) return
        viewModelScope.launch {
            resultOf {
                sessionRepository.favoriteCard(cardId = cardId, language = language, content = content)
            }.onSuccess {
                // 重复收藏也提示已收藏：用户要的是“这件事成了”，而不是区分首次与重复。
                MuseToast.show(appContext.getString(R.string.card_favorite_done))
            }.onError { msg, _ ->
                Logger.w("ChatVM", "卡片收藏失败: $msg")
                MuseToast.show(appContext.getString(R.string.card_favorite_failed, msg))
            }
        }
    }

    fun send() = sendFromComposer(null)

    internal fun sendWithPhotoHandoff(onPhotoAccepted: (String, Deferred<Boolean>) -> Unit) =
        sendFromComposer(onPhotoAccepted)

    internal val restartRecoverySpace = settings.currentSpaceIdFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private fun inquiry(
        source: ChatUiState,
        session: String?,
        spoken: String? = null,
        otherwise: (() -> Unit)? = null,
    ): Boolean {
        if (source.isDrawMode || source.pendingImages.isNotEmpty() || source.pendingDocuments.isNotEmpty() ||
            source.replyingTo != null || source.replyQuoteOverride != null || mirrored(source)
        ) return false
        val command = TaskInquiry.parse(spoken ?: source.input) ?: return false
        val token = composerRecipient() ?: return true
        val assistant = source.currentAssistant?.id ?: "default"
        val space = restartRecoverySpace.value
        val generation = ProcessWriteGate.generation
        val questions = messages.value.filter { it.role == MessageRole.USER }.mapTo(linkedSetOf()) { it.id.toString() }
        val last = questions.lastOrNull()
        val active = source.isStreaming || session != null && session in chatGenerationManager.activeGenerations.value
        val approval = source.pendingToolApprovals.any { it.sessionId == session }
        val recovery = restartRecoveryTarget(messages.value, source.chatPreferences)
        if (session == null || space == null) {
            if (command == TaskInquiry.CONTINUE && !active && !approval && recovery == null && session == null) return false
            MuseToast.show(appContext.getString(R.string.task_inquiry_unknown))
            return true
        }
        val owner = source.currentComposerSnapshot()
        fun current() = token == composerRecipient() && !snapshot.isDrawMode && snapshot.currentComposerSnapshot() == owner &&
            restartRecoverySpace.value == space && !ProcessWriteGate.restoring && generation == ProcessWriteGate.generation &&
            session !in deletingChatSessions && messages.value.lastOrNull { it.role == MessageRole.USER }?.id?.toString() == last
        viewModelScope.launch {
            val repository = org.koin.core.context.GlobalContext.getOrNull()
                ?.getOrNull<io.zer0.muse.data.agentbot.AgentBotRepository>()
            val missions = resultOf {
                repository?.inquiryMissions(assistant, session, space, generation, questions, null, last)
            }.onError { _, _ -> Logger.w("ChatVM", "Could not read task progress") }.getOrNull()
            if (!current()) return@launch
            val note = sessionRepository.taskNotes.observe(session, assistant, space, false, generation).firstOrNull()?.get(last)
            val saved = if (recovery != null && !active && !approval) {
                resultOf {
                    loadChatToolRecovery(sessionRepository, session, reconcile = false).map { it.summary }
                }.onError { _, _ -> Logger.w("ChatVM", "Could not verify recovery receipts") }.getOrNull()
            } else null
            if (!current()) return@launch
            val now = snapshot
            val waiting = now.pendingToolApprovals.any { it.sessionId == session }
            val running = now.isStreaming || session in chatGenerationManager.activeGenerations.value
            val interruption = restartRecoveryTarget(messages.value, now.chatPreferences)
            val tail = messages.value.lastOrNull()
            val interrupted = tail != null && tail.role == MessageRole.ASSISTANT && tail.parentGroupId == last &&
                io.zer0.muse.data.session.MessageMarkers.isInterrupted(tail.content)
            val prompt = when {
                waiting -> R.string.agent_bot_status_waiting_approval
                running -> R.string.task_inquiry_running
                active || approval -> R.string.task_inquiry_unknown
                interruption != null -> {
                    if (saved == null || recovery != interruption || interruption.interruption.spaceId != space ||
                        interruption.interruption.assistantId != assistant
                    ) R.string.task_inquiry_unknown
                    else when (interruption.recoveryDecision(saved)) {
                        RestartRecoveryDecision.VerifyResult -> R.string.chat_restart_verify_result
                        RestartRecoveryDecision.NeedsApproval -> R.string.chat_restart_needs_approval
                        RestartRecoveryDecision.MissingScope -> R.string.chat_restart_missing_scope
                        is RestartRecoveryDecision.Continue -> R.string.chat_restart_continue
                    }
                }
                note?.notificationMissed == true -> R.string.task_inquiry_notification
                interrupted || now.streamState.toolRecovery.any { it.questionId == last } -> R.string.chat_restart_verify_result
                else -> null
            }
            if (command == TaskInquiry.CONTINUE && !active && !approval && !running && !waiting &&
                missions?.isEmpty() == true && recovery == interruption && otherwise != null &&
                (interruption != null && saved != null || prompt == null)
            ) {
                otherwise()
                return@launch
            }
            MuseToast.show(taskFeedback(appContext, missions, prompt))
            if (spoken == null && current()) updateInput("")
        }
        return true
    }

    private fun continueRestartFromComposer(
        source: ChatUiState,
        sessionId: String?,
        spokenCommand: String? = null,
    ): Boolean {
        if (sessionId == null || source.isDrawMode || source.pendingImages.isNotEmpty() ||
            source.pendingDocuments.isNotEmpty() || source.replyingTo != null || source.replyQuoteOverride != null ||
            !isRestartContinueCommand(spokenCommand ?: source.input)
        ) return false
        val target = restartRecoveryTarget(messages.value, source.chatPreferences) ?: return false
        val assistantId = source.currentAssistant?.id ?: "default"
        if (target.interruption.assistantId?.let { it != assistantId } == true) {
            MuseToast.show(appContext.getString(R.string.chat_restart_missing_scope))
            return true
        }
        val space = restartRecoverySpace.value ?: run {
            MuseToast.show(appContext.getString(R.string.task_inquiry_unknown))
            return true
        }
        if (target.interruption.spaceId?.let { it != space } == true) {
            MuseToast.show(appContext.getString(R.string.chat_restart_wrong_space))
            return true
        }
        val switchToken = switchGuard.currentToken()
        val generation = ProcessWriteGate.generation
        val branch = conversationTree.value.draftBranchId
        fun ownsContext(): Boolean {
            val current = snapshot
            return isReplyArtifactContextCurrent(sessionId, switchToken, generation) &&
                !current.isSwitchingSession && current.isAgentMode == source.isAgentMode &&
                (current.currentAssistant?.id ?: "default") == assistantId &&
                current.activeProviderId == source.activeProviderId && current.selectedModelId == source.selectedModelId &&
                conversationTree.value.draftBranchId == branch && restartRecoverySpace.value == space &&
                sessionId !in deletingChatSessions
        }
        fun ownsSource(): Boolean {
            val current = snapshot
            return ownsContext() && appForegroundFlow.value && !current.isStreaming && !current.isCompressing &&
                sessionId !in chatGenerationManager.activeGenerations.value && !current.isDrawMode &&
                current.input == source.input && current.pendingImages.isEmpty() && current.pendingDocuments.isEmpty() &&
                current.replyingTo == null && current.replyQuoteOverride == null && !mirrored(current)
        }
        suspend fun validateOwner(): Boolean {
            if (!ownsSource()) return false
            val session = sessionRepository.getSessionById(sessionId) ?: return false
            val assistant = assistantRepository.getById(assistantId) ?: return false
            return session.deletedAt == null && !session.archived && !session.externalA2aSession &&
                session.assistantId == assistantId && session.isAgentSession == source.isAgentMode &&
                assistant.enabled && settings.currentSpaceIdFlow.first() == space && ownsSource()
        }
        toolResumeCoordinator.resume(sessionId, target, ::ownsSource, ::validateOwner, ::ownsContext) {
            if (spokenCommand == null && ownsContext() && snapshot.input == source.input) updateInput("")
        }
        return true
    }

    private var pendingImageRouteCheck: kotlinx.coroutines.Job? = null

    private fun sendFromComposer(onPhotoAccepted: ((String, Deferred<Boolean>) -> Unit)?) {
        if (isInterjectionSettling()) return
        if (isComposerQueueChanging || _state.value.isSwitchingSession || displayedSessionId() in deletingChatSessions) return
        if (visualAttachmentsStillImporting()) return
        val drawingState = snapshot
        if (ChatInputDraft.capture(drawingState, drawingState.input).refusesSubmission() ||
            drawingState.pendingDocuments.any { VerificationPrivacy.sensitive(it.content) }
        ) {
            MuseToast.show(VerificationPrivacy.USER_ONLY)
            return
        }
        if (drawingState.isDrawMode && !canSubmitDrawing(drawingState.input, drawingState.pendingImages.size, drawingState.pendingDocuments.size)) {
            MuseToast.show(appContext.getString(R.string.media_draw_input_hint))
            return
        }
        if (drawingOwner()?.let { it in activeDrawings.value } == true) return
        val sessionToken = switchGuard.currentToken()
        val id = effectiveGenerationSessionId(drawingState)
        fun submit() {
            if (isInterjectionSettling()) return
            composerDraftGeneration += 1
            generationController.send(onPhotoAccepted) { !switchGuard.isStale(sessionToken) }
        }
        if (inquiry(drawingState, id) {
                if (!continueRestartFromComposer(drawingState, id)) submit()
            }
        ) return
        if (continueRestartFromComposer(drawingState, id)) return
        if (!drawingState.isDrawMode && !id.isNullOrBlank() && drawingState.pendingImages.isNotEmpty() &&
            drawingState.pendingDocuments.isEmpty() && drawingState.input.isBlank() &&
            previewConversationReasoning(drawingState).model?.let(::acceptsImagesDirectly) == false
        ) {
            if (pendingImageRouteCheck?.isActive == true) return
            val generation = ProcessWriteGate.generation
            pendingImageRouteCheck = viewModelScope.launch {
                val available = resultOf {
                    withContext(AppDispatchers.io) {
                        val owner = sessionRepository.getSessionById(id)
                        owner != null && owner.deletedAt == null && !owner.ignoreMemory && settings.visionEnabledFlow.first() &&
                            partitionDraftVisionImages(drawingState.pendingImages, DraftPrivateVisualMarks.saved(appContext, id), true)
                                .eligible.isNotEmpty()
                    }
                }.onError { _, error -> Logger.w("ChatVM", "Image route check failed: " + error?.javaClass?.simpleName) }
                    .getOrNull() == true
                val now = snapshot
                if (switchGuard.isStale(sessionToken) || effectiveGenerationSessionId(now) != id ||
                    generation != ProcessWriteGate.generation || ProcessWriteGate.restoring || now.isSwitchingSession ||
                    now.pendingImages != drawingState.pendingImages || now.input != drawingState.input ||
                    now.pendingDocuments.isNotEmpty() || now.isDrawMode ||
                    now.currentAssistant?.id != drawingState.currentAssistant?.id || id in deletingChatSessions
                ) return@launch
                if (available) submit() else MuseToast.show(appContext.getString(R.string.vision_helper_none_allowed))
            }
            return
        }
        submit()
    }

    internal fun delegationRecipient(): String? {
        val state = _state.value
        val recipient = composerRecipient()
        val problem = delegationProblem(state, recipient)
        if (problem != null) MuseToast.show(appContext.getString(problem))
        return recipient.takeIf { problem == null }
    }

    internal fun delegationMessage(id: String) = conversationTree.value.displayMessages.firstOrNull { it.id.toString() == id }

    internal suspend fun sendExplicitDelegation(
        recipient: String,
        target: io.zer0.muse.tools.ExplicitDelegationTarget,
        goal: String,
        quotedMessageId: String?,
        quotedText: String?,
    ): Boolean {
        fun reject(reason: Int): Boolean {
            MuseToast.show(appContext.getString(reason))
            return false
        }
        if (goal.isBlank() || delegationRecipient() == null) return false
        val sessionId = _state.value.currentSessionId ?: return reject(R.string.delegation_source_unavailable)
        val configuration = settings.multiAgentConfigFlow.first()
        val spaceId = settings.currentSpaceIdFlow.first()
        if (!target.matches(configuration)) return reject(R.string.delegation_target_unavailable)
        if (quotedMessageId != null) {
            val persisted = sessionRepository.getVisibleMessageIds(sessionId, setOf(quotedMessageId))
            val source = delegationMessage(quotedMessageId)
            if (persisted.isEmpty() || source == null || quotedText.isNullOrBlank() ||
                io.zer0.muse.transformer.InternalMarkupSanitizer.displayContent(source.content).take(200) != quotedText
            ) return reject(R.string.delegation_source_unavailable)
        }
        val current = delegationRecipient() ?: return false
        if (current != recipient || sessionId in deletingChatSessions) return reject(R.string.delegation_source_unavailable)
        val botId = _state.value.currentAssistant?.id ?: "default"
        var outbox: Deferred<Boolean>? = null
        generationController.enqueueSend(
            text = goal,
            images = emptyList(),
            sessionId = sessionId,
            preserveComposer = true,
            replyToMessageId = quotedMessageId,
            delegation = io.zer0.muse.tools.ExplicitDelegation(target, goal, spaceId, botId, quotedMessageId, quotedText),
            onOutboxAccepted = { outbox = it },
        ) ?: return reject(R.string.delegation_submit_failed)
        // 只有请求已持久化才可收起编辑框，防止队列写入失败后目标丢失。
        return composerWriteSucceeded(outbox) || reject(R.string.common_save_failed)
    }

    private suspend fun dispatchExplicitDelegation(request: SendRequest): Boolean {
        val delegation = request.delegation ?: return false
        val koin = org.koin.core.context.GlobalContext.get()
        val taskRepository = koin.get<io.zer0.muse.data.agentbot.AgentBotRepository>()
        val messageId = request.userMessage.id.toString()
        val origin = io.zer0.muse.tools.ExplicitDelegationOrigin(
            botId = delegation.originBotId,
            sessionId = request.sessionId,
            turnId = request.assistantMessageId.toString(),
            branchId = messageId,
            messageId = messageId,
            spaceId = delegation.originSpaceId,
        )
        taskRepository.acceptExplicitChatDelegation(origin, delegation, request.outboxId, request.storageGeneration) ?: return false
        koin.get<io.zer0.muse.data.agentbot.BotTaskScheduler>().requestImmediateTick()
        return true
    }

    internal fun observeExplicitDelegations(botId: String, sessionId: String?) =
        sessionId?.let {
            org.koin.core.context.GlobalContext.getOrNull()
                ?.getOrNull<io.zer0.muse.data.agentbot.AgentBotRepository>()
                ?.observeExplicitTasks(botId, sessionId)
        } ?: kotlinx.coroutines.flow.flowOf(emptyMap())

    internal fun observeAssistantReactions(sessionId: String) = sessionRepository.observeAssistantReactions(sessionId)

    internal fun sendComposerSpeech(expectedRecipient: String?, text: String): Boolean {
        if (expectedRecipient == null || composerRecipient() != expectedRecipient) return false
        val session = displayedSessionId() ?: return false
        if (session in deletingChatSessions) return false
        val source = snapshot
        val assistant = source.currentAssistant?.id ?: "default"
        if (inquiry(source, session, text) {
                if (!continueRestartFromComposer(source, session, spokenCommand = text)) {
                    generationController.enqueueVoiceTurn(session, assistant, text)
                }
            }
        ) return true
        if (continueRestartFromComposer(source, session, spokenCommand = text)) return true
        return generationController.enqueueVoiceTurn(session, assistant, text) != null
    }

    internal fun handleVoiceInquiry(origin: VoiceConversationOrigin, text: String): Boolean =
        io.zer0.muse.ui.speech.voiceConversationMatches(snapshot, origin) && inquiry(snapshot, origin.sessionId, text) {
            if (!continueRestartFromComposer(snapshot, origin.sessionId, text)) {
                MuseToast.show(appContext.getString(R.string.task_inquiry_unknown))
            }
        }

    internal fun sendVoiceTurn(origin: VoiceConversationOrigin, text: String): String? =
        if (origin.sessionId in deletingChatSessions) null else generationController.enqueueVoiceTurn(origin.sessionId, origin.assistantId, text)

    internal fun stopVoiceTurn(origin: VoiceConversationOrigin, replyId: String) =
        generationController.stopVoiceTurn(origin.sessionId, replyId)

    internal val livePersistenceScope get() = viewModelScope

    internal val failedCallReceipts = CallReceiptRetries(PendingCallReceiptStore(appContext))

    init {
        viewModelScope.launch(AppDispatchers.io) {
            _state.map { if (it.isSwitchingSession) null else effectiveChatSessionId(it) }
                .distinctUntilChanged().collect { id ->
                    if (id.isNullOrBlank() || ProcessWriteGate.restoring) return@collect
                    val generation = ProcessWriteGate.generation
                    resultOf {
                        val session = sessionRepository.getSessionById(id) ?: return@resultOf
                        if (session.deletedAt == null && generation == ProcessWriteGate.generation && !ProcessWriteGate.restoring) {
                            failedCallReceipts.restorePending(id, generation, session.assistantId)
                        }
                    }.onError { _, e -> Logger.w("ChatVM", "Pending receipt read failed: " + e?.javaClass?.simpleName) }
                }
        }
    }

    internal fun retryLiveReceipt(item: PendingCallReceipt) {
        if (!io.zer0.muse.ui.speech.voiceConversationMatches(_state.value, item.origin) ||
            _state.value.isSwitchingSession || !failedCallReceipts.take(item)
        ) return
        viewModelScope.launch { persistLiveCallReceipt(item.origin, item.receipt) }
    }

    internal fun dismissFailedCallReceipt(item: PendingCallReceipt) {
        viewModelScope.launch(io.zer0.common.AppDispatchers.io) { failedCallReceipts.dismiss(item) }
    }

    internal suspend fun persistLiveCallReceipt(origin: VoiceConversationOrigin, receipt: CallReceipt): Boolean {
        if (origin.sessionId in deletingChatSessions || origin.restoreGeneration != ProcessWriteGate.generation ||
            ProcessWriteGate.restoring
        ) return false
        return failedCallReceipts.save(PendingCallReceipt(origin, receipt)) {
            if (appendCallReceipt(origin, receipt)) return@save true
            // 原会话已删除或被恢复替换时，不应再向新会话补写。
            origin.sessionId in deletingChatSessions || origin.restoreGeneration != ProcessWriteGate.generation ||
                sessionRepository.getSessionById(origin.sessionId)?.let { it.deletedAt != null || it.assistantId != origin.assistantId } != false
        }
    }

    private suspend fun appendCallReceipt(origin: VoiceConversationOrigin, receipt: CallReceipt): Boolean {
        val stored = sessionRepository.appendLiveCallReceipt(origin.sessionId, origin.assistantId, receipt, origin.restoreGeneration)
            ?: return false
        sessionMemoryCache.remove(origin.sessionId)
        if (io.zer0.muse.ui.speech.voiceConversationMatches(state.value, origin) && !state.value.isSwitchingSession &&
            origin.sessionId !in deletingChatSessions && _messages.value.none { it.id == stored.id }
        ) {
            _messages.update { existing -> existing + stored }
            messageController.rebuildConversationTree()
        }
        return true
    }

    /**
     * 仅移除通话回执的逐字稿，保留时长、摘要与已确认任务。
     * 与删除消息不同，这里只收回原话留存；写入前校验会话、写入代次与同消息版本。
     */
    internal suspend fun removeLiveCallTranscript(origin: VoiceConversationOrigin, messageId: Uuid): Boolean {
        val sessionId = origin.sessionId
        val state = _state.value
        if (!io.zer0.muse.ui.speech.voiceConversationMatches(state, origin) || state.isSwitchingSession ||
            ProcessWriteGate.restoring || sessionId in deletingChatSessions
        ) return false
        val source = _messages.value.firstOrNull { it.id == messageId } ?: return false
        val receipt = source.callReceipt ?: return false
        if (!receipt.hasRemovableTranscript()) return false
        val switchToken = switchGuard.currentToken()
        val generation = ProcessWriteGate.generation
        fun current() = isReplyArtifactContextCurrent(sessionId, switchToken, generation) &&
            !_state.value.isSwitchingSession && sessionId !in deletingChatSessions &&
            io.zer0.muse.ui.speech.voiceConversationMatches(_state.value, origin)
        return withContext(NonCancellable) {
            val stored = resultOf { sessionRepository.getMessageAsUiMessage(sessionId, messageId.toString()) }
                .onError { _, error -> Logger.w("ChatVM", "Could not read the call receipt before removing its transcript", error) }
                .getOrNull()
            if (!current() || !callReceiptRemovalVersionMatches(receipt, source.content, stored?.callReceipt, stored?.content.orEmpty())) {
                return@withContext false
            }
            val updatedReceipt = receipt.withoutTranscript()
            val updated = updatedReceipt.toHistoryMessage()
            val saved = resultOf {
                sessionRepository.removeCallTranscript(sessionId, origin.assistantId, source, generation)
            }.onError { _, error -> Logger.w("ChatVM", "Could not remove the call transcript", error) }.getOrNull() == true
            if (!saved) return@withContext false
            sessionMemoryCache.remove(sessionId)
            if (current()) {
                _messages.update { list -> list.map { if (it.id == messageId) it.copy(callReceipt = updatedReceipt, content = updated.content) else it } }
                messageController.rebuildConversationTree()
            }
            true
        }
    }

    /** 把通话已确认的任务存为卡片，复用卡片库幂等 id；完成或失败都给用户明确反馈。 */
    internal fun saveLiveCallOutputCard(origin: VoiceConversationOrigin, messageId: Uuid, output: CallOutput) {
        val sessionId = origin.sessionId
        val current = _state.value
        val content = output.toCardContent()
        if (!io.zer0.muse.ui.speech.voiceConversationMatches(current, origin) || current.isSwitchingSession ||
            sessionId in deletingChatSessions || content.isBlank() ||
            _messages.value.none { it.id == messageId && it.callReceipt != null }
        ) {
            MuseToast.show(appContext.getString(R.string.artifact_save_failed))
            return
        }
        viewModelScope.launch {
            val saved = resultOf {
                artifactRepository.upsert(
                    ArtifactEntity(
                        id = io.zer0.muse.ui.artifact.RichCardArtifacts.id(messageId.toString(), "markdown", content),
                        sessionId = sessionId,
                        messageId = messageId.toString(),
                        title = output.title.ifBlank { appContext.getString(R.string.call_receipt_saved_checklists) },
                        type = "rich_card",
                        content = content,
                        language = "markdown",
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }.onError { _, error -> Logger.w("ChatVM", "Could not save a confirmed call task as a card", error) }
            if (saved.isSuccess) {
                MuseToast.show(appContext.getString(R.string.artifact_saved_to_library))
            } else {
                MuseToast.show(appContext.getString(R.string.artifact_save_failed))
            }
        }
    }

    internal fun keepLiveCallInDraft(origin: VoiceConversationOrigin, messageId: Uuid, text: String): Boolean {
        val current = state.value
        if (!io.zer0.muse.ui.speech.voiceConversationMatches(current, origin) || current.isSwitchingSession ||
            origin.sessionId in deletingChatSessions || isComposerQueueChanging || text.isBlank() ||
            _messages.value.none { it.id == messageId && it.callReceipt != null }
        ) return false
        val updated = listOf(current.input, text).filter(String::isNotBlank).joinToString("\n\n")
        updateInput(updated)
        return true
    }

    /** v1.28: send 的内部实现(发消息 + 启动流式)。 */

    /**
     * v1.200: 尝试根据用户消息自动路由到更合适 Agent/团队。
     * 返回 true 表示已路由并填充 assistant 占位消息，调用方应跳过 launchStream。
     */
    private suspend fun maybeAutoRoute(text: String, assistantMessageId: Uuid, sessionId: String): Boolean {
        val config = settings.multiAgentConfigCache
        if (!config.enabled || !config.autoRoutingEnabled) return false
        val sourceState = _state.value
        if (effectiveChatSessionId(sourceState) != sessionId || sourceState.isSwitchingSession) return false
        val history = _messages.value.filterNot { it.id == assistantMessageId }
        val restoreGeneration = ProcessWriteGate.generation
        val sourceIds = history.mapTo(mutableSetOf()) { it.id.toString() }
        if (sessionRepository.getVisibleMessageIds(sessionId, sourceIds) != sourceIds) return false
        val currentId = sessionRepository.getAssistantId(sessionId)
        // v2.x: LLM 语义路由开关开启时走 routeWithLlm,否则走规则路由。
        // routeWithLlm 内部会在 chatService 未注入或异常时自动降级到规则路由。
        val route =
            if (config.llmRoutingEnabled) {
                agentRouter.routeWithLlm(text, excludeAssistantId = currentId)
            } else {
                agentRouter.route(text, excludeAssistantId = currentId)
            }
        val routing = settings.multiAgentConfigCache
        if (!routing.enabled || !routing.autoRoutingEnabled || ProcessWriteGate.restoring ||
            ProcessWriteGate.generation != restoreGeneration || effectiveChatSessionId(_state.value) != sessionId ||
            currentAssistantId() != currentId
        ) return false
        if (route.confidence < AgentRouter.AUTO_DELEGATION_MIN_CONFIDENCE || route.targetId.isNullOrBlank()) return false
        if (route.targetId == currentId) return false

        val targetType =
            when (route.targetType) {
                "team" -> DelegationContract.DelegationRequest.TargetType.TEAM
                else -> DelegationContract.DelegationRequest.TargetType.ASSISTANT
            }

        val request =
            DelegationContract.DelegationRequest(
            requestId = "auto-$assistantMessageId",
                task = text,
                targetType = targetType,
                targetId = route.targetId,
                parentSessionId = sessionId,
                callerAssistantId = currentId,
                requireApproval = routing.pausePolicy.pauseOnHighRisk,
                origin = io.zer0.muse.tools.DelegationOrigin(
                    surface = io.zer0.muse.tools.DelegationOrigin.Surface.CHAT,
                    sessionId = sessionId,
                    assistantId = currentId,
                    turnId = history.lastOrNull { it.role == MessageRole.USER }?.id?.toString()
                        ?: assistantMessageId.toString(),
                    anchorMessageId = assistantMessageId.toString(),
                    runId = "auto-$assistantMessageId",
                ),
                contextMessages =
                DelegationContextBuilder.build(
                    sessionMessages = history,
                    maxMessages = DelegationContextBuilder.DEFAULT_MAX_MESSAGES,
                    includeImages = false,
                ),
                timeoutSec = 120,
            )

        // v1.202: 流式呈现 — 先显示"正在委派给 ${name}..."让用户感知中间过程,
        // 而非阻塞调用结束后一次性出现结果。isStreaming=true 让 MessageBubble 显示流式光标。
        val routeTargetName = route.targetName ?: route.targetId
        val pendingText =
            appContext.getString(R.string.chat_auto_route_prefix, routeTargetName) +
                "\n\n" + resolveAuditStateString(R.string.chat_process_delegating, arrayOf(routeTargetName))
        updateAssistant(assistantMessageId, pendingText, "", null, null, null, true)

        val result = skillExecutor.delegateAgent(request, policy = routing.pausePolicy) {
            !ProcessWriteGate.restoring && ProcessWriteGate.generation == restoreGeneration &&
                settings.multiAgentConfigCache.enabled && settings.multiAgentConfigCache.autoRoutingEnabled &&
                sessionRepository.getAssistantId(sessionId) == currentId &&
                sessionRepository.getVisibleMessageIds(sessionId, sourceIds) == sourceIds
        }
        val output =
            buildString {
                appendLine(appContext.getString(R.string.chat_auto_route_prefix, route.targetName ?: route.targetId))
                appendLine()
                when {
                    result.success -> append(result.resultText)
                    result.hasSuccessfulMembers -> append(result.resultText)
                    else -> append(result.error ?: appContext.getString(R.string.skill_unknown_error))
                }
            }

        updateAssistant(assistantMessageId, output, "", null, null, null, false)
        _state.update { if (effectiveChatSessionId(it) == sessionId) it.copy(isStreaming = false) else it }
        // B-1: 会话已删除则跳过落盘,防止删后"复活"。
        if (!generationController.isSessionWritesSuppressed(sessionId) &&
            !ProcessWriteGate.restoring && ProcessWriteGate.generation == restoreGeneration
        ) {
            val finalReply = _messages.value.firstOrNull { it.id == assistantMessageId }
                ?.copy(content = output)
                ?: UIMessage(id = assistantMessageId, role = MessageRole.ASSISTANT, content = output)
            val card = UIMessage(
                role = MessageRole.ASSISTANT,
                content = "",
                parentMessageId = assistantMessageId.toString(),
                parentGroupId = assistantMessageId.toString(),
                toolCallInfo = io.zer0.ai.core.ToolCallInfo(
                    toolName = "delegate_agent",
                    arguments = "{}",
                    result = "",
                    isSuccess = result.success,
                    delegationMembers = if (targetType == DelegationContract.DelegationRequest.TargetType.TEAM) {
                        result.memberReceipts()
                    } else {
                        result.memberReceipts(text, routeTargetName, route.targetId)
                    },
                ),
            )
            resultOf {
                sessionRepository.saveAutoDelegationMessages(sessionId, finalReply, card, restoreGeneration)
            }.onError { _, error ->
                Logger.w("ChatViewModel", "保存自动委派回执失败", error)
            }.onSuccess {
                if (effectiveChatSessionId(_state.value) == sessionId && !_state.value.isSwitchingSession) {
                    updateMessages { messages -> messages + card }
                    messageController.rebuildConversationTree()
                }
            }
        }
        return true
    }

    private val composerOwner = Uuid.random().toString()
    private var composerDraftGeneration = 0L

    internal fun composerRecipient(): String? {
        val state = _state.value
        if (isComposerQueueChanging || state.isSwitchingSession || ProcessWriteGate.restoring || mirrored(state)) return null
        return "$composerOwner/${switchGuard.currentToken()}/$composerDraftGeneration/${ProcessWriteGate.generation}/" +
            "${state.isAgentMode}/${displayedSessionId(state).orEmpty()}/${state.currentAssistant?.id.orEmpty()}/" +
            _conversationTree.value.draftBranchId
    }

    internal fun ownsComposerDraft(source: ChatUiState, branchId: String): Boolean {
        val live = snapshot
        return !live.isSwitchingSession && !ProcessWriteGate.restoring && !mirrored(live) &&
            displayedSessionId(live) == displayedSessionId(source) &&
            live.isAgentMode == source.isAgentMode && live.currentAssistant?.id == source.currentAssistant?.id &&
            _conversationTree.value.draftBranchId == branchId
    }

    internal fun visualAttachmentRecipient(): String? = composerRecipient()?.takeUnless { _state.value.isStreaming }

    private fun visualAttachmentsStillImporting(): Boolean {
        if (!imageGenCoordinator.isImportingVisualAttachments(composerRecipient())) return false
        MuseToast.show(appContext.getString(R.string.chat_visual_attachments_reading))
        return true
    }

    internal fun prepareScheduledComposerDraft(): ScheduledComposerDraft? {
        val state = _state.value
        val sessionId = state.currentSessionId ?: return null
        val recipient = composerRecipient() ?: return null
        if (state.isAgentMode || state.isDrawMode || state.isStreaming || sessionId in deletingChatSessions) return null
        if (visualAttachmentsStillImporting()) return null
        if (state.input.isBlank() || state.pendingImages.isNotEmpty() || state.pendingDocuments.isNotEmpty() ||
            state.replyingTo != null || SlashCommand.isSlashCommand(state.input) ||
            io.zer0.muse.ui.plugin.shouldQueryPluginCommands(state.input)
        ) {
            MuseToast.show(appContext.getString(R.string.chat_schedule_message_text_only))
            return null
        }
        return ScheduledComposerDraft(sessionId, recipient, state.input)
    }

    internal suspend fun scheduleComposerDraft(
        manager: io.zer0.muse.data.schedule.PendingMessageManager,
        draft: ScheduledComposerDraft,
        sendAtMillis: Long,
    ): Boolean {
        if (composerRecipient() != draft.recipient || draft.sessionId in deletingChatSessions) return false
        val session = sessionRepository.getSessionById(draft.sessionId) ?: return false
        if (session.archived || session.deletedAt != null || session.externalA2aSession ||
            composerRecipient() != draft.recipient || draft.sessionId in deletingChatSessions
        ) return false
        manager.scheduleIfAvailable(draft.text.trim(), draft.sessionId, session.assistantId, sendAtMillis) {
            val current = sessionRepository.getSessionById(draft.sessionId)
            current != null && current.createdAt == session.createdAt && current.assistantId == session.assistantId &&
                current.deletedAt == null && !current.archived && !current.externalA2aSession
        } ?: return false
        val current = _state.value
        if (composerRecipient() == draft.recipient && current.input == draft.text &&
            current.pendingImages.isEmpty() && current.pendingDocuments.isEmpty() && current.replyingTo == null
        ) {
            composerDraftGeneration += 1
            _state.update { it.copy(input = "", hasDraft = false, inputHistoryIndex = null) }
            persistDraftDebounced("", immediate = true)
        }
        return true
    }

    internal suspend fun onScheduledMessageDelivered(pending: io.zer0.muse.data.schedule.PendingMessage) {
        sessionMemoryCache.remove(pending.sessionId)
        val token = switchGuard.currentToken()
        if (displayedSessionId() != pending.sessionId || _state.value.isSwitchingSession) return
        val message = sessionRepository.getMessageAsUiMessage(pending.deliveredMessageId.toString()) ?: return
        if (switchGuard.isStale(token) || displayedSessionId() != pending.sessionId || _state.value.isSwitchingSession) return
        updateMessages { existing ->
            if (existing.any { it.id == message.id }) existing else existing + message
        }
        messageController.rebuildConversationTree()
    }

    internal suspend fun cancelScheduledMessage(
        manager: io.zer0.muse.data.schedule.PendingMessageManager,
        pending: io.zer0.muse.data.schedule.PendingMessage,
    ): Boolean = manager.cancelMessage(pending.sessionId, pending.id) { entry ->
        sessionRepository.getMessageById(entry.deliveredMessageId.toString()) != null
    }

    internal suspend fun rescheduleMessage(
        manager: io.zer0.muse.data.schedule.PendingMessageManager,
        pending: io.zer0.muse.data.schedule.PendingMessage,
        sendAtMillis: Long,
    ): Boolean = manager.rescheduleMessage(pending.sessionId, pending.id, sendAtMillis) { entry ->
        sessionRepository.getMessageById(entry.deliveredMessageId.toString()) != null
    }

    internal fun beginImageAnnotation(source: String): (suspend (String) -> Boolean)? {
        val recipient = visualAttachmentRecipient() ?: return null
        if (source !in _state.value.pendingImages) return null
        return save@{ copy ->
            val current = _state.value
            if (visualAttachmentRecipient() != recipient || source !in current.pendingImages) return@save false
            val sessionId = displayedSessionId(current) ?: return@save false
            val draft = ChatInputDraft.capture(current, current.inputHistoryDraft ?: current.input)
            applyComposerQueueChange {
                storeAnnotationCopy(
                    current.pendingImages, copy,
                    save = { images ->
                        composerWriteSucceeded(enqueueComposerDraftWrite(sessionId, draft, images, immediate = true))
                    },
                    publish = { images ->
                        if (visualAttachmentRecipient() == recipient && displayedSessionId() == sessionId && _state.value.pendingImages == current.pendingImages) {
                            _state.update { it.copy(pendingImages = images) }
                            true
                        } else false
                    },
                )
            }
        }
    }

    internal fun applySystemVoiceDraft(expectedRecipient: String?, spoken: String) {
        val text = spoken.trim()
        if (expectedRecipient == null || text.isEmpty()) return
        _state.update { state ->
            if (composerRecipient() != expectedRecipient) state
            else state.copy(
                input = io.zer0.muse.ui.speech.SpeechInput.appendSegment(state.input, text),
                inputHistoryIndex = null,
            )
        }
        if (composerRecipient() == expectedRecipient) persistDraftDebounced(_state.value.input)
    }

    internal fun pickVisualAttachments(request: VisualAttachmentRequest, uris: List<Uri>, context: Context): Job {
        val sessionId = displayedSessionId()
        val app = context.applicationContext
        val isCurrent = { request.belongsTo(composerRecipient()) }
        return imageGenCoordinator.pickVisualAttachments(
            recipient = request.recipient,
            uris = uris,
            context = app,
            asOcr = request.asOcr,
            recipientStillCurrent = isCurrent,
            reportError = ::reportError,
            importVideo = { uri -> documentCoordinator.importAttachment(uri, app, ::reportError, sessionId, isCurrent) },
            onComposerChanged = { persistDraftDebounced(_state.value.input, immediate = true) },
        )
    }

    /** Phase 8.6: 移除指定索引的待发送图片。v1.105: 委托至 [ImageGenCoordinator]。 */
    fun removePendingImage(index: Int) {
        if (isComposerQueueChanging) return
        imageGenCoordinator.removePendingImage(index)
        persistDraftDebounced(_state.value.input, immediate = true)
    }

    internal fun movePendingImage(expected: List<String>, from: Int, to: Int): Boolean {
        if (composerRecipient() == null) return false
        val reordered = expected.movePendingImage(from, to) ?: return false
        val edited = _state.updateAndGet { state ->
            if (state.pendingImages == expected) state.copy(pendingImages = reordered) else state
        }
        if (edited.pendingImages !== reordered) return false
        persistDraftDebounced(edited.input, immediate = true)
        return true
    }

    /** 草稿提交与普通发送共享写入顺序，后续编辑必须等待当前提交完成。 */
    private fun generateImage(prompt: String, sessionId: String) {
        val owner = drawingOwner()?.takeIf { it.sessionId == sessionId } ?: return
        val submitted = snapshot
        fun current() = !snapshot.isSwitchingSession && drawingOwner() == owner && !ProcessWriteGate.restoring
        imageGenCoordinator.generateImage(
            prompt, owner, _conversationTree.value.continuationParentId, submitted.imageGenParams, drawingDefaults,
            isCurrent = ::current,
            submit = { user ->
                val submission = viewModelScope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                    val saved = resultOf {
                        draftWriteMutex.withLock {
                            val raw = sessionRepository.readComposerDraft(sessionId)
                            val draft = ChatInputDraft.decode(raw)
                            val expected = raw.takeIf { draft.branchId == null || draft.branchId == owner.branch }
                            sessionRepository.submitDrawing(sessionId, user, expected, owner.generation)
                        }
                    }.onError { _, cause -> Logger.w("ChatVM", "Could not submit drawing", cause) }.isSuccess
                    if (drawingOwner() == owner && !ProcessWriteGate.restoring) {
                        if (saved) {
                            sessionMemoryCache.remove(sessionId)
                            _messages.update { messages -> if (messages.any { it.id == user.id }) messages else messages + user }
                            messageController.rebuildConversationTree()
                        } else {
                            if (snapshot.input.isEmpty() && !snapshot.hasPendingComposerDraft()) {
                                _state.update { state ->
                                    val unchanged = state.imageGenParams == submitted.imageGenParams.copy(referenceImageUri = null)
                                    state.copy(
                                        input = submitted.input,
                                        replyingTo = submitted.replyingTo,
                                        replyQuoteOverride = submitted.replyQuoteOverride,
                                        imageGenParams = if (state.isDrawMode && unchanged) submitted.imageGenParams else state.imageGenParams,
                                    )
                                }
                            }
                            MuseToast.show(appContext.getString(R.string.common_save_failed))
                        }
                    }
                    saved
                }
                registerComposerSubmission(sessionId, submission)
                _state.update {
                    it.copy(
                        input = "", inputHistoryDraft = null, inputHistoryIndex = null, hasDraft = false,
                        replyingTo = null, replyQuoteOverride = null, errors = emptyList(),
                        imageGenParams = it.imageGenParams.copy(referenceImageUri = null),
                    )
                }
                submission.start()
                submission
            },
            rebuild = { messageController.rebuildConversationTree() },
            addError = ::addError,
            onPersisted = {
                // 切换可能正在读取旧页，提交界面后再作废离开会话时写回的缓存。
                sessionMemoryCache.remove(sessionId)
                if (snapshot.isSwitchingSession) {
                    _state.first { !it.isSwitchingSession }
                    sessionMemoryCache.remove(sessionId)
                }
            },
        )
    }

    internal fun pickDocument(request: VisualAttachmentRequest, uri: Uri) {
        documentCoordinator.pickDocument(
            uri,
            appContext,
            isRecipientCurrent = { request.belongsTo(visualAttachmentRecipient()) },
            reportError = ::reportError,
            onComposerChanged = { persistDraftDebounced(_state.value.input, immediate = true) },
        )
    }

    /** v1.136 T10: 移除待发送文档(用户在 InputBar 芯片上点击移除)。 */
    fun removePendingDocument(document: PendingDocument) {
        if (isComposerQueueChanging) return
        var removed = false
        _state.update { state ->
            removed = document in state.pendingDocuments
            state.withoutPendingDocument(document)
        }
        if (removed) persistDraftDebounced(_state.value.input, immediate = true)
    }

    /**
     * v1.0.47 P5-2: 把大段粘贴文本作为 txt 附件加入 [ChatUiState.pendingDocuments]。
     *
     * v2.6.13: 委托到 [ChatDocumentCoordinator.addPastedText] —— 粘贴的长文与上传的
     * 文件走同一条通道：原件落工作区，消息里只留一行引用，正文不再塞进本轮上下文。
     * 不清空输入框(保留用户已输入的其他内容)。
     */
    suspend fun addPastedTextAsDocument(text: String): Boolean {
        val recipient = visualAttachmentRecipient() ?: return false
        return documentCoordinator.addPastedText(
            text,
            appContext,
            isRecipientCurrent = { visualAttachmentRecipient() == recipient },
            onComposerChanged = { persistDraftDebounced(_state.value.input, immediate = true) },
        )
    }

    /**
     * P5-F / P6-B3: 翻译指定消息到目标语言。
     *
     * v1.0.30 gap4.9: prompt 构建策略与 [TranslateViewModel.buildTranslationPrompt] 统一,
     * 支持可选 style 参数(默认"通用"),并对结果统一调用 stripThinkTags 处理。
     *
     * @param targetLanguage 目标语言中文名(如"中文"/"English"/"日本語"),默认"中文"兼容旧调用
     * @param style 翻译风格(默认"通用",与 TranslateViewModel.TRANSLATION_STYLES 对齐)
     * 翻译结果挂到源消息的 translations 上(UI 以可展开块展示)。
     */
    fun translateMessage(messageId: Uuid, targetLanguage: String = "中文", style: String = "通用") {
        translationCoordinator.translate(messageId, targetLanguage, style)
    }

    internal fun openUserMessageEdit(message: UIMessage): UserMessageEditRequest? {
        val sessionId = displayedSessionId() ?: return null
        val state = _state.value
        if (message.role != MessageRole.USER || state.isStreaming || state.isSwitchingSession || ProcessWriteGate.restoring) return null
        return UserMessageEditRequest(message, sessionId, switchGuard.currentToken(), ProcessWriteGate.generation)
    }

    internal fun isUserMessageEditCurrent(request: UserMessageEditRequest): Boolean =
        !_state.value.isSwitchingSession && isReplyArtifactContextCurrent(request.sessionId, request.switchToken, request.storageGeneration)

    internal suspend fun applyUserEdit(request: UserMessageEditRequest, draft: String): Boolean {
        if (VerificationPrivacy.refuseInput(draft)) return false
        val sessionId = request.sessionId
        if (!isUserMessageEditCurrent(request) || _state.value.isStreaming || sessionId in chatGenerationManager.activeGenerations.value) {
            return false
        }
        val content = request.editedContent(draft) ?: return false
        val tree = _conversationTree.value
        val edit = tree.editUserMessage(request.source.id, content) ?: return false
        val streamSerial = generationState.streamGenerationSerial
        _state.update { it.copy(isStreaming = true, isWaitingFirstToken = true) }
        return withContext(NonCancellable) {
            val saved = resultOf {
                sessionRepository.saveEditedQuestion(sessionId, request.source, edit, request.storageGeneration)
            }.onError { _, error -> Logger.w("ChatVM", "Could not save the edited question", error) }.getOrNull() == true
            if (!isUserMessageEditCurrent(request) || generationState.streamGenerationSerial != streamSerial) return@withContext saved
            if (!saved || _conversationTree.value != tree) {
                _state.update { it.copy(isStreaming = false, isWaitingFirstToken = false) }
                if (saved) refreshDisplayedSessionFromDatabase()
                return@withContext saved
            }
            val display = edit.tree.displayMessages
            val placeholder = edit.newAssistantPlaceholder
            if (!switchBranchComposer(sessionId, tree, edit.tree)) {
                if (isUserMessageEditCurrent(request)) {
                    _state.update { it.copy(isStreaming = false, isWaitingFirstToken = false) }
                    refreshDisplayedSessionFromDatabase()
                }
                return@withContext true
            }
            _conversationTree.value = edit.tree
            _messages.value = display
            _state.update { it.copy(errors = emptyList()) }
            messageController.persistTreeSelection(edit.tree)
            sessionMemoryCache.remove(sessionId)
            generationController.launchStream(
                placeholder.id,
                sessionId,
                isNewBranch = true,
                questionEditHistory = display.takeWhile { it.id != placeholder.id },
            )
            true
        }
    }

    internal fun retryChatError(errorId: String) {
        val state = snapshot
        val target = state.errors.firstOrNull { it.id == errorId }
            ?.availableRetry(state, _conversationTree.value.lastDisplayedQuestion?.id) ?: return
        if (target.sessionId in deletingChatSessions) return
        val replyId = target.editedReplyId
        when {
            replyId != null -> retryEditedQuestion(target.sessionId, target.questionId, replyId, errorId)
            target.pendingSendId != null -> viewModelScope.launch {
                generationController.requeueOutboxForSession(target.sessionId, retryErrorId = errorId)
            }
            else -> generationController.regenerateLastAssistant(target.sessionId, target.questionId, target)
        }
    }

    private fun retryEditedQuestion(sessionId: String, questionId: Uuid, replyId: Uuid, errorId: String) {
        val switchToken = switchGuard.currentToken()
        val storageGeneration = ProcessWriteGate.generation
        fun canRetry(): Boolean {
            val state = _state.value
            return state.errors.any { it.id == errorId } && sessionId !in deletingChatSessions &&
                state.streamState.failedEditedQuestionId == questionId && !state.isStreaming &&
                !state.isSwitchingSession && isReplyArtifactContextCurrent(sessionId, switchToken, storageGeneration) &&
                sessionId !in chatGenerationManager.activeGenerations.value
        }
        if (!canRetry()) return
        viewModelScope.launch {
            val pending = resultOf { sessionRepository.getPendingEditedQuestion(sessionId) }
                .onError { _, error -> Logger.w("ChatVM", "Could not load the edited question", error) }
                .getOrNull()?.takeIf {
                    it.userMessageId == questionId.toString() && it.assistantMessageId == replyId.toString()
                } ?: return@launch
            val original = _conversationTree.value
            val tree = if (original.userNodes.any { node -> node.variants.any { it.message.id == questionId } }) {
                original
            } else {
                val messages = resultOf { sessionRepository.getAllMessagesForWarmup(sessionId) }
                    .onError { _, error -> Logger.w("ChatVM", "Could not load the edited question history", error) }
                    .getOrNull() ?: return@launch
                ConversationTree.build(messages, original)
            }
            if (!canRetry()) return@launch
            val question = tree.userNodes.firstOrNull { node -> node.variants.any { it.message.id == questionId } } ?: return@launch
            val index = question.variants.indexOfFirst { it.message.id == questionId }
            val selected = tree.selectUserVariant(question.userId, index)
            val reply = selected.selectedUserNode?.currentVariant?.assistantNodes
                ?.firstNotNullOfOrNull { node -> node.variants.firstOrNull { it.id.toString() == pending.assistantMessageId } }
                ?: return@launch
            val display = selected.displayMessages
            if (display.none { it.id == reply.id }) return@launch
            if (!switchBranchComposer(sessionId, original, selected) || !canRetry()) return@launch
            _conversationTree.value = selected
            _messages.value = display
            _state.update { it.copy(isStreaming = true, isWaitingFirstToken = true, errors = emptyList()) }
            sessionMemoryCache.remove(sessionId)
            generationController.launchStream(
                reply.id,
                sessionId,
                isNewBranch = true,
                questionEditHistory = display.takeWhile { it.id != reply.id },
            )
        }
    }

    internal fun openAssistantMessageEdit(message: UIMessage): AssistantMessageEditRequest? {
        val sessionId = displayedSessionId() ?: return null
        val state = _state.value
        if (!canEditAssistantReply(message) || state.isStreaming || state.isSwitchingSession || ProcessWriteGate.restoring) return null
        return AssistantMessageEditRequest(message, sessionId, switchGuard.currentToken(), ProcessWriteGate.generation)
    }

    internal fun isAssistantMessageEditCurrent(request: AssistantMessageEditRequest): Boolean =
        !_state.value.isSwitchingSession && isReplyArtifactContextCurrent(request.sessionId, request.switchToken, request.storageGeneration)

    internal suspend fun applyAssistantEdit(request: AssistantMessageEditRequest, draft: String): Boolean {
        if (VerificationPrivacy.refuseInput(draft)) return false
        val sessionId = request.sessionId
        if (!isAssistantMessageEditCurrent(request) || _state.value.isStreaming || sessionId in chatGenerationManager.activeGenerations.value) {
            return false
        }
        val content = request.editedContent(draft) ?: return false
        val tree = _conversationTree.value
        val edit = tree.editAssistantMessage(request.source.id, content) ?: return false
        val message = edit.newMessage ?: return false
        val updatePreview = tree.displayMessages.lastOrNull()?.id == request.source.id
        return withContext(NonCancellable) {
            val saved = resultOf {
                sessionRepository.saveEditedAssistantReply(sessionId, request.source, message, request.storageGeneration, updatePreview)
            }.onError { _, error -> Logger.w("ChatVM", "Could not save the edited reply", error) }.getOrNull() == true
            if (!saved) return@withContext false
            sessionMemoryCache.remove(sessionId)
            if (isAssistantMessageEditCurrent(request)) {
                if (_conversationTree.value == tree && !_state.value.isStreaming && switchBranchComposer(sessionId, tree, edit.tree)) {
                    _conversationTree.value = edit.tree
                    _messages.value = edit.tree.displayMessages
                    messageController.persistTreeSelection(edit.tree)
                } else if (!_state.value.isStreaming) {
                    refreshDisplayedSessionFromDatabase()
                }
            }
            true
        }
    }

    fun continueGeneration(sessionId: String, expectedAssistantId: Uuid) {
        val state = _state.value
        if (state.isSwitchingSession || ProcessWriteGate.restoring || effectiveGenerationSessionId(state) != sessionId ||
            sessionId in deletingChatSessions
        ) return
        val history = messages.value
        val last = latestActionableAssistantReply(history, state.chatPreferences)?.takeIf { it.id == expectedAssistantId } ?: return
        if (!canContinueGeneration(state.isStreaming, last)) return
        val questionId = history.lastOrNull { it.role == MessageRole.USER }?.id?.toString()
        if (state.streamState.toolRecovery.any { it.blocksReplyAction(last.id.toString(), questionId) }) return
        generationController.continueGeneration(expectedAssistantId)
    }
    /**
     * 重生成最后一条 assistant 回复: 保留旧回复作为分支,创建新分支并重新请求。
     * 仅当最后一条是 assistant 且非流式时可用。
     */

    /**
     * 重生成当前用户变体下的最后一条 assistant 回复（P0 对话树）。
     * 保留旧回复为助手变体,在当前用户变体下新建助手变体并重新请求。
     */
    fun regenerateLastAssistant(sessionId: String, expectedMessageId: Uuid) {
        val latest = messages.value.lastOrNull { it.id == expectedMessageId }
        if (latest != null && MessageMarkers.restartInterruption(latest.reasoningReceiptJson) != null) return
        if (sessionId !in deletingChatSessions) generationController.regenerateLastAssistant(sessionId, expectedMessageId)
    }

    internal fun stepMessageVersion(sessionId: String, messageId: Uuid, direction: Int) {
        if (ProcessWriteGate.restoring || sessionId in deletingChatSessions || sessionId in chatGenerationManager.activeGenerations.value) return
        val previous = _conversationTree.value
        messageController.stepMessageVersion(sessionId, messageId, direction) { selected ->
            viewModelScope.launch {
                if (switchBranchComposer(sessionId, previous, selected)) {
                    messageController.publishTreeSelection(selected)
                    _state.update { state -> state.copy(errors = state.errors.filterNot { it.retryTarget != null }) }
                }
            }
        }
    }

    internal suspend fun selectReplyVersion(sessionId: String, anchorId: Uuid, targetId: Uuid): Boolean {
        val state = snapshot
        val token = switchGuard.currentToken()
        val generation = ProcessWriteGate.generation
        val before = _conversationTree.value
        fun canSwitch() =
            isReplyArtifactContextCurrent(sessionId, token, generation) &&
                !snapshot.isSwitchingSession && !snapshot.isStreaming && !snapshot.selectionMode &&
                sessionId !in deletingChatSessions && sessionId !in chatGenerationManager.activeGenerations.value &&
                _conversationTree.value == before
        if (state.isAgentMode || !canSwitch() || messages.value.none { it.id == anchorId }) return false
        val comparison = before.replyVersionsFor(anchorId) ?: return false
        if (comparison.replies.none { it.id == targetId }) return false
        if (targetId == comparison.selectedId) return true
        if (!sessionRepository.messageExistsInSession(sessionId, targetId.toString()) || !canSwitch()) return false
        val selected = before.selectMessageVersion(targetId) ?: return false
        if (selected.displayMessages.none { it.id == targetId } || !switchBranchComposer(sessionId, before, selected)) return false
        if (!canSwitch()) return false
        messageController.publishTreeSelection(selected)
        _state.update { it.copy(errors = it.errors.filterNot { error -> error.retryTarget != null }) }
        return true
    }

    private suspend fun switchBranchComposer(sessionId: String, before: ConversationTree, after: ConversationTree): Boolean {
        if (displayedSessionId() != sessionId || ProcessWriteGate.restoring) return false
        if (before.draftBranchId == after.draftBranchId) return _conversationTree.value == before
        val store = treeSnapshotStore ?: return false
        val token = switchGuard.currentToken()
        val generation = ProcessWriteGate.generation
        val source = _state.value
        val draft = ChatInputDraft.capture(source).copy(branchId = before.draftBranchId)
        if (draft.refusesSubmission()) {
            MuseToast.show(VerificationPrivacy.USER_ONLY)
            return false
        }
        fun stillCurrent() = isReplyArtifactContextCurrent(sessionId, token, generation) && _conversationTree.value == before &&
            ChatInputDraft.capture(_state.value) == draft.copy(branchId = null) && _state.value.pendingImages == source.pendingImages
        if (!stillCurrent()) return false
        composerSubmissions[sessionId]?.join()
        draftWrites[sessionId]?.join()
        val restored = draftWriteMutex.withLock {
            if (!stillCurrent()) return@withLock null
            resultOf {
                val refs = sessionRepository.persistQueueImages(sessionId, source.pendingImages)
                val outgoing = draft.copy(imageRefs = refs).withRevision()
                val next = ChatInputDraft.decode(store.readBranchDraft(sessionId, after.draftBranchId))
                if (next.refusesSubmission()) {
                    MuseToast.show(VerificationPrivacy.USER_ONLY)
                    return@resultOf null
                }
                val visible = after.displayMessages.mapTo(HashSet()) { it.id }
                val safeDraft = next.forBranch(after.draftBranchId, visible)
                val images = sessionRepository.readDraftImages(safeDraft.imageRefs)
                if (!stillCurrent()) return@resultOf null
                store.writeBranchDraft(sessionId, before.draftBranchId, outgoing.encode())
                if (!stillCurrent()) return@resultOf null
                sessionRepository.saveInputDraft(sessionId, safeDraft.encode())
                safeDraft to images
            }.onError { _, error -> Logger.w("ChatVM", "Could not switch composer branch", error) }.getOrNull()
        } ?: return false
        if (!stillCurrent()) return false
        val (incoming, images) = restored
        composerDraftGeneration += 1
        sessionMemoryCache.remove(sessionId)
        io.zer0.muse.transformer.CompressionSummaryStore.clear(sessionId)
        _state.update {
            it.copy(
                isDrawMode = false,
                imageGenParams = drawingParams(),
                input = incoming.text,
                hasDraft = incoming.hasContent,
                pendingDocuments = incoming.documents,
                pendingImages = images,
                replyingTo = incoming.reply?.toSourceMessage(),
                replyQuoteOverride = incoming.reply?.customText,
                inputHistoryDraft = null,
                inputHistoryIndex = null,
            )
        }
        return true
    }

    /**
     * 审批工具调用:用户批准待审批的工具调用。
     */
    fun approveToolCall(toolCallId: String) = toolController.approveToolCall(toolCallId)

    /**
     * F-37: 批准工具调用并注入由调用方(如 Host 网关)提供的任意参数覆盖映射。
     * 用于 web 审批 answered:用户在网页填写参数后,覆盖值透传于此并经
     * [io.zer0.muse.tools.ToolApprovalState.Approved.argOverrides] 合并进工具参数。
     */
    fun approveToolCallWithOverrides(toolCallId: String, argOverrides: Map<String, String>) =
        toolController.approveToolCallWithOverrides(toolCallId, argOverrides)

    /**
     * v1.x: 设置待审批工具调用的参考图覆盖值。
     *
     * 由 ToolApprovalCard 中的"选择图片"按钮触发:用户从相册选择图片后,
     * UI 把图片转为 data URI 传到这里存入 [PendingToolApproval.referenceImageOverride],
     * 批准时由 [approveToolCall] 注入 argOverrides。
     *
     * @param dataUri 形如 "data:image/jpeg;base64,...";传 null 清除已选图片
     */
    fun setToolApprovalReferenceImage(toolCallId: String, dataUri: String?) =
        toolController.setToolApprovalReferenceImage(toolCallId, dataUri)

    /**
     * 更新待审批工具调用的"始终允许"勾选状态。
     */
    fun setToolApprovalAlwaysAllow(toolCallId: String, alwaysAllow: Boolean) =
        toolController.setToolApprovalAlwaysAllow(toolCallId, alwaysAllow)

    /**
     * v1.0.16: 更新待审批工具调用的"本次开启期间批准全部"勾选状态。
     * F-AUDIT: 此前只写 PendingToolApproval.appRunAllowAll(无人读取),按钮形同虚设;
     * 现在同时写 appRunAllowAllTools,让 resolve() 真正读到"本次运行全部放行"。
     */
    fun setToolApprovalAppRunAllowAll(toolCallId: String, allowAll: Boolean) =
        toolController.setToolApprovalAppRunAllowAll(toolCallId, allowAll)

    /**
     * 拒绝工具调用:用户拒绝待审批的工具调用。
     */
    fun denyToolCall(toolCallId: String, reason: String) = toolController.denyToolCall(toolCallId, reason)

    /**
     * P3: 设置当前会话的工具权限模式。
     */
    fun setSessionPermissionMode(mode: SessionPermissionMode) = toolController.setSessionPermissionMode(mode)

    private suspend fun persistDeferredCompletion(sessionId: String, task: DeferredResultStore.DeferredTask) {
        val generation = ProcessWriteGate.generation
        if (ProcessWriteGate.restoring) return
        if (sessionId != task.parentSessionId || sessionId.isBlank()) return
        if (!withContext(Dispatchers.IO) { deferredResultStore.prepareDelivery(task.taskId, sessionId) }) return
        val terminal = task.terminal
        val space = if (terminal != null) settings.currentSpaceIdFlow.first() else ""
        fun terminalCurrent() = terminal == null || (
            terminal.owns(task, sessionId, _state.value.currentAssistant?.id, space) &&
                displayedSessionId() == sessionId && !_state.value.isSwitchingSession &&
                !_state.value.isStreaming && sessionId !in chatGenerationManager.activeGenerations.value &&
                messages.value.any { it.id.toString() == task.origin?.anchorMessageId }
            )
        fun canDeliver() = !ProcessWriteGate.restoring && generation == ProcessWriteGate.generation &&
            terminalCurrent() && deferredResultStore.shouldWakeSession(task.taskId)
        suspend fun acknowledge() = withContext(Dispatchers.IO) {
            if (canDeliver()) deferredResultStore.markDeliveredOnce(task.taskId, sessionId, requireActiveWaiter = true)
        }
        val receiptId = task.receiptMessageId
        val origin = task.origin
        if (origin != null && origin.sessionId != sessionId) return
        val existing = sessionRepository.deferredReceipt(sessionId, receiptId, origin, generation) ?: return
        if (!canDeliver()) return
        if (existing.removed) {
            acknowledge()
            return
        }
        val existingOwner = existing.owner
        val prefix = task.label?.let { "[$it] " }.orEmpty()
        val content = if (terminal != null) {
            if (settings.currentSpaceIdFlow.first() != space || !canDeliver()) return
            when (terminal.outcome) {
                io.zer0.muse.terminal.TerminalJobOutcome.EXITED_OK ->
                    resolveAuditStateString(R.string.terminal_wait_zero, emptyArray())
                io.zer0.muse.terminal.TerminalJobOutcome.EXITED_NONZERO ->
                    resolveAuditStateString(R.string.ux91_wake_terminal_failed, arrayOf(checkNotNull(terminal.exitCode)))
                io.zer0.muse.terminal.TerminalJobOutcome.STOPPED_BY_USER ->
                    resolveAuditStateString(R.string.terminal_wait_stopped, emptyArray())
                io.zer0.muse.terminal.TerminalJobOutcome.RESULT_UNKNOWN_LOST, null ->
                    resolveAuditStateString(R.string.terminal_wait_unknown, emptyArray())
            }
        } else if (task.status == DeferredResultStore.TaskStatus.RESOLVED) {
            prefix + resolveAuditStateString(R.string.code_more_subagent_completed, arrayOf(task.result.orEmpty()))
        } else {
            prefix + resolveAuditStateString(R.string.code_more_subagent_failed, arrayOf(task.error.orEmpty()))
        }
        val message = UIMessage(id = Uuid.parse(receiptId), role = MessageRole.ASSISTANT, content = content)
        if (origin != null) {
            val anchored = message.asDelegationReceipt(origin.anchorMessageId)
            if (!sessionRepository.appendAnchoredDelegationReceipt(anchored, origin, generation, ::canDeliver)) return
            if (canDeliver()) {
                if (existingOwner == null && displayedSessionId() == sessionId && !_state.value.isSwitchingSession) {
                    _conversationTree.update { previous ->
                        if (previous.allFlatMessages.any { it.id == anchored.id }) return@update previous
                        ConversationTree.build(previous.allFlatMessages + anchored, previous)
                    }
                    updateMessages { messages ->
                        if (messages.any { it.id == anchored.id }) return@updateMessages messages
                        val index = messages.indexOfFirst { it.id.toString() == origin.anchorMessageId }
                        if (index < 0) messages else messages.toMutableList().apply { add(index + 1, anchored) }
                    }
                }
                acknowledge()
            }
            return
        }
        commitDeferredReceipt(
            sessionId = sessionId,
            unowned = false,
            existingOwner = existingOwner,
            commit = {
                if (!canDeliver()) {
                    false
                } else {
                    sessionRepository.appendMessageWithTransaction(sessionId, message) {
                        check(canDeliver())
                    } == receiptId
                }
            },
            acknowledge = {
                if (canDeliver()) {
                    if (existingOwner == null && displayedSessionId() == sessionId && !_state.value.isSwitchingSession) {
                        updateMessages { messages -> if (messages.any { it.id == message.id }) messages else messages + message }
                    }
                    acknowledge()
                }
            },
        )
    }

    /**
     * v1.x: 获取当前用于工具审批的会话 id(Agent 模式取 agentSessionId,否则取 currentSessionId)。
     *
     * 用于会话级临时允许缓存的键,与 [setSessionPermissionMode] 的会话判定逻辑保持一致。
     */
    private fun currentSessionIdForApproval(): String? {
        return effectiveChatSessionId(_state.value)
    }

    /**
     * v1.x: 持久化单工具策略(由审批卡片"始终允许"按钮触发)。
     *
     * 与本次批准解耦:按钮点击时先持久化策略,再走 onApprove 处理本次调用。
     */
    fun persistToolPolicy(toolCallId: String, policy: ToolApprovalPolicy) = toolController.persistToolPolicy(toolCallId, policy)

    /**
     * v1.x: 把工具加入当前会话的临时允许集合(本会话不再问)。
     *
     * 由 ToolApprovalCard 中的"本会话允许"按钮触发:
     *  1. 把工具名加入 [SessionPermissionStore] 的会话级缓存(仅内存,不持久化)
     *  2. 后续本会话内该工具调用直接 Auto 执行,不再弹审批卡片
     *  3. 切换会话/新建会话时由 [switchSession] / [createNewSession] 清理旧会话缓存
     *
     * 注意:本方法仅更新缓存,不处理当前待审批项 —— 当前调用仍由 [approveToolCall]
     * 通过 onApprove 回调处理(与"始终允许"按钮的模式一致:onPersistPolicy + onApprove)。
     *
     * @param toolCallId 待审批工具调用 id
     */
    fun allowToolForSession(toolCallId: String) = toolController.allowToolForSession(toolCallId)

    fun dismissResolvedToolApproval(sessionId: String?, requestId: String) =
        toolController.dismissResolvedToolApproval(sessionId, requestId)

    /**
     * CHAT-08: 审批超时是否暂停(用户折叠阅读「N 项待审批」期间为 true)。
     * 暂停时 [requestToolApprovalForSession] 的 30s 倒计时冻结,避免审批在用户阅读时被自动拒绝。
     */
    @Volatile
    private var approvalTimeoutPaused = false

    /**
     * CHAT-08: 由 UI 调用 — 折叠审批卡阅读期间暂停/恢复审批超时。
     */
    fun setApprovalTimeoutPaused(paused: Boolean) {
        approvalTimeoutPaused = paused
    }

    private fun cancelPendingApprovalsForSession(sessionId: String?) {
        _state.value.taskCards.values.filter { sessionId == null || it.retryOrigin?.sessionId == sessionId }
            .forEach { taskCardCoordinator.cancelRetry(it.id) }
        synchronized(toolApprovalResults) {
            val ids = toolApprovalSessions.filterValues { sessionId.isNullOrBlank() || it == sessionId }.keys
            _state.update { state ->
                state.copy(pendingToolApprovals = state.pendingToolApprovals.filterNot { it.requestId in ids })
            }
            ids.forEach { id ->
                pendingToolApprovalRecords.remove(id)
                toolApprovalSessions.remove(id)
                toolApprovalResults.remove(id)?.complete(
                    ToolApprovalState.Denied("Generation stopped", source = DenySource.CANCELLED),
                )
            }
        }
    }

    private fun restorePendingApprovalsForSession(sessionId: String, focus: String? = null) {
        _state.update { state ->
            if (displayedSessionId(state) != sessionId) return@update state
            val records = pendingToolApprovalRecords.values.mapNotNull { record ->
                val id = record.requestId
                if (toolApprovalSessions[id] != sessionId || toolApprovalResults[id]?.isActive != true) return@mapNotNull null
                val current = state.pendingToolApprovals.firstOrNull { it.requestId == id } ?: record
                if (focus != null) current.copy(focusFromNotification = id == focus) else current
            }.sortedByDescending { it.focusFromNotification }
            state.copy(pendingToolApprovals = records)
        }
    }

    /**
     * 请求用户审批工具调用,挂起直到用户做出决定。
     *
     * P3: 综合三要素决定审批状态:
     *  - 单工具持久化策略([ToolConfigStore])
     *  - 当前会话权限模式([SessionPermissionMode])
     *  - 工具自身风险等级([ToolRiskLevel])
     * 最终由 [ToolPermissionResolver] 统一解析。
     */
    override suspend fun requestToolApproval(
        toolName: String,
        toolCallId: String,
        argsPreview: String,
        args: Map<String, Any?>,
    ): ToolApprovalState {
        val sessionId =
            currentSessionIdForApproval()
                ?: return ToolApprovalState.Denied("No active chat session", source = DenySource.SYSTEM)
        val pluginApproval = kotlin.coroutines.coroutineContext[io.zer0.muse.data.plugin.ToolPkgToolApproval] != null
        val origin = kotlin.coroutines.coroutineContext[io.zer0.muse.data.plugin.PluginSessionContext]
        if (pluginApproval && origin?.sessionId != sessionId) {
            return ToolApprovalState.Denied("Plugin tool approval belongs to another chat", source = DenySource.POLICY)
        }
        val scope = approvalScopeForSession(sessionId, toolName, args)
            ?: return ToolApprovalState.Denied(appContext.getString(R.string.chat_approval_target_unconfirmed), source = DenySource.POLICY)
        val approval = requestScopedToolApproval(
            scope = scope,
            toolName = toolName,
            toolCallId = toolCallId,
            argsPreview = argsPreview,
            args = args,
            confirmRetry = pluginApproval,
        )
        return if (pluginApproval && currentSessionIdForApproval() != sessionId) {
            ToolApprovalState.Denied("Plugin tool approval belongs to another chat", source = DenySource.POLICY)
        } else approval
    }

    override suspend fun requestToolApproval(
        toolName: String,
        toolCallId: String,
        argsPreview: String,
        args: Map<String, Any?>,
        scope: ToolApprovalScope,
    ): ToolApprovalState = requestScopedToolApproval(
        scope = scope,
        toolName = toolName,
        toolCallId = toolCallId,
        argsPreview = argsPreview,
        args = args,
        confirmRetry = kotlin.coroutines.coroutineContext[io.zer0.muse.data.plugin.ToolPkgToolApproval] != null,
    )

    override suspend fun isToolApprovalScopeCurrent(
        toolName: String,
        toolCallId: String,
        scope: ToolApprovalScope,
    ): Boolean {
        val sessionId = currentSessionIdForApproval() ?: return false
        if (scope.sessionId != sessionId || scope.assistantId != currentAssistantId()) return false
        val origin = kotlin.coroutines.coroutineContext[io.zer0.muse.data.plugin.PluginSessionContext]
        if (origin != null) {
            if (origin.sessionId != scope.sessionId) return false
            val originAssistant = origin.assistantId ?: origin.execution?.assistantId
            if (!originAssistant.isNullOrBlank() && originAssistant != scope.assistantId) return false
        }
        val pendingArgs = pendingApprovalArgs(scope.sessionId, toolCallId)
        return if (pendingArgs == null) {
            toolApprovalCoordinator.approvalScopeIdentityCurrent(scope, toolName)
        } else {
            toolApprovalCoordinator.approvalScopeCurrent(scope, toolName, pendingArgs)
        }
    }

    private suspend fun requestScopedToolApproval(
        scope: ToolApprovalScope,
        toolName: String,
        toolCallId: String,
        argsPreview: String,
        args: Map<String, Any?>,
        allowAutonomous: Boolean = false,
        confirmRetry: Boolean = false,
        onWaitingForUser: suspend () -> Unit = {},
    ): ToolApprovalState {
        val sessionId = currentSessionIdForApproval()
            ?: return ToolApprovalState.Denied("No active chat session", source = DenySource.SYSTEM)
        if (scope.sessionId != sessionId) {
            return ToolApprovalState.Denied("The conversation changed", source = DenySource.POLICY)
        }
        val pluginApproval = kotlin.coroutines.coroutineContext[io.zer0.muse.data.plugin.ToolPkgToolApproval] != null
        val origin = kotlin.coroutines.coroutineContext[io.zer0.muse.data.plugin.PluginSessionContext]
        if (pluginApproval && origin?.sessionId != sessionId) {
            return ToolApprovalState.Denied("Plugin tool approval belongs to another chat", source = DenySource.POLICY)
        }
        if (origin != null) {
            if (origin.sessionId != scope.sessionId) {
                return ToolApprovalState.Denied("Plugin tool approval belongs to another chat", source = DenySource.POLICY)
            }
            val originAssistant = origin.assistantId ?: origin.execution?.assistantId
            if (!originAssistant.isNullOrBlank() && originAssistant != scope.assistantId) {
                return ToolApprovalState.Denied("Plugin tool approval belongs to another assistant", source = DenySource.POLICY)
            }
        }
        return toolApprovalCoordinator.requestToolApprovalForScope(
            scope = scope,
            toolName = toolName,
            toolCallId = toolCallId,
            argsPreview = argsPreview,
            args = args,
            allowAutonomous = allowAutonomous,
            confirmRetry = confirmRetry || pluginApproval,
            onWaitingForUser = onWaitingForUser,
        )
    }

    private suspend fun approvalScopeForSession(
        sessionId: String,
        toolName: String,
        args: Map<String, Any?>,
    ): ToolApprovalScope? {
        val session = sessionRepository.getSessionById(sessionId)
        if (session?.deletedAt != null || session?.archived == true ||
            session?.isMiniPhone == true || session?.externalA2aSession == true
        ) {
            return null
        }
        val assistantId = session?.assistantId?.takeIf(String::isNotBlank)
            ?: currentAssistantId().takeIf { currentSessionIdForApproval() == sessionId }
            ?: return null
        return ToolApprovalScopeFactory.create(assistantId, sessionId, toolName, args)
    }

    private suspend fun pendingApprovalArgs(sessionId: String, toolCallId: String): Map<String, Any?>? {
        val pending = synchronized(toolApprovalResults) {
            pendingToolApprovalRecords.values.firstOrNull {
                it.sessionId == sessionId && it.toolCallId == toolCallId
            }
        }
        if (pending != null) return pending.argumentsFull
        val stored = PendingToolCallStore.getForChat(sessionId).firstOrNull { it.toolCallId == toolCallId }
            ?: return null
        return parseToolArgs(stored.arguments)
    }

    /**
     * v2.x 重构 S4: 工具审批已提取到 [io.zer0.muse.ui.chat.ChatToolApprovalCoordinator]。
     * 原实现(4218-4331)原样搬入新类,此处保留委托 —— 纯抽取,行为不变。
     */
    private suspend fun requestToolApprovalForSession(
        sessionId: String,
        toolName: String,
        toolCallId: String,
        argsPreview: String,
        args: Map<String, Any?>,
        allowAutonomous: Boolean = false,
        onWaitingForUser: suspend () -> Unit = {},
        confirmRetry: Boolean = false,
    ): ToolApprovalState {
        val scope = approvalScopeForSession(sessionId, toolName, args)
            ?: return ToolApprovalState.Denied(appContext.getString(R.string.chat_approval_target_unconfirmed), source = DenySource.POLICY)
        return requestScopedToolApproval(
            scope = scope,
            toolName = toolName,
            toolCallId = toolCallId,
            argsPreview = argsPreview,
            args = args,
            allowAutonomous = allowAutonomous,
            confirmRetry = confirmRetry,
            onWaitingForUser = onWaitingForUser,
        )
    }

    /**
     * v0.29 P0-3: 导出当前会话为 Markdown 文本(用于分享/导出)。
     *
     * v1.105: 委托至 [ChatExportCoordinator.exportSessionAsMarkdown]。
     */
    suspend fun exportSessionAsMarkdown(): String {
        return exportCoordinator.exportSessionAsMarkdown()
    }

    /** 功能4: 导出当前会话为 JSON。 */
    suspend fun exportSessionAsJson(): String {
        return exportCoordinator.exportSessionAsJson()
    }

    /** 功能4: 导出当前会话为纯文本。 */
    suspend fun exportSessionAsPlainText(): String {
        return exportCoordinator.exportSessionAsPlainText()
    }

    /** 功能4: 统一导出入口。 */
    suspend fun exportSession(format: io.zer0.muse.ui.chat.ExportFormat): Pair<String, String> {
        return exportCoordinator.exportSession(format)
    }

    /**
     * 导出当前会话为单文件 HTML(内联 CSS + base64 图片 + highlight.js CDN)。
     *
     * 委托至 [ChatExportCoordinator.exportSessionAsHtml]。
     */
    suspend fun exportSessionAsHtml(): String {
        return exportCoordinator.exportSessionAsHtml()
    }

    /**
     * 导出当前会话为 PDF 文件(Android 原生 PdfDocument,A4 分页)。
     *
     * 委托至 [ChatExportCoordinator.exportSessionAsPdf]。
     * 返回的文件位于 cacheDir/export/,通过 FileProvider 暴露给分享 Intent。
     *
     * @param context Android Context(用于读取 cacheDir)
     */
    suspend fun exportSessionAsPdf(context: android.content.Context): java.io.File {
        return exportCoordinator.exportSessionAsPdf(context)
    }

    internal fun captureSessionExport(): ChatSessionExportRequest? {
        val state = snapshot
        val sessionId = effectiveChatSessionId(state) ?: return null
        val title = state.sessions.firstOrNull { it.id == sessionId }?.title.orEmpty()
        if (state.isSwitchingSession) return null
        return ChatSessionExportRequest(sessionId, title, switchGuard.currentToken(), ProcessWriteGate.generation, _conversationTree.value)
    }

    internal fun isSessionExportCurrent(
        request: ChatSessionExportRequest,
        selection: ConversationTree = _conversationTree.value,
    ): Boolean =
        !snapshot.isSwitchingSession &&
            isReplyArtifactContextCurrent(request.sessionId, request.switchToken, request.generation) &&
            selection.displayMessages == request.selection.displayMessages

    internal val sessionShareTemplate by lazy {
        settings.shareTemplateFlow.catch { failure ->
            Logger.w("ChatShare", "Could not read share settings: " + failure.javaClass.simpleName)
            emit(io.zer0.muse.data.ShareTemplateConfig())
        }
    }

    internal suspend fun previewSessionShare(
        request: ChatSessionExportRequest,
        format: io.zer0.muse.data.export.ExportFormat,
        template: io.zer0.muse.data.ShareTemplateConfig,
    ): ChatSessionSharePreview? = withContext(Dispatchers.IO) {
        if (!isSessionExportCurrent(request)) return@withContext null
        exportCoordinator.previewSessionShare(request, snapshot, format, template)
            ?.takeIf(::isSessionSharePreviewCurrent)
    }

    internal fun isSessionSharePreviewCurrent(preview: ChatSessionSharePreview): Boolean =
        isSessionExportCurrent(preview.request) && exportCoordinator.isSessionShareStateCurrent(preview, snapshot)

    internal suspend fun prepareSessionShare(
        context: Context,
        preview: ChatSessionSharePreview,
        handOff: (android.content.Intent) -> Boolean,
    ): Boolean = exportCoordinator.prepareSessionShare(context, preview, { isSessionSharePreviewCurrent(preview) }, handOff)

    /**
     * 启动流式请求。history 取当前 messages 去掉占位 assistant。
     * memory 注入 + ticker 通知在此统一处理,供 send / regenerate 复用。
     *
     * Phase 7: 接入 function calling tool-call 循环 —
     *  1. 发送 messages + tools 给 LLM
     *  2. 收集 ContentDelta / ReasoningDelta / ToolCallDelta
     *  3. 流结束时若累积了 toolCalls,执行工具 → 回填 TOOL 消息 → 再次请求(最多 25 轮防死循环,v1.52 由 5 提升)
     *  4. 无 toolCalls 则正常结束
     *
     * Phase 8.2: 接入 Assistant 配置 —
     *  - 注入 systemPrompt 作为 SYSTEM 消息(放最前)
     *  - 注入 presetMessages(预设对话,放 SYSTEM 之后、用户消息之前)
     *  - 按 [AssistantEntity.contextMessageSize] 截断历史(取最近 N 条)
     *  - 用 Assistant.temperature / maxTokens / reasoningLevel 透传给 ChatService
     *  - 按 Assistant.memoryEnabled / enableTimeReminder 控制 Transformer 管道开关
     *  - 通过 TemplateTransformer 处理 Assistant.messageTemplate 的 {{var}} 变量
     */
    // v1.0.27 Phase 4-A.1: StreamRunState 抽到 chat/StreamRunState.kt (internal class)
    // 由 ChatStreamCoordinator 与本类共享,catch 块仍可访问 state.builder / state.unmaskPii

    // ===== Phase A: 历史准备 =====
    // v1.0.27 Phase 4-A.2: prepareHistory 抽到 ChatStreamCoordinator

    // ===== Phase B: system prompt 组装 + prefix 消息(含 RAG 注入)=====
    private suspend fun buildSystemPromptForStream(state: StreamRunState) = generationController.buildSystemPromptForStream(state)

    // ===== Phase C+D: Transformer 管道 =====
    // v1.0.27 Phase 4-A.2: applyTransformers 抽到 ChatStreamCoordinator

    // ===== Phase E: 工具定义 + 模型解析 =====
    // v1.0.27 Phase 4-A.2: resolveToolsAndModel 抽到 ChatStreamCoordinator

    // ===== Phase F: PII Guard 遮蔽 =====
    // v1.0.27 Phase 4-A.2: applyPiiGuard 抽到 ChatStreamCoordinator

    // ===== Phase G: 视觉辅助 =====
    // v1.0.27 Phase 4-A.2: prepareVisionContext 抽到 ChatStreamCoordinator

    /**
     * v2.x 工具瘦身阶段1:从会话历史收集"用过的工具"粘性集合。
     *
     * ASSISTANT 消息的 [UIMessage.toolCalls] 即本会话真实(或曾尝试)调用的工具;
     * 只扫最近 [STICKY_HISTORY_SCAN_MESSAGES] 条,长会话不做全量扫描。
     */
    private fun collectStickyToolNames(history: List<UIMessage>): Set<String> {
        val names = mutableSetOf<String>()
        history.asReversed().take(STICKY_HISTORY_SCAN_MESSAGES).forEach { message ->
            message.toolCalls?.forEach { call -> names += call.name }
        }
        return names
    }

    // ===== Phase H: 工具调用循环(含流式 streamRound)=====
    // 返回 true 表示成功完成(可继续 finalizeResponse),false 表示已处理错误并应跳过 finalize。
    /**
     * v2.x 重构 S1: 工具循环体已整体提取到 [io.zer0.muse.ui.chat.ChatToolLoopRunner]。
     *
     * 原实现(L4746-L6137,1392 行,含内嵌 object : ToolLoopHost)原样搬入新类,
     * 此处保留一行委托 —— 纯抽取,行为不变。
     */
    private suspend fun runToolLoop(state: StreamRunState): Boolean = toolLoopRunner.run(state)

    // ===== Phase I: 收尾(状态清理 / debugInfo / 通知 / memory ticker)=====
    private suspend fun finalizeResponse(state: StreamRunState) = generationController.finalizeResponse(state)

    /**
     * v1.97: 切页/切会话/切 Tab 时脱离流式 UI,不停止后台生成。
     *
     * 与 [stop] 的区别:
     * - stop():用户主动停止,取消 SSE 连接 + 生成协程
     * - detachStreaming():切页触发,生成闭包继续在 appScope 运行
     *   - updateAssistant 因 index==-1 静默跳过(不更新错误会话的 messages)
     *   - persistCurrentAssistant 用 builder 内容直接落盘(不依赖 _messages.value)
     *   - 通知仍正常更新(notificationManager 不依赖 _state)
     *   - 切回原会话时从 DB 加载最新内容(含中间落盘)+ 恢复 isStreaming
     */
    private fun detachStreaming() = streamCoordinator.detachStreaming()

    /** 用户点"停止"。 */
    fun stopTaskCard(cardId: String) {
        if (!taskCardCoordinator.cancelRetry(cardId)) generationController.stop()
    }

    fun stop() {
        taskCardCoordinator.cancelRetries()
        if (drawingOwner()?.let { imageGenCoordinator.cancelImageGeneration(it) } == true) {
            translationCoordinator.cancel()
            return
        }
        generationController.stop()
    }

    private val settlingInterjection = InterjectionGate()
    internal val interjectionRecipient = settlingInterjection.pending
    internal fun isInterjectionSettling() = settlingInterjection.blocks(composerRecipient())

    /**
     * A8 流式插话:打断当前生成并立即用输入框内容重定向生成。
     *
     * 等旧回复的持久化收尾结束后再发送，期间切页或继续修改草稿都会放弃本次插话。
     */
    fun interject() {
        if (ChatInputDraft.capture(snapshot, snapshot.input).refusesSubmission() ||
            snapshot.pendingDocuments.any { VerificationPrivacy.sensitive(it.content) }
        ) {
            MuseToast.show(VerificationPrivacy.USER_ONLY)
            return
        }
        val sessionId = displayedSessionId() ?: return
        if (sessionId in deletingChatSessions || inquiry(snapshot, sessionId) || !generationController.canInterject()) return
        val recipient = composerRecipient() ?: return
        if (!settlingInterjection.begin(recipient)) return
        val original = snapshot
        val purpose = settlingInterjection.purpose
        val previousJob = sessionManager.runtime(sessionId)?.generationJob
        val previous = stateStore.liveReplies[sessionId]
        val settled = generationController.stop(ChatEndRequest.INTERJECT)
        viewModelScope.launch {
            try {
                val settledSend = settled?.await() != false
                if (settledSend) previousJob?.join()
                val saved = settledSend && previous?.saveFailed != true
                if (composerRecipient() != recipient) return@launch
                val current = snapshot
                val unchanged = settlingInterjection.purpose == purpose && !current.isDrawMode && !original.isDrawMode &&
                    current.isAgentMode == original.isAgentMode && current.webSearchEnabled == original.webSearchEnabled &&
                    current.activeProviderId == original.activeProviderId && current.selectedModelId == original.selectedModelId &&
                    current.input == original.input && current.pendingImages == original.pendingImages &&
                    current.pendingDocuments == original.pendingDocuments && current.replyingTo == original.replyingTo &&
                    current.replyQuoteOverride == original.replyQuoteOverride
                when {
                    !saved -> MuseToast.show(appContext.getString(R.string.chat_motion_interject_failed))
                    !unchanged -> MuseToast.show(appContext.getString(R.string.chat_motion_interject_changed))
                    else -> if (settlingInterjection.release(recipient)) send()
                }
            } finally {
                settlingInterjection.release(recipient)
            }
        }
    }

    private suspend fun recheckApprovalForResume(
        chatId: String,
        pending: PendingToolCallStore.PendingToolCall,
    ): ToolApprovalState {
        if (snapshot.chatPreferences.pauseToolExecution || toolApprovalCoordinator.isClosedForRecovery(chatId, pending)) {
            return ToolApprovalState.Denied(appContext.getString(R.string.chat_tool_resume_approval_stopped), source = DenySource.SYSTEM)
        }
        return requestToolApprovalForSession(
            sessionId = chatId,
            toolName = pending.toolName,
            toolCallId = pending.toolCallId,
            argsPreview = pending.arguments.take(MAX_TOOL_APPROVAL_ARGS_CHARS),
            args = parseToolArgs(pending.arguments),
        )
    }
    /** P0-6: 解析工具参数 JSON 为 Map<String, String>(参数化策略只读字符串值)。 */
    private fun parseToolArgs(arguments: String): Map<String, Any?> = runCatching {
        val element = io.zer0.common.AppJson.parseToJsonElement(arguments)
        (element as? JsonObject)?.mapValues { (_, value) ->
            (value as? JsonPrimitive)?.contentOrNull ?: value.toString()
        } ?: emptyMap()
    }.getOrNull() ?: emptyMap()

    override fun onCleared() {
        super.onCleared()
        release()
    }

    /**
     * 释放 TTS/ASR 等资源。
     *
     * v1.92: ChatViewModel 改为 single{} 后 onCleared 永不调用,
     * 由 MuseApp 的 ProcessLifecycleOwner ON_STOP 观察者显式调用。
     */
    fun release() {
        releaseInternal(notifySessionEnd = true)
    }

    /**
     * 应用切后台时释放语音资源，但不把当前会话当作结束会话通知记忆 LLM。
     * 进程回到前台后仍可能继续生成，后台生命周期不应重复排队 completeText。
     */
    fun releaseForBackground() {
        releaseInternal(notifySessionEnd = false)
    }

    private fun releaseInternal(notifySessionEnd: Boolean) {
        // 语音对话模式:取消循环协程并释放 ASR/TTS 资源(避免后台继续录音/朗读)
        stopVoiceConversation()
        // Phase 8.7: ViewModel 销毁时停止 TTS(避免页面退出后继续朗读)
        stopTts()
        // v1.53: 清除 TTS 状态回调,避免单例 TtsManager 持有已销毁 ViewModel 的回调导致内存泄漏
        ttsManager.onStateChange = null
        if (notifySessionEnd) notifySessionEndForCurrent()
        // v1.91: 释放流式 ASR Controller(AudioRecord / WebSocket / 协程 scope)
        // v1.105: 委托至 ChatAudioCoordinator
        audioCoordinator.disposeAsr()
        // v1.x: 释放当前会话的引用计数(与 switchSession / createNewSession 中的 acquire 配对)
        currentSessionIdForApproval()?.let { sessionManager.release(it) }
    }

    /**
     * v1.0.29: 应用切到后台时调用。
     *
     * 如果当前有正在进行的流式生成,启动前台服务通知(让用户知道后台生成进度,
     * 同时保持进程前台优先级防止被系统回收)。前台时不显示通知(避免"正在生成"打扰)。
     */
    fun onAppBackground() {
        // v2.6.8: 退后台后错误横幅不在用户眼前,自动消失读秒必须挂起(见 [scheduleAutoDismiss])。
        appForegroundFlow.value = false
        val activeGenerations = chatGenerationManager.activeGenerations.value
        if (activeGenerations.isNotEmpty()) {
            val latest = activeGenerations.values.maxByOrNull { it.lastUpdatedAt }
            Logger.i(
                "ChatViewModel",
                "background keep-alive started | tasks=${activeGenerations.size} | " +
                    "latestSession=${latest?.sessionTitle ?: "unknown"}",
            )
            runCatching { ChatGenerationService.start(appContext) }
                .onFailure { Logger.w("ChatViewModel", "前台服务启动失败,切后台可能被回收", it) }
        }
    }

    /**
     * 应用切回前台时调用。
     *
     * 仍有生成任务时不能停止前台服务；服务是后台生成的保活身份，
     * 只会在全部任务结束后由 ChatGenerationService 自行退出。
     */
    fun onAppForeground() {
        // v2.6.8: 回前台后错误重新可见,挂起的自动消失读秒继续。
        appForegroundFlow.value = true
        if (chatGenerationManager.activeGenerations.value.isEmpty()) {
            runCatching { notificationManager.updateLiveProgress("", 0, false) }
                .onFailure { Logger.w("ChatVM", "清理进度通知失败: ${it.message}") }
        } else {
            Logger.i(
                "ChatViewModel",
                "foreground resumed; keep generation service alive, tasks=${chatGenerationManager.activeGenerations.value.size}",
            )
        }
        refreshDisplayedSessionFromDatabase()
    }

    /** 从 Room 刷新当前查看会话，不修改导航焦点，也不取消后台生成。 */
    private fun refreshDisplayedSessionFromDatabase() {
        if (_state.value.isSwitchingSession) return
        val sessionId = displayedSessionId() ?: return
        // A retained ViewModel already has the live projection. Room can be one checkpoint behind.
        fun busy() = _state.value.isStreaming || sessionId in generationState.activeOutboxRequests ||
            chatGenerationManager.isStreaming(sessionId)
        if (busy()) return
        val originalMessages = _messages.value
        val generation = ProcessWriteGate.generation
        val switchToken = switchGuard.currentToken()
        sessionMemoryCache.remove(sessionId)
        viewModelScope.launch {
            val loaded =
                runCatching {
                    withContext(Dispatchers.IO) { messageController.loadMessagesPaged(sessionId) }
                }.onFailure { Logger.w("ChatVM", "前台刷新会话失败: ${it.message}") }.getOrNull() ?: return@launch
            if (switchGuard.isStale(switchToken) || displayedSessionId() != sessionId) {
                return@launch
            }
            val messages = loaded.messages
            val isBackgroundStreaming = chatGenerationManager.isStreaming(sessionId)
            val restoredAgentPlans =
                messageController.restoreAgentPlansForSession(
                    sessionId,
                    messages,
                    settleUnfinished = !isBackgroundStreaming,
                )
            if (switchGuard.isStale(switchToken) || displayedSessionId() != sessionId) {
                return@launch
            }
            val treeSnapshot = withContext(Dispatchers.IO) { treeSnapshotStore?.load(sessionId) }
            if (switchGuard.isStale(switchToken) || displayedSessionId() != sessionId ||
                busy() || _state.value.isSwitchingSession || ProcessWriteGate.restoring ||
                generation != ProcessWriteGate.generation || _messages.value !== originalMessages
            ) return@launch
            if (!_messages.compareAndSet(originalMessages, messages)) return@launch
            _state.update { state ->
                if (displayedSessionId(state) != sessionId) {
                    state
                } else {
                    state.copy(
                        hasMoreHistory = loaded.older != null,
                        isLoadingMore = false,
                        memoryCacheHit = false,
                        agentPlans = restoredAgentPlans,
                        isStreaming = isBackgroundStreaming,
                        isWaitingFirstToken =
                        isBackgroundStreaming && messages
                            .lastOrNull { it.role == MessageRole.ASSISTANT }
                            ?.let { it.content.isBlank() && it.toolCalls.isNullOrEmpty() }
                            == true,
                    )
                }
            }
            messageController.adoptHistoryPage(sessionId, loaded)
            messageController.rebuildConversationTree(previousOverride = treeSnapshot)
        }
    }

    /**
     * 通知 ticker 当前 session 结束(fire-and-forget)。
     *
     * Phase 8.5 修复: 原实现用 `runBlocking { settings.getSelectedModel() }` 在主线程阻塞,
     * onCleared / createNewSession / switchSession 调用时会 ANR。
     * 改为:model 传 null(MemoryTicker 内部 launchTracked 异步执行,能处理 null model
     * 的降级场景),完全去掉 runBlocking。
     */
    private fun notifySessionEndForCurrent() {
        streamCoordinator.notifySessionEndForCurrent()
    }

    /**
     * v1.80 (M-CVM2): 标记当前 assistant 消息为 [已中断] 并把部分回复落盘。
     *
     * 在流式被取消(用户点停止/切会话)或异常中断时调用,确保已接收的内容不随 ViewModel 销毁丢失。
     * 持久化用 [NonCancellable] 包裹,保证协程被取消时仍能完成 DB 写入
     * (否则 suspend 调用在已取消协程中会立即抛 CancellationException,落盘失败)。
     */
    // A-12/A-14: 透传 expectedAssistantId — [已中断] 只允许标记本轮生成消息
    private suspend fun persistInterruptedAssistant(
        sessionId: String,
        partialMsg: UIMessage? = null,
        expectedAssistantId: Uuid? = null,
        durationMs: Long? = null,
    ) = streamCoordinator.persistInterruptedAssistant(sessionId, partialMsg, expectedAssistantId, durationMs)

    /**
     * v1.43: 周期性落盘 — 把当前 assistant 消息的流中进度持久化到数据库,
     * 让切页/后台后的新 ViewModel 能从 DB 恢复最新内容。
     * 不提取产物(产物只在流式结束后提取),也不附加 citation(流式中 pending)。
     *
     * v1.97 (P1-2): 周期性落盘用 skipFts=true 跳过 FTS 重建(toNgram 对长文本开销大)。
     * 流式结束后最终落盘(直接 upsertMessage)会同步 FTS;中断走 persistInterruptedAssistant 也同步。
     * 若 app 崩溃导致 FTS 漂移,下次启动 ensureFtsIndexConsistent 会自动 rebuild。
     */
    private suspend fun persistCurrentAssistant(sessionId: String, assistantId: Uuid, msg: UIMessage? = null) =
        streamCoordinator.persistCurrentAssistant(sessionId, assistantId, msg, ::addError)

    private fun updateAssistant(
        id: Uuid,
        content: String,
        reasoning: String? = null,
        imageBase64List: List<String>? = null,
        imageUrls: List<String>? = null,
        videoFileUri: String? = null,
        isStreaming: Boolean = false,
    ) = streamCoordinator.updateAssistant(id, content, reasoning, imageBase64List, imageUrls, videoFileUri, isStreaming)

    /**
     * B10: 流式 ThinkTag 实时剥离(轻量纯函数路径)。
     *
     * 只有缓冲内容含 `<think>` 标记时才做视觉转换,其余情况直接走原始
     * [updateAssistant] 快速路径 —— 不含标签的普通流式路径零行为变化。
     *
     * 性能契约(替代原 applyVisualTransform 全管道调用):
     *  - 短路: 先做一次 O(n) 的 `contains("<think>")`,绝大多数 chunk 不含标签,
     *    直接命中快速路径,不触达任何转换逻辑。
     *  - 轻量: 命中时调用 [splitThinkTagsForStreaming] 纯函数(单趟正则 + 单趟字符串拼接),
     *    不再跑 transformerPipeline.applyVisualTransform(那会遍历全部 Transformer
     *    并为每次节流 flush 构造临时消息列表)。
     *  - 触发频率: 每次节流 UI flush 一次(默认 50ms,长文本按 streamFlushIntervalMs 自适应放大),
     *    且仅在内容含 `<think>` 期间;一次生成通常只在开头 think 段落命中。
     *
     * 说明: 流式视觉转换当前唯一实现是 ThinkTag 剥离;若将来新增 visualTransform 钩子,
     * 需评估是否并入本轻量路径(而非无条件回退全管道)。
     */
    private suspend fun updateAssistantWithVisualTransform(assistantId: Uuid, content: String, reasoning: String?, isStreaming: Boolean) {
        val (visualReasoning, visualContent) =
            if (content.contains("<think>", ignoreCase = true)) {
                splitThinkTagsForStreaming(content, reasoning)
            } else {
                reasoning to content
            }
        updateAssistant(assistantId, visualContent, visualReasoning, isStreaming = isStreaming)
    }

    // ── v1.135 / P2-23: 媒体工具结果落盘(工具本体已迁至 MediaGenToolsImpl) ──────

    /**
     * 审计修复 (S-01): 工具执行成功后把含媒体的消息立即落盘。
     *
     * 工具实现见 [io.zer0.muse.tools.MediaGenToolsImpl](App 启动时注册),本方法由
     * [ChatMediaGenHost] 的 persistMediaMessage 回调在"当前会话仍显示中"时调用。
     *
     * 背景: 多轮 Agent Loop 中,工具轮消息 A1 在工具执行前已被
     * ToolOrchestrator.persistAssistantToolMsg 落盘(无媒体字段),此后没有任何代码
     * 重新 upsert A1 — 媒体只存在于内存 _messages,重启/切页后图片视频全部丢失。
     * 收尾合并只处理 finalAssistantMessage(A2),对 A1 是 no-op。
     *
     * 落盘对象取 _messages 中该 id 的当前消息(含 updateAssistant 写入的媒体),
     * 用 NonCancellable 包裹保证取消时也能完成写入。
     */
    private suspend fun persistToolMessageMedia(sessionId: String?, assistantId: Uuid) {
        if (sessionId.isNullOrBlank()) return
        val msg = _messages.value.firstOrNull { it.id == assistantId } ?: return
        // 语音消息只有 voiceUri 一个媒体字段，同样需要立即落盘：新起的语音消息（同一回合
        // 第二条及以后）除此之外没有别的落盘时机，跳过会让整条消息在重启/切页后消失。
        if (msg.imageUrls.isEmpty() && msg.imageBase64List.isEmpty() &&
            msg.videoFileUri == null && msg.voiceUri == null
        ) {
            return
        }
        withContext(Dispatchers.IO + NonCancellable) {
            // B-1: 会话已删除则跳过媒体消息落盘,防止删后"复活"。
            if (generationController.isSessionWritesSuppressed(sessionId).not()) {
                runCatching { sessionRepository.upsertMessage(sessionId, msg) }
                    .onFailure { Logger.e("ChatVM", "媒体消息落盘失败 | session=$sessionId | id=$assistantId", it) }
            }
        }
    }

    // ── Phase 10.1: 任务卡完整调度(v1.134 P1-5 转发到 taskCardCoordinator) ────

    /** 判断工具执行结果是否成功(转发到 taskCardCoordinator)。 */
    private fun isToolResultSuccess(result: String): Boolean = taskCardCoordinator.isToolResultSuccess(result)

    /** 更新任务卡阶段(转发到 taskCardCoordinator)。 */
    private fun updateTaskCardPhase(taskCardId: String, phase: io.zer0.muse.ui.taskcard.TaskCardPhase) =
        taskCardCoordinator.updateTaskCardPhase(taskCardId, phase)

    /** 精准更新单个 TaskStep(转发到 taskCardCoordinator)。 */
    private fun updateTaskCardStep(
        taskCardId: String,
        stepIndex: Int,
        transform: (io.zer0.muse.ui.taskcard.TaskStep) -> io.zer0.muse.ui.taskcard.TaskStep,
    ) = taskCardCoordinator.updateTaskCardStep(taskCardId, stepIndex, transform)

    /** 切换任务卡展开 / 折叠状态(转发到 taskCardCoordinator)。 */
    fun toggleTaskCardExpand(taskCardId: String) = taskCardCoordinator.toggleTaskCardExpand(taskCardId)

    /** 切换任务卡中单个尚未开始工具步骤的暂停意图。 */
    fun toggleTaskStepPause(taskCardId: String, stepId: String) = taskCardCoordinator.toggleTaskStepPause(taskCardId, stepId)

    /** 切换任务卡中所有尚未开始工具步骤的暂停意图。 */
    fun toggleTaskCardPause(taskCardId: String) = taskCardCoordinator.toggleTaskCardPause(taskCardId)

    /**
     * 重试任务卡中失败的步骤(转发到 taskCardCoordinator)。
     *
     * - stepId = "ALL_FAILED":重试全部失败步骤
     * - stepId = 具体 step id:重试单个失败步骤
     *
     * 重试保留独立工具回执，
     * 不重新请求 LLM(工具参数已在步骤中保留)。
     * 若需要让 LLM 基于新结果继续,用户应手动重生成。
     */
    fun retryFailedStep(taskCardId: String, stepId: String) = taskCardCoordinator.retryFailedStep(taskCardId, stepId)

    // ── Phase 8.2: Assistant 多人格管理 ─────────────────────────────────────

    /** Choose the room belonging to the selected Agent assistant. */
    internal suspend fun openDrawerAssistant(assistantId: String): Boolean {
        if (ProcessWriteGate.restoring) return false
        val generation = ProcessWriteGate.generation
        val token = resultOf {
            val bound = sessionRepository.getBoundAgentConversation(assistantId)
            sessionController.switchToAgentAssistant(assistantId, bound?.id)
        }.onError { _, cause -> Logger.w("ChatVM", "Could not open the assistant conversation", cause) }
            .getOrNull() ?: return false
        val current = _state.value
        return current.isAgentMode && current.currentAssistant?.id == assistantId && !current.isSwitchingSession &&
            !switchGuard.isStale(token) && !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation
    }

    fun switchAgentAssistant(assistantId: String) {
        val origin = captureAssistantSwitch()?.takeIf { it.isAgentMode } ?: return
        viewModelScope.launch {
            if (!applyConversationAssistant(origin, assistantId.ifBlank { "default" })) {
                MuseToast.show(appContext.getString(R.string.common_save_failed))
            }
        }
    }

    private val assistantChangeMutex = Mutex()

    internal fun captureAssistantSwitch(): AssistantSwitchOrigin? {
        val state = _state.value
        val sessionId = displayedSessionId(state) ?: return null
        if (state.isSwitchingSession || ProcessWriteGate.restoring) return null
        return AssistantSwitchOrigin(sessionId, state.isAgentMode, ProcessWriteGate.generation)
    }

    private fun canChangeConversationAssistant(origin: AssistantSwitchOrigin): Boolean {
        val current = _state.value
        return !current.isSwitchingSession && !current.isStreaming && current.isAgentMode == origin.isAgentMode &&
            displayedSessionId(current) == origin.sessionId && !ProcessWriteGate.restoring &&
            ProcessWriteGate.generation == origin.generation
    }

    internal suspend fun switchToMessageHandoffAssistant(assistantId: String, sessionId: String? = null): Boolean {
        val token = sessionController.switchToAgentAssistant(assistantId, sessionId) ?: return false
        val current = _state.value
        return !switchGuard.isStale(token) && !current.isSwitchingSession && current.isAgentMode &&
            current.currentAssistant?.id == assistantId
    }

    /** Rebind the same conversation without moving its composer or messages. */
    internal suspend fun applyConversationAssistant(origin: AssistantSwitchOrigin, assistantId: String): Boolean =
        assistantChangeMutex.withLock {
            if (!canChangeConversationAssistant(origin)) return@withLock false
            if (_state.value.currentAssistant?.id == assistantId) return@withLock true
            resultOf {
                val assistant = assistantRepository.getById(assistantId)?.takeIf { it.enabled } ?: return@resultOf false
                if (!canChangeConversationAssistant(origin)) return@resultOf false
                if (origin.isAgentMode) return@resultOf openAgentAssistant(origin, assistant.id)
                val saved = sessionRepository.setSessionAssistant(origin.sessionId, assistant.id, origin.generation)
                if (!saved || !canChangeConversationAssistant(origin)) return@resultOf false
                _state.update { it.copy(currentAssistant = assistant) }
                true
            }.onError { _, cause -> Logger.w("ChatVM", "Could not change the conversation assistant", cause) }.getOrNull() == true
        }

    private suspend fun openAgentAssistant(origin: AssistantSwitchOrigin, assistantId: String): Boolean {
        val token = sessionController.switchToAgentAssistant(assistantId) ?: return false
        val current = _state.value
        if (switchGuard.isStale(token) || current.isSwitchingSession || !current.isAgentMode || current.currentAssistant?.id != assistantId ||
            ProcessWriteGate.restoring || ProcessWriteGate.generation != origin.generation
        ) return false
        viewModelScope.launch {
            resultOf {
                val config = settings.proactiveMessageConfigFlow.first()
                if (config.agentId != assistantId && _state.value.currentAssistant?.id == assistantId) {
                    settings.saveProactiveMessageConfig(config.copy(agentId = assistantId))
                }
            }.onError { _, cause -> Logger.w("ChatVM", "Could not save the default Agent assistant", cause) }
        }
        return true
    }

    /** 新增 Assistant。返回新 id。 */
    fun createAssistant(name: String, callback: (String) -> Unit = {}) {
        viewModelScope.launch {
            val id = "assistant-" + System.currentTimeMillis()
            val now = System.currentTimeMillis()
            assistantRepository.upsert(
                AssistantEntity(
                    id = id,
                    name = name.ifBlank { resolveAuditStateString(R.string.assistant_new_default_name, arrayOf()) },
                    avatarEmoji = "",
                    // v1.0.51: 新建助手预填默认 prompt(从 assets 加载,带 locale 回落)
                    systemPrompt = assistantRepository.loadDefaultPrompt(),
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            callback(id)
        }
    }

    /** 更新 Assistant 字段(任意 subset)。 */
    fun saveAssistant(assistant: AssistantEntity) {
        val now = System.currentTimeMillis()
        val saved = assistant.copy(updatedAt = now)
        viewModelScope.launch {
            resultOf { assistantRepository.upsert(saved) }
                .onSuccess {
                    // Phase 8.5 修复: 用含新 updatedAt 的 saved 刷新 currentAssistant,避免 UI 拿到旧对象
                    if (_state.value.currentAssistant?.id == assistant.id) {
                        _state.update { it.copy(currentAssistant = saved) }
                    }
                }
                .onError { msg, t ->
                    Logger.e("ChatVM", "saveAssistant failed", t)
                    reportError(appContext.getString(R.string.err_chat_assistant_save_failed, msg))
                }
        }
    }

    /**
     * v2.x（用户反馈）: 删除 Assistant —— 默认助手也可删（条件保护）。
     *
     * 规则:
     *  - 至少保留 2 个助手才允许删除（删默认后必须有接替者）;
     *  - 不允许删当前会话绑定的助手（原保护保留）;
     *  - 删除的是默认助手（id=default 或默认指针指向的）时，
     *    自动把默认指针切到另一个助手。
     * @param onDeleteDefaultBlocked 删除被拒绝（只剩一个助手）时的回调，用于 UI 提示。
     */
    fun deleteAssistant(id: String, onDeleteDefaultBlocked: ((String) -> Unit)? = null) {
        viewModelScope.launch {
            val assistants = assistantRepository.getAll()
            if (_state.value.currentAssistant?.id == id) {
                onDeleteDefaultBlocked?.invoke(appContext.getString(R.string.persona_switch_before_delete))
                return@launch
            }
            if (assistants.size < 2) {
                onDeleteDefaultBlocked?.invoke(appContext.getString(R.string.err_chat_assistant_delete_last))
                return@launch
            }
            if (assistants.none { it.enabled && it.id != id } &&
                (assistants.any { it.id == id && it.enabled } || settings.getDefaultAssistantId() == id)
            ) {
                onDeleteDefaultBlocked?.invoke(appContext.getString(R.string.persona_enable_another))
                return@launch
            }
            resultOf { assistantRepository.delete(id) }
                .onError { msg, t ->
                    Logger.e("ChatVM", "deleteAssistant failed", t)
                    val message = appContext.getString(R.string.err_chat_assistant_delete_failed, msg)
                    if (onDeleteDefaultBlocked != null) onDeleteDefaultBlocked(message) else reportError(message)
                }
        }
    }

    /**
     * Phase 8.3: 切换消息收藏状态。
     * - 同步 DB(乐观先改 UI 列表,DB 失败回滚)
     * - 同时更新 messages(当前会话)与 favoriteMessages(跨会话列表)两个 state 字段
     *
     * Phase 8.5 修复: 原实现只在 `messages`(当前会话)里找 target,跨会话取消收藏
     * (FavoritesScreen 点掉非当前会话的收藏)会因 target==null 直接 return,完全失效。
     * 改为:先查 currentSession messages,找不到再查 favoriteMessages(跨会话收藏列表)。
     */
    private val favoriteWrites = Mutex()

    internal fun retainedFavorites() = sessionRepository.observeRetainedFavorites()

    internal suspend fun changeRetainedFavorite(item: RetainedFavorite, generation: Long, delete: Boolean): Boolean {
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return false
        return resultOf {
            if (delete) {
                sessionRepository.deleteRetainedFavorite(item, generation)
            } else {
                sessionRepository.restoreRetainedFavorite(item, generation)
            }
        }.onError { _, error -> Logger.w("ChatVM", "Could not update a retained original", error) }.getOrNull() == true
    }

    fun setMessageFavorite(messageId: Uuid, favorite: Boolean) {
        val session = displayedSessionId() ?: return
        viewModelScope.launch {
            writeFavorites(setOf(messageId.toString()), MessageFavoriteChange.SetFavorite(favorite), activeSession = session)
        }
    }

    internal suspend fun updateFavorites(ids: Set<Uuid>, change: MessageFavoriteChange): Boolean {
        val keys = ids.mapTo(linkedSetOf()) { it.toString() }
        val originals = _state.value.favoriteStorageIds.filterKeys { it in keys }
        if (originals.size != keys.size) return false
        val result = writeFavorites(keys, change, originals) ?: return false
        val missing = ids.size - result.messages.size
        if (missing > 0) MuseToast.show(appContext.getString(R.string.chat_favorite_selected_unavailable, missing))
        return result.messages.isNotEmpty()
    }

    private suspend fun writeFavorites(
        ids: Set<String>,
        change: MessageFavoriteChange,
        addresses: Map<String, FavoriteAddress> = emptyMap(),
        activeSession: String? = null,
    ): MessageFavoriteResult? {
        if (ids.isEmpty() || ProcessWriteGate.restoring) return null
        val generation = ProcessWriteGate.generation
        return favoriteWrites.withLock {
            withContext(NonCancellable) {
                val result = resultOf {
                    sessionRepository.changeMessageFavorites(ids, change, generation, addresses, activeSession)
                }
                    .onError { _, error -> Logger.w("ChatVM", "Could not update message favorites", error) }.getOrNull()
                if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withContext null
                if (result == null) {
                    MuseToast.show(appContext.getString(R.string.common_save_failed))
                    return@withContext null
                }
                result.messages.mapTo(HashSet()) { it.sessionId }.forEach(sessionMemoryCache::remove)
                val displayKeys = addresses.entries.associate { it.value.messageId to it.key }
                val byId = result.messages.associateBy { displayKeys[it.id] ?: it.id }
                if (byId.isNotEmpty()) {
                    val updateFavorite: (UIMessage) -> UIMessage = { message ->
                        byId[message.id.toString()]?.let { message.copy(favorite = it.favorite, favoriteTag = it.favoriteTag) } ?: message
                    }
                    _messages.update { messages -> messages.map(updateFavorite) }
                    _conversationTree.update { tree -> tree.mapMessages(updateFavorite) }
                }
                result
            }
        }
    }

    /**
     * 删除一批消息（外部入口用：网页端多选删除）。
     *
     * 与 [deleteMessage] 的区别：不停掉该会话的在途生成、不抑制后续落盘 ——
     * 外部删的是历史消息，当前回复仍可生成。删除集合由同一数据库事务提交。
     */
    fun deleteMessages(messageIds: List<Uuid>) {
        deleteChatMessages(messageIds.mapTo(linkedSetOf()) { it.toString() }, stopGeneration = false)
    }

    /** 功能1: 设置消息表情回应(null = 取消)。写入失败时回滚乐观更新，不让界面留下未落盘的回应。 */
    fun setReaction(messageId: Uuid, reaction: String?) {
        val messageIdStr = messageId.toString()
        val next = reaction?.takeIf { it.isNotEmpty() }
        val previous = messagesSnapshot.firstOrNull { it.id == messageId }?.reaction
        updateMessages { list ->
            list.map { msg -> if (msg.id == messageId) msg.copy(reaction = next) else msg }
        }
        viewModelScope.launch {
            val saved = resultOf { sessionRepository.setMessageReaction(messageIdStr, next) }
                .onError { message, error -> Logger.w("ChatVM", "设置消息回应失败: $message", error) }
                .isSuccess
            if (!saved) {
                // 写入失败或掉线：恢复原值，重试不会叠加出第二个回应。
                updateMessages { list ->
                    list.map { msg -> if (msg.id == messageId) msg.copy(reaction = previous) else msg }
                }
            }
        }
    }

    fun setFavoriteTagFilter(tag: FavoriteTagFilter) {
        _state.update { it.copy(favoriteTagFilter = tag) }
    }

    private val deletingChatSessions = mutableSetOf<String>()

    fun deleteMessage(messageId: Uuid, sessionId: String? = displayedSessionId()) =
        deleteChatMessages(setOf(messageId.toString()), expectedSessionId = sessionId)

    fun deleteMessageWithFollowing(messageId: Uuid, sessionId: String? = displayedSessionId()) =
        deleteChatMessages(setOf(messageId.toString()), includeFollowing = true, expectedSessionId = sessionId)

    private fun deleteChatMessages(
        messageIds: Set<String>,
        includeFollowing: Boolean = false,
        stopGeneration: Boolean = true,
        fromSelection: Boolean = false,
        expectedSessionId: String? = displayedSessionId(),
        allHistory: Boolean = false,
        onSuccess: () -> Unit = {},
    ) {
        val sessionId = displayedSessionId() ?: return
        if (sessionId != expectedSessionId || (messageIds.isEmpty() && !allHistory) || ProcessWriteGate.restoring || _state.value.isSwitchingSession ||
            !deletingChatSessions.add(sessionId)
        ) return
        messageController.invalidateHistoryLoad()
        val sourceTree = _conversationTree.value
        val switchToken = switchGuard.currentToken()
        val storageGeneration = ProcessWriteGate.generation
        val failureMessage = appContext.getString(R.string.chat_message_delete_failed)
        val stoppedJob = sessionManager.runtime(sessionId)?.generationJob.takeIf { stopGeneration }
        val activeAssistantId = chatGenerationManager.activeGenerations.value[sessionId]?.assistantId.takeIf { stopGeneration }
        val stoppedSend = if (stopGeneration) generationController.beginMessageDeletion(sessionId) else null
        viewModelScope.launch {
            try {
                stoppedJob?.join()
                awaitComposerQueueChange(sessionId)
                // An accepted send can still be writing its outbox. Wait before choosing the deletion scope.
                stoppedSend?.control?.settled?.join()
                val removed = withContext(NonCancellable) {
                    resultOf {
                        sessionRepository.deleteChatMessages(
                            sessionId, messageIds, includeFollowing, sourceTree, storageGeneration,
                            stoppedOutboxId = stoppedSend?.outboxId,
                            stoppedAssistantId = stoppedSend?.assistantMessageId?.toString() ?: activeAssistantId,
                            allHistory = allHistory,
                        )
                    }.onError { _, error -> Logger.w("ChatVM", "Could not delete chat messages", error) }.getOrNull()
                }
                if (removed == null) {
                    if (isReplyArtifactContextCurrent(sessionId, switchToken, storageGeneration) &&
                        _state.value.errors.none { it.message == failureMessage }
                    ) {
                        addError(ChatErrorType.UNKNOWN, failureMessage, isRecoverable = false, showMessageAsSummary = true)
                    }
                    return@launch
                }
                if (allHistory && ProcessWriteGate.generation == storageGeneration && !ProcessWriteGate.restoring) {
                    failedCallReceipts.forgetSession(sessionId)
                    resultOf { PendingToolCallStore.clearForChat(sessionId) }
                        .onError { _, error -> Logger.w("ChatVM", "Could not clear unfinished calls for the reset conversation", error) }
                    cancelPendingApprovalsForSession(sessionId)
                }
                sessionMemoryCache.remove(sessionId)
                state.first { displayedSessionId(it) != sessionId || !it.isSwitchingSession }
                if (displayedSessionId() != sessionId || ProcessWriteGate.generation != storageGeneration || ProcessWriteGate.restoring) return@launch

                val tree = _conversationTree.value.removeMessages(removed)
                _conversationTree.value = tree
                _messages.update { messages -> messages.filterNot { it.id in removed } }
                messageController.rebuildConversationTree(previousOverride = tree)
                val removedTexts = sourceTree.allFlatMessages.asSequence()
                    .filter { it.id in removed && it.role == MessageRole.USER }
                    .mapTo(HashSet()) { it.content }
                val resetReply = allHistory || _state.value.replyingTo?.id in removed
                _state.update { current ->
                    val ids = removed.mapTo(HashSet()) { it.toString() }
                    val selected = current.selectedMessageIds - ids - (if (fromSelection) messageIds else emptySet())
                    current.afterMessageRemoval(removed, removedTexts, allHistory).copy(
                        errors = current.errors.filterNot {
                            it.message == failureMessage || it.retryTarget?.questionId in removed ||
                                it.retryTarget?.editedReplyId in removed
                        },
                        selectionMode = !allHistory && current.selectionMode && (selected.isNotEmpty() || !fromSelection),
                        selectedMessageIds = if (allHistory) emptySet() else selected,
                        pendingToolCallCount = if (allHistory) 0 else current.pendingToolCallCount,
                        hasMoreHistory = !allHistory && current.hasMoreHistory,
                        lastHistoryLoadCount = if (allHistory) 0 else current.lastHistoryLoadCount,
                    )
                }
                if (resetReply) persistDraftDebounced(_state.value.input, immediate = true)
                if (switchGuard.currentToken() == switchToken) onSuccess()
            } finally {
                if (stopGeneration) generationController.endMessageDeletion(sessionId)
                deletingChatSessions.remove(sessionId)
            }
        }
    }

    // ── B7-01: 消息多选批量操作 ──────────────────────────────────────────

    fun setSelectionMode(enabled: Boolean) {
        _state.update {
            it.copy(
                selectionMode = enabled,
                selectedMessageIds = if (enabled) it.selectedMessageIds else emptySet(),
            )
        }
    }

    fun toggleMessageSelection(messageId: Uuid) {
        _state.update {
            val id = messageId.toString()
            it.copy(
                selectedMessageIds =
                if (id in it.selectedMessageIds) {
                    it.selectedMessageIds - id
                } else {
                    it.selectedMessageIds + id
                },
            )
        }
    }

    fun selectAllMessages(ids: Collection<String>) {
        _state.update { it.copy(selectedMessageIds = ids.toSet()) }
    }

    /** B7-03: 滚动到底部时标记当前会话已读。 */
    fun markSessionRead() {
        val sessionId = displayedSessionId() ?: return
        // 新会话消息可能尚未加载（_messages 为空），此时也必须按 messageCount 标记已读，
        // 否则 lastReadCount 一直为 0，messageCount - lastReadCount > 0，新会话永远显示“未读 1”。
        viewModelScope.launch {
            val session = _state.value.sessions.find { it.id == sessionId }
            val last = _messages.value.lastOrNull()
            val readCount = session?.messageCount?.coerceAtLeast(_messages.value.size) ?: _messages.value.size
            sessionRepository.updateLastReadMessage(sessionId, last?.id?.toString() ?: "", readCount)
        }
    }

    fun deleteSelectedMessages(
        ids: Set<String> = _state.value.selectedMessageIds,
        sessionId: String? = displayedSessionId(),
    ) = deleteChatMessages(ids, fromSelection = true, expectedSessionId = sessionId)

    fun favoriteSelectedMessages() {
        val ids = _state.value.selectedMessageIds
        if (ids.isEmpty()) return
        val sessionId = displayedSessionId() ?: return
        val token = switchGuard.currentToken()
        viewModelScope.launch {
            val result = writeFavorites(ids, MessageFavoriteChange.SetFavorite(true), activeSession = sessionId) ?: return@launch
            if (displayedSessionId() != sessionId || switchGuard.isStale(token)) return@launch
            _state.update { current ->
                val remaining = current.selectedMessageIds - ids
                current.copy(selectionMode = current.selectionMode && remaining.isNotEmpty(), selectedMessageIds = remaining)
            }
            val total = result.messages.size
            val added = result.changed
            val saved = when {
                total == 0 -> null
                added == 0 -> appContext.getString(R.string.chat_favorite_selected_all_exist, total)
                added == total -> appContext.getString(R.string.chat_favorite_selected_ok, added)
                else -> appContext.getString(R.string.chat_favorite_selected_partial, added, total - added)
            }
            val unavailable = (ids.size - total).takeIf { it > 0 }?.let {
                appContext.getString(R.string.chat_favorite_selected_unavailable, it)
            }
            MuseToast.show(listOfNotNull(saved, unavailable).joinToString("\n"))
        }
    }

    // ── Phase 9.1 (M13): 文件夹分组 CRUD ──────────────────────────────────

    /** 新建文件夹。 */
    internal suspend fun createFolder(name: String) = miscCoordinator.createFolder(name)

    internal suspend fun moveFolder(id: String, parentId: String?) = miscCoordinator.moveFolder(id, parentId)

    /** 重命名文件夹。 */
    internal suspend fun renameFolder(id: String, name: String) = miscCoordinator.renameFolder(id, name)

    /** 删除文件夹(关联会话移到未分组)。 */
    internal suspend fun deleteFolder(id: String) = miscCoordinator.deleteFolder(id)

    /** 切换文件夹展开/折叠状态。 */
    fun toggleFolderExpanded(id: String, expanded: Boolean) = miscCoordinator.toggleFolderExpanded(id, expanded)

    /** 移动会话到文件夹(folderId=null = 移到未分组)。 */
    internal suspend fun moveSessionToFolder(sessionId: String, sourceFolderId: String, destinationFolderId: String?) =
        miscCoordinator.moveSessionToFolder(sessionId, sourceFolderId, destinationFolderId)

    internal val conversationListActions = ConversationListActions(
        rename = { id, title ->
            resultOf { sessionRepository.renameTaskConversation(id, title) }
                .onError { _, error -> Logger.w("ChatVM", "Could not rename the task conversation", error) }
                .getOrNull() == true
        },
        setPinned = { id, pinned ->
            resultOf { sessionRepository.setSessionPinned(id, pinned) }
                .onError { _, error -> Logger.w("ChatVM", "Could not change the conversation pin", error) }
                .getOrNull() == true
        },
        move = ::moveSessionToFolder,
        edit = { operation, id ->
            viewModelScope.async { id in sessionController.applyTaskSessionEdit(operation, setOf(id)) }.await()
        },
        reorder = ::reorderPinnedSessions,
    )

    private suspend fun reorderPinnedSessions(ids: List<String>): Boolean =
        resultOf { sessionRepository.reorderPinnedSessions(ids) }
            .onError { _, error -> Logger.w("ChatVM", "Could not save the pinned conversation order", error) }
            .getOrNull() == true

    /**
     * Phase 8.4: 切换联网搜索开关(InputBar 上的图标按钮)。
     * 仅改 UI 即时反馈 + 持久化到 settings(下次启动恢复)。
     */
    fun toggleWebSearch() = settingsController.toggleWebSearch()

    fun setWebSearchEnabled(enabled: Boolean) = settingsController.setWebSearchEnabled(enabled)

    /** v0.39: 切换深度思考开关(仅运行时状态,不持久化,下次进入会话恢复助手默认)。 */
    fun toggleDeepThinking() = settingsController.toggleDeepThinking()

    internal fun setConversationReasoning(level: ReasoningLevel?, expectedSessionId: String?) {
        _state.update { snapshot ->
            val session = effectiveGenerationSessionId(snapshot) ?: return@update snapshot
            if (session != expectedSessionId || snapshot.isSwitchingSession || snapshot.isStreaming ||
                snapshot.isDrawMode
            ) return@update snapshot
            val key = snapshot.reasoningKey(session)
            snapshot.copy(
                reasoningSelections = if (level == null) snapshot.reasoningSelections - key
                    else snapshot.reasoningSelections + (key to level),
            )
        }
    }

    internal fun acceptsImagesDirectly(model: io.zer0.ai.core.Model): Boolean = visionBridge.supportsVision(model)

    internal fun previewConversationReasoning(snapshot: ChatUiState): io.zer0.muse.data.ReasoningDecision {
        val session = effectiveGenerationSessionId(snapshot)
        val binding = streamCoordinator.resolveModelBinding(
            snapshot = snapshot,
            assistant = snapshot.currentAssistant,
            modelOverride = session?.let(generationState.sessionModelOverrides::get),
            providerOverride = session?.let(generationState.sessionProviderOverrides::get),
            fallbackModelId = generationState.globalSelectedModelId,
            fallbackProviderId = generationState.globalActiveProviderId,
        )
        return io.zer0.muse.data.ThinkingPolicyResolver.resolve(
            requestedReasoning(snapshot, snapshot.currentAssistant),
            binding.model,
            binding.providerConfig,
        )
    }

    /** v1.43: 选中产物卡片,打开 ArtifactViewerDialog。 */
    fun selectArtifact(artifact: io.zer0.muse.data.artifact.ArtifactEntity) = mediaController.selectArtifact(artifact)

    /** v1.43: 关闭产物卡片查看弹窗。 */
    fun dismissArtifactViewer() = mediaController.dismissArtifactViewer()

    internal data class ReplyChecklistDraft(
        val source: MessageEntity,
        val items: List<ArtifactChecklistItem>,
        val switchToken: Int,
        val generation: Long,
    )

    private val _replyChecklistDraft = MutableStateFlow<ReplyChecklistDraft?>(null)
    internal val replyChecklistDraft = _replyChecklistDraft.asStateFlow()
    private var replyChecklistRequest: Job? = null

    internal fun prepareReplyChecklist(messageId: String) {
        val sessionId = displayedSessionId() ?: return
        val switchToken = switchGuard.currentToken()
        val generation = ProcessWriteGate.generation
        replyChecklistRequest?.cancel()
        _replyChecklistDraft.value = null
        replyChecklistRequest = viewModelScope.launch {
            resultOf {
                val source = sessionRepository.getMessageById(messageId)
                if (!isReplyArtifactContextCurrent(sessionId, switchToken, generation)) return@launch
                if (source == null || source.sessionId != sessionId || source.superseded || source.deletedAt != null ||
                    !source.role.equals(MessageRole.ASSISTANT.name, ignoreCase = true)
                ) {
                    MuseToast.show(appContext.getString(R.string.artifact_checklist_source_unavailable))
                    return@launch
                }
                val existing = artifactRepository.replyChecklist(sessionId, messageId)
                if (!isReplyArtifactContextCurrent(sessionId, switchToken, generation)) return@launch
                if (existing != null) {
                    selectArtifact(existing)
                    return@launch
                }
                val items = ArtifactChecklist.initialItems(InternalMarkupSanitizer.exportContent(source.content))
                if (items.isEmpty()) {
                    MuseToast.show(appContext.getString(R.string.artifact_checklist_empty_reply))
                } else {
                    _replyChecklistDraft.value = ReplyChecklistDraft(source, items, switchToken, generation)
                }
            }.onError { _, cause ->
                Logger.w("ChatVM", "Could not prepare reply checklist: " + cause?.javaClass?.simpleName)
                if (isReplyArtifactContextCurrent(sessionId, switchToken, generation)) {
                    MuseToast.show(appContext.getString(R.string.artifact_checklist_save_error))
                }
            }
        }
    }

    internal fun dismissReplyChecklist(draft: ReplyChecklistDraft) {
        _replyChecklistDraft.compareAndSet(draft, null)
    }

    internal fun isReplyChecklistContextCurrent(draft: ReplyChecklistDraft): Boolean =
        isReplyArtifactContextCurrent(draft.source.sessionId, draft.switchToken, draft.generation)

    private fun isReplyArtifactContextCurrent(sessionId: String, switchToken: Int, generation: Long): Boolean =
        displayedSessionId() == sessionId && switchGuard.currentToken() == switchToken &&
            !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation

    internal suspend fun confirmReplyChecklist(
        draft: ReplyChecklistDraft,
        title: String,
        items: List<ArtifactChecklistItem>,
    ): Boolean {
        if (_replyChecklistDraft.value !== draft || !isReplyChecklistContextCurrent(draft)) return false
        val saved = artifactRepository.createChecklist(draft.source, title, items, draft.generation) ?: return false
        if (_replyChecklistDraft.compareAndSet(draft, null) && isReplyChecklistContextCurrent(draft)) {
            selectArtifact(saved)
        }
        return true
    }

    internal data class ReplyPresentationDraft(
        val source: MessageEntity,
        val preview: ArtifactEntity,
        val switchToken: Int,
        val generation: Long,
    )

    private val _replyPresentationDraft = MutableStateFlow<ReplyPresentationDraft?>(null)
    internal val replyPresentationDraft = _replyPresentationDraft.asStateFlow()
    private var replyPresentationRequest: Job? = null

    internal fun prepareReplyPresentation(messageId: String) {
        val sessionId = displayedSessionId() ?: return
        val switchToken = switchGuard.currentToken()
        val generation = ProcessWriteGate.generation
        replyPresentationRequest?.cancel()
        _replyPresentationDraft.value = null
        replyPresentationRequest = viewModelScope.launch {
            resultOf {
                val source = sessionRepository.getMessageById(messageId)
                if (!isReplyArtifactContextCurrent(sessionId, switchToken, generation)) return@launch
                if (source == null || source.sessionId != sessionId || source.superseded || source.deletedAt != null ||
                    !source.role.equals(MessageRole.ASSISTANT.name, ignoreCase = true)
                ) {
                    MuseToast.show(appContext.getString(R.string.deck_source_unavailable))
                    return@launch
                }
                val existing = artifactRepository.replyPresentation(sessionId, messageId)
                if (!isReplyArtifactContextCurrent(sessionId, switchToken, generation)) return@launch
                if (existing != null) {
                    selectArtifact(existing)
                    return@launch
                }
                val deck = PresentationDeck.fromOutline(
                    InternalMarkupSanitizer.exportContent(source.content),
                    appContext.getString(R.string.deck_title),
                )
                if (deck == null) {
                    MuseToast.show(appContext.getString(R.string.deck_outline_invalid))
                } else {
                    val preview = deck.asReplyArtifact(sessionId, messageId)
                    _replyPresentationDraft.value = ReplyPresentationDraft(source, preview, switchToken, generation)
                }
            }.onError { _, cause ->
                Logger.w("ChatVM", "Could not prepare reply presentation: " + cause?.javaClass?.simpleName)
                if (isReplyArtifactContextCurrent(sessionId, switchToken, generation)) {
                    MuseToast.show(appContext.getString(R.string.deck_prepare_failed))
                }
            }
        }
    }

    internal fun dismissReplyPresentation(draft: ReplyPresentationDraft) {
        _replyPresentationDraft.compareAndSet(draft, null)
    }

    internal fun isReplyPresentationContextCurrent(draft: ReplyPresentationDraft): Boolean =
        isReplyArtifactContextCurrent(draft.source.sessionId, draft.switchToken, draft.generation)

    internal suspend fun confirmReplyPresentation(draft: ReplyPresentationDraft, deck: PresentationDeck): ArtifactEntity? {
        if (_replyPresentationDraft.value !== draft || !isReplyPresentationContextCurrent(draft)) return null
        return artifactRepository.createReplyPresentation(draft.source, deck, draft.generation)
    }

    /** v1.43: 观察某条消息关联的产物卡片列表。 */
    fun observeArtifactsByMessage(messageId: String): kotlinx.coroutines.flow.Flow<List<io.zer0.muse.data.artifact.ArtifactEntity>> =
        mediaController.observeArtifactsByMessage(messageId)

    fun observeArtifactsByMessages(messageIds: List<String>): Flow<List<ArtifactEntity>> =
        mediaController.observeArtifactsByMessages(messageIds)

    /** v1.45: 缓存列表滚动位置,切页/后台后恢复。 */
    fun onListScrollPositionChanged(index: Int, offset: Int) = messageController.onListScrollPositionChanged(index, offset)

    /**
     * v2.6.7: 从聊天页横幅一键恢复工具执行。
     *
     * 用户打开「暂停工具执行」后，每个工具都只会回「已暂停、本轮未执行真实操作」，
     * 看上去很像联网/工具坏了。横幅给一个一键关掉的出口，不必再去翻设置。
     */
    fun resumeToolExecution() {
        viewModelScope.launch {
            resultOf { settings.updateChatPreferences { it.copy(pauseToolExecution = false) } }
                .onError { msg, _ -> Logger.w("ChatVM", "resumeToolExecution 失败: $msg") }
        }
    }

    /** v1.45: 切换指定消息 mood 块的展开/折叠状态。 */
    fun toggleMessageMoodExpanded(messageId: String) = messageController.toggleMessageMoodExpanded(messageId)

    /** v1.45: 切换指定消息 reasoning 块的展开/折叠状态。 */
    fun toggleMessageReasoningExpanded(messageId: String) = messageController.toggleMessageReasoningExpanded(messageId)

    /** v1.64: 切换指定消息 reflection 块的展开/折叠状态。 */
    fun toggleMessageReflectionExpanded(messageId: String, defaultExpanded: Boolean? = null) =
        messageController.toggleMessageReflectionExpanded(messageId, defaultExpanded)

    /** v2.4.6: 切换指定消息译文块的展开/折叠状态。 */
    fun toggleMessageTranslationExpanded(messageId: String) = messageController.toggleMessageTranslationExpanded(messageId)

    /** 更新指定消息过程时间线的展开状态（思考块 / 工具组 / 单步操作）。 */
    fun setMessageProcessExpansion(messageId: String, expansion: ReplyProcessExpansion) =
        messageController.setMessageProcessExpansion(messageId, expansion)

    /**
     * 播放或暂停已有语音条，或为消息合成新语音条。
     *
     *  - 若消息已绑定可用语音条 → 直接点按播放/暂停；
     *  - 若未绑定 → 后台合成为本地语音条后静默展示（默认点按才播，不再直接后台干念）。
     */
    fun toggleTts(messageId: Uuid, content: String) {
        val existingUri = _messages.value.firstOrNull { it.id == messageId }?.voiceUri?.takeIf { it.isNotBlank() }
        val resolvedExisting = existingUri?.let { voiceMessageStore?.resolve(it) }
        if (resolvedExisting == null && _state.value.speakingMessageId != messageId && !ttsManager.isEngineAvailable()) {
            MuseToast.show(
                appContext.getString(
                    if (ttsManager.initFailedState.value) {
                        R.string.speech_tts_init_failed
                    } else {
                        R.string.tts_not_ready
                    },
                ),
            )
            return
        }
        audioCoordinator.toggleTts(messageId, content, ::reportError)
    }

    /** 回复完成后若开启了「自动附带语音条」，在后台合成为点按才播的对话语音条。 */
    private fun maybeGenerateAutoVoiceBar(assistantId: String, sessionId: String, messageId: Uuid) {
        if (voiceMessageStore == null) return
        if (voiceState.state.value != VoiceConversationState.IDLE) return
        if (!ttsManager.isEngineAvailable()) return
        viewModelScope.launch {
            val enabled = runCatching {
                io.zer0.muse.data.assistant.VoiceReplyPolicyStore.of(appContext).autoVoiceBarFor(assistantId)
            }.getOrDefault(false)
            if (!enabled) return@launch
            val msg = _messages.value.firstOrNull { it.id == messageId }
                ?: sessionRepository.getMessageAsUiMessage(messageId.toString())
                ?: return@launch
            if (!msg.voiceUri.isNullOrBlank()) return@launch
            val speakable = io.zer0.muse.transformer.InternalMarkupSanitizer.exportContent(msg.content)
            if (speakable.isBlank()) return@launch
            audioCoordinator.synthesizeVoiceBarForMessage(
                sessionId = sessionId,
                messageId = messageId,
                rawContent = speakable,
                notifyReady = false,
                voice = assistantRepository.getById(assistantId)?.roleVoiceSettings()?.speech?.takeIf { it.valid },
            )
        }
    }

    /** 将本轮回复末尾模型判断需要主动跟进的 `<proactive_thought>` 写入牵挂账本（含可选定时唤醒）。 */
    private fun persistExtractedProactiveThoughts(
        memoryScope: io.zer0.memory.runtime.MemoryScopeKey,
        sessionId: String,
        messageId: Uuid,
        rawContent: String,
        isAuthorized: () -> Boolean,
    ) {
        val repo = proactiveThoughtRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val scheduler = org.koin.core.context.GlobalContext.getOrNull()
                ?.let { runCatching { it.get<io.zer0.muse.proactive.ProactiveScheduler>() }.getOrNull() }
            io.zer0.muse.proactive.ProactiveThoughtRecorder.persistFromModelOutput(
                repo = repo,
                scheduler = scheduler,
                assistantId = memoryScope.assistantId,
                sourceIdPrefix = "turn_$messageId",
                rawContent = rawContent,
                memoryScope = memoryScope,
                sessionId = sessionId,
                isAuthorized = isAuthorized,
            )
        }
    }

    /** Phase 8.7: 停止当前朗读(切换会话/退出页面时调用)。v1.105: 委托至 [ChatAudioCoordinator]。 */
    fun stopTts() {
        audioCoordinator.stopTts()
    }

    // ── v1.91: 流式 ASR(v1.105 委托至 ChatAudioCoordinator)─────────────

    /** v1.91: 开始流式录音识别。v1.105: 委托至 [ChatAudioCoordinator]。 */
    fun startStreamingAsr(): Boolean {
        val recipient = composerRecipient() ?: return false
        return audioCoordinator.startStreamingAsr { composerRecipient() == recipient }
    }

    /** v1.91: 停止流式录音,等待最后结果。v1.105: 委托至 [ChatAudioCoordinator]。 */
    fun stopStreamingAsr() {
        if (composerRecipient() == null) audioCoordinator.disposeAsr()
        else audioCoordinator.stopStreamingAsr()
    }

    /** v1.91: 取消流式录音(恢复原始输入框文本)。v1.105: 委托至 [ChatAudioCoordinator]。 */
    fun cancelStreamingAsr() {
        audioCoordinator.cancelStreamingAsr()
    }

    /** v1.91: 释放 ASR Controller(会话切换/ViewModel 销毁时)。v1.105: 委托至 [ChatAudioCoordinator]。 */
    fun disposeAsr() {
        audioCoordinator.disposeAsr()
    }

    /**
     * Phase 9.3 (M2): 保存 ASR 配置。v1.105: 委托至 [ChatAudioCoordinator]。
     *
     * ⚠️ 入参必须是用户编辑后的原始配置(来自 `settings.asrConfigFlow` 或设置页).
     * **不得传入 `state.asrConfig`** —— 那个副本可能已被供应商配置覆盖(跟随供应商时
     * baseUrl/apiKey/model 取供应商值),落盘会把供应商密钥写进 `asr_config_json`。
     */
    fun saveAsrConfig(config: io.zer0.muse.asr.AsrConfig) {
        audioCoordinator.saveAsrConfig(config)
    }

    /**
     * Phase 9.3 (M2): 判断当前是否应走 API 录音路径(而非系统 Intent)。
     * v1.105: 委托至 [ChatAudioCoordinator]。
     */
    fun shouldUseApiRecording(): Boolean {
        return audioCoordinator.shouldUseApiRecording()
    }

    // ── 语音对话模式(完整 ASR + AI + TTS 循环)──────────────────────────────

    /**
     * 进入语音对话模式:开始首轮 LISTENING 并启动状态机循环观察。
     *
     * 前置条件:
     *  - RECORD_AUDIO 权限已授予(UI 层负责检查/申请)
     *  - ASR API 已配置([shouldUseApiRecording] 返回 true),否则报错退出
     *
     * 状态流转:IDLE → LISTENING(启动 ASR)→ 用户点「结束」→ THINKING →
     * SPEAKING(TTS 朗读)→ LISTENING(连续对话)→ ...
     *
     * 本段输入何时结束由用户决定:ASR 不会把“录音结束”自动当成提交信号。
     */
    fun startVoiceConversation() = mediaController.startVoiceConversation()

    /**
     * 退出语音对话模式:停止 ASR/TTS,取消循环观察协程,状态归零。
     *
     * 调用时机:用户点击关闭按钮(X)、页面退出、ViewModel 销毁。
     */
    fun stopVoiceConversation() = mediaController.stopVoiceConversation()

    /**
     * 中断当前语音对话状态(用户点击主按钮)。
     *
     * 行为:
     *  - LISTENING:停止 ASR,丢弃当前转写
     *  - THINKING:停止 ASR + 停止 AI 生成
     *  - SPEAKING:停止 TTS 朗读
     *  - IDLE:无操作
     *
     * 中断后状态回到 IDLE,等待用户再次点击主按钮开始新一轮对话。
     */
    fun interruptVoiceConversation() = mediaController.interruptVoiceConversation()

    /**
     * 语音对话主按钮(非按住式 toggle)：
     *  - IDLE：开始一轮对话
     *  - LISTENING 且正在录音：结束本段输入并提交
     *  - LISTENING 但未在录音：重新开始录音
     *  - THINKING / SPEAKING：中断当前回复
     */
    fun toggleVoiceConversation() = mediaController.toggleVoiceConversation()

    /**
     * 启动一轮 ASR 录音,识别文本通过回调写入 [_voiceConversationTranscript]。
     *
     * 注意:不写入输入框字段(语音对话模式不走 InputBar 文本流),
     * 与 [io.zer0.muse.ui.chat.ChatAudioCoordinator.startStreamingAsr] 区分。
     */
    /** 语音对话循环观察协程已迁至 ChatMediaController。 */

    /**
     * 启动状态机循环观察协程:监听 ASR/流式/TTS 状态切换,自动驱动状态机循环。
     *
     * 三个观察点(单一 collect,内部分支处理):
     *  1. LISTENING 期间 ASR isRecording 由 true → false：仅当用户已显式结束本段输入(已先置
     *     pendingCommit)时取本轮累积文本提交 → THINKING；否则(Error / 服务端收尾 / 空文本)
     *     不发消息，已累积文本保留，回到 LISTENING 重新收音（累积为空才给「再说一次」轻提示）
     *  2. THINKING 状态下 isStreaming 由 true → false：AI 回复完成，取最后一条 assistant 消息调 TTS → SPEAKING
     *  3. SPEAKING 状态下 isSpeaking 由 true → false：TTS 朗读完成，恢复录音 → LISTENING(连续对话)
     *
     * THINKING / SPEAKING 期间麦克风保持关闭(TTS 不自录)，只在回到 LISTENING 时重开。
     *
     * 协程在 [stopVoiceConversation] / [interruptVoiceConversation] 时被 cancel。
     */
    /** 语音对话状态机循环观察协程已迁至 ChatMediaController。 */

    /** 查询系统 TTS 可用声音列表(切换语音 Bottom Sheet 用)。 */
    fun getAvailableTtsVoices(): List<android.speech.tts.Voice> = mediaController.getAvailableTtsVoices()

    /** 当前生效的 TTS 声音名称(用于切换语音 Sheet 标记选中项)。 */
    fun currentTtsVoiceName(): String = mediaController.currentTtsVoiceName()

    /**
     * 切换 TTS 声音:立即应用到 TtsManager,并持久化到 Settings(下次启动仍生效)。
     *
     * @param voiceName 系统 TTS Voice 的 name(来自 [getAvailableTtsVoices])
     */
    fun setTtsVoice(voiceName: String) = mediaController.setTtsVoice(voiceName)

    /**
     * Phase 8.4: 保存 Web 搜索配置(Settings 页编辑后调用)。
     * Phase 8.5 修复:同步调用 CompositeWebSearchService.updateConfig 使运行时切换立即生效。
     */
    fun saveWebSearchConfig(config: WebSearchConfig) {
        viewModelScope.launch {
            // v1.117: 改用 resultOf 避免吞 CancellationException(saveWebSearchConfig 是 suspend)
            resultOf { settings.saveWebSearchConfig(config) }
            // 同步刷新运行时 service,避免下次 search 仍用启动时旧 config
            (webSearchService as? io.zer0.muse.web.CompositeWebSearchService)?.updateConfig(config)
        }
    }

    // ── Phase 8.5: QuickMessages / Lorebook / PromptInjection ────────────

    /**
     * Phase 8.5: 插入快捷消息到输入框。
     * 支持 {{input}} / {{clipboard}} / {{date}} 模板变量替换。
     * 若模板包含 {{input}},替换为当前输入框内容;否则追加到输入框末尾。
     */
    fun insertQuickMessage(quickMessage: QuickMessageEntity, clipboardText: String = "") {
        val currentInput = _state.value.input
        val newInput = quickMessageRepository.insertInDraft(quickMessage.content, currentInput, clipboardText)
        if (currentInput != newInput) updateInput(newInput)
    }

    internal suspend fun insertCurrentQuickMessage(
        shown: QuickMessageEntity,
        recipient: String,
        readClipboard: suspend () -> String,
    ): Boolean {
        fun isEligible(entry: QuickMessageEntity): Boolean {
            val assistant = snapshot.currentAssistant
            val boundIds = assistant?.let { parseIdList(it.quickMessageIdsJson) }.orEmpty().map(String::trim)
                .filter(String::isNotBlank).toSet()
            return composerRecipient() == recipient && displayedSessionId() !in deletingChatSessions &&
                entry == shown && entry.enabled && entry.isInQuickMessageScope(assistant?.id ?: "default", boundIds)
        }

        val live = quickMessageRepository.getById(shown.id) ?: return false
        if (!isEligible(live)) return false
        val clipboard = if (quickMessageUsesClipboard(live.content)) {
            val text = readClipboard()
            val checked = quickMessageRepository.getById(live.id) ?: return false
            if (!isEligible(checked)) return false
            text
        } else {
            ""
        }
        val input = snapshot.input
        val filled = quickMessageRepository.insertInDraft(live.content, input, clipboard)
        if (filled.isBlank() || VerificationPrivacy.refuseInput(filled)) return false
        if (filled != input) updateInput(filled)
        return true
    }

    internal fun applyChatDraft(
        content: String,
        sessionId: String?,
        isAgentMode: Boolean,
        replaceInput: String?,
        imageBase64: String? = null,
    ): Boolean {
        if (isComposerQueueChanging) return false
        val current = _state.value
        if (current.isAgentMode != isAgentMode || displayedSessionId(current) != sessionId) return false
        if (replaceInput != null && current.input != replaceInput) return false
        if (content.isBlank()) return false
        val input = if (replaceInput != null || current.input.isBlank()) content else "${current.input}\n\n$content"
        if (VerificationPrivacy.refuseInput(input)) {
            MuseToast.show(VerificationPrivacy.USER_ONLY)
            return false
        }
        updateInput(input, imageBase64)
        return true
    }

    /** Phase 8.5: 解析 Assistant.quickMessageIdsJson / lorebookIdsJson / modeInjectionIdsJson。 */
    private fun parseIdList(json: String): List<String> = runCatching { idListJson.decodeFromString<List<String>>(json) }
        .getOrDefault(emptyList())

    /** ST-01: 收藏列表加载失败后的重试入口。 */
    fun retryLoadFavorites() = loadFavorites()

    /** ST-01: 归档会话列表加载失败后的重试入口。 */
    fun retryLoadArchivedSessions() = loadArchivedSessions()

    /** ST-01: 观察跨会话收藏消息,失败时记录 [favoritesError] 供收藏页错误态展示。 */
    private fun loadFavorites() {
        favoriteObserverJob?.cancel()
        _state.update { it.copy(isFavoritesLoading = true, favoritesError = null) }
        favoriteObserverJob = viewModelScope.launch {
            try {
                sessionRepository.observeAllFavorites().collect { (favs, olderVersionIds, originalIds) ->
                    val tags = favs.mapNotNull { it.favoriteTag }.distinct().sorted()
                    _state.update { current ->
                        val filter = current.favoriteTagFilter.takeIf { group -> favs.any { group.matches(it.favoriteTag) } }
                            ?: FavoriteTagFilter.All
                        current.copy(
                            favoriteMessages = favs,
                            staleFavoriteIds = olderVersionIds,
                            favoriteStorageIds = originalIds,
                            favoriteTags = tags,
                            favoriteTagFilter = filter,
                            isFavoritesLoading = false,
                            favoritesError = null,
                        )
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w("ChatVM", "Could not read message favorites", e)
                _state.update {
                    it.copy(
                        isFavoritesLoading = false,
                        favoritesError = appContext.getString(R.string.common_load_failed),
                    )
                }
            }
        }
    }

    /** ST-01: 观察已归档会话,失败时记录 [archivedSessionsError] 供归档页错误态展示。 */
    private fun loadArchivedSessions() {
        archivedObserverJob?.cancel()
        _state.update { it.copy(isArchivedSessionsLoading = true, archivedSessionsError = null) }
        archivedObserverJob = viewModelScope.launch {
            try {
                sessionRepository.observeArchived().collect { archived ->
                    _state.update { it.copy(archivedSessions = archived, isArchivedSessionsLoading = false, archivedSessionsError = null) }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w("ChatVM", "Could not load archived conversations", e)
                _state.update {
                    it.copy(isArchivedSessionsLoading = false, archivedSessionsError = appContext.getString(R.string.common_load_failed))
                }
            }
        }
    }

    private suspend fun persistCheckpointAndReleaseOutbox(
        state: StreamRunState,
        sessionId: String,
        userMessageId: String,
        assistantMessageId: String,
        content: String,
        createdAt: Long,
    ) {
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != state.storageGeneration ||
            state.sessionId != sessionId || state.currentAssistantId.toString() != assistantMessageId ||
            chatGenerationManager.activeGenerations.value[sessionId]?.generationId != state.generationIdentity.generationId
        ) throw kotlinx.coroutines.CancellationException("Chat checkpoint owner changed")
        val pendingOutboxId = state.outboxId
        val payload = if (state.isRegeneratedReply) content else {
            io.zer0.muse.data.session.ChatCheckpointBody(
                state.inputState.currentAssistant?.id ?: state.session?.assistantId ?: "default",
                state.spaceId,
                content,
                state.generationIdentity.generationId,
                agentSession = state.inputState.isAgentMode,
            ).encode(sessionId, userMessageId, assistantMessageId, createdAt)
        }
        val checkpoint = resultOf {
            if (pendingOutboxId != null) {
                sessionRepository.upsertGenerationCheckpointAndDeleteOutbox(
                    sessionId = sessionId,
                    userMessageId = userMessageId,
                    assistantMessageId = assistantMessageId,
                    content = payload,
                    createdAt = createdAt,
                    outboxId = pendingOutboxId,
                )
            } else {
                sessionRepository.upsertGenerationCheckpoint(
                    sessionId = sessionId,
                    userMessageId = userMessageId,
                    assistantMessageId = assistantMessageId,
                    content = payload,
                    createdAt = createdAt,
                    isRegeneratedReply = state.isRegeneratedReply && assistantMessageId == state.assistantId.toString(),
                )
            }
        }.onError { msg, _ -> Logger.w("ChatVM", "generation checkpoint 写入失败: $msg") }
        if (pendingOutboxId != null) {
            // The provider or a tool may have side effects once generation starts.
            checkpoint.onError { message, cause -> throw ChatCheckpointWriteFailure(cause ?: IllegalStateException(message)) }
            state.outboxId = null
        }
    }
}

internal suspend fun commitDeferredReceipt(
    sessionId: String,
    unowned: Boolean,
    existingOwner: String?,
    commit: suspend () -> Boolean,
    acknowledge: suspend () -> Unit,
) {
    val committed = if (existingOwner == null) commit() else unowned || existingOwner == sessionId
    if (committed) acknowledge()
}

internal fun delegationProblem(state: ChatUiState, recipient: String?): Int? {
    if (state.isDrawMode) return R.string.bot_exit_draw_first
    if (state.isStreaming || state.isSwitchingSession || recipient == null) return R.string.bot_chat_busy
    if (state.isAgentMode || state.currentSessionId.isNullOrBlank()) return R.string.delegation_source_unavailable
    return null
}

internal suspend fun composerWriteSucceeded(write: Deferred<Boolean>?): Boolean = try {
    write?.await() == true
} catch (cancelled: kotlinx.coroutines.CancellationException) {
    if (!kotlinx.coroutines.currentCoroutineContext().isActive) throw cancelled
    false
}
