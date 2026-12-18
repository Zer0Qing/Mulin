package io.zer0.muse.ui.chat

import io.zer0.ai.core.ConversationContextAuthorization
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.ToolDefinition
import io.zer0.ai.core.UIMessage
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.chat.ReasoningTimer
import io.zer0.muse.data.ExperimentsConfig
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.chat.forChatRequest
import io.zer0.muse.data.chat.isEmptyChatReply
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.skill.SkillEntity
import io.zer0.muse.privacy.PiiGuard
import io.zer0.muse.transformer.ContextCheckpointMerge
import io.zer0.muse.transformer.TransformContext
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource
import kotlin.uuid.Uuid

/**
 * 流式生成过程中的可变状态容器。
 *
 * v1.97: builder/reasoningBuilder/currentAssistantId/piiMask 提到 try 块外声明(现收入本类),
 * 让 catch 块也能访问 —— 切页后 catch 块用 builder 内容 + currentAssistantId 构造部分回复落盘,
 * PII Guard 还原占位符避免 [PHONE_001] 等占位符被持久化到数据库。
 *
 * v1.0.27 Phase 4-A.1: 从 ChatViewModel 内部 private class 抽出到独立文件,可见性改为 internal,
 * 以便 ChatStreamCoordinator 接管流式 6 步准备函数后能直接访问 state 字段。
 * ChatViewModel 仍保留 StreamRunState 实例化与 catch 块访问,until 后续 step 把 catch 也移走。
 */
