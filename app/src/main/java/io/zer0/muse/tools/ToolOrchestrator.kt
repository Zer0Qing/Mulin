package io.zer0.muse.tools

import android.content.Context
import io.zer0.ai.core.DelegationCallReceipt
import io.zer0.ai.core.DelegationCallState
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCall
import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.ToolCallSanitizer
import io.zer0.ai.core.ToolProcessEvidence
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.Perf
import io.zer0.common.TextTruncation
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.data.ExperimentsConfig
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.audit.AuditLogger
import io.zer0.muse.data.session.MessageMarkers
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.data.session.ToolRoundEntity
import io.zer0.muse.data.skill.SkillRepository
import io.zer0.muse.runtime.RuntimeMissing
import io.zer0.muse.ui.chat.ChatErrorType
import io.zer0.muse.ui.chat.ChatStateAccessor
import io.zer0.muse.ui.chat.ChatTaskCardCoordinator
import io.zer0.muse.ui.chat.STICKER_PATH_PATTERN
import io.zer0.muse.ui.chat.ToolCallRecord
import io.zer0.muse.ui.chat.delegationDraft
import io.zer0.muse.ui.chat.extractStickerPaths
import io.zer0.muse.ui.chat.hasMainChatReplyPayload
import io.zer0.muse.ui.chat.mainChatNeedsVisibleReply
import io.zer0.muse.ui.taskcard.TaskCardData
import io.zer0.muse.ui.taskcard.TaskCardPhase
import io.zer0.muse.ui.taskcard.TaskStepStatus
import io.zer0.muse.ui.taskcard.planIdFromCreationResult
import io.zer0.muse.util.TokenEstimator
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.uuid.Uuid