internal class StreamRunState(
    val sessionId: String,
    val assistantId: Uuid,
    val isNewBranch: Boolean,
    val inputState: ChatUiState,
    inputHistory: List<UIMessage>,
    val spaceId: String?,
    val submittedRoute: SubmittedChatRoute? = null,
    attachmentDocIds: Set<String> = emptySet(),
    val isReplyContinuation: Boolean = false,
    val isRegeneratedReply: Boolean = false,
    val editedQuestionId: Uuid? = null,
    val allowDeviceFacts: Boolean = false,
) {
    val inputHistory: List<UIMessage> = inputHistory.toList()
    val sessionAttachments: Set<String> = attachmentDocIds.toSet()
    val storageGeneration = ProcessWriteGate.generation
    private val memoryOwner = (inputState.sessions + inputState.archivedSessions)
        .firstOrNull { it.id == sessionId }?.assistantId ?: inputState.currentAssistant?.id ?: "default"
    val memoryAuthorization = io.zer0.memory.runtime.ConversationMemoryAuthorization.capture(memoryOwner, sessionId)
    var memorySourcesCurrent: () -> Boolean = { true }
    var memoryPromptIncluded: Boolean = false
    var deviceFactsIncluded: Boolean = false
    var briefingContinuation: Boolean = false
    var briefingRequestContext: (suspend () -> UIMessage?)? = null

    fun canUseMemory(): Boolean = recoveredTools == null && memoryEnabled &&
        memoryAuthorization?.isCurrent() == true && memorySourcesCurrent()

    suspend fun verifiedBranchHistory(readVisibleIds: suspend (sessionId: String, ids: Set<String>) -> Set<String>): List<UIMessage> {
        val branch = inputHistory.filterNot { it.id == assistantId || it.seq == 0L && it.commitSeq == 0L && it.isEmptyChatReply() }
            .forChatRequest()
        val ids = branch.mapTo(mutableSetOf()) { it.id.toString() }
        check(readVisibleIds(sessionId, ids) == ids) { "The conversation history changed. Open the conversation and try again." }
        return branch
    }

    /**
     * F-12: 本轮生成的统一链路 id — 贯穿 LLM 请求/工具执行/记忆/错误日志与审计,
     * 供 AuditLogPage 按 traceId 检索整条调用链。
     */
    val traceId: String = kotlin.uuid.Uuid.random().toString()

    /** shadow 回合身份，与 provider 的 streamId 分离，旧事件不能跨回合写入。 */
    val turnId: String = kotlin.uuid.Uuid.random().toString()
    val streamId: String = kotlin.uuid.Uuid.random().toString()

    /** 跨生成、LLM 流和工具执行共享的代际身份。traceId 作为本次生成的唯一 generationId。 */
    val generationIdentity: io.zer0.muse.session.GenerationIdentity
        get() = io.zer0.muse.session.GenerationIdentity(
            sessionId = sessionId,
            turnId = turnId,
            generationId = traceId,
            streamId = streamId,
        )
    var shadowTurnStarted: Boolean = false

    // Phase A: prepareHistory
    var streamStartedAt: Long = 0L
    val generationStarted = TimeSource.Monotonic.markNow()

    /** 持久化发送请求的 outbox；首个 generation checkpoint 成功后才删除。 */
    var outboxId: String? = null
    var keepUnansweredRetry: Boolean = false
    var regenerationPrepared: Boolean = false
    var replyPersistenceFailed: Boolean = false
    var sessionTitle: String = ""
    var experiments: ExperimentsConfig = ExperimentsConfig()
    var assistant: AssistantEntity? = null
    var session: SessionEntity? = null
    val allowsAppUiVisibility: Boolean
        get() = allowDeviceFacts && !isRegeneratedReply && editedQuestionId == null && !isReplyContinuation &&
            !inputState.isAgentMode && session?.let { !it.isAgentSession && !it.isMiniPhone && !it.externalA2aSession } == true
    var memoryEnabled: Boolean = false
    var summaryHistory: List<UIMessage> = emptyList()

/**
     * v1.0.79 (F-1): 会话内手动切换的模型 id(覆盖助手专属模型)。
     * 用户在会话里主动切换模型时写入,模型解析优先于 assistant.modelId;
     * 仅内存态,切会话/重启后回到助手专属模型。
     */
    var sessionModelOverride: String? = null

    /** 会话级 Provider 覆盖，与 sessionModelOverride 成对解析。 */
    var sessionProviderOverride: String? = null

    /** 当前请求的自动任务路由;只对本轮生效,不污染会话级手动选择。 */
    var taskRouteSelection: io.zer0.muse.data.SettingsRepository.TaskRouteSelection? = null

    /** 生成启动时捕获的全局回退配置，防止切页后从新会话 UI 快照取错模型。 */
    var fallbackModelId: String? = null
    var fallbackProviderId: String? = null
    var requestedReasoningLevel: ReasoningLevel = ReasoningLevel.OFF
    var reasoningSource = io.zer0.muse.data.ReasoningSource.DEFAULT
    var effectiveTemperature: Float = 0f
    var contextSize: Int = 20

    /** v2.x 导入预热:本轮为导入会话首轮,历史走全量 + token 预算截断(见 WarmupHistory)。 */
    var warmupActive: Boolean = false
    var rawHistory: List<UIMessage> = emptyList()
    var truncatedHistory: List<UIMessage> = emptyList()
    private var verifiedCheckpointSummary: UIMessage? = null
    private var historyBeforeCheckpoint: List<UIMessage> = emptyList()
    var checkpointAuthorization: ConversationContextAuthorization? = null
        private set

    fun setHistoryFromCheckpoint(merge: ContextCheckpointMerge.Result, authorization: ConversationContextAuthorization) {
        if (!merge.applied) return
        historyBeforeCheckpoint = rawHistory
        rawHistory = merge.messages
        verifiedCheckpointSummary = merge.messages.first()
        checkpointAuthorization = authorization
    }

    fun requestHistoryWindow(): List<UIMessage> {
        val authorization = checkpointAuthorization ?: return buildContextWindow(rawHistory, contextSize)
        if (!authorization.isCurrent()) return buildContextWindow(historyBeforeCheckpoint, contextSize)
        return buildContextWindow(rawHistory, contextSize, verifiedCheckpointSummary)
    }

    suspend fun <T> withCheckpointAuthorization(block: suspend () -> T): T {
        val authorization = checkpointAuthorization ?: return block()
        return withContext(authorization + Logger.mutedContext()) { block() }
    }

    // Phase B: buildSystemPromptForStream
    var systemMessages: List<UIMessage> = emptyList()
    var memoryPromptProjection: ChatMemoryPromptProjection? = null
    var prefixMessages: List<UIMessage> = emptyList()
    var knowledgeSourcesCurrent: (suspend () -> Boolean)? = null
    var knowledgeAccess: io.zer0.muse.knowledge.retrieval.KnowledgeReadAccess? = null

    // Phase D: applyTransformers
    var transformedMessages: List<UIMessage> = emptyList()

    // v1.x: 三钩子接入 — 保存 applyTransformers 构造的 context,
    // 供后续 applyVisualTransform / applyOnGenerationFinish 复用,避免重复构造
    var transformContext: TransformContext? = null

    // Phase E: resolveToolsAndModel
    var tools: List<ToolDefinition> = emptyList()
    var toolPkgToolPrompt: String? = null
    var toolPkgReactionTool: ToolDefinition? = null
    var assistantReactionAllowed: Boolean = false
    var skillMap: Map<String, SkillEntity> = emptyMap()
    var routeSnapshot: io.zer0.muse.tools.ToolRouteSnapshot =
        io.zer0.muse.tools.RouteTable.snapshot(emptyList(), emptyList())

    // C-12: 主模型(可能支持视觉)—— 供视觉辅助判定与最终回复轮使用
    var effectiveModel: Model? = null
    var effectiveProviderConfig: ProviderConfig? = null

    // C-12: 工具模型(用户配置的轻量 toolModel,可为 null)——
    //  仅"工具轮"(上一轮结果含 toolCalls 的续接轮)使用,最终回复轮切回主模型,
    //  避免主模型支持视觉也被 toolModel 降级为纯文本路由。
    var toolModel: Model? = null
    var toolProviderConfig: ProviderConfig? = null
    var reasoningLevel: ReasoningLevel = ReasoningLevel.OFF
    var conversationHistory: MutableList<UIMessage> = mutableListOf()
    var recoveredTools: RecoveredChatTools? = null

    // Phase F: applyPiiGuard — 也需被 catch 块通过 unmaskPii 访问
    var piiMask: PiiGuard.HistoryMask? = null

    // Phase H: runToolLoop 结果(也供 finalizeResponse 读取)
    var currentAssistantId: Uuid = assistantId
    var round: Int = 0
    var totalCharCount: Int = 0
    var totalToolCallCount: Int = 0
    var firstTokenTime: Long = 0L
    var toolReplySettledWithoutText: Boolean = false
    var reasoningTimer = ReasoningTimer()

    /**
     * v2.0: 本代生成中推给 UI 的刷新次数(内容/思考/图片)。
     * 仅用于 debug 日志与长回复节拍调优,不参与业务逻辑。
     */
    var uiFlushCount: Int = 0

    // builder/reasoningBuilder:catch 块用(流式过程中 streamRound 使用 params.builder,
    // 此处 builder 保留与原实现一致的行为)
    val builder: StringBuilder = StringBuilder()
    val reasoningBuilder: StringBuilder = StringBuilder()

    /**
     * B-24: 本代生成的序号 — launchStream 启动时从 ChatViewModel.streamGenerationSerial
     * 捕获。finalizeResponse/错误路径清零 isStreaming 前校验自己仍是"最新生成",
     * 防止快速连发时 gen-1 收尾把 gen-2 的流式状态清掉。
     */
    var generationSerial: Long = 0L

    fun unmaskPii(text: String): String = piiMask?.restore(text) ?: text
}