class ToolOrchestrator(
    private val toolRegistry: ToolRegistry,
    private val skillRepository: SkillRepository,
    private val skillExecutor: SkillExecutor,
    private val assistantRepository: AssistantRepository,
    private val sessionRepository: SessionRepository,
    // v1.x: 注入 Context 用于把超长工具输出落盘到 filesDir/tool_outputs/,
    // 让 LLM 通过 read_file 工具按需读取完整内容。
    private val context: Context,
    // P1-1: Hook 注册表 — 在工具调用各阶段调用 ToolLifecycleHook
    private val hookRegistry: io.zer0.muse.hook.HookRegistry? = null,
    // P2-4: 审计日志记录器(工具审批放行时记录)。
    private val auditLogger: AuditLogger? = null,
    // F-08: Agent Run 收据内存账本(每次工具执行写入,含 parentRunId 调用链)。
    private val agentRunTracker: io.zer0.muse.data.audit.AgentRunTracker? = null,
    // v1.x: 会话级浏览器实例注册表(每个会话独立 WebView)。
    private val browserManagerRegistry: BrowserManagerRegistry = BrowserManagerRegistry(context),
    // R-TEST-10: 工具超时可注入,生产默认 2 分钟
    private val toolTimeoutMs: Long = TOOL_TIMEOUT_MS,
    // v1.x: 统一登记工具执行资源，供按 session 取消和 late-result 诊断使用。
    private val executionRegistry: io.zer0.muse.session.SessionExecutionRegistry? = null,
    /**
     * Phase 3: 只读工具有限并发开关(默认开启 = 灰度;测试可注入 false 验证串行路径)。
     *
     * 打开后,仅当同一轮全部为只读工具(白名单,且不路由到 skill)时才按
     * [READ_ONLY_TOOL_MAX_PARALLELISM] 有限并发;含写入/副作用工具则整轮串行。
     * 用户可经「实验功能」的 [ExperimentsConfig.parallelReadOnlyTools] 一键关闭。
     */
    private val parallelReadOnlyToolsEnabled: Boolean = PARALLEL_READ_ONLY_TOOLS_ENABLED_DEFAULT,
    /** Phase 3: 工具输出落盘超时(测试可注入更短值)。 */
    private val toolOutputWriteTimeoutMs: Long = TOOL_OUTPUT_WRITE_TIMEOUT_MS,
    /** Phase 3: 工具输出写盘实现(测试可注入慢写/抛错替身)。 */
    private val toolOutputWriter: suspend (File, String) -> Unit = DEFAULT_TOOL_OUTPUT_WRITER,
    private val executionLimits: ToolExecutionLimits = ToolExecutionLimits(),
) {
    private val routeGuard = ToolRouteExecutionGuard(toolRegistry)

    internal suspend fun currentRequestToolPool(
        snapshot: ToolRouteSnapshot,
        definitions: List<io.zer0.ai.core.ToolDefinition>,
        execution: ToolExecutionContext,
    ): Pair<List<io.zer0.ai.core.ToolDefinition>, Set<String>> =
        toolRegistry.activeRequestTools(snapshot, definitions, execution) to toolRegistry.requestLoadedTools(snapshot, execution)

    private companion object {
        const val TAG = "ToolOrchestrator"
        val SCRIPT_RUNTIME_TOOLS = setOf("execute_node_script", "execute_python_script")

        /**
         * F-12/B-28: 审计脱敏 — 移除文本中 URL 的 query 部分。
         * 防止工具参数/结果里的 URL 携带 API key 等敏感参数被写入审计收据。
         * 仅保留协议+主机+路径;query/fragment 一律丢弃。
         */
        private val URL_QUERY_SANITIZER = Regex("""(https?://[^\s"'\]\}]+)(\?[^\s"'\]\}]*)?(#\S*)?""")

        /** v1.x: 浏览器工具名(按会话路由到独立 BrowserManager)。 */
        private val BROWSER_TOOL_NAMES =
            setOf(
                BrowserAutomationTool.TOOL_NAVIGATE,
                BrowserAutomationTool.TOOL_CLICK,
                BrowserAutomationTool.TOOL_TYPE,
                BrowserAutomationTool.TOOL_EXTRACT,
                BrowserAutomationTool.TOOL_SCROLL_BOTTOM,
                BrowserAutomationTool.TOOL_GET_HTML,
                BrowserAutomationTool.TOOL_SNAPSHOT,
                // v2.6.0: 截图工具 —— 让模型能“看”页面渲染图
                BrowserAutomationTool.TOOL_SCREENSHOT,
            )
    }

    /**
     * F-12/B-28: 对文本内所有 URL 去掉 query/fragment(见 [URL_QUERY_SANITIZER])。
     * 非 URL 文本原样返回。
     */
    private fun sanitizeUrlQuery(text: String): String = URL_QUERY_SANITIZER.replace(text) { match -> match.groupValues[1] }

    private fun safeArgumentsForHistory(toolName: String, arguments: String): String =
        if (toolName == AssistantManageTools.NAME_UPDATE_PERSONA) {
            AssistantManageTools.redactedPersonaArgumentsForStorage(arguments)
        } else {
            ToolDataPrivacy.safeArgumentsForPersistence(toolName, arguments)
        }

    /**
     * v2.6.0: 从工具结果 JSON 中提取截图。
     *
     * 解析规则已抽到文件级的 [ToolScreenshotPayload]：它是纯字符串规则，
     * 放在需要一堆依赖才能构造的编排器里就等于没法测，而它的失效方式是静默的。
     */
    private fun screenshotOf(toolResult: String, isSuccess: Boolean): ScreenshotPayload? = ToolScreenshotPayload.of(toolResult, isSuccess)

    enum class ToolExecStatus { SUCCESS, FAILED, DENIED, BUDGET_BLOCKED, INTERRUPTED, APPROVAL_PENDING, TIMED_OUT, CANCELLED, UNKNOWN }

    /**
     * Phase 3: 工具执行终态 → 任务卡步骤状态映射。
     *
     * TIMED_OUT / CANCELLED 不再被折叠成 FAILED,任务卡因此能呈现真实终态
     * (折叠态步骤条与展开态步骤行都会据此显示超时/取消图标)。
     */
    private fun ToolExecStatus.toTaskStepStatus(): TaskStepStatus = when (this) {
        ToolExecStatus.SUCCESS -> TaskStepStatus.SUCCESS
        ToolExecStatus.FAILED, ToolExecStatus.UNKNOWN -> TaskStepStatus.FAILED
        // 用户主动拒绝不是失败:工具没跑、也没报错,与「取消」同档更贴实际。
        ToolExecStatus.DENIED -> TaskStepStatus.CANCELLED
        ToolExecStatus.BUDGET_BLOCKED -> TaskStepStatus.BUDGET_BLOCKED
        ToolExecStatus.INTERRUPTED -> TaskStepStatus.CANCELLED
        ToolExecStatus.CANCELLED -> TaskStepStatus.CANCELLED
        ToolExecStatus.TIMED_OUT -> TaskStepStatus.TIMED_OUT
        ToolExecStatus.APPROVAL_PENDING -> TaskStepStatus.RUNNING
    }

    private val ToolExecStatus.outcomeUnknown: Boolean
        get() = this == ToolExecStatus.TIMED_OUT || this == ToolExecStatus.UNKNOWN || this == ToolExecStatus.CANCELLED

    private data class ToolExecResult(
        val idx: Int,
        val tc: ToolCall,
        val finalToolResult: String,
        val isSuccess: Boolean,
        /** v1.x: 展示给用户的结果(失败时不含 LLM 引导语),null 时回退 [finalToolResult]。 */
        val displayResult: String? = null,
        /** F-07: 执行状态(默认 SUCCESS,失败/中断点显式标注)。 */
        val status: ToolExecStatus = ToolExecStatus.SUCCESS,
        val budgetStopReason: ToolExecutionPolicy.StopReason? = null,
        /** F-08: 工具执行耗时(ms),供 AgentRunRecord 收据。 */
        val durationMs: Long = 0L,
        val startedAt: Long = System.currentTimeMillis(),
        val finishedAt: Long = startedAt,
        val traceDispatchAt: Long? = null,
        val traceFinishedAt: Long? = null,
        val executionId: String = "",
        /**
         * v2.6.0: 工具产出的截图(Base64 PNG,无 data: 前缀)。
         * 仅浏览器截图工具有值;调用方会把它作为一条带图用户消息追加到对话,
         * 让模型真正“看到”页面渲染图(工具结果本身无法携带图片)。
         */
        val screenshotBase64: String? = null,
        /**
         * v2.6.22: 随图那条消息的说明文本，由产图的工具自己写。
         *
         * 以前编排器把“这是你刚截的页面”写死，工作区图片读取复用同一条通道时
         * 那句话就成了假话；谁产图谁写字。
         */
        val screenshotCaption: String? = null,
        /** Pre-allocated toolDisplay UIMessage id so show_card binds to the rendered bubble id. */
        val displayMessageId: Uuid = Uuid.random(),
        val delegation: DelegationCallReceipt? = null,
    )

    /**
     * 运行工具调用循环，直到模型给出答复或执行达到预算边界。
     *
     * @param params 循环参数
     * @param conversationHistory 可变对话历史(会在此方法内被追加 tool_calls/tool 消息)
     * @param host 宿主回调
     */
    suspend fun runLoop(
        params: ToolLoopParams,
        conversationHistory: MutableList<UIMessage>,
        host: ToolLoopHost,
        accessor: ChatStateAccessor,
        taskCardCoordinator: ChatTaskCardCoordinator,
    ): ToolLoopResult {
        try {
            return runSearchScopedLoop(params, conversationHistory, host, accessor, taskCardCoordinator)
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                skillExecutor.clearSearchTurn(params.searchTurnKey())
            }
        }
    }

    private fun ToolLoopParams.searchTurnKey(): String =
        "$sessionId/${turnId.ifBlank { traceId.ifBlank { initialAssistantId.toString() } }}"

    private suspend fun runSearchScopedLoop(
        params: ToolLoopParams,
        conversationHistory: MutableList<UIMessage>,
        host: ToolLoopHost,
        accessor: ChatStateAccessor,
        taskCardCoordinator: ChatTaskCardCoordinator,
    ): ToolLoopResult {
        val usedCallIds = mutableSetOf<String>()
        var priorToolCallIdsRead = false
        var round = 0
        var currentAssistantId = params.initialAssistantId
        var firstTokenTime = 0L
        val citationUrls = mutableListOf<String>()
        val memoryReceipts = MemoryReceipts(context)
        val toolRounds = mutableListOf<ToolRoundEntity>()
        var forceFinalResponse = false
        var nativeFallbackUsed = false
        var hasDeliveredToolPayload = false
        var finalAssistantMessage: UIMessage? = null
        // 保留编排器提前结束时的可见原因。
        var abortReason: String? = null
        // Phase 3: 结构化终止原因 — 每个退出路径显式标注,循环末尾兜底为 ROUND_LIMIT。
        var terminationReason: ToolLoopTerminationReason? = null

        val execPolicy = ToolExecutionPolicy(executionLimits)
        val retryBudget = ToolRetryBudget()
        val progressTracker = ToolProgressTracker()
        val maxRounds = resolveToolRoundLimit(params.maxRounds)
        val roundLimitLabel = if (maxRounds == UNLIMITED_TOOL_ROUNDS) "∞" else "$maxRounds"
        val executionIdentity =
            params.generationIdentity ?: io.zer0.muse.session.GenerationIdentity(
                sessionId = params.sessionId,
                turnId = params.turnId.ifBlank { "turn-${params.traceId.ifBlank { currentAssistantId.toString() }}" },
                generationId = params.traceId.ifBlank { "generation-$currentAssistantId" },
                streamId = "stream-${params.traceId.ifBlank { currentAssistantId.toString() }}",
            )
        Logger.i(TAG, "Agent Loop 开始 | sessionId=${params.sessionId} | 初始最大轮次: $roundLimitLabel")

        // 每轮都要按"当前历史"算一次 token 占用（给内联输出预算用）。历史每轮只多两条，
        // 共用一份按实例的计数缓存后，第 2 轮起只算新增的那两条，不再整份重跑 BPE。
        val loopTokenCache = io.zer0.muse.util.MessageTokenCache()
        val lastShownCardIdRef = java.util.concurrent.atomic.AtomicReference<String?>(null)

        while (round < maxRounds) {
            round++
            val stepStartedAt = System.currentTimeMillis()
            Logger.d(TAG, "Agent Loop step $round/$roundLimitLabel 开始 | sessionId=${params.sessionId}")

            // 用户暂停工具后的纯文本回复无需工具预算。
            val roundBudget = if (forceFinalResponse) null else execPolicy.checkRoundBudget()
            val roundStopReason = roundBudget?.reason
            if (roundBudget != null && roundStopReason != null) {
                abortReason = roundBudgetStopText(roundStopReason)
                terminationReason = ToolLoopTerminationReason.BUDGET_EXHAUSTED
                Logger.w(
                    TAG,
                    "Agent Loop 轮次预算耗尽,提前终止 | sessionId=${params.sessionId} | " +
                        "reason=$roundStopReason | ${roundBudget.detail} | " +
                        "traceId=${params.traceId} | 已执行调用=${execPolicy.executedCalls}",
                )
                break
            }

            // C1-2: 工具链过长时截断,保留初始上下文 + 最近工具链。
            // v2.x: 除条数外增加 **token 预算**判定 —— 几条超大工具结果就能在条数限额内
            //   把窗口撞爆,而生成中途没有压缩机会。这一级是零请求的本地重建:
            //   丢弃旧工具链、只保留最新尾部,并插入可见标记告知模型历史被整理过。
            val toolChainSize = conversationHistory.size - params.baseHistorySize
            val budget = host.contextBudgetTokens()
            val chainTokens =
                if (budget > 0 && toolChainSize > 0) {
                    TokenEstimator.estimate(conversationHistory.subList(params.baseHistorySize, conversationHistory.size))
                } else {
                    0
                }
            val keepTailCount = toolChainTailToKeep(toolChainSize, chainTokens, budget)
            if (keepTailCount < toolChainSize) {
                val keepHead = conversationHistory.subList(0, params.baseHistorySize).toList()
                val keepTail =
                    if (keepTailCount <= 0) {
                        emptyList()
                    } else {
                        conversationHistory.subList(conversationHistory.size - keepTailCount, conversationHistory.size).toList()
                    }
                val truncatedList =
                    keepHead +
                        listOf(
                            UIMessage(
                                role = MessageRole.SYSTEM,
                                content = TRUNCATED_TOOL_CHAIN_MARKER,
                            ),
                        ) + keepTail
                conversationHistory.clear()
                conversationHistory.addAll(truncatedList)
                Logger.i(
                    "ToolOrchestrator",
                    "tool-chain truncated | round=$round | size ${params.baseHistorySize + toolChainSize} → " +
                        "${conversationHistory.size} | chainTokens=$chainTokens budget=$budget keepTail=$keepTailCount",
                )
            }

            // 每轮重置流式累积器;第一轮继续生成时预置已产出内容
            val isFirstRound = round == 1
            val builder =
                StringBuilder().apply {
                    if (isFirstRound && params.initialBuilderContent.isNotEmpty()) append(params.initialBuilderContent)
                }
            val reasoningBuilder =
                StringBuilder().apply {
                    if (isFirstRound && params.initialReasoningContent.isNotEmpty()) append(params.initialReasoningContent)
                }

            val outcome =
                host.streamRound(
                    StreamRoundParams(
                        round = round,
                        history = conversationHistory.toList(),
                        currentAssistantId = currentAssistantId,
                        builder = builder,
                        reasoningBuilder = reasoningBuilder,
                        preservePartialContent = isFirstRound && params.initialBuilderContent.isNotEmpty(),
                        nativeWebSearch = params.nativeWebSearch && isFirstRound && !nativeFallbackUsed,
                        forceMainModel = forceFinalResponse,
                        forceFinalResponse = forceFinalResponse,
                        hasDeliveredToolPayload = hasDeliveredToolPayload,
                    ),
                )

            when (outcome) {
                is StreamRoundResult.Error -> {
                    // 原生搜索失败时降级到本地搜索链：其中先尝试用户已配置的 API，
                    // 最后才是 Bing HTTP 与百度 HTTP。只降级一次，避免重复计费请求。
                    if (!outcome.providerBlocked && params.nativeWebSearch && !nativeFallbackUsed && !forceFinalResponse) {
                        nativeFallbackUsed = true
                        round--
                        Logger.w(TAG, "原生搜索请求失败，降级到用户 API/HTTP 搜索链")
                        continue
                    }
                    Logger.w(
                        TAG,
                        "Agent Loop 因流式错误终止 | sessionId=${params.sessionId} | traceId=${params.traceId}" +
                            " | round=$round | type=${outcome.type} | msg=${outcome.message}",
                    )
                    return ToolLoopResult(
                        finalAssistantId = currentAssistantId,
                        round = round,
                        totalToolCallCount = execPolicy.emittedToolCallCount,
                        totalCharCount = execPolicy.streamedCharCount,
                        firstTokenTime = firstTokenTime,
                        citationUrls = citationUrls.toList(),
                        success = false,
                        error =
                        ToolLoopError(
                            type = outcome.type,
                            message = outcome.message,
                            partialContent = outcome.partialContent,
                            partialReasoning = outcome.partialReasoning,
                            providerBlocked = outcome.providerBlocked,
                        ),
                        toolRounds = toolRounds.toList(),
                        terminationReason = ToolLoopTerminationReason.STREAM_ERROR,
                    )
                }

                is StreamRoundResult.Success -> {
                    citationUrls.addAll(outcome.citationUrls)
                    execPolicy.recordStreamedChars(outcome.contentLength)
                    if (outcome.firstTokenTime > 0L && firstTokenTime == 0L) {
                        firstTokenTime = outcome.firstTokenTime
                    }

                    if (!outcome.hasToolCalls && outcome.continueAfterOpening && !outcome.missingVisibleReply &&
                        isFirstRound && !forceFinalResponse && params.allowToolExecution && round < maxRounds &&
                        params.initialBuilderContent.isEmpty() && toolRounds.isEmpty()
                    ) {
                        // Keep the original request and generation. An opening sentence is not an action receipt.
                        continue
                    }
                    if (!outcome.hasToolCalls) {
                        finalAssistantMessage = outcome.assistantMessage
                        terminationReason = if (outcome.missingVisibleReply) {
                            abortReason = context.getString(R.string.chat_reply_missing)
                            ToolLoopTerminationReason.MISSING_VISIBLE_REPLY
                        } else {
                            ToolLoopTerminationReason.COMPLETED
                        }
                        break
                    }

                    // 用户暂停后，即使上游仍返回工具调用，收尾轮也只接受文本。
                    if (forceFinalResponse) {
                        finalAssistantMessage =
                            outcome.assistantMessage.copy(
                                toolCalls = null,
                                content = outcome.assistantMessage.content.ifBlank {
                                    "工具调用已暂停。"
                                },
                            )
                        terminationReason = ToolLoopTerminationReason.COMPLETED
                        break
                    }

                    val assistantToolMsg = outcome.assistantMessage
                    val rawToolCallList = assistantToolMsg.toolCalls.orEmpty().map(ToolDataPrivacy::forDispatch)
                    val truncatedArgsRound = outcome.toolCallsTruncated
                    val sanitizedCalls =
                        if (truncatedArgsRound) {
                            truncatedToolCallsForBackfill(rawToolCallList, round)
                        } else {
                            // v1.0.48: 过滤无效 toolCalls — 商汤 completeText 回退等场景可能返回
                            //   空 name 或空 arguments 的 toolCall,直接执行会引发 HTTP 400
                            //   (invalid tool_call function, function/name/arguments cannot be empty)
                            //   过滤后若无有效调用,按"无工具调用"处理本轮,避免卡死
                            // v2.6.10: 传入本轮暴露的工具名。模型偶尔把台词和函数名连成一串提交,
                            //   有了这份名单才能把末尾那个真工具名还原出来,而不是把整条调用丢掉。
                            ToolCallSanitizer.sanitize(
                                rawToolCallList,
                                params.tools.mapTo(HashSet()) { it.name },
                            )
                        }
                    val questionId = params.recoveryQuestionId
                    if (!priorToolCallIdsRead && params.allowToolExecution && !truncatedArgsRound &&
                        !questionId.isNullOrBlank() && sanitizedCalls.any { !it.isProductHelpSearch() }
                    ) {
                        priorToolCallIdsRead = true
                        // Only separate user requests can reuse a provider call ID.
                        val earlierCalls = resultOf { PendingToolCallStore.getForChat(params.sessionId) }
                            .onError { _, error -> Logger.w(TAG, "Could not read saved tool call IDs", error) }
                            .getOrNull().orEmpty()
                        earlierCalls.filter { call ->
                            !call.turnId.isNullOrBlank() && call.turnId != executionIdentity.turnId &&
                                !call.questionMessageId.isNullOrBlank() && call.questionMessageId != questionId
                        }.mapTo(usedCallIds) { it.toolCallId }
                    }
                    val toolCallList = uniqueToolCalls(sanitizedCalls, round, usedCallIds).map(ToolDataPrivacy::forDispatch)
                    if (rawToolCallList.size != toolCallList.size) {
                        Logger.w(
                            TAG,
                            "过滤无效 toolCalls: ${rawToolCallList.size} -> ${toolCallList.size}" +
                                " | sessionId=${params.sessionId}",
                        )
                    }
                    execPolicy.recordEmittedToolCalls(toolCallList.size)

                    // v1.0.48: 过滤后无有效 toolCalls,按"无工具调用"处理本轮
                    if (toolCallList.isEmpty()) {
                        if (params.reuseReplyAcrossToolRounds) {
                            val needsReply = mainChatNeedsVisibleReply(
                                body = assistantToolMsg.content,
                                userText = conversationHistory.lastOrNull { it.role == MessageRole.USER }?.content.orEmpty(),
                                hasVisiblePayload = hasDeliveredToolPayload || assistantToolMsg.hasMainChatReplyPayload(),
                            )
                            finalAssistantMessage = assistantToolMsg.copy(
                                toolCalls = null,
                                content = if (needsReply) MessageMarkers.NO_VISIBLE_REPLY else assistantToolMsg.content,
                            )
                            terminationReason = if (needsReply) {
                                abortReason = context.getString(R.string.chat_reply_missing)
                                ToolLoopTerminationReason.MISSING_VISIBLE_REPLY
                            } else {
                                ToolLoopTerminationReason.COMPLETED
                            }
                            break
                        }
                        val rawCount = assistantToolMsg.toolCalls?.size ?: 0
                        // v2.6.10: 小模型常把要说的话整个塞进工具调用里（name 为空、
                        // arguments 就是一整句）。那句话本身就是模型想说的话，
                        // 应当当作正文展示，而不是向用户报"参数格式异常"。
                        val recovered = recoverProseFromInvalidToolCalls(rawToolCallList)
                        if (recovered != null) {
                            finalAssistantMessage =
                                assistantToolMsg.copy(toolCalls = null, content = recovered)
                            terminationReason = ToolLoopTerminationReason.COMPLETED
                            Logger.w(
                                TAG,
                                "Agent Loop step $round/$roundLimitLabel: toolCalls 不可执行但内容是正文," +
                                    "已当文本回复收口(raw=$rawCount, chars=${recovered.length})",
                            )
                            break
                        }
                        // v1.0.81: 不再留 content 为空的气泡(那会显示空 UI 且无任何提示)。
                        // 工具调用被清洗通常是模型输出了不完整/非法的工具参数(Sanitizer 丢弃),
                        // 给用户和模型一个明确提示,让本轮可观测、下一轮可重试。
                        val hint =
                            if (rawCount > 0) {
                                "模型发起了 $rawCount 个工具调用,但参数格式异常未能执行。请重新描述你的需求,我会再试一次。"
                            } else {
                                "模型未输出有效的工具调用,本轮无工具可执行。如需搜索或其他工具,请重新描述你的需求。"
                            }
                        finalAssistantMessage =
                            assistantToolMsg.copy(
                                toolCalls = null,
                                content = hint,
                            )
                        // Phase 3: 清洗后无有效调用不是"正常完成最终答复" — 记录结构化原因,
                        // 收尾时同时把 hint 作为 error message,便于上层区分模型答复与编排器兜底。
                        abortReason = hint
                        terminationReason = ToolLoopTerminationReason.INVALID_TOOL_CALLS
                        Logger.w(
                            TAG,
                            "Agent Loop step $round/$roundLimitLabel: toolCalls 清洗后为空(raw=$rawCount),注入提示",
                        )
                        break
                    }

                    // v1.0.62: 历史与持久化必须使用清洗后的 toolCalls,
                    // 避免空 name/空 arguments 的非法调用在下一轮请求中触发 400。
                    // v1.0.80: 旧实现仅当数量变化时才用清洗结果 — 若 sanitize 只修复了
                    // arguments(坏 JSON → "{}")而数量不变,坏 arguments 仍会进入历史回传,
                    // 下一轮请求触发 400 "Assistant tool call arguments must be valid JSON"。
                    // 改为始终使用清洗后的 toolCallList。
                    val cleanedAssistantToolMsg = assistantToolMsg.copy(toolCalls = toolCallList)

                    // 带 tool_calls 的 assistant 消息只属于本轮 Provider 协议历史。
                    // MessageEntity 不保存 toolCalls 字段，若把 content 为空的协议消息落库，
                    // 重载后只会剩下一条没有任何内容的 assistant 空壳。
                    conversationHistory.add(cleanedAssistantToolMsg)
                    if (!params.reuseReplyAcrossToolRounds && (
                            cleanedAssistantToolMsg.content.isNotBlank() ||
                                !cleanedAssistantToolMsg.reasoning.isNullOrBlank() ||
                                cleanedAssistantToolMsg.imageUrls.isNotEmpty() ||
                                cleanedAssistantToolMsg.imageBase64List.isNotEmpty() ||
                                cleanedAssistantToolMsg.toolCallInfo != null
                            )
                    ) {
                        persistAssistantToolMsg(params.sessionId, cleanedAssistantToolMsg, host)
                    }

                    // 断点续传:持久化未完成的工具调用。暂停模式是用户明确选择的
                    // “本轮不执行”，不应把这些调用重启后误当成待恢复副作用。
                    // 参数截断轮同理：回填用的 arguments 只是 `{}` 占位，落进 pending
                    // 会在重启后被当成真调用执行。
                    val productHelpCallIds = toolCallList.filter(ToolCall::isProductHelpSearch).mapTo(hashSetOf()) { it.id }
                    if (params.allowToolExecution && !truncatedArgsRound &&
                        !savePendingToolCalls(
                            params.sessionId,
                            toolCallList.filterNot { it.id in productHelpCallIds },
                            executionIdentity,
                            params.initialAssistantId.toString(),
                            params.recoveryQuestionId,
                        )
                    ) {
                        conversationHistory.removeAt(conversationHistory.lastIndex)
                        terminationReason = ToolLoopTerminationReason.STREAM_ERROR
                        val failure = context.getString(R.string.chat_tool_checkpoint_failed)
                        abortReason = failure
                        host.onToolLoopError(ChatErrorType.TOOL_ERROR, failure, true)
                        break
                    }

                    // 构建任务卡并切换到 EXECUTING
                    // v1.0.53: send_sticker 不纳入任务卡(表情包是趣味交互,不展示执行计划),
                    //   全部调用均为静默工具时不建卡(taskCardId=null,后续对卡的操作内部判空跳过)。
                    // v1.0.54: list_stickers 同样静默(列表情包是内部工作,用户无需看到)。
                    // 参数截断轮不建卡：本轮没有一个调用会真的执行，卡片只会挂一排
                    // 不前进的步骤；截断事实由下面的工具回执卡片向用户说明。
                    val silentToolNames = setOf("send_sticker", "list_stickers")
                    val taskCardToolCallsWithIds =
                        toolCallList
                            .filter { it.name !in silentToolNames && it.id !in productHelpCallIds }
                            .map { it.id to (it.name to it.arguments) }
                    val taskCardToolCalls = taskCardToolCallsWithIds.map { it.second }
                    val taskCardToolCallIds = taskCardToolCallsWithIds.map { it.first }
                    val taskCardId: String? =
                        if (taskCardToolCalls.isNotEmpty() && !truncatedArgsRound) {
                            val id = currentAssistantId.toString()
                            val newCard = TaskCardData.fromToolCalls(
                                context = context,
                                assistantId = currentAssistantId,
                                toolCalls = taskCardToolCalls,
                                toolCallIds = taskCardToolCallIds,
                            )
                            val taskCard = newCard.copy(
                                steps = newCard.steps.map { it.copy(traceGenerationId = executionIdentity.generationId) },
                                retryOrigin = ToolRetryOrigin.capture(
                                    params,
                                    round,
                                    taskCardToolCalls.mapTo(hashSetOf()) { it.first },
                                    toolRegistry,
                                ),
                            )
                            accessor.update {
                                it.copy(taskCards = it.taskCards + (id to taskCard))
                            }
                            taskCardCoordinator.updateTaskCardPhase(id, TaskCardPhase.EXECUTING)
                            id
                        } else {
                            null
                        }
                    // 并行/串行执行工具调用
                    // v1.0.47 P6-2: 弱工具模型降级为串行执行,避免并行 tool_calls 导致格式错乱
                    // Phase 3: stateLock/approvalLock 仅在只读并发轮创建;串行路径传 null(行为与现状完全一致)
                    val contextBudgetTokens = host.contextBudgetTokens()
                    val currentHistoryTokens =
                        if (contextBudgetTokens > 0) {
                            TokenEstimator.estimate(conversationHistory, cache = loopTokenCache)
                        } else {
                            0
                        }
                    val inlineOutputBudgetTokens =
                        toolOutputInlineBudgetTokens(
                            contextBudgetTokens = contextBudgetTokens,
                            currentHistoryTokens = currentHistoryTokens,
                            toolCallCount = toolCallList.size,
                        )
                    val executeToolCall: suspend (Int, ToolCall, Mutex?, Mutex?) -> ToolExecResult =
                        { idx, tc, stateLock, approvalLock ->
                            val productHelp = tc.id in productHelpCallIds
                            val stepCardId = taskCardId.takeUnless { productHelp }
                            val executionJob = coroutineContext[Job]
                            val executionId =
                                executionRegistry?.register(
                                    identity = executionIdentity,
                                    kind = io.zer0.muse.session.ExecutionKind.TOOL,
                                    cancel = { executionJob?.cancel() },
                                )
                            executionId?.let { id -> executionRegistry?.start(id) }
                            // F-13: 非阻塞进度 — 当前工具名进 toolProgressMessage(UI 显示),
                            // 工具阶段结束(execResults 回填后)清除, 与 F-07 状态机联动
                            accessor.update {
                                when {
                                    !productHelp -> it.copy(toolProgressMessage = context.getString(R.string.tool_running, tc.name))
                                    stateLock == null -> it.copy(toolProgressMessage = null)
                                    else -> it
                                }
                            }
                            val preAllocatedDisplayId = Uuid.random()
                            val delegation = if (tc.name == "delegate_agent") {
                                val args = TaskCardData.parseDelegateAgentArgs(tc.arguments)
                                accessor.snapshot.delegationDraft(args.assistantId, args.task)
                            } else {
                                null
                            }
                            try {
                                val lastShownCardId = lastShownCardIdRef.get()
                                val result =
                                    io.zer0.muse.notification.TaskStageControl(params.sessionId, tc.id, params.generationIdentity).track {
                                        executeSingleToolCall(
                                            params, stepCardId, tc, idx, host, taskCardCoordinator, execPolicy,
                                            stateLock, approvalLock, inlineOutputBudgetTokens, retryBudget,
                                            displayMessageId = preAllocatedDisplayId,
                                            lastShownCardId = lastShownCardId,
                                            delegated = delegation,
                                        )
                                    }.copy(executionId = executionId ?: "")
                                if (tc.name == "show_card" && result.isSuccess) {
                                    lastShownCardIdRef.set(preAllocatedDisplayId.toString())
                                }
                                withContext(NonCancellable) {
                                    if (params.allowToolExecution && !productHelp) {
                                        resultOf {
                                            PendingToolCallStore.recordResult(
                                                params.sessionId,
                                                tc.id,
                                                if (result.status == ToolExecStatus.TIMED_OUT) {
                                                    "Result unknown after a timeout. Verify any external effects."
                                                } else {
                                                    ToolDataPrivacy.safeResultForPersistence(tc.name, result.finalToolResult)
                                                },
                                                generationId = executionIdentity.generationId,
                                                outcomeUnknown = result.status.outcomeUnknown,
                                            )
                                        }.onError { _, error -> Logger.w(TAG, "保存工具回执失败", error) }
                                    }
                                    persistToolRoundIncrementally(params, round, result)
                                }
                                result.delegation?.let { receipt ->
                                    persistAssistantToolMsg(
                                        params.sessionId,
                                        delegationDisplayMessage(
                                            preAllocatedDisplayId,
                                            currentAssistantId,
                                            tc,
                                            receipt,
                                            executionIdentity.generationId,
                                        ),
                                        host,
                                    )
                                }
                                executionId?.let { id -> executionRegistry?.finish(id) }
                                result
                            } catch (ce: kotlinx.coroutines.CancellationException) {
                                executionId?.let { id -> executionRegistry?.markCancelled(id) }
                                // 取消时协程上下文已不可挂起；在 NonCancellable 中把磁盘断点明确
                                // 标为 ABORTED，避免重启后将已取消/可能部分副作用的调用误当成可执行任务。
                                withContext(NonCancellable) {
                                    if (delegation != null) {
                                        val receipt = delegation.copy(state = DelegationCallState.CANCELLED)
                                        val message = delegationDisplayMessage(
                                            preAllocatedDisplayId,
                                            currentAssistantId,
                                            tc,
                                            receipt,
                                            executionIdentity.generationId,
                                        )
                                        persistAssistantToolMsg(params.sessionId, message, host)
                                        val snapshot = accessor.snapshot
                                        if ((if (snapshot.isAgentMode) snapshot.agentSessionId else snapshot.currentSessionId) == params.sessionId) {
                                            accessor.updateMessages { messages -> messages + message }
                                        }
                                    }
                                    runCatching {
                                        PendingToolCallStore.updateState(
                                            tc.id,
                                            PendingToolCallStore.ABORTED,
                                            "generation_cancelled",
                                            params.sessionId,
                                        )
                                    }.onFailure { error ->
                                        Logger.w(TAG, "取消工具后写入 ABORTED 失败: ${tc.id}", error)
                                    }
                                }

                                // F-07: 中断标记 — 工具执行被流式中断(用户停止/会话切换)。
                                // 结果不完整, 记录 INTERRUPTED 状态日志与任务卡步骤, 再向上传播取消。
                                Logger.w(TAG, "工具 ${tc.name} 被中断(INTERRUPTED) | sessionId=${params.sessionId}")
                                val interruptedAt = System.currentTimeMillis()
                                val interruptedText = "[中断] 工具 ${tc.name} 执行被取消"
                                // Phase 3: 取消是独立终态,不再落成 FAILED(TaskStepStatus.CANCELLED)。
                                taskCardCoordinator.updateTaskCardStepForCall(stepCardId, tc.id, idx) { s ->
                                    s.copy(
                                        status = ToolExecStatus.CANCELLED.toTaskStepStatus(),
                                        result = interruptedText,
                                        progressText = null,
                                        finishedAt = interruptedAt,
                                    )
                                }
                                // Cancellation previously vanished from the message stream and the
                                // tool history; record it so the中断 is visible after the fact.
                                if (!productHelp) {
                                    accessor.update { state ->
                                        state.copy(
                                            toolCallHistory =
                                            state.toolCallHistory +
                                                ToolCallRecord(
                                                    toolName = tc.name,
                                                    arguments = safeArgumentsForHistory(tc.name, tc.arguments),
                                                    result = interruptedText,
                                                    isSuccess = false,
                                                    timestamp = interruptedAt,
                                                    traceId = params.traceId,
                                                    sessionId = params.sessionId,
                                                    turnId = params.turnId,
                                                    generationId = executionIdentity.generationId,
                                                    roundIndex = round,
                                                    toolCallId = tc.id,
                                                    executionId = executionId ?: "",
                                                    startedAt = stepStartedAt,
                                                    finishedAt = interruptedAt,
                                                    status = ToolExecStatus.CANCELLED.name,
                                                    terminationReason = interruptedText,
                                                ),
                                        )
                                    }
                                }
                                throw ce
                            } catch (e: Exception) {
                                executionId?.let { id -> executionRegistry?.fail(id) }
                                // 工具已经可能完成了外部副作用(例如写入记忆),但回调/清理阶段异常
                                // 不能让整个工具循环直接消失,否则用户只会看到“执行中”。
                                Logger.e(TAG, "工具结果回传失败: ${tc.name}", e)
                                failedToolResult(
                                    taskCardId = stepCardId,
                                    tc = tc,
                                    idx = idx,
                                    host = host,
                                    taskCardCoordinator = taskCardCoordinator,
                                    reason = e.message ?: "未知错误",
                                )
                            }
                        }

                    // B-38: 默认串行执行 — async+awaitAll 并发下执行预算 /
                    // taskCardCoordinator / PendingToolCallStore 等非原子状态写入存在竞态
                    // (ToolExecutionPolicy 明确按"单 turn 顺序使用"设计)。LLM 单帧工具
                    // 调用通常 1-3 个,串行性能可接受,且与弱工具模型降级路径一致。
                    // Phase 3: 开关开启且整轮均为只读工具时,按有限并发执行;所有 per-turn 状态写入
                    // (TaskCard / PendingToolCallStore / execPolicy / hook / host 回调)经 stateLock 串行化,
                    // 审批提示经 approvalLock 串行化,结果仍按原始 tool-call 顺序回填。
                    if (toolCallList.size > 1 && WeakToolUseDetector.isWeakToolModel(params.model)) {
                        Logger.i(TAG, "弱工具模型检测到 ${toolCallList.size} 个工具调用,串行执行 | model=${params.model?.id}")
                    }
                    val parallelRound = !truncatedArgsRound && shouldExecuteRoundInParallel(toolCallList, params)
                    val stateLock = if (parallelRound) Mutex() else null
                    val approvalLock = if (parallelRound) Mutex() else null
                    if (parallelRound) {
                        Logger.i(
                            TAG,
                            "只读工具有限并发执行: ${toolCallList.size} 个调用" +
                                " | 并发上限=$READ_ONLY_TOOL_MAX_PARALLELISM | sessionId=${params.sessionId}",
                        )
                    }
                    val execResults: List<ToolExecResult> =
                        if (truncatedArgsRound) {
                            // 不执行、不审批、不落 pending：只把“这次调用的参数被输出上限截断”
                            // 作为 tool result 回填给模型，由它在下一轮重发完整参数。
                            // 代价是本回合多占一轮请求（轮次上限最坏多吃 1 轮），
                            // 优于一整轮静默作废。
                            toolCallList.mapIndexed { idx, tc ->
                                ToolExecResult(
                                    idx = idx,
                                    tc = tc,
                                    finalToolResult = truncatedArgumentsToolResult(tc.name),
                                    isSuccess = false,
                                    displayResult = "工具 ${tc.name} 未执行：参数在生成时被输出长度上限截断",
                                    status = ToolExecStatus.FAILED,
                                    finishedAt = System.currentTimeMillis(),
                                )
                            }
                        } else {
                            executeToolRound(
                                toolCallList = toolCallList,
                                parallel = parallelRound,
                                execute = { idx, tc -> executeToolCall(idx, tc, stateLock, approvalLock) },
                            )
                        }
                    currentCoroutineContext().ensureActive()
                    if (!params.allowToolExecution) {
                        // 给模型一轮明确的“工具已暂停”结果，然后强制关闭工具收尾；
                        // 思考和最终回复仍然保留，不会触发真实工具副作用。
                        forceFinalResponse = true
                    }

                    // 结构化记录本轮工具调用；UI 消息仍走兼容字段，重进会话时由此表恢复。
                    if (params.turnId.isNotBlank()) {
                        toolRounds += execResults.map { toolRoundEntity(params, round, it) }
                    }

                    // 按顺序回填结果到历史和 UI
                    val planCreationMessages = mutableMapOf<String, String>()
                    var reasoningArchived = false
                    for (result in execResults) {
                        val (idx, tc, finalToolResult, isSuccess, displayResult) = result
                        memoryReceipts.record(tc.name, finalToolResult, isSuccess)
                        val showToolReceipt = tc.id !in productHelpCallIds &&
                            (tc.name !in silentToolNames || tc.name == "send_sticker")
                        if (showToolReceipt && isSuccess && (tc.name == "show_card" || tc.name == "render_data")) {
                            hasDeliveredToolPayload = true
                        }
                        val delegationState = result.delegation?.state
                        if (showToolReceipt && (
                                delegationState == DelegationCallState.RUNNING ||
                                    delegationState == DelegationCallState.COMPLETED
                                )
                        ) {
                            hasDeliveredToolPayload = true
                        }
                        // F-07: 状态日志 — 每工具执行结束记录终态(SUCCESS/FAILED/INTERRUPTED/APPROVAL_PENDING)
                        Logger.d(
                            TAG,
                            "工具执行结束: ${tc.name} status=${result.status} isSuccess=$isSuccess" +
                                " | sessionId=${params.sessionId}",
                        )
                        // F-08: Agent Run 统一收据 — 内存账本 + 审计日志(可选持久化)。
                        // parentRunId: 本工具若是 delegate_agent/subagent_task 的发起者,
                        // 其子 agent 内的工具调用会以本 runId 为 parentRunId 形成调用链。
                        // F-11: exposedToolIds 记录本轮 LLM 可见工具(暴露快照证据,
                        // 与 calledToolId 对照可判定"工具是否被合理暴露")。
                        val isDelegationTool = tc.name == "delegate_agent" || tc.name == "subagent_task"
                        agentRunTracker?.record(
                            io.zer0.muse.data.audit.AgentRunRecord(
                                runId = tc.id,
                                parentRunId = null,
                                sessionId = params.sessionId,
                                round = round,
                                toolName = tc.name,
                                // 摘要截断前应用工具的持久化策略，避免保存部分私密输入或结果。
                                argumentsSummary = sanitizeUrlQuery(
                                    safeArgumentsForHistory(tc.name, tc.arguments).take(200),
                                ),
                                resultSummary = sanitizeUrlQuery(
                                    ToolDataPrivacy.safeResultForPersistence(tc.name, finalToolResult).take(200),
                                ),
                                status = result.status.name,
                                durationMs = result.durationMs,
                                exposedToolIds = params.tools.joinToString(",") { it.name },
                                traceId = params.traceId,
                            ),
                        )
                        auditLogger?.log(
                            category = "agent_run",
                            action = if (isDelegationTool) "delegate_tool" else "tool_exec",
                            target = tc.id,
                            detail =
                            mapOf(
                                "sessionId" to params.sessionId,
                                "traceId" to params.traceId,
                                "round" to round,
                                "tool" to tc.name,
                                "status" to result.status.name,
                                "durationMs" to result.durationMs,
                                "isSuccess" to isSuccess,
                            ),
                        )
                        val toolMsg =
                            UIMessage(
                                role = MessageRole.TOOL,
                                content = finalToolResult,
                                toolCallId = tc.id,
                            )
                        conversationHistory.add(toolMsg)

                        // v2.6.0: 工具产出截图时,追加一条带图用户消息 —— 工具结果本身只能回填
                        // 文本(function_call_output 限字符串),图片得走 user 消息的 imageBase64List
                        // 通道(已被各 Provider 的视觉输入支持)。注:追加到历史不直接展示给用户;
                        // UI 侧的截图展示由工具卡片自身处理。
                        result.screenshotBase64?.let { b64 ->
                            conversationHistory.add(
                                UIMessage(
                                    role = MessageRole.USER,
                                    content = result.screenshotCaption
                                        ?: "[浏览器截图] 这是你刚调用的 browser_screenshot 返回的当前页面渲染图。",
                                    imageBase64List = listOf(b64),
                                ),
                            )
                            Logger.d(TAG, "工具产出图片已作为带图消息追加 | sessionId=${params.sessionId}")
                        }

                        // The reply is reused for the next request, so keep each observed segment on one receipt.
                        val archiveReasoning = params.reuseReplyAcrossToolRounds && showToolReceipt &&
                            tc.name != "send_sticker" && !reasoningArchived && !assistantToolMsg.reasoning.isNullOrBlank()
                        if (archiveReasoning) reasoningArchived = true
                        val toolDisplay =
                            UIMessage(
                                id = result.displayMessageId,
                                role = MessageRole.ASSISTANT,
                                // v2.5.2 fix: 工具展示消息挂到所属助手消息上（父关联），
                                // 否则删除该轮助手消息时级联删除（按 parent 查找）找不到工具卡，
                                // 留下孤儿卡片（用户实测：“删消息后调用工具的记录还留着”）。
                                parentMessageId = currentAssistantId.toString(),
                                parentGroupId = currentAssistantId.toString(),
                                // v1.0.54: 工具调用展示统一为折叠卡片(ToolCallCard,与思考过程/mood 同构),
                                //   消息本体不再拼"调用工具/参数/结果"文本。
                                //   send_sticker 特例: content 只保留贴纸路径(MessageBubble.extractStickerPaths
                                //   据此渲染图片),工具卡片静默(isSilentTool)。
                                content =
                                if (tc.name == "send_sticker") {
                                    extractStickerPaths(finalToolResult).joinToString("\n")
                                } else {
                                    ""
                                },
                                toolCallInfo =
                                ToolCallInfo(
                                    toolName = tc.name,
                                    arguments = safeArgumentsForHistory(tc.name, tc.arguments),
                                    result = displayResult ?: finalToolResult,
                                    isSuccess = isSuccess,
                                    delegationReceipt = result.delegation,
                                    budgetBlocked = result.status == ToolExecStatus.BUDGET_BLOCKED,
                                    // 记录本地执行耗时（不含网络等待与模型生成），
                                    // 供工具步骤右侧展示，让用户能判断慢在模型还是慢在工具。
                                    durationMs = result.durationMs,
                                    processEvidence = ToolProcessEvidence(
                                        callId = tc.id,
                                        generationId = executionIdentity.generationId,
                                        status = result.status.name,
                                        startedAt = result.traceDispatchAt,
                                        finishedAt = result.traceFinishedAt,
                                        reasoning = assistantToolMsg.reasoning.takeIf { archiveReasoning },
                                        reasoningDurationMs = assistantToolMsg.reasoningDurationMs.takeIf { archiveReasoning },
                                    ),
                                ),
                            )
                        if (tc.name == "task_plan" && isSuccess && showToolReceipt) {
                            planIdFromCreationResult(toolDisplay.toolCallInfo?.result.orEmpty())?.let { planId ->
                                planCreationMessages[planId] = toolDisplay.id.toString()
                            }
                        }
                        val finishedAt = result.finishedAt
                        val record =
                            ToolCallRecord(
                                toolName = tc.name,
                                arguments = safeArgumentsForHistory(tc.name, tc.arguments),
                                result = displayResult ?: finalToolResult,
                                isSuccess = isSuccess,
                                timestamp = finishedAt,
                                traceId = params.traceId,
                                sessionId = params.sessionId,
                                turnId = params.turnId,
                                generationId = executionIdentity.generationId,
                                roundIndex = round,
                                toolCallId = tc.id,
                                executionId = result.executionId,
                                startedAt = result.startedAt,
                                finishedAt = finishedAt,
                                status = result.status.name,
                                terminationReason =
                                if (isSuccess) {
                                    null
                                } else {
                                    (displayResult ?: finalToolResult).lineSequence().firstOrNull()?.take(200)
                                },
                            )

                        // 工具结果消息不能只放在内存 UI：切出会话、进程重启后仍需显示工具卡片。
                        // assistant(tool_calls) 已在上方落盘，这里补齐对应的 tool result 展示消息。
                        // 使用消息自身 id 做幂等 upsert，不影响当前 UI 是否正在展示该会话。
                        if (showToolReceipt) {
                            val persistedToolDisplay =
                                toolDisplay.copy(
                                    toolCallInfo =
                                    toolDisplay.toolCallInfo?.copy(
                                        arguments = safeArgumentsForHistory(tc.name, tc.arguments),
                                        result = ToolDataPrivacy.safeResultForPersistence(
                                            tc.name,
                                            displayResult ?: finalToolResult,
                                        ),
                                    ),
                                )
                            persistAssistantToolMsg(params.sessionId, persistedToolDisplay, host)
                        }
                        val snapshot = accessor.snapshot
                        val isCurrentDisplayedSession =
                            if (snapshot.isAgentMode) {
                                snapshot.agentSessionId == params.sessionId
                            } else {
                                snapshot.currentSessionId == params.sessionId
                            }
                        if (isCurrentDisplayedSession) {
                            // v1.0.54: 静默工具(list_stickers)完全不推 UI 消息 — 内部工作无痕;
                            //   send_sticker 推送 content=贴纸路径的消息(渲染图片,卡片静默);
                            //   其余工具推送空 content + toolCallInfo(折叠卡片展示)。
                            if (showToolReceipt) {
                                accessor.updateMessages { messages ->
                                    val existingIndex = messages.indexOfFirst { it.id == toolDisplay.id }
                                    val replyIndex = if (params.reuseReplyAcrossToolRounds && existingIndex < 0) {
                                        messages.indexOfFirst { it.id == currentAssistantId }
                                    } else {
                                        -1
                                    }
                                    when {
                                        existingIndex >= 0 -> messages.toMutableList().apply { this[existingIndex] = toolDisplay }
                                        // Match the conversation tree's attachment order while the reply is still streaming.
                                        replyIndex >= 0 -> messages.toMutableList().apply { add(replyIndex, toolDisplay) }
                                        else -> messages + toolDisplay
                                    }
                                }
                                accessor.update {
                                    it.copy(
                                        toolCallHistory = it.toolCallHistory + record,
                                    )
                                }
                            }
                        } else {
                            Logger.d(
                                "ToolOrchestrator",
                                "toolDisplay skipped (detached): sessionId=${params.sessionId}, " +
                                    "current=${snapshot.currentSessionId}, agent=${snapshot.agentSessionId}, " +
                                    "isAgent=${snapshot.isAgentMode}",
                            )
                        }

                        // 从 web_search 结果中提取 citation URL
                        if (tc.name == "web_search") {
                            citationUrls.addAll(extractWebSearchUrls(finalToolResult))
                        }
                    }

                    // F-13: 工具阶段结束,清除"正在执行"进度(下一轮流式生成不残留)
                    accessor.update { it.copy(toolProgressMessage = null) }
                    taskCardCoordinator.updateTaskCardPhase(taskCardId, TaskCardPhase.DONE)

                    val latestPlans = skillExecutor.getActivePlans(params.sessionId)
                    if (latestPlans.isNotEmpty()) {
                        accessor.update { state ->
                            val displayedSession = if (state.isAgentMode) state.agentSessionId else state.currentSessionId
                            if (displayedSession != params.sessionId) {
                                state
                            } else {
                                val anchoredPlans = latestPlans.mapValues { (id, plan) ->
                                    plan.withDisplayAnchor(state.agentPlans[id], planCreationMessages[id])
                                }
                                state.copy(agentPlans = state.agentPlans + anchoredPlans)
                            }
                        }
                    }

                    val callStop = execResults.firstNotNullOfOrNull { it.budgetStopReason }
                    val nextRoundBudget = if (round < maxRounds && !forceFinalResponse) execPolicy.checkRoundBudget() else null
                    val exhausted = callStop ?: nextRoundBudget?.reason
                    // 成功也可能原地打转：同工具同参数再次拿到同一结果，按进展判断而不是看失败。
                    val stalled = progressTracker.recordRound(
                        execResults.mapNotNull { result ->
                            if (result.status != ToolExecStatus.SUCCESS || !result.isSuccess) {
                                null
                            } else {
                                ToolProgressTracker.Observation(
                                    toolName = result.tc.name,
                                    arguments = result.tc.arguments,
                                    result = result.displayResult ?: result.finalToolResult,
                                )
                            }
                        },
                    ).stop
                    if (stalled) {
                        abortReason = context.getString(R.string.audit04_tool_no_progress)
                        terminationReason = ToolLoopTerminationReason.NO_PROGRESS
                        Logger.i(
                            TAG,
                            "Agent Loop 无进展停止 | round=$round | sessionId=${params.sessionId} | traceId=${params.traceId}",
                        )
                    } else if (exhausted != null) {
                        abortReason = roundBudgetStopText(exhausted)
                        terminationReason = ToolLoopTerminationReason.BUDGET_EXHAUSTED
                        Logger.i(
                            TAG,
                            "Agent Loop 工具预算耗尽 | reason=$exhausted | sessionId=${params.sessionId} | " +
                                "traceId=${params.traceId} | executedCalls=${execPolicy.executedCalls}",
                        )
                    }

                    // 是否还有下一轮请求要发。插话只在有下一轮时取：本轮就结束的话，
                    // 取出来也无处可送（用户那条消息会既没进请求、又不在队列里）。
                    val willRunAnotherRound = exhausted == null && !stalled && round < maxRounds

                    // 用户插话：工具轮跑完、下一轮请求之前，把用户生成期间说的话作为 USER 消息接在
                    // **全部 tool 结果之后**。位置只有这一处合法：
                    //  - 插在本轮 assistant(tool_calls) 与 tool 结果之间 → 拆散配对，Provider 直接 400；
                    //  - 并进某条 TOOL 消息 → TOOL 只能回填对应 tool_call_id 的结果，塞别的内容同样 400；
                    //  - 插在更早的历史中间 → 会改写模型已经看过的前缀，缓存与思考块回放都会错位。
                    // 作为一条独立的 USER 消息接在尾部，既不改动既有配对，又保证下一轮模型看到它。
                    if (willRunAnotherRound) {
                        val steeringMessages = host.drainSteeringMessages()
                        if (steeringMessages.isNotEmpty()) {
                            steeringMessages.forEach { text ->
                                conversationHistory.add(UIMessage(role = MessageRole.USER, content = text))
                            }
                            Logger.i(
                                TAG,
                                "插入用户插话 ${steeringMessages.size} 条 | sessionId=${params.sessionId} | round=$round",
                            )
                        }
                    }

                    // 创建新的占位 assistant 消息接收下一轮流式回复
                    if (willRunAnotherRound) {
                        val snapshot = accessor.snapshot
                        val isCurrentDisplayedSession2 =
                            if (snapshot.isAgentMode) {
                                snapshot.agentSessionId == params.sessionId
                            } else {
                                snapshot.currentSessionId == params.sessionId
                            }
                        if (params.reuseReplyAcrossToolRounds) {
                            if (isCurrentDisplayedSession2) {
                                accessor.updateMessages { messages ->
                                    messages.map { item ->
                                        if (item.id == currentAssistantId) {
                                            item.copy(
                                                reasoning = null,
                                                mood = null,
                                                reflection = null,
                                                reasoningDurationMs = null,
                                                reasoningReceiptJson = null,
                                                moodSkin = null,
                                            )
                                        } else {
                                            item
                                        }
                                    }
                                }
                            }
                        } else {
                            val nextAssistant = UIMessage(role = MessageRole.ASSISTANT, content = "")
                            if (isCurrentDisplayedSession2) accessor.updateMessages { it + nextAssistant }
                            currentAssistantId = nextAssistant.id
                        }
                    }

                    val stepElapsedMs = System.currentTimeMillis() - stepStartedAt
                    val toolNames = toolCallList.joinToString(",") { it.name }
                    val statuses = execResults.groupingBy { it.status }.eachCount()
                    // P3-9: 每轮耗时埋点 — 除 debug 日志外同时写入 Perf(供一次日志/ANR 诊断定位慢在哪一段)
                    Perf.log("chat-tool-round", stepElapsedMs)
                    Logger.d(
                        TAG,
                        "Agent Loop step $round/$roundLimitLabel 结束 | 工具=[$toolNames]" +
                            " | status=$statuses | 耗时=${stepElapsedMs}ms",
                    )
                    if (exhausted != null || stalled) break
                }
            }
        }

        // 计划卡必须反映未完成步骤的实际结束原因。
        val roundLimitText = context.getString(R.string.tool_budget_round_limit, maxRounds)
        val budgetEndReason = when (terminationReason) {
            ToolLoopTerminationReason.BUDGET_EXHAUSTED, ToolLoopTerminationReason.NO_PROGRESS -> abortReason
            null -> roundLimitText
            else -> null
        }
        val settledPlans = skillExecutor.settleUnfinishedPlans(params.sessionId, budgetEndReason)
        if (settledPlans.isNotEmpty()) {
            val snapshot = accessor.snapshot
            val isCurrentDisplayedSession3 =
                if (snapshot.isAgentMode) {
                    snapshot.agentSessionId == params.sessionId
                } else {
                    snapshot.currentSessionId == params.sessionId
                }
            if (isCurrentDisplayedSession3) {
                accessor.update { state ->
                    val anchoredPlans = settledPlans.mapValues { (id, plan) ->
                        plan.withDisplayAnchor(state.agentPlans[id])
                    }
                    state.copy(agentPlans = state.agentPlans + anchoredPlans)
                }
            }
        }

        // 默认由模型提供最终答复。编排器结束时补上具体原因。
        if (finalAssistantMessage == null) {
            val reasonText = abortReason ?: if (terminationReason == null) roundLimitText else null
            if (reasonText != null) {
                finalAssistantMessage =
                    UIMessage(
                        id = currentAssistantId,
                        role = MessageRole.ASSISTANT,
                        content = reasonText,
                    )
                // B-04: 替换语义而非追加 — 占位消息已在 UI 中,追加同 id 会渲染两条相同气泡。
                // 命中既有同 id 消息则原地替换,否则追加新消息。
                accessor.updateMessages { list ->
                    if (list.any { it.id == finalAssistantMessage.id }) {
                        list.map { item ->
                            if (item.id == finalAssistantMessage.id && params.reuseReplyAcrossToolRounds && item.content.isNotBlank()) {
                                item.copy(content = item.content + "\n\n" + reasonText)
                            } else if (item.id == finalAssistantMessage.id) finalAssistantMessage else item
                        }
                    } else {
                        list + finalAssistantMessage
                    }
                }
            }
        }

        // Phase 3: 结构化终态 — 循环条件退出(while 条件失败)只可能是轮次上限;
        // success 仅表示"正常完成最终答复",熔断/兜底退出一律为 false,
        // 并把终止原因作为 error message 交给上层(否则 ChatViewModel 只能报未知错误)。
        val effectiveReason = terminationReason ?: ToolLoopTerminationReason.ROUND_LIMIT
        val completed = effectiveReason == ToolLoopTerminationReason.COMPLETED
        val terminationDetail =
            when (effectiveReason) {
                ToolLoopTerminationReason.COMPLETED -> null
                ToolLoopTerminationReason.ROUND_LIMIT -> roundLimitText
                else -> abortReason ?: "工具调用循环提前终止(${effectiveReason.name})"
            }

        Logger.i(
            TAG,
            "Agent Loop 结束 | sessionId=${params.sessionId} | rounds=$round/$roundLimitLabel" +
                " | toolCalls=${execPolicy.emittedToolCallCount} | chars=${execPolicy.streamedCharCount}" +
                " | success=$completed | reason=$effectiveReason",
        )
        return ToolLoopResult(
            finalAssistantId = currentAssistantId,
            round = round,
            totalToolCallCount = execPolicy.emittedToolCallCount,
            totalCharCount = execPolicy.streamedCharCount,
            firstTokenTime = firstTokenTime,
            citationUrls = citationUrls.toList(),
            success = completed,
            error =
            if (completed) {
                null
            } else {
                ToolLoopError(
                    type = ChatErrorType.TOOL_ERROR,
                    message = terminationDetail ?: effectiveReason.name,
                )
            },
            finalAssistantMessage = finalAssistantMessage?.let { message ->
                val text = memoryReceipts.finish(params.toolExecutionContext?.memoryUserText, message.content)
                if (text == message.content) message else message.copy(content = text)
            },
            toolRounds = toolRounds.toList(),
            terminationReason = effectiveReason,
        )
    }

    /**
     * P2-7: 轮次预算命中的用户可见收尾文案。
     *
     * 与 ToolLoopResult.error.message 同源,最终由 runLoop 收尾注入为 assistant 消息,
     * 保证"提前收尾"对用户可见(而不是只有任务卡悬空)。
     */
    private fun roundBudgetStopText(reason: ToolExecutionPolicy.StopReason): String = context.getString(
        when (reason) {
            ToolExecutionPolicy.StopReason.MAX_TOTAL_CALLS -> R.string.tool_budget_call_limit
            ToolExecutionPolicy.StopReason.MAX_TOTAL_OUTPUT_CHARS -> R.string.tool_budget_output_limit
            ToolExecutionPolicy.StopReason.TIME_BUDGET_EXHAUSTED -> R.string.tool_budget_time_limit
        },
    )

    private fun toolRoundEntity(params: ToolLoopParams, round: Int, result: ToolExecResult) = ToolRoundEntity(
        id = "${params.traceId.ifBlank { params.sessionId }}:$round:${result.tc.id}",
        turnId = params.turnId,
        roundIndex = round,
        toolCallId = result.tc.id,
        toolName = result.tc.name,
        argsJson = safeArgumentsForHistory(result.tc.name, result.tc.arguments),
        resultJson = ToolDataPrivacy.safeResultForPersistence(result.tc.name, result.finalToolResult),
        status = result.status.name,
        startedAt = result.startedAt.coerceAtMost(result.finishedAt),
        finishedAt = result.finishedAt,
        errorDetail =
        if (result.isSuccess) {
            null
        } else {
            ToolDataPrivacy.safeResultForPersistence(
                result.tc.name,
                result.displayResult ?: result.finalToolResult,
            )
        },
    )

    private suspend fun persistToolRoundIncrementally(params: ToolLoopParams, round: Int, result: ToolExecResult) {
        if (params.turnId.isBlank()) return
        resultOf { sessionRepository.upsertToolRound(toolRoundEntity(params, round, result)) }
            .onError { msg, t ->
                Logger.w(TAG, "工具轮增量落盘失败: ${result.tc.name}: $msg", t)
            }
    }

    /**
     * Phase 3: 是否整轮按只读并发执行。
     *
     * 条件(需全部满足):
     *  - [parallelReadOnlyToolsEnabled] 开启(默认关闭 → 与 B-38 串行行为完全一致);
     *  - 同一轮 ≥2 个调用(单调用无需并发);
     *  - 非弱工具模型(沿用 B-38 的弱模型降级);
     *  - 每个调用都命中只读白名单,且不路由到 skill(未知工具/skill 一律串行)。
     *
     * 混合轮(含写入/副作用工具)整体串行,避免破坏"先读后写"的调用顺序语义。
     */
    private fun shouldExecuteRoundInParallel(toolCallList: List<ToolCall>, params: ToolLoopParams): Boolean {
        if (!parallelReadOnlyToolsEnabled || toolCallList.size <= 1) return false
        // 用户可在「实验功能」中一键关闭只读工具并行(灰度开关)
        if (!params.experiments.parallelReadOnlyTools) return false
        if (WeakToolUseDetector.isWeakToolModel(params.model)) return false
        return toolCallList.all { tc ->
            val routedToSkill =
                params.routeSnapshot?.routeFor(tc.name) is ToolRouteSnapshot.Route.Skill ||
                    (params.routeSnapshot == null && params.skillMap.containsKey(tc.name))
            !routedToSkill && classifyToolExecution(tc.name) == ToolExecCategory.READ_ONLY
        }
    }

    /**
     * Phase 3: 按模式执行一轮工具调用。
     *
     * - [parallel] = false: 顺序执行(与既有行为一致);
     * - [parallel] = true: 以 [READ_ONLY_TOOL_MAX_PARALLELISM] 为上限并发执行,
     *   `awaitAll` 保证结果列表与 [toolCallList] 顺序一一对应(原始 tool-call 顺序回填)。
     */
    private suspend fun executeToolRound(
        toolCallList: List<ToolCall>,
        parallel: Boolean,
        execute: suspend (Int, ToolCall) -> ToolExecResult,
    ): List<ToolExecResult> {
        if (!parallel || toolCallList.size <= 1) {
            return toolCallList.mapIndexed { idx, tc -> execute(idx, tc) }
        }
        val semaphore = Semaphore(minOf(READ_ONLY_TOOL_MAX_PARALLELISM, toolCallList.size))
        return coroutineScope {
            toolCallList.mapIndexed { idx, tc ->
                async { semaphore.withPermit { execute(idx, tc) } }
            }.awaitAll()
        }
    }

    /**
     * Phase 3: per-turn 状态写入串行锁。
     *
     * 只读并发轮中,TaskCard/PendingToolCallStore/execPolicy/hook/host 回调等
     * "按单 turn 顺序使用"设计的非原子状态,统一经此锁串行写入;
     * [lock] 为 null(串行路径)时直接执行,零额外开销、行为与现状一致。
     */
    private suspend fun <T> withTurnLock(lock: Mutex?, block: suspend () -> T): T {
        if (lock == null) return block()
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }

    /**
     * P2-18: 阻塞型工具专用执行线程池。
     *
     * 工具实现(BrowserAutomationTool / CodeExecutionTool / WorkspaceTool 等)为适配
     * ToolRegistry 的同步 ToolFn 签名,内部用 [kotlinx.coroutines.runBlocking] 桥接
     * suspend API;runBlocking 是阻塞调用,协程取消无法送达,导致外层 withTimeoutOrNull
     * 失效(假超时:超时分支永远走不到,IO 线程被卡死)。
     *
     * 方案:阻塞调用放到专用 daemon 线程池执行,外层用轮询 future 的方式保持协程可取消;
     * 超时后 [java.util.concurrent.Future.cancel] 中断专用线程(runBlocking 事件循环感知
     * 线程中断并取消内部挂起),让超时真正生效,同时不占共享 IO 池线程。
     */
    private val blockingToolExecutor: java.util.concurrent.ExecutorService =
        java.util.concurrent.Executors.newCachedThreadPool { r ->
            Thread(r, "muse-tool-blocking").apply { isDaemon = true }
        }

    /**
     * P2-33: 发生过「超时后迟到结果」的工具调用 id 台账(诊断用;同一 id 的后续新执行
     * 不会被它阻断,因为结果闸门按执行代次(每次执行新建)判定)。
     */
    private val abandonedToolCallIds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** P2-33: 超时后被丢弃的迟到结果计数(诊断/单测断言)。 */
    private val lateDroppedResultCount = java.util.concurrent.atomic.AtomicInteger(0)

    /** P2-33: 该 toolCallId 是否发生过超时迟到(其结果已被丢弃)。 */
    internal fun isToolCallAbandoned(toolCallId: String): Boolean = toolCallId in abandonedToolCallIds

    /** P2-33: 超时后被丢弃的迟到结果数量。 */
    internal fun droppedLateResultCount(): Int = lateDroppedResultCount.get()

    /**
     * P2-18: 在专用线程执行阻塞型工具调用并施加可中断的超时。
     *
     * P2-33: 结果经 [ToolResultGate] 发布 — 超时先作废闸门再 cancel,忽略中断的调用即使
     * 稍后跑完,其结果也只会被丢弃([lateDroppedResultCount] 计数 + 日志),不会进入
     * TaskCard / 消息 / toolCallRecord;同一 toolCallId 的迟到结果因此无法再影响状态
     * ([abandonedToolCallIds] 留痕)。同一 toolCallId 的后续新执行使用新闸门,不受旧代次影响。
     *
     * @param timeoutMs 超时毫秒
     * @param toolCallId 工具调用 id(迟到丢弃留痕/诊断用)
     * @param block 阻塞型工具执行(内部可含 runBlocking)
     * @return 执行结果;超时返回 null(调用方按既有超时语义处理)
     */
    internal suspend fun executeBlockingToolWithHardTimeout(
        timeoutMs: Long,
        toolCallId: String,
        block: (ToolResultGate) -> String,
    ): String? {
        currentCoroutineContext().ensureActive()
        val gate = ToolResultGate { onLateResultDropped(toolCallId) }
        val future = blockingToolExecutor.submit { gate.publish(block(gate)) }
        var received = false
        return try {
            withTimeoutOrNull(timeoutMs) {
                while (!future.isDone) delay(50)
                try {
                    future.get()
                } catch (e: java.util.concurrent.ExecutionException) {
                    throw (e.cause ?: e)
                }
                gate.valueOrNull()
            }.also { received = it != null }
        } finally {
            if (!received) {
                gate.abandon()
                abandonedToolCallIds.add(toolCallId)
                future.cancel(true)
            }
        }
    }

    /**
     * P2-33: 超时执行的结果未被发布(迟到)时的诊断入口。
     * 结果本身已被 [ToolResultGate] 丢弃,这里只计数与留痕,不做任何状态写入。
     */
    private fun onLateResultDropped(toolCallId: String) {
        lateDroppedResultCount.incrementAndGet()
        Logger.w(TAG, "丢弃超时工具的迟到结果(已切断回写) | toolCallId=$toolCallId")
    }

    /** 手动重试也使用原审批、预检、超时和分派链。独立调用号让旧的失败回执仍可追溯。 */
    internal suspend fun retryStep(
        cardId: String,
        step: io.zer0.muse.ui.taskcard.TaskStep,
        origin: ToolRetryOrigin,
        coordinator: ChatTaskCardCoordinator,
        host: ToolLoopHost,
        current: suspend () -> Boolean,
    ) {
        val session = origin.sessionId
        val tc = ToolCall(step.toolCallId, step.toolName, step.rawArgs)
        val params = origin.parameters(cardId).copy(
            toolExecutionContext = origin.context.copy(expectedRegistration = origin.registration(tc.name)),
        )
        val job = currentCoroutineContext()[Job]
        suspend fun valid(): Boolean {
            if (!origin.storageCurrent() || job?.isActive != true) return false
            val record = sessionRepository.getSessionById(session) ?: return false
            if (record.deletedAt != null || record.assistantId != (origin.context.assistantId ?: "default")) return false
            val assistant = assistantRepository.getById(record.assistantId) ?: return false
            if (!origin.accepts(tc.name, assistant, toolRegistry, skillRepository::getById)) return false
            if (cardId !in sessionRepository.getVisibleMessageIds(session, setOf(cardId))) return false
            return current() && job.isActive
        }
        fun failed(message: String): ToolExecResult {
            coordinator.updateTaskCardStepForCall(cardId, tc.id, -1) {
                it.copy(status = TaskStepStatus.FAILED, result = message, finishedAt = System.currentTimeMillis(), progressText = null)
            }
            return ToolExecResult(step.toolCallIndex, tc, message, false, status = ToolExecStatus.FAILED)
        }
        val identity = io.zer0.muse.session.GenerationIdentity(session, origin.turnId, tc.id, tc.id)
        var saved = false
        var result: ToolExecResult? = null
        try {
            if (!valid()) {
                result = failed(context.getString(R.string.tools_retry_context_changed))
                return
            }
            saved = savePendingToolCalls(session, listOf(tc), identity)
            if (!saved) {
                result = failed(context.getString(R.string.chat_tool_checkpoint_failed))
                return
            }
            result = executeSingleToolCall(
                params, cardId, tc, step.toolCallIndex, host, coordinator,
                ToolExecutionPolicy(executionLimits), null, null, null, ToolRetryBudget(),
                retryCurrent = ::valid,
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            val status = if (cancelled is kotlinx.coroutines.TimeoutCancellationException) ToolExecStatus.TIMED_OUT else ToolExecStatus.CANCELLED
            result = ToolExecResult(step.toolCallIndex, tc, status.name, false, status = status)
            throw cancelled
        } catch (error: Exception) {
            Logger.w(TAG, "Could not retry tool", error)
            result = failed(context.getString(R.string.tools_retry_context_changed))
        } finally {
            withContext(NonCancellable) {
                if (origin.storageCurrent()) {
                    result?.let { receipt ->
                        val durable = resultOf {
                            sessionRepository.upsertToolRound(toolRoundEntity(params, origin.round, receipt))
                        }.onError { _, cause -> Logger.w(TAG, "Unable to persist retry receipt", cause) }.isSuccess
                        if (saved) {
                            resultOf {
                                if (durable && !receipt.status.outcomeUnknown) {
                                    PendingToolCallStore.clearResolved(session, setOf(tc.id))
                                } else {
                                    PendingToolCallStore.recordResult(
                                        session,
                                        tc.id,
                                        ToolDataPrivacy.safeResultForPersistence(tc.name, receipt.finalToolResult),
                                        generationId = identity.generationId,
                                        outcomeUnknown = receipt.status.outcomeUnknown,
                                    )
                                }
                            }.onError { _, cause -> Logger.w(TAG, "Unable to settle retry checkpoint", cause) }
                        }
                    }
                }
            }
        }
    }

    // M3.2 接线:函数体量/复杂度为本文件历史遗留(审批、Hook、媒体落库、任务卡多路径汇聚),
    // 本次仅新增预算放行/落账两小段;整体拆分属独立重构任务(先例:A5 LargeClass 豁免注释)。
    @Suppress("LongMethod", "CyclomaticComplexMethod", "ReturnCount")
    private suspend fun executeSingleToolCall(
        params: ToolLoopParams,
        taskCardId: String?,
        tc: ToolCall,
        idx: Int,
        host: ToolLoopHost,
        taskCardCoordinator: ChatTaskCardCoordinator,
        execPolicy: ToolExecutionPolicy,
        /** Phase 3: 只读并发轮的 per-turn 状态写锁;串行路径为 null(无开销)。 */
        stateLock: Mutex?,
        /** Phase 3: 只读并发轮的审批提示写锁(审批挂起期间不持有 stateLock)。 */
        approvalLock: Mutex?,
        inlineOutputBudgetTokens: Int?,
        retryBudget: ToolRetryBudget,
        displayMessageId: Uuid = Uuid.random(),
        lastShownCardId: String? = null,
        delegated: DelegationCallReceipt? = null,
        retryCurrent: (suspend () -> Boolean)? = null,
    ): ToolExecResult {
        if (!params.allowToolExecution) {
            val finishedAt = System.currentTimeMillis()
            val pausedText = "工具 ${tc.name} 已暂停，本轮未执行真实操作"
            val safeToolName = tc.name.replace("\\", "\\\\").replace("\"", "\\\"")
            withTurnLock(stateLock) {
                taskCardCoordinator.updateTaskCardStepForCall(taskCardId, tc.id, idx) { s ->
                    s.copy(
                        status = ToolExecStatus.CANCELLED.toTaskStepStatus(),
                        result = pausedText,
                        finishedAt = finishedAt,
                    )
                }
            }
            return ToolExecResult(
                idx = idx,
                tc = tc,
                finalToolResult = """{"error":"tool_execution_paused","tool":"$safeToolName"}""",
                isSuccess = false,
                displayResult = pausedText,
                status = ToolExecStatus.CANCELLED,
                finishedAt = finishedAt,
            )
        }
        // 单工具暂停是动态状态:用户可在前一个步骤执行/审批期间暂停后续调用。
        // 只在真实副作用开始前检查,不强杀已在途工具。
        if (taskCardCoordinator.isTaskStepPauseRequested(taskCardId, tc.id, idx)) {
            return pausedToolCallResult(
                sessionId = params.sessionId,
                taskCardId = taskCardId,
                tc = tc,
                idx = idx,
                taskCardCoordinator = taskCardCoordinator,
                stateLock = stateLock,
                host = null,
            )
        }
        val snapshot = params.routeSnapshot
        val freshMcp = snapshot?.registrations?.get(tc.name)?.definition?.mcpOrigin?.requiresFreshApproval == true
        if (!host.wasToolOffered(tc.name) ||
            (snapshot != null && !toolRegistry.currentSnapshotRoute(snapshot, tc.name, params.toolExecutionContext))
        ) {
            val reason = "工具或权限已变化。请重新查找工具。"
            val finishedAt = System.currentTimeMillis()
            withTurnLock(stateLock) {
                PendingToolCallStore.updateState(tc.id, PendingToolCallStore.ABORTED, "tool_access_changed", params.sessionId)
                taskCardCoordinator.updateTaskCardStepForCall(taskCardId, tc.id, idx) { step ->
                    step.copy(status = TaskStepStatus.FAILED, result = reason, finishedAt = finishedAt, progressText = null)
                }
            }
            return ToolExecResult(idx, tc, "Error: $reason", false, status = ToolExecStatus.FAILED, finishedAt = finishedAt)
        }
        suspend fun budgetBlocked(decision: ToolExecutionPolicy.Decision, toolStartAt: Long? = null): ToolExecResult {
            val reason = checkNotNull(decision.reason)
            val finishedAt = System.currentTimeMillis()
            val displayResult = context.getString(R.string.tool_budget_call_skipped, roundBudgetStopText(reason))
            Logger.w(
                TAG,
                "工具未执行 | status=BUDGET_BLOCKED | reason=$reason | ${decision.detail} | " +
                    "sessionId=${params.sessionId} | traceId=${params.traceId} | tool=${tc.name}",
            )
            withTurnLock(stateLock) {
                taskCardCoordinator.updateTaskCardStepForCall(taskCardId, tc.id, idx) { step ->
                    step.copy(
                        status = TaskStepStatus.BUDGET_BLOCKED,
                        result = displayResult,
                        progressText = null,
                        finishedAt = finishedAt,
                    )
                }
                PendingToolCallStore.updateState(tc.id, PendingToolCallStore.ABORTED, "budget_blocked", params.sessionId)
                if (toolStartAt != null) host.onToolFinish(tc.id, tc.name, false, 0L)
            }
            return ToolExecResult(
                idx = idx,
                tc = tc,
                finalToolResult = """{"error":"tool_execution_policy_blocked","reason":"$reason"}""",
                isSuccess = false,
                displayResult = displayResult,
                status = ToolExecStatus.BUDGET_BLOCKED,
                budgetStopReason = reason,
                finishedAt = finishedAt,
            )
        }
        val initialBudget = withTurnLock(stateLock) { execPolicy.checkRoundBudget() }
        if (!initialBudget.allowed) return budgetBlocked(initialBudget)
        // v1.x: 通知宿主工具开始执行(含审批等待时间),用于细粒度进度
        val toolStartAt = System.currentTimeMillis()
        withTurnLock(stateLock) { host.onToolStart(tc.id, tc.name) }

        // v1.0.53: 统一解析参数(Hook 拦截与参数化审批共用)
        val paramsMap = parseToolCallArgs(tc.arguments)

        fun publishToolEvent(name: String, outcome: Boolean? = null) =
            io.zer0.muse.data.plugin.PluginActivationBridge.publishToolEvent(name, tc.name, tc.id, params.sessionId, outcome)
        publishToolEvent("tool_call_requested")
        var settingsPreview: SettingsProposalOutcome.Proposal? = null
        try {
            // P1-1: ToolLifecycleHook.onToolCallRequested — 可拦截工具调用
            if (hookRegistry != null) {
                var blocked: io.zer0.muse.hook.ToolCallAction.Block? = null
                // Phase 3: hook 注册表非并发安全,并发轮经 stateLock 串行调用
                withTurnLock(stateLock) {
                    hookRegistry.executeNoResult(io.zer0.muse.hook.ToolLifecycleHook::class) { hook ->
                        if (blocked != null) return@executeNoResult
                        when (val action = hook.onToolCallRequested(tc.name, paramsMap)) {
                            is io.zer0.muse.hook.ToolCallAction.Block -> blocked = action
                            is io.zer0.muse.hook.ToolCallAction.Allow -> { /* 继续 */ }
                        }
                    }
                }
                if (blocked != null) {
                    val blockResult = """{"error": "Tool blocked by hook", "reason": "${blocked.reason}"}"""
                    // v2.6.2（工具审计）: 与 Denied 同口径收尾 —— 写终态步骤 + 清理 pending，
                    // 否则重启恢复时该调用可能被当作未完成调用重新执行。
                    withTurnLock(stateLock) {
                        taskCardCoordinator.updateTaskCardStepForCall(taskCardId, tc.id, idx) { s ->
                            s.copy(
                                status = TaskStepStatus.FAILED,
                                result = blockResult,
                                finishedAt = System.currentTimeMillis(),
                            )
                        }
                        PendingToolCallStore.updateState(tc.id, PendingToolCallStore.ABORTED, "hook_blocked", params.sessionId)
                        host.onToolFinish(tc.id, tc.name, false, 0L)
                    }
                    return ToolExecResult(idx, tc, blockResult, false, status = ToolExecStatus.FAILED)
                }
            }

            // v2.6.7 / v2.7: 通道预检 + 总闸判断必须**早于审批**。
            // 原来预检在审批之后：注定失败的调用也会先弹一次审批，用户点了「允许」再被告知执行不了。
            val screenTool = io.zer0.muse.automation.core.isScreenAutomationTool(tc.name)
            val screenEnabled = !screenTool || host.automationEnabled()
            val notificationBlock = if (tc.name == "notify" && snapshot?.routeFor(tc.name) !is ToolRouteSnapshot.Route.Skill) {
                NotifyTool.preflight(paramsMap["priority"]?.toString(), toolRegistry.toolAlertAvailable)
            } else {
                null
            }
            val preflight = notificationBlock ?: ToolChannelPreflight.checkPreflightable(
                tc.name,
                if (screenTool && screenEnabled) host.availableDeviceChannels() else null,
                screenEnabled,
            )
            if (preflight is ToolChannelPreflight.Result.Blocked) {
                if (tc.name == "notify" && NotifyTool.needsTaskFollowUp(preflight.message)) {
                    currentCoroutineContext()[MissedTaskNotification]?.record?.invoke(params.sessionId)
                }
                Logger.w(TAG, "预检拦截 ${tc.name}: ${preflight.message.take(60)}")
                withTurnLock(stateLock) {
                    taskCardCoordinator.updateTaskCardStepForCall(taskCardId, tc.id, idx) { s ->
                        s.copy(
                            status = TaskStepStatus.FAILED,
                            result = preflight.message,
                            finishedAt = System.currentTimeMillis(),
                        )
                    }
                    PendingToolCallStore.updateState(tc.id, PendingToolCallStore.ABORTED, "channel_preflight_blocked", params.sessionId)
                    host.onToolFinish(tc.id, tc.name, false, 0L)
                }
                return ToolExecResult(idx, tc, preflight.message, false, status = ToolExecStatus.FAILED)
            }

            // 等待用户决定时释放 stateLock，其他只读工具可以写入结果。
            var userApprovalRequested = false
            val appUi = params.toolExecutionContext?.appUiVisibility
            val appUiCall = tc.name == AppUiVisibilityTool.NAME
            val appUiWrite = AppUiVisibilityTool.isWrite(tc.name, paramsMap["action"] as? String)
            val appUiChange = if (appUiWrite) AppUiVisibilityTool.parseChange(tc.arguments) else null
            val approvalContext = params.toolExecutionContext?.copy(toolCallId = tc.id)
            // 审批快照只属于本次调用。不同会话可能复用相同的工具调用号。
            val approvalBrowser = if (BrowserAutomationTool.requiresPerCallApproval(tc.name)) {
                params.sessionId.takeIf(String::isNotBlank)?.let(browserManagerRegistry::getForSession)
            } else null
            val approvalOrigin = approvalBrowser?.let(BrowserAutomationTool::currentPageOrigin)
            val action = TaskAction(tc, approvalContext, snapshot, approvalOrigin.orEmpty())
            val resolvedApproval =
                withTurnLock(approvalLock) {
                    action.refusal()?.let { return@withTurnLock ToolApprovalState.Denied(it, source = DenySource.POLICY) }
                    val blocked = toolRegistry.screenAutomationBlock(tc.name)
                    val browserOriginDenied = if (BrowserAutomationTool.requiresPerCallApproval(tc.name) && approvalOrigin == null) {
                        ToolApprovalState.Denied("当前页面域名未知，无法确认在哪个站点操作", source = DenySource.POLICY)
                    } else null
                    val memoryBlock = MemoryActions.blocked(tc.name, approvalContext?.memoryUserText)
                    val specialOutcome: SettingsProposalOutcome? = when {
                        ToolDataPrivacy.rejectsArguments(tc.name, tc.arguments) ->
                            SettingsProposalOutcome.Denied("Invalid or protected arguments.")
                        memoryBlock != null -> SettingsProposalOutcome.Denied(memoryBlock)
                        tc.name in MemoryActions.confirm -> toolRegistry.memoryFacts?.preview(
                            tc.name,
                            toolRegistry.parseArgumentsLenient(tc.arguments).mapValues { toolRegistry.jsonArgValue(it.value) },
                            approvalContext,
                        ) ?: SettingsProposalOutcome.Denied("Memory unavailable.")
                        appUiWrite -> appUiChange?.let {
                            AppUiVisibilityTool.registeredApprovalPreview(it, tc.id, approvalContext)
                        }
                        tc.name == MemoryConfigTool.NAME_SET -> MemoryConfigTool.registeredApprovalPreview(
                            paramsMap.mapValues { (_, value) -> value?.toString().orEmpty() },
                            tc.id,
                            approvalContext,
                        )
                        tc.name == AssistantManageTools.NAME_UPDATE_PERSONA ->
                            AssistantManageTools.preparePersonaUpdateApproval(
                                assistantRepository,
                                paramsMap.mapValues { (_, value) -> value.toString() },
                                tc.id,
                                approvalContext,
                            )
                        else -> null
                    }
                    settingsPreview = specialOutcome as? SettingsProposalOutcome.Proposal
                    val specialPreview = settingsPreview?.summary
                    if (appUiCall && (appUi == null || !appUi.current())) {
                        ToolApprovalState.Denied(AppUiVisibilityTool.FOREGROUND_REQUIRED, source = DenySource.POLICY)
                    } else if (appUiWrite && appUiChange == null) {
                        ToolApprovalState.Denied(AppUiVisibilityTool.INVALID_CHANGE, source = DenySource.POLICY)
                    } else if (specialOutcome is SettingsProposalOutcome.Denied) {
                        ToolApprovalState.Denied(specialOutcome.reason, source = DenySource.POLICY)
                    } else if (specialOutcome is SettingsProposalOutcome.NoChange) {
                        ToolApprovalState.Auto
                    } else if (blocked != null) {
                        ToolApprovalState.Denied(blocked.message, source = DenySource.POLICY)
                    } else if (browserOriginDenied != null) {
                        browserOriginDenied
                    } else {
                        val approvalArgs =
                            if (tc.name == AssistantManageTools.NAME_UPDATE_PERSONA) {
                                AssistantManageTools.redactedApprovalArguments(paramsMap)
                            } else {
                                paramsMap
                            }
                        host.requestToolApproval(tc.name, tc.id, specialPreview ?: approvalPreview(tc, approvalOrigin), approvalArgs) {
                            userApprovalRequested = true
                            Logger.d(TAG, "工具 ${tc.name} 等待审批(APPROVAL_PENDING) | sessionId=${params.sessionId}")
                            withTurnLock(stateLock) {
                                PendingToolCallStore.updateState(tc.id, PendingToolCallStore.APPROVAL_PENDING, chatId = params.sessionId)
                                taskCardCoordinator.updateTaskCardStepForCall(taskCardId, tc.id, idx) { step ->
                                    step.copy(progressText = APPROVAL_WAIT_LABEL)
                                }
                            }
                            hookRegistry?.executeNoResult(io.zer0.muse.hook.ToolLifecycleHook::class) { hook ->
                                hook.onToolApprovalRequested(tc.name)
                            }
                        }
                    }
                }
            val approvalState = when {
                freshMcp && resolvedApproval.isExecutable &&
                    (
                        !userApprovalRequested || resolvedApproval !is ToolApprovalState.Approved ||
                            resolvedApproval.argOverrides.isNotEmpty()
                        ) ->
                    ToolApprovalState.Denied("Fresh MCP confirmation required.", source = DenySource.POLICY)
                action.needsApproval && resolvedApproval !is ToolApprovalState.Denied &&
                    resolvedApproval !is ToolApprovalState.Answered &&
                    (!userApprovalRequested || resolvedApproval !is ToolApprovalState.Approved || resolvedApproval.argOverrides.isNotEmpty()) ->
                    ToolApprovalState.Denied(TaskActionPolicy.STALE, source = DenySource.POLICY)
                resolvedApproval == ToolApprovalState.Pending ->
                    ToolApprovalState.Denied("Approval is still pending", source = DenySource.SYSTEM)
                retryCurrent != null && resolvedApproval !is ToolApprovalState.Denied &&
                    (!retryCurrent() || !host.mayDispatchDeviceTool(tc.name, paramsMap, resolvedApproval)) ->
                    ToolApprovalState.Denied(context.getString(R.string.tools_retry_context_changed), source = DenySource.POLICY)
                else -> resolvedApproval
            }
            publishToolEvent("tool_permission_checked", approvalState !is ToolApprovalState.Denied)

            // P1-1: ToolLifecycleHook.onToolPermissionChecked
            if (hookRegistry != null) {
                val approved = approvalState !is ToolApprovalState.Denied
                withTurnLock(stateLock) {
                    hookRegistry.executeNoResult(io.zer0.muse.hook.ToolLifecycleHook::class) { hook ->
                        hook.onToolPermissionChecked(tc.name, approved)
                    }
                }
            }

            if (approvalState is ToolApprovalState.Denied) {
                TaskActionPolicy.notice(approvalState.reason)?.let { host.onToolLoopError(ChatErrorType.TOOL_ERROR, it, false) }
                val deniedResult = kotlinx.serialization.json.buildJsonObject {
                    put("error", kotlinx.serialization.json.JsonPrimitive(denialErrorLabel(approvalState.source)))
                    put("reason", kotlinx.serialization.json.JsonPrimitive(approvalState.reason))
                }.toString()
                val denial = when (approvalState.source) {
                    DenySource.USER -> DelegationCallState.REJECTED
                    DenySource.POLICY -> DelegationCallState.POLICY_BLOCKED
                    DenySource.SYSTEM -> DelegationCallState.APPROVAL_FAILED
                    DenySource.TIMEOUT -> DelegationCallState.TIMED_OUT
                    DenySource.CANCELLED -> DelegationCallState.CANCELLED
                }
                withTurnLock(stateLock) {
                    taskCardCoordinator.updateTaskCardStepForCall(taskCardId, tc.id, idx) { s ->
                        s.copy(
                            status = TaskStepStatus.CANCELLED,
                            result = deniedResult,
                            progressText = null,
                            finishedAt = System.currentTimeMillis(),
                        )
                    }
                    PendingToolCallStore.updateState(
                        tc.id,
                        PendingToolCallStore.ABORTED,
                        denialAuditNote(approvalState.source),
                        params.sessionId,
                    )
                }
                withTurnLock(stateLock) {
                    host.onToolFinish(tc.id, tc.name, false, 0L)
                }
                return ToolExecResult(
                    idx,
                    tc,
                    deniedResult,
                    false,
                    status = if (approvalState.reason == TaskActionPolicy.UNVERIFIED) ToolExecStatus.UNKNOWN else ToolExecStatus.DENIED,
                    delegation = delegated?.copy(state = denial),
                )
            }

            // v2.6.2（工具审计）: Answered 语义是“用户提供自定义回答，不执行工具”。
            // 旧实现只对 Denied 短路，Answered 会继续合并参数并真实执行 —— 语义与实现相反。
            // 这里把 Answered 当成终态：把用户回答作为工具结果返回，不执行。
            if (approvalState is ToolApprovalState.Answered) {
                val answeredResult = """{"user_answer": "${approvalState.answer}"}"""
                withTurnLock(stateLock) {
                    taskCardCoordinator.updateTaskCardStepForCall(taskCardId, tc.id, idx) { s ->
                        s.copy(
                            status = TaskStepStatus.SUCCESS,
                            result = approvalState.answer,
                            progressText = null,
                            finishedAt = System.currentTimeMillis(),
                        )
                    }
                    PendingToolCallStore.updateState(tc.id, PendingToolCallStore.ABORTED, "user_answered", params.sessionId)
                }
                withTurnLock(stateLock) {
                    host.onToolFinish(tc.id, tc.name, true, 0L)
                }
                return ToolExecResult(idx, tc, answeredResult, true, status = ToolExecStatus.SUCCESS)
            }

            // 审批弹窗期间也允许用户暂停尚未开始的工具;批准返回后再次闸门检查,
            // 确保审批通过不会绕过用户刚设置的暂停意图。
            if (taskCardCoordinator.isTaskStepPauseRequested(taskCardId, tc.id, idx)) {
                return pausedToolCallResult(
                    sessionId = params.sessionId,
                    taskCardId = taskCardId,
                    tc = tc,
                    idx = idx,
                    taskCardCoordinator = taskCardCoordinator,
                    stateLock = stateLock,
                    host = host,
                )
            }

            // P2-4: 审计日志 — 用户审批放行工具
            if (userApprovalRequested && approvalState is ToolApprovalState.Approved) {
                withTurnLock(stateLock) {
                    auditLogger?.log(
                        category = "user_action",
                        action = "approve_tool",
                        target = tc.id,
                        detail = mapOf("tool" to tc.name),
                    )
                }
            }

            // v1.x: 审批阶段用户覆盖的参数(如 generate_image 的 reference_image 本地图)合并到 tc.arguments
            // 合并规则: argOverrides 中的键覆盖 LLM 原始 JSON 中的同名键;原始 JSON 解析失败时仅用 overrides
            val effectiveArguments =
                if (approvalState is ToolApprovalState.Approved && approvalState.argOverrides.isNotEmpty()) {
                    mergeToolArguments(tc.arguments, approvalState.argOverrides)
                } else {
                    tc.arguments
                }

            val stepStartedAt = System.currentTimeMillis()

            // delegate_agent 步骤启动前解析助手名,更新步骤标题/进度文本
            val delegateAgentInfo =
                if (tc.name == "delegate_agent") {
                    resultOf {
                        TaskCardData.parseDelegateAgentArgs(tc.arguments)
                    }.getOrNull()
                } else {
                    null
                }
            val assistantName =
                delegateAgentInfo?.assistantId?.takeIf { it.isNotBlank() }?.let { id ->
                    resultOf { assistantRepository.getById(id)?.name }.getOrNull()?.takeIf { it.isNotBlank() }
                }
            val stepTitle = if (assistantName != null) "委托给 $assistantName" else tc.name
            val stepProgress = if (assistantName != null) "正在委托给 $assistantName..." else null
            val claimedForExecution =
                withTurnLock(stateLock) {
                    taskCardCoordinator.markTaskStepRunningIfNotPaused(
                        taskCardId = taskCardId,
                        toolCallId = tc.id,
                        fallbackIndex = idx,
                    ) { s ->
                        s.copy(
                            title = stepTitle,
                            status = TaskStepStatus.RUNNING,
                            startedAt = stepStartedAt,
                            progressText = stepProgress,
                            pauseRequested = false,
                        )
                    }
                }
            if (!claimedForExecution) {
                return pausedToolCallResult(
                    sessionId = params.sessionId,
                    taskCardId = taskCardId,
                    tc = tc,
                    idx = idx,
                    taskCardCoordinator = taskCardCoordinator,
                    stateLock = stateLock,
                    host = host,
                )
            }
            val dispatchBudget = withTurnLock(stateLock) { execPolicy.tryStartCall() }
            if (!dispatchBudget.allowed) return budgetBlocked(dispatchBudget, toolStartAt)
            PendingToolCallStore.updateState(tc.id, PendingToolCallStore.EXECUTING, chatId = params.sessionId)

            // 异步结果由发起会话签收，避免模型参数把结果写到另一个会话。
            val subagentSessionFix = if (tc.name == "subagent_task") {
                mergeToolArguments(effectiveArguments, mapOf("parent_session_id" to params.sessionId))
            } else {
                effectiveArguments
            }

            val effectiveToolTimeoutMs = ToolExecutionTimeoutPolicy.forTool(tc.name, subagentSessionFix, toolTimeoutMs)

            // 执行工具:skill 走 SkillExecutor(挂起、可取消),本地工具走 ToolRegistry
            // P2-18: 阻塞型工具(内部 runBlocking 桥接 WebView/文件 IO)无法被协程取消,
            // 必须走专用线程池 + future.cancel(true),否则外层超时形同虚设(假超时)。
            val route = params.routeSnapshot?.routeFor(tc.name)
            val skill = params.skillMap[tc.name]
            var observedDelegation: DelegationCallReceipt? = null
            var knowledgeUserResult: String? = null
            val knowledgeCall = params.knowledgeTurnEvidence?.openCall(tc.name, tc.id)
            val executionContext = params.toolExecutionContext?.copy(knowledgeEvidence = knowledgeCall, toolCallId = tc.id)
            suspend fun permitted(): Boolean {
                val args = if (subagentSessionFix == tc.arguments) paramsMap else parseToolCallArgs(subagentSessionFix)
                if (snapshot != null && !toolRegistry.currentSnapshotRoute(snapshot, tc.name, params.toolExecutionContext)) return false
                if (!host.mayDispatchDeviceTool(tc.name, args, approvalState)) return false
                return retryCurrent?.invoke() != false
            }
            suspend fun dispatchAction(abandoned: () -> Boolean, execute: suspend () -> String): String =
                action.dispatch(
                    tc.copy(arguments = effectiveArguments), executionContext,
                    approved = userApprovalRequested && approvalState is ToolApprovalState.Approved,
                    current = {
                        permitted() && !abandoned() &&
                            (!action.needsApproval || retryCurrent != null || approvalContext?.toolPkgSourceCurrent?.invoke() != false) &&
                            (approvalBrowser == null || BrowserAutomationTool.currentPageOrigin(approvalBrowser) == approvalOrigin)
                    },
                    execute = execute,
                )
            val executionStartedAt = System.currentTimeMillis()
            val traceDispatchAt = java.util.concurrent.atomic.AtomicReference<Long?>(null)
            fun recordDispatch() {
                val dispatchedAt = android.os.SystemClock.elapsedRealtime()
                traceDispatchAt.set(dispatchedAt)
                taskCardCoordinator.updateTaskCardStepForCall(taskCardId, tc.id, idx) { step ->
                    step.copy(traceDispatchedAt = dispatchedAt)
                }
                publishToolEvent("tool_execution_started")
            }
            val observation = currentCoroutineContext()[RunningToolReply]?.attempt(tc.name)
            val dispatchContext = observation ?: kotlin.coroutines.EmptyCoroutineContext
            val rawToolResultOrNull: String? = try {
                if (preflight is ToolChannelPreflight.Result.Blocked) {
                    preflight.message
                } else if (params.routeSnapshot != null && route == null) {
                    "Error: tool '${tc.name}' is not exposed in this turn"
                } else if (route is ToolRouteSnapshot.Route.Skill || (route == null && skill != null)) {
                    val skillToExecute = (route as? ToolRouteSnapshot.Route.Skill)?.skill ?: requireNotNull(skill)
                    withTimeoutOrNull(effectiveToolTimeoutMs) {
                        dispatchAction({ false }) {
                            recordDispatch()
                            val capture = DelegationCallObserver { observedDelegation = it }
                            kotlinx.coroutines.withContext(capture + dispatchContext) {
                                skillExecutor.execute(
                                    skill = skillToExecute,
                                    argumentsJson = effectiveArguments,
                                    onProgress = { msg ->
                                        // Phase 3: onProgress 仅 skill 执行分支可达,而 skill 路由的工具不会进入
                                        // 只读并发轮(shouldExecuteRoundInParallel 排除 skill),此处无需加锁。
                                        taskCardCoordinator.updateTaskCardStepForCall(taskCardId, tc.id, idx) { s ->
                                            s.copy(progressText = msg)
                                        }
                                    },
                                    turnKey = params.searchTurnKey(),
                                    sessionId = params.sessionId,
                                    executionContext = executionContext,
                                    onKnowledgeUserResult = { knowledgeUserResult = it },
                                )
                            }
                        }
                    }
                } else {
                    executeBlockingToolWithHardTimeout(effectiveToolTimeoutMs, tc.id) { gate ->
                        observation?.bindDispatchLifetime { !gate.isAbandoned }
                        // 阻塞型工具在专用线程执行;顶层 suspend 的 executeFromJson 用 runBlocking
                        // 桥接为阻塞调用(与工具内部 runBlocking 同线程,中断可传递),超时可被真正中断
                        kotlinx.coroutines.runBlocking(dispatchContext) {
                            dispatchAction({ gate.isAbandoned }) {
                                recordDispatch()
                                if (tc.name in BROWSER_TOOL_NAMES) {
                                    val sessionBm = browserManagerRegistry.getForSession(params.sessionId)
                                    val argsMap = toolRegistry.parseArgumentsLenient(subagentSessionFix)
                                        .mapValues { (_, value) -> toolRegistry.jsonArgValue(value) }
                                    BrowserAutomationTool.executeFromArgs(
                                        tc.name,
                                        argsMap,
                                        sessionBm,
                                        userApproved = (approvalState is ToolApprovalState.Approved || approvalState is ToolApprovalState.Auto) &&
                                            sessionBm === approvalBrowser,
                                        approvedOrigin = approvalOrigin,
                                        observation = observation,
                                    )
                                } else {
                                    val approved = approvalState as? ToolApprovalState.Approved
                                    val approvedPlugin = approved?.pluginInstall
                                    val baseContext = executionContext ?: if (
                                        tc.name == "show_card" || tc.name == "update_card_data" || approvedPlugin != null ||
                                        tc.name in reminderContextTools || io.zer0.muse.automation.core.isScreenAutomationTool(tc.name)
                                    ) {
                                        ToolExecutionContext(scope = "chat", spaceId = "", sessionId = params.sessionId)
                                    } else {
                                        null
                                    }
                                    if (baseContext != null) {
                                        val effectiveMessageId =
                                            when (tc.name) {
                                                "show_card" -> displayMessageId.toString()
                                                "update_card_data" -> lastShownCardId ?: baseContext.messageId
                                                else -> baseContext.messageId
                                            }
                                        // 进度回调是**每次调用**的上下文（要绑 taskCardId + idx），
                                        // 宿主只能给出会话级字段，所以在这里 copy 一份补上。
                                        // 与 skill 分支写的是同一块 progressText，用户看到的是同一个入口。
                                        val callContext = baseContext.copy(
                                            offeredToolNames = host.offeredToolNames(),
                                            messageId = effectiveMessageId,
                                            sessionId = if (tc.name in reminderContextTools) baseContext.sessionId ?: params.sessionId else baseContext.sessionId,
                                            toolCallId = if (tc.name in reminderContextTools || tc.name in MemoryActions.all ||
                                                tc.name.startsWith("mcp_") || freshMcp
                                            ) {
                                                tc.id
                                            } else {
                                                baseContext.toolCallId
                                            },
                                            approvedPluginInstall = approvedPlugin,
                                            autonomousAccessibility = approved?.autonomousAccessibility,
                                            settingsChangeApproval = settingsPreview?.approval.takeIf {
                                                userApprovalRequested && approved != null
                                            },
                                            appUiVisibility = when (tc.name) {
                                                AppUiVisibilityTool.NAME -> appUi?.let { access ->
                                                    AppUiVisibilityAccess(access.current, appUiChange.takeIf { userApprovalRequested && approved != null })
                                                }
                                                FindToolsTool.TOOL_NAME, ToolStatusTool.TOOL_NAME -> appUi
                                                else -> null
                                            },
                                            mayExecute = {
                                                !gate.isAbandoned && baseContext.mayExecute?.invoke() != false &&
                                                    ((retryCurrent == null && !action.needsApproval) || permitted()) &&
                                                    (!freshMcp || baseContext.toolPkgSourceCurrent?.invoke() == true) &&
                                                    (settingsPreview == null || baseContext.toolPkgSourceCurrent?.invoke() != false) &&
                                                    (
                                                        (
                                                            !io.zer0.muse.automation.core.isScreenAutomationTool(tc.name) &&
                                                                !appUiCall && settingsPreview == null && tc.name !in MemoryActions.all && !freshMcp
                                                            ) ||
                                                            host.mayDispatchDeviceTool(tc.name, paramsMap, approvalState)
                                                        ) && (!action.needsApproval || action.authorizationCurrent(executionContext)) && !gate.isAbandoned
                                            },
                                            onProgress = { msg ->
                                                if (!gate.isAbandoned) {
                                                    taskCardCoordinator.updateTaskCardStepForCall(taskCardId, tc.id, idx) { step ->
                                                        if (gate.isAbandoned) step else step.copy(progressText = msg)
                                                    }
                                                }
                                            },
                                        )
                                        if (params.routeSnapshot == null) {
                                            toolRegistry.executeFromJson(tc.name, subagentSessionFix, callContext)
                                        } else {
                                            routeGuard.executeHostCall(
                                                tc,
                                                subagentSessionFix,
                                                params.routeSnapshot,
                                                callContext,
                                                confirmed = userApprovalRequested && approved != null,
                                            )
                                        }
                                    } else {
                                        if (params.routeSnapshot == null) {
                                            toolRegistry.executeFromJson(tc.name, subagentSessionFix)
                                        } else {
                                            routeGuard.executeFromJson(tc.name, subagentSessionFix, params.routeSnapshot)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (!action.enteredExecutor) throw failure
                Logger.w(TAG, "Tool dispatch receipt unavailable")
                TaskActionPolicy.UNVERIFIED
            } finally {
                // A timed-out blocking handler might still be unwinding on its worker thread.
                observation?.closeAttempt()
            }
            val traceFinishedAt = traceDispatchAt.get()?.let { android.os.SystemClock.elapsedRealtime() }
            val executionFinishedAt = System.currentTimeMillis().coerceAtLeast(executionStartedAt)
            val durationMs = executionFinishedAt - executionStartedAt
            val timedOut = rawToolResultOrNull == null
            val rawToolResult =
                rawToolResultOrNull
                    ?: "[超时] 工具 ${tc.name} ${effectiveToolTimeoutMs / 1000} 秒未响应，已发出取消请求。请先核实外部操作。"
            // 某些只产生外部副作用的工具可能返回空字符串。无论副作用是否已经成功,
            // 都必须给 UI 和下一轮模型一个明确的终态文本,避免卡片看起来像仍在等待。
            // Only an actual tool result can override its terminal state through a receipt notice.
            val notice = rawToolResultOrNull?.let { TaskActionPolicy.notice(it, tc.name) }
            notice?.let { host.onToolLoopError(ChatErrorType.TOOL_ERROR, it, false) }
            val toolResult = notice ?: normalizeToolResult(tc.name, rawToolResult)
            if (tc.name == "notify" && (route == ToolRouteSnapshot.Route.Local || route == null && skill == null) &&
                NotifyTool.needsTaskFollowUp(rawToolResult)
            ) {
                currentCoroutineContext()[MissedTaskNotification]?.record?.invoke(params.sessionId)
            }

            val delegation = observedDelegation?.let { receipt ->
                receipt.copy(
                    expectedModel = receipt.expectedModel ?: delegated?.expectedModel,
                    expectedProviderId = receipt.expectedProviderId ?: delegated?.expectedProviderId,
                )
            }
                ?: delegated?.copy(state = if (timedOut) DelegationCallState.TIMED_OUT else DelegationCallState.FAILED)
            val isSuccess = if (delegation != null) {
                delegation.state == DelegationCallState.COMPLETED
            } else {
                taskCardCoordinator.isToolResultSuccess(toolResult)
            }
            // 前置运行时缺失由安装卡处理。
            val runtimeMissing = (!isSuccess || tc.name in SCRIPT_RUNTIME_TOOLS) && RuntimeMissing.isRuntimeMissingPayload(toolResult)
            if (runtimeMissing) {
                params.toolExecutionContext?.onRuntimeMissing?.invoke()
            }
            val effectiveSuccess = notice == null && isSuccess && !runtimeMissing && !timedOut
            // Phase 3: 工具执行终态在任务卡上与 ToolExecStatus 保持一致 —
            // 超时 → TaskStepStatus.TIMED_OUT(不再被 isSuccess=false 折叠成 FAILED)。
            val execStatus =
                when {
                    notice == TaskActionPolicy.UNVERIFIED -> ToolExecStatus.UNKNOWN
                    timedOut || delegation?.state == DelegationCallState.TIMED_OUT -> ToolExecStatus.TIMED_OUT
                    delegation?.state == DelegationCallState.CANCELLED -> ToolExecStatus.CANCELLED
                    effectiveSuccess -> ToolExecStatus.SUCCESS
                    else -> ToolExecStatus.FAILED
                }
            // 按剩余上下文预算选择直传或"完整落盘 + 文件引用"；
            // 需要更多内容时助手可用 read_file 的字符游标分段读取。
            // 只生成一次结果表示，展示与 LLM 共用同一份完整文本或完整文件引用。
            // v2.6.22: 工具产出图片时，结果里的 Base64 只是传输载体，不是正文。
            // 不拆这一层，几 MB 字符串会被当成普通超长输出：走截断、落盘到 tool_outputs，
            // 而模型和任务卡看到的只是被削头的 JSON。图片本体走单独的带图消息（见下）。
            val screenshotPayload = screenshotOf(toolResult, effectiveSuccess)
            // 失败引导只进 LLM 历史,不泄漏到用户可见的任务卡/工具卡片。
            val baseResult = screenshotPayload?.let { ToolScreenshotPayload.resultText(it) }
                ?: prepareToolOutput(tc.id, tc.name, toolResult, inlineOutputBudgetTokens)
            val repeatedFailure = withTurnLock(stateLock) {
                when (execStatus) {
                    ToolExecStatus.FAILED, ToolExecStatus.TIMED_OUT ->
                        retryBudget.recordResult(tc.name, subagentSessionFix, success = false)
                    ToolExecStatus.SUCCESS -> {
                        if (isSuccess) retryBudget.recordResult(tc.name, subagentSessionFix, success = true)
                        false
                    }
                    else -> false
                }
            }
            val llmResult =
                if (notice != null || effectiveSuccess || runtimeMissing || execStatus == ToolExecStatus.CANCELLED) {
                    baseResult
                } else {
                    val verdict = ToolFailureClassifier.classify(toolResult, timedOut = execStatus == ToolExecStatus.TIMED_OUT)
                    val repeatHint = if (repeatedFailure) "\n[重试提示] 同样的参数再次失败。" else ""
                    "$baseResult\n\n${ToolFailureClassifier.receiptLine(verdict)}$repeatHint"
                }
            val finalToolResult = llmResult
            // B-09: 展示用纯报错文本,不含 LLM 引导语
            val displayResult = knowledgeUserResult ?: baseResult

            withTurnLock(stateLock) {
                taskCardCoordinator.updateTaskCardStepForCall(taskCardId, tc.id, idx) { s ->
                    s.copy(
                        status = execStatus.toTaskStepStatus(),
                        result = displayResult,
                        startedAt = executionStartedAt,
                        finishedAt = executionFinishedAt,
                        traceFinishedAt = traceFinishedAt,
                        progressText = null,
                    )
                }
            }

            publishToolEvent("tool_execution_result", effectiveSuccess)
            // P1-1: ToolLifecycleHook.onToolExecutionResult
            if (hookRegistry != null) {
                val execResult =
                    io.zer0.muse.hook.ToolExecutionResult(
                        toolName = tc.name,
                        success = effectiveSuccess,
                        output = finalToolResult,
                        durationMs = durationMs,
                    )
                withTurnLock(stateLock) {
                    hookRegistry.executeNoResult(io.zer0.muse.hook.ToolLifecycleHook::class) { hook ->
                        hook.onToolExecutionResult(execResult)
                    }
                }
            }

            // Phase 3: host 回调与执行预算落账(非线程安全)统一经 stateLock 串行写入
            val (clampedResult, wasTruncated) =
                withTurnLock(stateLock) {
                    host.onToolFinish(tc.id, tc.name, effectiveSuccess, durationMs)
                    val clamped = execPolicy.clampOutput(finalToolResult)
                    // 记录实际回填字符数;输出总量默认不设上限。
                    execPolicy.recordOutputChars(clamped.first.length)
                    clamped
                }
            if (wasTruncated) {
                Logger.w(
                    TAG,
                    "工具结果超限截断 | tool=${tc.name} | 原始长度=${finalToolResult.length} | sessionId=${params.sessionId}",
                )
            }
            // 图片从**原始**结果里取：clampOutput 会把超长 JSON 截断或落盘，
            // 截断后的串里凑不出完整的 Base64。
            knowledgeCall?.finish(clampedResult, execStatus == ToolExecStatus.SUCCESS && !runtimeMissing)
            return ToolExecResult(
                idx,
                tc,
                clampedResult,
                effectiveSuccess,
                displayResult = displayResult,
                // v2.6.0: 若工具结果带截图(浏览器截图工具、工作区图片读取),提取出来交给调用方,
                // 由它追加一条带图用户消息让模型真的看到图。
                screenshotBase64 = screenshotPayload?.base64,
                screenshotCaption = screenshotPayload?.caption,
                // Timeout must not be reported as a plain success/failure: callers use the
                // status to render the terminal state and to record a terminationReason.
                status = execStatus,
                durationMs = durationMs,
                startedAt = executionStartedAt,
                finishedAt = executionFinishedAt,
                traceDispatchAt = traceDispatchAt.get(),
                traceFinishedAt = traceFinishedAt,
                displayMessageId = displayMessageId,
                delegation = delegation,
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            publishToolEvent("tool_execution_error", false)
            throw error
        } finally {
            settingsPreview?.discard()
            publishToolEvent("tool_execution_finished")
        }
    }

    /**
     * 审批卡预览：浏览器点击/输入把审批前固定的真实页面域名放在最前。
     * 只用于展示，不进审批参数，避免改变参数哈希。
     */
    private fun approvalPreview(tc: ToolCall, origin: String?): String {
        if (tc.name in MemoryActions.all) return ToolDataPrivacy.redactText(tc.arguments)
        return if (!origin.isNullOrBlank()) {
            "当前页面域名：$origin · ${ToolDataPrivacy.safeArgumentsForPreview(tc.name, tc.arguments, 160)}"
        } else {
            tc.arguments.take(200)
        }
    }

    /** 工具没有返回可显示文本时的统一可见回执。 */
    private fun normalizeToolResult(toolName: String, result: String): String = if (result.isBlank()) {
        "工具 $toolName 已执行完成,但没有返回可显示的内容。"
    } else {
        result
    }

    /**
     * 单工具暂停的统一收尾。
     *
     * 与全局 pauseToolExecution 保持相同的协议结果和 CANCELLED 终态,但额外清理
     * 已写入的 pending 记录,防止重启恢复路径把用户明确暂停的副作用重新执行。
     */
    private suspend fun pausedToolCallResult(
        sessionId: String,
        taskCardId: String?,
        tc: ToolCall,
        idx: Int,
        taskCardCoordinator: ChatTaskCardCoordinator,
        stateLock: Mutex?,
        host: ToolLoopHost?,
    ): ToolExecResult {
        val finishedAt = System.currentTimeMillis()
        val pausedText = "工具 ${tc.name} 已暂停，本轮未执行真实操作"
        val safeToolName = tc.name.replace("\\", "\\\\").replace("\"", "\\\"")
        withTurnLock(stateLock) {
            taskCardCoordinator.updateTaskCardStepForCall(taskCardId, tc.id, idx) { step ->
                step.copy(
                    status = TaskStepStatus.CANCELLED,
                    result = pausedText,
                    progressText = null,
                    finishedAt = finishedAt,
                    pauseRequested = false,
                )
            }
            runCatching {
                PendingToolCallStore.updateState(
                    tc.id,
                    PendingToolCallStore.ABORTED,
                    "tool_paused",
                    sessionId,
                )
            }.onFailure { error ->
                Logger.w(TAG, "暂停工具后写入 ABORTED 失败: ${tc.id}", error)
            }
        }
        if (host != null) {
            host.onToolFinish(tc.id, tc.name, false, 0L)
        }
        return ToolExecResult(
            idx = idx,
            tc = tc,
            finalToolResult = """{"error":"tool_execution_paused","tool":"$safeToolName"}""",
            isSuccess = false,
            displayResult = pausedText,
            status = ToolExecStatus.CANCELLED,
            finishedAt = finishedAt,
        )
    }

    /**
     * 工具副作用可能已经完成,但结果回传链路仍发生异常时的终态。
     * 这条路径专门保证 TaskCard、ToolCallCard 和 pending 记录都不再停留在运行中。
     */
    private suspend fun failedToolResult(
        taskCardId: String?,
        tc: ToolCall,
        idx: Int,
        host: ToolLoopHost,
        taskCardCoordinator: ChatTaskCardCoordinator,
        reason: String,
    ): ToolExecResult {
        val result = "工具 ${tc.name} 执行完成后回传失败: $reason"
        taskCardCoordinator.updateTaskCardStepForCall(taskCardId, tc.id, idx) { step ->
            step.copy(
                status = TaskStepStatus.FAILED,
                result = result,
                finishedAt = System.currentTimeMillis(),
            )
        }
        host.onToolFinish(tc.id, tc.name, false, 0L)
        return ToolExecResult(
            idx = idx,
            tc = tc,
            finalToolResult = result,
            isSuccess = false,
            displayResult = result,
            status = ToolExecStatus.FAILED,
        )
    }

    /**
     * 为“参数被输出长度上限截断”的工具轮构造回填用的调用列表。
     *
     * 残缺 arguments 到此为止不解析、不修复、不执行：半截 JSON 补出来的形状永远不是模型的本意。
     * 这里只保留协议上必需的两样事实：工具名与 tool_call_id。
     *  - arguments 统一换成 `{}` 占位：回传给 provider 的 assistant tool_calls 必须是合法 JSON，
     *    否则下一轮请求会被“Assistant tool call arguments must be valid JSON”直接拒掉；
     *  - 连工具名都没收到的调用无从描述、也无从配对，整条丢弃（assistant 里的对应项一并消失，
     *    不会留下无结果的 tool_call）；全部丢弃时回到“本轮无有效调用”的既有收口路径；
     *  - id 缺失或重复时按轮次+序号合成，保证每条调用都能被自己的 tool result 指认。
     */
    internal fun truncatedToolCallsForBackfill(raw: List<ToolCall>, round: Int): List<ToolCall> {
        return uniqueToolCalls(raw.filter { it.name.isNotBlank() }.map { it.copy(arguments = "{}") }, round, prefix = "truncated_call")
    }

    /** 参数截断回执：机器可读的错误码，加上模型下一步该做什么。 */
    internal fun truncatedArgumentsToolResult(toolName: String): String {
        val safeToolName = toolName.replace("\\", "\\\\").replace("\"", "\\\"")
        return """{"error":"arguments_truncated_by_output_limit","tool":"$safeToolName",""" +
            """"detail":"这次调用的参数在生成时被输出长度上限截断，未执行；""" +
            """请用完整参数重新发起该调用，内容过长时拆成多次较小的调用。"}"""
    }

    /**
     * 有些模型会把要说的话整个塞进工具调用里：name 为空或非法，arguments 是一整句人话。
     *
     * 这种调用无法执行，但里面装的不是参数，而是模型本来想说给用户的话。
     * 直接回一句"参数格式异常"会把一句好好的话变成一次失败，所以这里把它取出来当正文。
     *
     * 只接纯文本：形状像结构化数据的（以 { 或 [ 开头）一律不接，那说明参数是真坏了，
     * 应该走提示重试的路径。
     */
    private fun recoverProseFromInvalidToolCalls(raw: List<ToolCall>): String? {
        val joined = raw.joinToString(" ") { it.arguments.trim() }.trim()
        // 形状像结构化数据（以 { 或 [ 开头）说明参数是真坏了，走提示重试；
        // 纯文本且带字母才当作模型想说的话。
        val looksStructured = joined.startsWith("{") || joined.startsWith("[")
        val isProse = joined.isNotEmpty() &&
            !looksStructured &&
            !ToolCallSanitizer.isValidJson(joined) &&
            joined.any { it.isLetter() }
        return if (isProse) joined else null
    }

    /** P1-1: 解析工具调用 JSON 参数为 Map(供 ToolLifecycleHook 与参数化审批使用)。 */
    private fun parseToolCallArgs(argumentsJson: String): Map<String, Any> =
        runCatching { toolArgsToMap(toolRegistry.parseArgumentsLenient(argumentsJson)) }
            .getOrDefault(emptyMap())

    /**
     * v1.x: 把用户在审批阶段覆盖的参数(键 → 值)合并进 LLM 原始 arguments JSON。
     *
     * 合并规则:
     *  - 原始 JSON 解析为 JsonObject,逐键保留;
     *  - [overrides] 中的键以新值覆盖(已存在)或新增(不存在);
     *  - 原始 JSON 解析失败时,仅用 [overrides] 构造一个新 JSON。
     * 所有值统一以 JSON 字符串形式写入(对齐 ToolRegistry.executeFromJson 的解析约定:
     * `v.toString().trim('"')`)。
     */
    internal fun mergeToolArguments(originalArguments: String, overrides: Map<String, String>): String {
        if (overrides.isEmpty()) return originalArguments
        val base: JsonObject =
            resultOf {
                AppJson.decodeFromString(JsonObject.serializer(), originalArguments)
            }.getOrNull() ?: JsonObject(emptyMap())
        val merged =
            buildJsonObject {
                base.forEach { (k, v) -> put(k, v) }
                overrides.forEach { (k, v) -> put(k, JsonPrimitive(v)) }
            }
        return merged.toString()
    }

    private fun delegationDisplayMessage(
        displayId: Uuid,
        parentId: Uuid,
        call: ToolCall,
        receipt: DelegationCallReceipt,
        generationId: String,
    ): UIMessage = UIMessage(
        id = displayId,
        role = MessageRole.ASSISTANT,
        content = "",
        parentMessageId = parentId.toString(),
        parentGroupId = parentId.toString(),
        toolCallInfo = ToolCallInfo(
            toolName = call.name,
            arguments = ToolDataPrivacy.safeArgumentsForPersistence(call.name, call.arguments),
            result = ToolDataPrivacy.safeResultForPersistence(call.name, receipt.result ?: receipt.error.orEmpty()),
            isSuccess = receipt.state == DelegationCallState.COMPLETED,
            delegationReceipt = receipt,
            processEvidence = ToolProcessEvidence(call.id, generationId, receipt.state.name, null, null),
        ),
    )

    private suspend fun persistAssistantToolMsg(sessionId: String, msg: UIMessage, host: ToolLoopHost) {
        try {
            sessionRepository.upsertMessage(sessionId, msg)
        } catch (ce: kotlin.coroutines.cancellation.CancellationException) {
            throw ce
        } catch (e: Exception) {
            Logger.e("ToolOrchestrator", "upsertMessage(toolCalls) failed", e)
            host.onToolLoopError(
                ChatErrorType.TOOL_ERROR,
                "工具调用记录保存失败: ${e.message ?: "未知错误"}",
            )
        }
    }

    private suspend fun savePendingToolCalls(
        sessionId: String,
        toolCalls: List<ToolCall>,
        identity: io.zer0.muse.session.GenerationIdentity,
        assistantMessageId: String? = null,
        questionMessageId: String? = null,
    ): Boolean {
        if (toolCalls.isEmpty()) return true
        val now = System.currentTimeMillis()
        val pendings =
            toolCalls.filterNot { ToolDataPrivacy.rejectsArguments(it.name, it.arguments) }.map { tc ->
                PendingToolCallStore.PendingToolCall(
                    chatId = sessionId,
                    toolCallId = tc.id,
                    toolName = tc.name,
                    arguments =
                        if (tc.name == AssistantManageTools.NAME_UPDATE_PERSONA) {
                            AssistantManageTools.redactedPersonaArgumentsForStorage(tc.arguments)
                        } else {
                            tc.arguments
                        },
                    createdAt = now,
                    generationId = identity.generationId,
                    turnId = identity.turnId,
                    assistantMessageId = assistantMessageId,
                    questionMessageId = questionMessageId,
                )
            }
        return try {
            PendingToolCallStore.saveAll(pendings)
            true
        } catch (ce: kotlin.coroutines.cancellation.CancellationException) {
            throw ce
        } catch (e: Exception) {
            Logger.w("ToolOrchestrator", "PendingToolCallStore.saveAll 失败: ${e.message}", e)
            false
        }
    }

    /**
     * v2.x: 解析本轮工具循环的轮次上限。
     *  - requested <= 0:无限制([UNLIMITED_TOOL_ROUNDS]) — 用户设置放开后长任务不再被轮次卡断,
     *    总调用数等其他预算仍独立生效
     *  - requested > 0:用户设定的固定上限(不再叠加 task_plan 动态扩容)
     */
    internal fun resolveToolRoundLimit(requested: Int): Int = if (requested <= 0) UNLIMITED_TOOL_ROUNDS else requested

    /**
     * v1.x: 根据任务复杂度动态计算最大工具调用轮次(保留:测试与自动档参考;生产链路现由用户设置控制)。
     *
     * 策略:
     *  - 若已有 task_plan(AgentPlan 缓存或历史 tool_call),按步骤数 * 2 + 5 推算
     *  - 否则简单任务默认 [DEFAULT_MAX_TOOL_ROUNDS](10 轮)
     *  - 上限 [MAX_TOOL_ROUNDS_HARD_CAP](25)兜底,且不超过 [hardCap](向后兼容调用方传入的 params.maxRounds)
     */
    internal fun computeMaxRounds(messages: List<UIMessage>, hardCap: Int = MAX_TOOL_ROUNDS_HARD_CAP, sessionId: String? = null): Int {
        val planSteps = countTaskPlanSteps(messages, sessionId)
        val base = if (planSteps > 0) planSteps * 2 + 5 else DEFAULT_MAX_TOOL_ROUNDS
        return minOf(base, MAX_TOOL_ROUNDS_HARD_CAP, hardCap)
    }

    /**
     * 统计 task_plan 步骤数:优先用 SkillExecutor 内存中的活跃计划,
     * 回退到从历史消息中解析 task_plan 工具调用的 steps 参数(断点续传/继续会话场景)。
     */
    internal fun countTaskPlanSteps(messages: List<UIMessage>, sessionId: String? = null): Int {
        val activePlanSteps =
            (
                if (sessionId == null) {
                    skillExecutor.getActivePlans()
                } else {
                    skillExecutor.getActivePlans(sessionId)
                }
                ).values.sumOf { it.steps.size }
        if (activePlanSteps > 0) return activePlanSteps
        return messages.asSequence()
            .filter { it.role == MessageRole.ASSISTANT }
            .flatMap { (it.toolCalls ?: emptyList()).asSequence() }
            .filter { it.name == "task_plan" }
            .mapNotNull { parseTaskPlanStepCount(it.arguments) }
            .maxOrNull() ?: 0
    }

    /**
     * 从 task_plan 工具调用的 arguments JSON 中解析 steps 数组长度。
     * 解析失败返回 null(容错,不影响主流程)。
     */
    internal fun parseTaskPlanStepCount(argumentsJson: String): Int? {
        return resultOf {
            val obj = AppJson.decodeFromString(JsonObject.serializer(), argumentsJson)
            val stepsEl = obj["steps"] ?: return@resultOf 0
            val stepsStr = AppJson.encodeToString(JsonElement.serializer(), stepsEl)
            AppJson.decodeFromString(
                kotlinx.serialization.builtins.ListSerializer(JsonElement.serializer()),
                stepsStr,
            ).size
        }.getOrNull()
    }

    internal fun extractWebSearchUrls(result: String): List<String> {
        val regex = Regex("""^\s*URL:\s*(.+)$""", RegexOption.MULTILINE)
        return regex.findAll(result).map { it.groupValues[1].trim() }.toList()
    }

    /**
     * 优先把完整结果送入当前模型窗口；放不下时保存完整文本并只传预览与分段读取指引。
     * 写盘失败时保留原始内存结果，不再悄悄裁掉尾部。
     *
     * 预览方向按工具语义选：[keepsOutputTail] 为真的命令类工具留尾部（报错/失败用例/退出码都在最后），
     * 其余（文件读取、搜索结果等）仍然首尾兼顾——开头就是他们最常用的定位信息。
     */
    private suspend fun prepareToolOutput(toolCallId: String, toolName: String, output: String, inlineBudgetTokens: Int?): String {
        if (output.length <= SMALL_TOOL_RESULT_INLINE_CHARS) return output
        val estimatedTokens = TokenEstimator.estimate(listOf(UIMessage(role = MessageRole.TOOL, content = output)))
        if (canInlineToolOutput(output.length, estimatedTokens, inlineBudgetTokens)) return output

        // 预览按码点安全截断:直接 take 会把代理对（emoji 等）切成两半，
        // 并把省略量告诉模型，避免它以为看到的就是全部。
        val keepTail = keepsOutputTail(toolName)
        val preview =
            if (keepTail) {
                TextTruncation.tailText(output, TOOL_RESULT_PREVIEW_CHARS)
            } else {
                TextTruncation.headTailText(output, TOOL_RESULT_PREVIEW_CHARS)
            }
        val fileName = "tool_output_${toolCallId}_${System.currentTimeMillis()}.txt"

        return try {
            val dir = File(context.filesDir, TOOL_OUTPUTS_DIR)
            val file = File(dir, fileName)
            // 独立超时:目录创建 + 写盘;超时保留当前内存中的完整原文
            val written =
                withTimeoutOrNull(toolOutputWriteTimeoutMs) {
                    if (!dir.exists()) dir.mkdirs()
                    toolOutputWriter(file, output)
                    true
                }
            if (written == null) {
                Logger.w(
                    TAG,
                    "工具输出落盘超时(${toolOutputWriteTimeoutMs}ms),保留完整内存结果" +
                        " | toolCallId=$toolCallId | 总长=${output.length}",
                )
                return output + "\n\n[完整输出落盘超时；本次消息仍保留完整原文]"
            }
            Logger.i(
                TAG,
                "工具输出完整落盘: toolCallId=$toolCallId | 总长=${output.length}" +
                    " | 完整输出已落盘: ${file.absolutePath}",
            )
            buildString {
                append("[完整结果已保存，共 ${output.length} 字符]\n")
                // Emit the absolute path so the UI can render it as an openable attachment
                // chip; the previous "/tool_outputs/..." form matched no extractor pattern.
                append("[完整输出已保存到: ${file.absolutePath}]\n")
                append(
                    "[需要完整内容时用 workspace_read 分段读取: path=$TOOL_OUTPUTS_DIR:/$fileName, " +
                        "offset_chars=0, length_chars=$TOOL_OUTPUT_READ_PAGE_CHARS；" +
                        "也可用 read_file 读取（path=$TOOL_OUTPUTS_DIR/$fileName）]\n\n",
                )
                append(preview)
                // 尾部预览时明确告知省略的是开头，否则模型会把最后几行当成完整结果的开头。
                append(
                    if (keepTail) {
                        "\n\n[以上是结果末尾的预览，不是完整结果；开头部分从 offset_chars=0 分段读取]"
                    } else {
                        "\n\n[以上是预览，不是完整结果；请按字符游标继续读取所需部分]"
                    },
                )
            }
        } catch (ce: kotlin.coroutines.cancellation.CancellationException) {
            throw ce
        } catch (e: Exception) {
            // 写盘失败不丢掉仍在内存中的原文；结果随后由上下文预算/模型窗口正常处理。
            Logger.w(TAG, "工具输出落盘失败,保留完整内存结果: ${e.message}", e)
            output + "\n\n[完整输出落盘失败；本次消息仍保留完整原文]"
        }
    }
}

/**
 * v1.x: 清理超过 [TOOL_OUTPUT_RETENTION_MS] 的工具输出文件。
 *
 * 在 App 启动时(MuseApp.onCreate)调用一次,避免 tool_outputs/ 目录无限累积。
 * 只删除本应用生成的 `tool_output_<调用id>_<时间戳>.txt`，且需同时满足：
 * 没有进行中的生成/任务、不是仍在运行的调用、不是已交付文件、且超过保留期。
 * 未知命名文件（如主会话/用户文件）不动。失败的删除操作仅记日志,不影响其他文件清理。
 */
fun cleanupOldToolOutputs(
    context: Context,
    retentionMs: Long = TOOL_OUTPUT_RETENTION_MS,
    activeTasks: Int = 0,
    runningToolCallIds: Set<String> = emptySet(),
    deliveredNames: Set<String> = emptySet(),
) {
    val dir = File(context.filesDir, TOOL_OUTPUTS_DIR)
    if (!dir.exists() || !dir.isDirectory) return
    val files = dir.listFiles()?.filter { it.isFile }?.map { file ->
        ToolOutputFile(file.name, runCatching { file.lastModified() }.getOrDefault(0L))
    } ?: return
    val plan = planToolOutputCleanup(
        files = files,
        nowMs = System.currentTimeMillis(),
        retentionMs = retentionMs,
        activeTasks = activeTasks,
        runningToolCallIds = runningToolCallIds,
        deliveredNames = deliveredNames,
    )
    if (plan.skippedActiveTasks) {
        Logger.i("ToolOrchestrator", "有进行中的任务，本轮跳过工具输出清理")
        return
    }
    var deleted = 0
    plan.delete.forEach { name ->
        runCatching { File(dir, name).delete() }
            .onSuccess { if (it) deleted++ }
            .onFailure { Logger.w("ToolOrchestrator", "删除过期工具输出失败: $name", it) }
    }
    if (deleted > 0) {
        Logger.i("ToolOrchestrator", "清理过期工具输出文件: 删除 $deleted 个")
    }
}

/**
 * v1.0.54: 从文本中提取表情包绝对路径(与 MessageBubble.extractStickerPaths 同款正则)。
 * send_sticker 的 toolDisplay content 只保留路径,供 MessageBubble 渲染贴纸图片。
 */
private val STICKER_PATH_PATTERN =
    Regex(
        """(/[^\s\]]*?/stickers/[^\s\]]+\.(?:png|jpg|jpeg|gif|webp|bmp))""",
        RegexOption.IGNORE_CASE,
    )

private fun extractStickerPaths(text: String): List<String> =
    STICKER_PATH_PATTERN.findAll(text).map { it.groupValues[1] }.distinct().toList()

internal fun browserArgument(value: kotlinx.serialization.json.JsonElement): String =
    (value as? kotlinx.serialization.json.JsonPrimitive)?.content ?: value.toString()

internal fun uniqueToolCalls(
    calls: List<ToolCall>,
    round: Int,
    used: MutableSet<String> = mutableSetOf(),
    prefix: String = "tool_call",
): List<ToolCall> {
    val reserved = calls.mapTo(hashSetOf()) { it.id }
    return calls.mapIndexed { index, call ->
        if (call.id.isNotBlank() && used.add(call.id)) return@mapIndexed call
        val base = "${prefix}_${round}_$index"
        var candidate = base
        var suffix = 0
        while (candidate in reserved || !used.add(candidate)) candidate = "${base}_${++suffix}"
        call.copy(id = candidate)
    }
}

private val reminderContextTools = setOf("schedule_reminder", "cancel_reminder", "list_reminders")
