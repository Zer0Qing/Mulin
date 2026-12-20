package io.zer0.ai.openai

import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.ChatRequest
import io.zer0.ai.core.ChatRequestMode
import io.zer0.ai.core.ChatStopReason
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.FreeModelConfig
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelAbility
import io.zer0.ai.core.ModelContextWindowRegistry
import io.zer0.ai.core.ProviderCompat
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderError
import io.zer0.ai.core.ProviderException
import io.zer0.ai.core.ProviderHttpDefaults
import io.zer0.ai.core.ProviderHttpSupport
import io.zer0.ai.core.ProviderPartialResponseException
import io.zer0.ai.core.ProviderPayloadNormalizer
import io.zer0.ai.core.ProviderPromptPatches
import io.zer0.ai.core.ProviderSpecificConfig
import io.zer0.ai.core.ProviderTemplateEngine
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.ReasoningCarrier
import io.zer0.ai.core.ReasoningReplayPolicy
import io.zer0.ai.core.ThinkingFormat
import io.zer0.ai.core.ToolCall
import io.zer0.ai.core.ToolCallSanitizer
import io.zer0.ai.core.ToolDefinition
import io.zer0.ai.core.UIMessage
import io.zer0.ai.core.invalidToolCompletion
import io.zer0.ai.core.malformedStreamFrameError
import io.zer0.ai.core.missingStreamTerminal
import io.zer0.ai.core.newChatEventSource
import io.zer0.ai.core.reasoningReplayIdentity
import io.zer0.ai.core.reportAcceptedModelRequest
import io.zer0.ai.core.toProviderException
import io.zer0.ai.core.withIdleWatchdog
import io.zer0.ai.ollama.OllamaVisionInferrer
import io.zer0.ai.registry.ModelRegistry
import io.zer0.common.AppJson
import io.zer0.common.ErrorCode
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.common.toMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random

/**
 * v2.x（日志排障）: Responses API 组装时对一条历史消息的处置结果。
 *
 * 背景: Responses API 拒绝 content 为空的消息（HTTP 400 `Message content cannot be empty`）。
 * 空 assistant 消息（常见于工具轮或上次失败残留）一旦进入历史，会让之后每一轮都 400，
 * 形成自我复现的死循环。
 */
internal enum class ResponsesMessageDisposition {
    /** 正常保留（连同其 message item）。 */
    KEEP,

    /** 保留消息（因其带 toolCalls，需转 function_call），但不产生 content 为空的 message item。 */
    SKIP_MESSAGE_ITEM,

    /** 完全无内容的纯空消息: 整体跳过。 */
    SKIP,
}

/** Only message blocks can provide conversational text. */
internal fun responsesOutputText(response: ResponsesResult): String {
    val blocks = response.output.asSequence().filter { it.type == "message" }.flatMap { it.content.orEmpty().asSequence() }
    val text = blocks.mapNotNull { it.visibleText() }.joinToString("")
    return if (response.hasRefusal()) text else response.outputText?.takeIf { it.isNotBlank() } ?: text
}

private fun ResponsesContentBlock.visibleText(): String? = when (type) {
    "output_text", "text" -> text
    "refusal" -> refusal ?: text
    else -> null // Non-text response blocks have separate handlers and must not appear in the answer.
}

private fun ResponsesResult.hasRefusal(): Boolean =
    output.any { item -> item.type == "message" && item.content.orEmpty().any { it.type == "refusal" } }

private fun ResponsesOutputItem.image(): ChatStreamEvent.ImageDelta? =
    result?.takeIf { type == "image_generation_call" && it.isNotBlank() }?.let { ChatStreamEvent.ImageDelta(it) }

internal fun isToolArgumentObject(arguments: String): Boolean =
    resultOf { AppJson.parseToJsonElement(arguments) is JsonObject }.getOrNull() == true

private fun openAIStreamError(detail: OpenAIErrorDetail? = null, code: String? = null): ChatStreamEvent.Error {
    val codes = listOf(detail?.type, (detail?.code as? JsonPrimitive)?.content, code)
    val error = when {
        codes.any { it == "insufficient_quota" } -> ProviderError.InsufficientQuota(displayMessage = "服务额度不足")
        codes.any { it in setOf("429", "rate_limit_exceeded", "rate_limit_error") } ->
            ProviderError.RateLimit(displayMessage = "请求过于频繁，请稍后重试")
        else -> ProviderError.Unknown(displayMessage = "服务未能完成回复，请重试")
    }
    return ChatStreamEvent.Error(error.displayMessage, ProviderException(error))
}

internal fun shouldRetryResponsesFailure(code: Int?, anyDeltaSent: Boolean, retryCount: Int, maxRetries: Int, aborted: Boolean): Boolean {
    val retryableHttp = code == 408 || code == 429 || code in 500..599
    val networkFailure = code == null || code <= 0
    return !aborted && !anyDeltaSent && retryCount < maxRetries && (retryableHttp || networkFailure)
}

/**
 * 审计修复 (用户反馈): DeepSeek 官方 API 模型名归一化。
 * listModels 返回带日期/大小写变体的 id(如 "DeepSeek-V4-Flash-0731"),
 * 但 /chat/completions 只接受小写规范名(deepseek-v4-pro / deepseek-v4-flash),
 * 直接发原 id 会 400 "The supported API model names are..."(真实用户实测)。
 * 归一化规则: 小写后去分隔符,若以 deepseek-v4-flash 开头 → deepseek-v4-flash;
 * 以 deepseek-v4-pro 开头 → deepseek-v4-pro; 仅对官方 DeepSeek baseUrl 生效。
 * 非 DeepSeek 官方 API 原样返回(中转站可能有自定义命名)。
 */
internal fun normalizeDeepSeekModelId(modelId: String, currentBaseUrl: String): String {
    if (!currentBaseUrl.lowercase().contains("api.deepseek.com")) return modelId
    val normalized = modelId.lowercase().replace("_", "-")
    return when {
        normalized.startsWith("deepseek-v4-flash") -> "deepseek-v4-flash"
        normalized.startsWith("deepseek-v4-pro") || normalized.startsWith("deepseek-v4") -> "deepseek-v4-pro"
        else -> modelId
    }
}

/**
 * 剥离 one-api/new-api 系中转站模型列表里的前导分组标签（`[ais]gemini-3.8-flash`）。
 *
 * 2026-11-21 起**请求层不再调用本函数**：另一类中转站把 `[ais]xxx` 当作真实模型名，
 * 剥掉反而 503（外部反馈附真机验证）。请求层已恢复为原样透传，见
 * [outgoingModelId]。
 *
 * 保留它是为了能力查表一侧的语义单一真源（io.zer0.ai.core.normalizeModelIdForLookup
 * 使用同一个共享实现），以及这层行为的回归测试。
 */
internal fun stripChannelGroupLabelsImpl(modelId: String): String = io.zer0.ai.core.stripChannelGroupLabels(modelId)

/**
 * 请求层最终发给上游的 model 名：只按用户**显式配置**的前缀剥离，未配置则原样透传。
 *
 * 为什么默认不改写：模型 id 是上游的不透明标识。同一串 `[ais]gemini-3.8-flash`，
 * 有的中转站当展示、有的当真实模型名，客户端没有可靠依据判断，替它改写只在一边正确。
 * 因此默认透传，由需要剥离的 provider 通过 [ProviderSpecificConfig.OpenAI.stripModelPrefix]
 * 声明（填 `[ais]` 即可）。
 */
internal fun outgoingModelId(modelId: String, configuredPrefix: String): String {
    val prefix = configuredPrefix.takeIf { it.isNotBlank() } ?: return modelId
    return if (modelId.startsWith(prefix)) modelId.removePrefix(prefix) else modelId
}

/**
 * OpenAI 兼容 Provider。同时兼容所有走 OpenAI Chat Completions 协议的中转/自托管服务,
 * 仅 [ProviderConfig.baseUrl] 不同。
 *
 * - 流式: 走 SSE,`data: [DONE]` 表示结束
 * - 取消: UI 调 [ChatRequest.abortSignal] -> 取消 OkHttp Call
 * - 错误: HTTP 非 200 时读 body 提取 OpenAI 错误结构,失败回退原始文本
 */
class OpenAIProvider(
    config: ProviderConfig,
) : ProviderHttpSupport(config) {

    override val id: String get() = config.id
    override val displayName: String get() = config.displayName

    /** 解析后的 OpenAI 特定配置(specific 为 null 时按 type 兜底)。L-OAI12: by lazy 避免重复解析。 */
    private val openAIConfig: ProviderSpecificConfig.OpenAI by lazy {
        config.resolvedSpecific() as? ProviderSpecificConfig.OpenAI
            ?: ProviderSpecificConfig.OpenAI()
    }

    /** B3-05: Custom 供应商专用配置(自定义请求模板 / 响应路径 / headers / body 字段)。 */
    private val customConfig: ProviderSpecificConfig.Custom? by lazy {
        config.specific as? ProviderSpecificConfig.Custom
    }

    /** 普通 OpenAI specific 与 Custom specific 都支持附加请求字段。 */
    private val customHeaders: Map<String, String> by lazy {
        customConfig?.customHeaders ?: openAIConfig.customHeaders
    }

    /**
     * v2.6.1: 实际发送的附加请求头。
     *
     * Codex 后端除 Bearer 外还需标识客户端家族的 originator / User-Agent,
     * 这里统一并入用户附加头(用户显式配置同名头时优先);其余端点保持原行为。
     * `ChatGPT-Account-ID` 由 OAuth 登录后写入 customHeaders,一并生效。
     */
    private val requestHeaders: Map<String, String> by lazy {
        if (!isCodexBackend()) {
            customHeaders
        } else {
            buildMap {
                put("originator", "muse")
                put("User-Agent", CODEX_USER_AGENT)
                // v2.6.2: Codex /responses 端点要求 Responses 协议 beta 头，
                // 官方 CLI 与社区实现均带 `responses=experimental`（或 codex-1）。
                // 缺失时后端可能直接拒绝流式请求（用户实测 Invalid content-type）。
                put("OpenAI-Beta", "responses=experimental")
                putAll(customHeaders)
            }
        }
    }
    private val customBody: Map<String, JsonElement> by lazy {
        customConfig?.customBody ?: openAIConfig.customBody
    }

    /**
     * v2.6.2: 本次请求实际发送的附加头。
     *
     * 在静态 [requestHeaders] 基础上，按 baseUrl host 自动补入中转站强制头
     * （如 OpenCode Go 的 `x-opencode-session`）—— 该头需按会话稳定，故必须
     * 在请求层按 [sessionId] 现算，不能缓存在 provider 实例上。
     * 用户在自定义头里显式填了同名头时优先（见 [RelayRequiredHeaders.mergeWithUserHeaders]）。
     */
    private fun requestHeadersFor(sessionId: String?): Map<String, String> {
        val auto = io.zer0.ai.core.RelayRequiredHeaders.autoHeaders(baseUrl(), sessionId, config.id)
        if (auto.isEmpty()) return requestHeaders
        return io.zer0.ai.core.RelayRequiredHeaders.mergeWithUserHeaders(auto, requestHeaders)
    }

    /**
     * v1.0.7: 是否走 Responses API(/v1/responses 端点)。
     *
     * 按 OpenAI 官方 Responses API 协议实现。
     * 当 [ProviderSpecificConfig.OpenAI.useResponseApi]=true 时:
     *  - streamChat/completeText 改走 [responsesPath] 端点(默认 /responses)
     *  - 请求体改用 ResponsesRequest 结构(messages → input, system → instructions)
     *  - 流式响应改用 response.output_text.delta 事件(替代 delta.content)
     *  - 非流式响应改用 output[] 数组(替代 choices[0].message)
     *
     * 修复"骗用户 bug":ProviderType.OPENAI_RESPONSES + useResponseApi=true 已声明,
     * 但旧版 OpenAIProvider 完全不读此标志,始终走 Chat Completions 协议,
     * 导致用户配置 Responses API 后实际发 Chat Completions 格式到 /chat/completions,
     * 而 Responses API 端点是 /responses 且请求/响应结构完全不同 — 会 404 或 400。
     */
    private val useResponsesApi: Boolean by lazy { config.type == ProviderType.OPENAI_RESPONSES || openAIConfig.useResponseApi }

    private val sseFactory by lazy {
        EventSources.createFactory(
            // v2.5.1 fix: 流式不设总超时 —— glm-5.3 等深度思考模型思考期(10min+)零 delta,
            // 共享 client 的 600s callTimeout 会硬杀整个流(用户实测第 2 轮整回复被截断)。
            // 静默挂起仍由 readTimeout(300s) 抓住,取消由 abortSignal 兑底。
            httpClient.newBuilder()
                .callTimeout(ProviderHttpDefaults.STREAM_CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
                .build(),
        )
    }

    /**
     * 获取实际发送给 API 的 model id。
     *
     * v1.0.2 修复 HTTP 400: 移除 v1.135 引入的自动 `substringAfterLast("/")` 剥离逻辑。
     *
     * 兼容实践结论:全部原样透传 model id,
     * 不做前缀剥离。OpenRouter / Console GO / new-api 等中转站明确要求保留 "provider/model"
     * 斜杠前缀(例如 `openai/gpt-4o`、`anthropic/claude-3`),自动剥离会让中转站找不到
     * 模型,返回 HTTP 400 invalid_request_error。
     *
     * v1.135 的自动剥离本是"修复"中转站 400,实际反而成了新的 400 根因。
     *
     * 现策略:
     * - 默认原样透传
     * - 用户需要剥离时,显式配置 [ProviderSpecificConfig.OpenAI.stripModelPrefix]
     *   (例如 stripModelPrefix = "openai/",会剥离成 "gpt-4o")
     *
     * 关于 `[分组]模型名`（v2.6.1 曾自动剥离，2026-11-21 撤销）：
     * 两边的真实反馈互相矛盾：
     *  - 一类 one-api/new-api 中转站把 `[ais]gemini-3.8-flash` 当作纯展示，路由只认
     *    `gemini-3.8-flash`，原样发出会 503 model_not_found；
     *  - 另一类中转站把 `[ais]gemini-3.8-flash` 当作**真实模型名**，剥掉反而 503，
     *    原样发出才能用（外部反馈附带真机验证）。
     *
     * 模型名是上游的不透明标识，客户端没有可靠依据替它改写。因此请求层恢复为
     * 「默认原样透传」，需要剥离的中转站通过 [ProviderSpecificConfig.OpenAI.stripModelPrefix]
     * 显式声明（例如填 `[ais]` 即可剥掉该分组前缀）。
     *
     * 注意：能力查表（contextWindow / maxOutputTokens / reasoning）仍会剥分组标签 ——
     * 那属于本地识别，与「发给上游的名字」是两件事，见
     * io.zer0.ai.core.normalizeModelIdForLookup。
     */
    private fun effectiveModelId(modelId: String): String {
        val base = outgoingModelId(modelId, openAIConfig.stripModelPrefix)
        // 审计修复 (用户反馈): 请求层 DeepSeek 模型名归一化(见 normalizeDeepSeekModelId)
        return normalizeDeepSeekModelId(base, baseUrl())
    }

    /**
     * 探测到 Responses 端点不存在后置位：本实例后续请求直接走 Chat Completions。
     *
     * 放在实例上而不是全局：ProviderRegistry 按配置指纹缓存实例，
     * 同一份配置的后续轮次复用这个结论，换配置会重建实例重新探测。
     */
    @Volatile
    private var responsesEndpointUnsupported = false

    override fun streamChat(request: ChatRequest): Flow<ChatStreamEvent> {
        // v1.0.7: useResponseApi=true 时走 Responses API 分支(修复"骗用户 bug")
        if (useResponsesApi && !responsesEndpointUnsupported) {
            return streamChatResponses(request).transform { event ->
                if (!request.singleAttempt && !request.abortSignal.aborted && event is ChatStreamEvent.Error && looksLikeEndpointMissing(event)) {
                    // 用户不该为了「这站没实现 /responses」去读文档改开关：
                    // 首帧之前的端点缺失直接换协议重放一次，并记住结论。
                    responsesEndpointUnsupported = true
                    Logger.w("OpenAIProvider", "Responses 端点不可用，自动回退 Chat Completions 重放一次")
                    emit(endpointFallbackNotice)
                    emitAll(streamChatCompletions(request.copy(singleAttempt = true)))
                } else {
                    emit(event)
                }
            }
        }
        return streamChatCompletions(request)
    }

    /** 端点缺失判定：只认确定性信号，账号/限流问题不换协议。 */
    private fun looksLikeEndpointMissing(event: ChatStreamEvent.Error): Boolean = OpenAiEndpointCandidates.looksLikeMissingEndpoint(
        status = (event.throwable as? OpenAIHttpException)?.code,
        contentType = null,
        message = event.message,
    )

    /**
     * B-28: 日志 URL 脱敏 — 移除 query 参数(部分网关用 ?key= 传密钥,
     * 完整 URL 进 logcat/文件日志/DebugLogStore 可被 adb 回捞)。与 AnthropicProvider 对齐。
     */
    private fun sanitizeUrl(url: String): String {
        val qIdx = url.indexOf('?')
        return if (qIdx >= 0) url.substring(0, qIdx) else url
    }

    /**
     * v2.6.9: 取证专用 —— 响应头摘要。
     *
     * 背景:Codex 链路偶发 `Invalid content-type: null`。该文案来自 okhttp-sse
     * (RealEventSource.processResponse: 响应 2xx 但 Content-Type 不是 event-stream 时抛
     * IllegalStateException("Invalid content-type: " + body.contentType()))。
     * `null` 表示响应完全没带 Content-Type。原先 onFailure 只在越过重试分支后才读
     * response?.code,响应头从未记录,无法定位是哪个中转站/哪类网关摘掉了头。
     *
     * 脱敏口径:只输出白名单头(协议层元信息),不输出 Authorization / Cookie /
     * 任何自定义凭证头;Content-Type 缺头时显式打 `null`,便于区分"缺失"与"非 event-stream"。
     */
    private fun forensicResponseHead(response: Response): String =
        "status=${response.code}, eventStream=${response.header("Content-Type")?.startsWith("text/event-stream")}, " +
            "contentLength=${response.header("Content-Length")?.toLongOrNull()}"

    /**
     * v1.0.7: Chat Completions API 流式(原 streamChat 主体,提取为独立函数便于分支)。
     *
     * C-35: 从 callbackFlow 改为 channelFlow(内部 channel 恒为 UNLIMITED,无需也不能传容量参数)。
     *   callbackFlow 的内部 channel 容量固定为 64,下游 `.buffer(Channel.UNLIMITED)`
     *   只作用于流转发的下一级 channel,**不改变 callbackFlow 内部 64 容量**;
     *   OkHttp 回调线程突发投递而 UI 收集慢时,内部 trySend 会失败丢片。
     *   改用 channelFlow 显式指定无界内部 channel,回调线程 trySend 永不因容量满失败。
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    // C-35: channelFlow 不接受 capacity 参数(其内部 channel 恒为 UNLIMITED,恰为所需语义)
    private fun streamChatCompletions(request: ChatRequest): Flow<ChatStreamEvent> = channelFlow {
        val body = buildRequestBody(request)
        // M-OAI4: 改用配置项 chatCompletionsPath(支持 Azure 等中转自定义路径)
        val url = baseUrl() + chatCompletionsPath()
        // B-28: 日志只记 scheme+host+path,不记 query
        Logger.i("OpenAIProvider", "streamChat: messages=${request.messages.size}")

        // v1.0.1: httpRequest 改为 var,429 切换 key 后重新构造
        fun buildHttpRequest(): Request = Request.Builder()
            .url(url)
            // v1.0.18: 走免费模型 fallback(用户未填 key + SiliconFlow 白名单模型 → 用内置 key)
            .apply { resolveEffectiveApiKey(request.model.id).takeIf(String::isNotBlank)?.let { header("Authorization", "Bearer $it") } }
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .apply { requestHeadersFor(request.sessionId).forEach { (k, v) -> header(k, v) } }
            .post(generationBody(request, body.toRequestBody(JSON_MEDIA_TYPE)))
            .build()

        var httpRequest = buildHttpRequest()

        // 捕获 ProducerScope,供匿名 listener 内启动重连协程
        val scope = this@channelFlow

        // v1.135 性能诊断:记录各阶段耗时,帮助定位 OpenCode 等中转平台的延迟来源
        val requestStartAt = System.currentTimeMillis()
        var firstByteAt = 0L
        var firstDeltaAt = 0L

        // M-OAI3: 有限次指数退避重连参数
        val retryCount = AtomicInteger(0)
        // H-OAI1: 任何 ContentDelta/ReasoningDelta/ToolCallDelta 发出后置 true,
        //   重试前检查 !anyDeltaSent.get(),避免已流出内容被重发(原仅检查 toolCallDeltaSent
        //   不足以覆盖纯文本/纯推理场景的重发风险)。
        val anyDeltaSent = AtomicBoolean(false)
        // M-OAI4: tool_call index 兜底,用累积 Map 按 API index 分配本地递增 index
        val toolCallIndexMap = mutableMapOf<Int, Int>()
        var nextToolCallIndex = 0
        // v1.0.20: stream-guard — 累积 tool_call 的 name / arguments / 已发送标志,
        //   用于拦截空 name 的无效 tool call 并在 Done 时恢复为 ContentDelta
        val toolCallAccMap = mutableMapOf<Int, ToolCallAccState>()
        // v2.x: "已命名但参数仍为空"的待补调用 localIndex —— 供无名参数续片归位（见下方 tool_calls 解析）
        var pendingArgsLocalIndex: Int? = null
        // v2.x: 中转站会把同一逻辑调用的参数片段改写成连续的新 index。
        // 记录最近一个仍未闭合的已命名调用，作为无 id/无名续片的顺序归属。
        var activeContinuationLocalIndex: Int? = null
        val streamGuardDone = AtomicBoolean(false)
        val contentCharsSent = AtomicInteger(0)
        val reasoningCharsSent = AtomicInteger(0)
        val consumerClosed = AtomicBoolean(false)
        var orphanToolFragment = false
        var refusalReceived = false

        fun emitDone(finishReason: String?) {
            if (!streamGuardDone.compareAndSet(false, true)) return
            val completeTools = toolCallAccMap.isNotEmpty() &&
                toolCallAccMap.values.distinctBy { it.id }.size == toolCallAccMap.size &&
                toolCallAccMap.values.all {
                    it.hasEmitted && !it.id.isNullOrBlank() && !it.name.isNullOrBlank() && it.args.isValidJson()
                }
            val incompleteTools = orphanToolFragment ||
                ((toolCallAccMap.isNotEmpty() || ChatStopReason.isToolCallStop(finishReason)) && !completeTools)
            Logger.d(
                "OpenAIProvider",
                "stream end: contentChars=${contentCharsSent.get()} reasoningChars=${reasoningCharsSent.get()} " +
                    "toolCount=${toolCallAccMap.size} incompleteTools=$incompleteTools",
            )
            val terminal = when {
                request.abortSignal.aborted -> ChatStreamEvent.StreamInterrupted("用户已停止生成")
                (refusalReceived || finishReason == "content_filter") && toolCallAccMap.isNotEmpty() ->
                    ChatStreamEvent.Error("服务拒绝完成这次回复")
                refusalReceived -> ChatStreamEvent.Done("refusal")
                finishReason == "content_filter" || ChatStopReason.isLengthLimited(finishReason) ->
                    ChatStreamEvent.Done(finishReason)
                incompleteTools -> invalidToolCompletion()
                else -> ChatStreamEvent.Done(finishReason)
            }
            trySend(terminal)
            close()
        }

        val currentEventSource = AtomicReference<EventSource?>(null)
        val connectionGeneration = AtomicInteger(0)
        fun cancelCurrentEventSource() {
            connectionGeneration.incrementAndGet()
            currentEventSource.getAndSet(null)?.cancel()
        }
        fun installEventSource(eventSource: EventSource) {
            // newEventSource() starts its OkHttp Call before returning. If abort/collector
            // cancellation races that return, publish the source atomically and compensate by
            // cancelling it after publication when the request is already no longer active.
            val previous = currentEventSource.getAndSet(eventSource)
            if (previous != null && previous !== eventSource) previous.cancel()
            if (request.abortSignal.aborted || consumerClosed.get() || scope.isClosedForSend) {
                currentEventSource.compareAndSet(eventSource, null)
                eventSource.cancel()
            }
        }
        val abortListener = request.abortSignal.addAbortListener {
            // Cancel the active SSE connection immediately; all callbacks observe aborted
            // and therefore must not schedule fallback/reconnect work.
            cancelCurrentEventSource()
        }

        fun connect() {
            if (request.abortSignal.aborted || scope.isClosedForSend) {
                // A signal can already be aborted before collection starts. Close the producer
                // instead of entering awaitClose forever with no EventSource to trigger a callback.
                if (request.abortSignal.aborted) close()
                return
            }
            val myGeneration = connectionGeneration.incrementAndGet()
            val eventSourceFactory = if (request.singleAttempt || hasCustomGenerationTimeout) {
                EventSources.createFactory(generationClient(request, streaming = true))
            } else {
                sseFactory
            }
            val eventSource = eventSourceFactory.newChatEventSource(
                httpRequest,
                request,
                object : EventSourceListener() {
                    private var deferredFinish: String? = null
                    private var deferredFinishTimeout: Job? = null

                    private fun rememberFinish(reason: String, eventSource: EventSource) {
                        if (deferredFinish != null) return
                        deferredFinish = reason
                        // Wait for the end marker or the tail frames, with a bound for gateways that stay open.
                        deferredFinishTimeout = scope.launch {
                            delay(STREAM_TAIL_GRACE_MS)
                            if (myGeneration == connectionGeneration.get() && !request.abortSignal.aborted) {
                                eventSource.cancel()
                            }
                        }
                    }

                    private fun finishDeferredStream(): Boolean {
                        val reason = deferredFinish ?: return false
                        deferredFinishTimeout?.cancel()
                        emitDone(reason)
                        return true
                    }

                    override fun onOpen(eventSource: EventSource, response: Response) {
                        if (myGeneration != connectionGeneration.get()) return
                        firstByteAt = System.currentTimeMillis()
                        if (response.isSuccessful) request.reportAcceptedModelRequest(config, ProviderType.OPENAI, body)
                        Logger.i("OpenAIProvider", "streamChat TTFB: ${firstByteAt - requestStartAt}ms | url=${sanitizeUrl(url)}")
                        if (!response.isSuccessful) {
                            val code = response.code
                            // v1.0.1: 429 限流时尝试切换 key重试(多 key 场景)
                            if (mayRotateAfterRateLimit(request, response) && !anyDeltaSent.get() && retryCount.get() < MAX_RETRIES &&
                                !request.abortSignal.aborted && switchToNextKey()
                            ) {
                                Logger.i("OpenAIProvider", "streamChat onOpen 429 限流,已切换到下一个 key,立即重试")
                                httpRequest = buildHttpRequest()
                                retryCount.incrementAndGet()
                                connectionGeneration.incrementAndGet()
                                eventSource.cancel()
                                scope.launch {
                                    if (!request.abortSignal.aborted && !scope.isClosedForSend) {
                                        connect()
                                    }
                                }
                                return
                            }
                            // L-OAI1: 用 readBodySafely 替代 runCatching
                            val errText = ProviderHttpSupport.readBodySafely(response)
                            val msg = parseErrorMessage(code, errText)
                            Logger.w("OpenAIProvider", "streamChat onOpen HTTP $code")
                            // v1.0.28: HTTP 400 时记录请求体和完整响应体,帮助诊断中转站参数错误
                            // 审计修复 (7.2): 响应体截断 500 字符 — 部分中转站错误响应会回显
                            // 请求内容(含对话/参数),全量打日志可能把用户对话写入日志文件。
                            if (code == 400) {
                                Logger.w("OpenAIProvider", "streamChat 400 请求摘要: ${describeRequestBody(body)}")
                            }
                            // v1.0.1: 401/403 鉴权失败时标记当前 key 失败(多 key 场景)
                            if (code == 401 || code == 403) {
                                markKeyFailed(hardBlock = true)
                            }
                            // L-OAI17: 错误事件携带 throwable,便于上层据此区分错误类型
                            trySend(
                                ChatStreamEvent.Error(
                                    msg,
                                    OpenAIHttpException(
                                        code,
                                        msg,
                                        ProviderError.parseRetryAfter(response.header("Retry-After")),
                                    ),
                                ),
                            )
                            close()
                            return
                        }
                    }

                    override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                        if (myGeneration != connectionGeneration.get()) return
                        if (request.abortSignal.aborted || streamGuardDone.get()) return
                        if (data == "[DONE]") {
                            if (!finishDeferredStream()) emitDone("stop".takeIf { anyDeltaSent.get() })
                            return
                        }
                        // B3-05: Custom 供应商流式响应路径(如 $.choices[0].delta.content)
                        val customStreamPath = customConfig?.streamResponsePath?.takeIf { it.isNotBlank() }
                        if (customStreamPath != null) {
                            var parseError: Throwable? = null
                            val element = resultOf { AppJson.parseToJsonElement(data) }
                                .onError { _, throwable -> parseError = throwable }
                                .getOrNull()
                            if (element == null) {
                                val error = malformedStreamFrameError("OpenAI", data, parseError)
                                Logger.w("OpenAIProvider", error.message)
                                trySend(error)
                                close()
                                return
                            }
                            val text = extractTextFromElement(
                                ProviderTemplateEngine.extractByPath(element, customStreamPath),
                            )
                            if (!text.isNullOrEmpty()) {
                                if (firstDeltaAt == 0L) {
                                    firstDeltaAt = System.currentTimeMillis()
                                }
                                anyDeltaSent.set(true)
                                contentCharsSent.addAndGet(text.length)
                                trySend(ChatStreamEvent.ContentDelta(text))
                            }
                            val finish =
                                (
                                    ((element as? JsonObject)?.get("choices") as? JsonArray)
                                        ?.firstOrNull() as? JsonObject
                                    )
                                    ?.get("finish_reason")
                                    ?.let { it as? JsonPrimitive }
                                    ?.takeIf { it.isString }
                                    ?.content
                            if (!finish.isNullOrBlank()) rememberFinish(finish, eventSource)
                            return
                        }
                        // M-OAI3: 改用 resultOf(会重抛 CancellationException),替代 runCatching(会吞 CancellationException)
                        var parseError: Throwable? = null
                        val chunk = resultOf {
                            AppJson.decodeFromString<OpenAIStreamChunk>(data)
                        }.onError { _, throwable -> parseError = throwable }.getOrNull()
                        if (chunk == null) {
                            val error = malformedStreamFrameError("OpenAI", data, parseError)
                            Logger.w("OpenAIProvider", error.message)
                            trySend(error)
                            close()
                            return
                        }

                        if (chunk.error != null) {
                            val error = openAIStreamError(chunk.error)
                            trySend(error)
                            close()
                            return
                        }

                        // A5: stream_options.include_usage 时末 chunk 仅带 usage(choices 为空数组),
                        // 必须在 choices 早退前解析,否则 usage chunk 被静默丢弃
                        chunk.usage?.let { usage ->
                            trySend(ChatStreamEvent.UsageDelta(usage.toUsageTokens()))
                        }

                        val choice = chunk.choices.firstOrNull() ?: return
                        val delta = choice.delta
                        if (delta != null) {
                            if (firstDeltaAt == 0L) {
                                firstDeltaAt = System.currentTimeMillis()
                                Logger.i(
                                    "OpenAIProvider",
                                    "streamChat first delta: ${firstDeltaAt - requestStartAt}ms " +
                                        "(TTFB=${firstByteAt - requestStartAt}ms) | url=${sanitizeUrl(url)}",
                                )
                            }
                            delta.reasoningContent?.takeIf { it.isNotEmpty() }
                                ?.let {
                                    anyDeltaSent.set(true)
                                    reasoningCharsSent.addAndGet(it.length)
                                    trySend(ChatStreamEvent.ReasoningDelta(it))
                                }
                            delta.refusal?.let { refusal ->
                                refusalReceived = true
                                if (refusal.isNotEmpty()) {
                                    anyDeltaSent.set(true)
                                    trySend(ChatStreamEvent.ContentDelta(refusal))
                                }
                            }
                            delta.content?.takeIf { it.isNotEmpty() }
                                ?.let {
                                    anyDeltaSent.set(true)
                                    contentCharsSent.addAndGet(it.length)
                                    trySend(ChatStreamEvent.ContentDelta(it))
                                }
                            // Phase 7: 解析 tool_calls 增量(每个 index 对应一个工具调用,arguments 分片累积)
                            delta.toolCalls?.forEach { tc ->
                                // M-OAI4: 用累积 Map 按 index 分配,避免默认 0 合并多个调用。
                                // 新工具调用(首片携带 id 或 name)触发新 index 分配。
                                val apiIndex = tc.index
                                val assignment = assignToolCallLocalIndex(
                                    apiIndex = apiIndex,
                                    id = tc.id,
                                    name = tc.function?.name,
                                    indexMap = toolCallIndexMap,
                                    nextLocalIndex = nextToolCallIndex,
                                )
                                nextToolCallIndex = assignment.nextLocalIndex
                                // L-OAI13: toolCallIndexMap 缺失时(首片丢了/乱序)不 fallback 到 0,
                                //   否则会把该片误并入 index=0 的工具调用。
                                var localIndex = assignment.localIndex
                                if (localIndex == null) {
                                    // v2.x 修复: 续片归位。
                                    //   实测(商汤/中转站流式)会出现"一个逻辑调用被拆成多片"：
                                    //   首片带 name 但 arguments 为空，后续纯参数续片(newApiIndex,
                                    //   无 id 也无 name)被分配了新索引 → 参数全落进无名调用，
                                    //   Done 时无名调用被恢复成正文，而**真正有名字的调用参数长度为 0**，
                                    //   下游校验直接报"缺少必填参数: query"，用户看到参数 JSON 混进正文。
                                    //   这里把纯参数续片并回"当前唯一待补参数"的已命名调用。
                                    //   优先沿用"最近一个尚未闭合的已命名调用"；若最近调用
                                    //   不可用，再回退到唯一的未发出候选。这样既覆盖参数已经
                                    //   发出首片后的续片，也保留首片/参数乱序时的保守判定。
                                    val pending = continuationTarget(
                                        accMap = toolCallAccMap,
                                        activeLocalIndex = activeContinuationLocalIndex,
                                        incomingName = tc.function?.name,
                                    )
                                    if (pending != null) {
                                        val target = toolCallAccMap[pending]
                                        if (target != null) {
                                            localIndex = pending
                                            toolCallIndexMap[apiIndex] = pending
                                            Logger.d(
                                                "OpenAIProvider",
                                                "tool_calls 续片归位: apiIndex=$apiIndex → localIndex=$pending" +
                                                    " (累积 args=${target.args.length} chars)",
                                            )
                                        }
                                    }
                                }
                                if (localIndex == null) {
                                    orphanToolFragment = true
                                    anyDeltaSent.set(true)
                                    Logger.w("OpenAIProvider", "tool fragment without a call index mapping")
                                    return@forEach
                                }
                                anyDeltaSent.set(true)
                                val acc = toolCallAccMap.getOrPut(localIndex) { ToolCallAccState() }
                                tc.id?.takeIf { it.isNotBlank() }?.let { id ->
                                    if (acc.id != null && acc.id != id) orphanToolFragment = true
                                    acc.id = id
                                }
                                tc.function?.name?.takeIf { it.isNotBlank() }?.let { acc.name = it }
                                tc.function?.arguments?.let { acc.args.append(it) }
                                if (!tc.function?.name.isNullOrBlank()) {
                                    activeContinuationLocalIndex = localIndex
                                }
                                if (activeContinuationLocalIndex == localIndex && acc.args.isValidJson()) {
                                    activeContinuationLocalIndex = null
                                }
                                // v2.x: 记录"已命名但参数仍为空"的待补调用（供无名续片归位使用）。
                                //   只有唯一一个候选时才允许归位，多个候选说明是并行调用，不能猜。
                                pendingArgsLocalIndex = pendingArgsCandidate(toolCallAccMap)

                                // A later delta can supply the name. Keep processing this frame and its finish reason.
                                val currentName = acc.name?.takeIf { it.isNotBlank() } ?: return@forEach
                                // name 已到 — 发送 ToolCallDelta
                                anyDeltaSent.set(true)
                                if (!acc.hasEmitted) {
                                    // 首次发送 — name 来晚了,一次性带上累积的 arguments(追赶)
                                    trySend(
                                        ChatStreamEvent.ToolCallDelta(
                                            index = localIndex,
                                            id = acc.id,
                                            name = currentName,
                                            argumentsDelta = acc.args.current(),
                                        ),
                                    )
                                    acc.hasEmitted = true
                                } else {
                                    // 后续增量。
                                    // v1.0.81: 若累积器发生过多 JSON 对象分片合并(模型把 arguments
                                    // 拆成 {"a":1}{"b":2}),不能再发原始增量给下游 append(那会重新拼成
                                    // 拼接串),改发合并后的完整 JSON 快照,下游用快照覆盖而非追加。
                                    val deltaArgs = if (acc.args.hasMergedObjects()) {
                                        acc.args.current()
                                    } else {
                                        tc.function?.arguments.orEmpty()
                                    }
                                    trySend(
                                        ChatStreamEvent.ToolCallDelta(
                                            index = localIndex,
                                            id = tc.id?.takeIf { it.isNotBlank() },
                                            // v2.5.0 fix: 后续片 name 可能是空串(中转站每个 delta 都带 name 字段,
                                            // 空串非 null 会穿透到下游覆盖已累积的工具名,导致 Sanitizer
                                            // 以 "name 为空" 丢弃全部工具调用)。空白一律发 null,
                                            // 下游用 null 语义保留已累积的名称。
                                            name = tc.function?.name?.takeIf { it.isNotBlank() },
                                            argumentsDelta = deltaArgs,
                                            isSnapshot = acc.args.hasMergedObjects(),
                                        ),
                                    )
                                }
                            }
                        }
                        choice.finishReason?.takeIf { it.isNotBlank() }?.let { rememberFinish(it, eventSource) }
                    }

                    override fun onClosed(eventSource: EventSource) {
                        if (myGeneration != connectionGeneration.get()) {
                            if (request.abortSignal.aborted) {
                                scope.trySend(ChatStreamEvent.StreamInterrupted("用户已停止生成"))
                                close()
                            } else if (consumerClosed.get() || scope.isClosedForSend) {
                                close()
                            }
                            return
                        }
                        if (request.abortSignal.aborted) {
                            trySend(ChatStreamEvent.StreamInterrupted("用户已停止生成"))
                        } else if (!finishDeferredStream()) {
                            trySend(missingStreamTerminal())
                        }
                        close()
                    }

                    override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                        if (myGeneration != connectionGeneration.get()) {
                            if (request.abortSignal.aborted) {
                                scope.trySend(ChatStreamEvent.StreamInterrupted("用户已停止生成", t))
                                close()
                            } else if (consumerClosed.get() || scope.isClosedForSend) {
                                close()
                            }
                            return
                        }
                        if (streamGuardDone.get() || consumerClosed.get() || scope.isClosedForSend) {
                            Logger.d("OpenAIProvider", "streamChat onFailure: 流已完成或消费者已关闭,忽略收尾回调")
                            close()
                            return
                        }
                        if (request.abortSignal.aborted) {
                            // v1.0.53: 区分真实中止与收尾清理 — 流正常完成后 ChatViewModel 会 abort signal
                            //   清理资源,此时若 onFailure 回调在飞,原日志会误导为"用户中止"。
                            if (streamGuardDone.get()) {
                                Logger.d("OpenAIProvider", "streamChat onFailure: 流已完成后的收尾回调(忽略,非用户中止)")
                            } else {
                                Logger.d(
                                    "OpenAIProvider",
                                    "streamChat aborted by user | contentChars=${contentCharsSent.get()} | " +
                                        "streamGuardDone=${streamGuardDone.get()} | anyDeltaSent=${anyDeltaSent.get()}",
                                )
                                // 用户主动停止：发 StreamInterrupted 让下游（含 FirstEventWatchdog）明确感知中断，
                                // 避免静默 close 导致 watchdog 误判为“无首事件”继续触发非流式回退。
                                scope.trySend(ChatStreamEvent.StreamInterrupted("用户已停止生成"))
                            }
                            close()
                            return
                        }
                        if (t is java.io.IOException && finishDeferredStream()) return
                        // M-OAI3: 判断是否可重试(408/429/5xx/IOException),且未发出任何增量,且未达重试上限
                        // H-OAI1: 重试条件改用 anyDeltaSent(覆盖 Content/Reasoning/ToolCall 三类增量),
                        //   原仅检查 toolCallDeltaSent 会导致已流出的正文/推理被重发。
                        val code = response?.code
                        val rotateLimitedKey = mayRotateAfterRateLimit(request, response) &&
                            !anyDeltaSent.get() && retryCount.get() < MAX_RETRIES && switchToNextKey()
                        val isRetryable = if (code == 429) {
                            rotateLimitedKey
                        } else {
                            (code != null && (code == 408 || code in 500..599)) || t is java.io.IOException
                        }
                        if (!request.singleAttempt && isRetryable && !anyDeltaSent.get() &&
                            retryCount.incrementAndGet() <= MAX_RETRIES &&
                            !request.abortSignal.aborted
                        ) {
                            val attempt = retryCount.get()
                            val backoffMs = if (rotateLimitedKey) {
                                0L
                            } else {
                                (1L shl attempt) * RETRY_BASE_DELAY_MS + Random.nextLong(0, 500)
                            }
                            // v1.0.1: key 切换后重新构造 httpRequest(更新 Authorization header)
                            httpRequest = buildHttpRequest()
                            connectionGeneration.incrementAndGet()
                            // R-AI-03: 重试前清掉连接池中的半开/空闲连接,避免复用已 reset 连接
                            ProviderHttpSupport.evictIdleConnections()
                            Logger.w(
                                "OpenAIProvider",
                                "streamChat onFailure, retry $attempt/$MAX_RETRIES after ${backoffMs}ms: httpCode=$code",
                            )
                            scope.launch {
                                delay(backoffMs)
                                if (!request.abortSignal.aborted && !scope.isClosedForSend) {
                                    connect()
                                }
                            }
                            return
                        }
                        // L-OAI1: 用 readBodySafely 替代 runCatching
                        // v1.109 修复: SSE 已建立(2xx)后中断是连接断开,不是 HTTP 错误
                        //   优先用 Throwable 信息,避免构造误导性的 "HTTP 200" 错误
                        val msg = response?.let {
                            if (it.code in 200..299) {
                                // 2xx 也可能是网关/中转站的 HTML 拦截页：先判 HTML 再退回原始异常，
                                // 否则用户只看到 okhttp-sse 的 "Invalid content-type: text/html"。
                                val body = runCatching { ProviderHttpSupport.readBodySafely(it) }.getOrNull().orEmpty()
                                explainSseHtmlFailure(it.header("Content-Type").orEmpty(), body, t?.message)
                                    ?: t?.message?.takeIf { m -> m.isNotBlank() }
                                    ?: ErrorCode.STREAM_INTERRUPTED.toMessage()
                            } else {
                                val bodyText = ProviderHttpSupport.readBodySafely(it)
                                parseErrorMessage(it.code, bodyText)
                            }
                        } ?: (t?.message ?: ErrorCode.NETWORK_ERROR.toMessage())
                        Logger.w("OpenAIProvider", "streamChat failure: httpCode=$code cause=${t?.javaClass?.simpleName}")
                        // v1.0.15: 已收到部分内容时发 StreamInterrupted,让 UI 保留已收内容并提示网络中断(可自动重连)
                        val failure = if (code == 429) {
                            OpenAIHttpException(
                                code,
                                msg,
                                ProviderError.parseRetryAfter(response?.header("Retry-After")),
                            )
                        } else {
                            t
                        }
                        if (anyDeltaSent.get()) {
                            trySend(ChatStreamEvent.StreamInterrupted(msg, failure))
                        } else {
                            trySend(ChatStreamEvent.Error(msg, failure))
                        }
                        close()
                    }
                },
            )
            installEventSource(eventSource)
        }

        connect()

        awaitClose {
            abortListener.close()
            // 只释放 HTTP 资源,不要把正常收尾标记成用户主动取消。
            consumerClosed.set(true)
            cancelCurrentEventSource()
        }
        // C-35: 内部 channel 已改为 channelFlow(capacity = UNLIMITED),trySend 不再因容量满丢片。
        //   下游 `.buffer(Channel.UNLIMITED)` 仅作用于生产者到收集者之间的下一级转发生效,
        //   无法修复 callbackFlow 内部 64 容量丢片问题(已由上方 channelFlow 显式容量根治)。
    }.flowOn(Dispatchers.IO).buffer(Channel.UNLIMITED)

    /**
     * 非流式聊天。
     *
     * v1.80 (L-OAI15): 设计决策 — completeText 不做自动重试(不同于 streamChat)。
     *   原因:completeText 主要服务于 memory 编译 / fact 抽取等后台任务,
     *   这些任务由 JobWorker 调度,本身已有重试机制(Worker.Result.retry);
     *   在 Provider 层再加一层重试会放大延迟且难以向用户暴露进度。
     *   如确需重试,应由调用方(Worker)根据返回的异常类型决定。
     */
    override suspend fun completeText(request: ChatRequest): ChatCompletion = completeTextImpl(request, 0)

    private suspend fun completeTextImpl(request: ChatRequest, keySwitchDepth: Int = 0): ChatCompletion = withContext(Dispatchers.IO) {
        // v1.0.7: useResponseApi=true 时走 Responses API 分支；
        // 端点缺失时自动换 Chat Completions 再试一次（与流式路径同一结论，只探测一次）。
        if (useResponsesApi && !responsesEndpointUnsupported) {
            try {
                return@withContext completeTextResponses(request, keySwitchDepth)
            } catch (error: OpenAIHttpException) {
                val missing = OpenAiEndpointCandidates.looksLikeMissingEndpoint(
                    status = error.code,
                    contentType = null,
                    message = error.message,
                )
                if (request.singleAttempt || request.abortSignal.aborted || !missing) throw error
                responsesEndpointUnsupported = true
                Logger.w("OpenAIProvider", "Responses 端点不可用，自动回退 Chat Completions（非流式）")
                return@withContext completeTextImpl(request.copy(singleAttempt = true), keySwitchDepth)
                    .copy(fallbackNotice = endpointFallbackNotice)
            }
        }
        val body = buildRequestBody(request, stream = false)
        // M-OAI4: 改用配置项 chatCompletionsPath(与 streamChat 一致)
        val url = baseUrl() + chatCompletionsPath()
        Logger.i("OpenAIProvider", "completeText: messages=${request.messages.size}")
        // v1.0.1: 用 effectiveApiKey() 支持多 key 轮换
        // v1.0.18: 走免费模型 fallback(用户未填 key + SiliconFlow 白名单模型 → 用内置 key)
        val httpRequest = Request.Builder()
            .url(url)
            .apply { resolveEffectiveApiKey(request.model.id).takeIf(String::isNotBlank)?.let { header("Authorization", "Bearer $it") } }
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .apply { requestHeadersFor(request.sessionId).forEach { (k, v) -> header(k, v) } }
            .post(generationBody(request, body.toRequestBody(JSON_MEDIA_TYPE)))
            .build()

        val call = generationClient(request).newCall(httpRequest)
        val abortListener = request.abortSignal.addAbortListener { call.cancel() }
        try {
            val response = call.execute()
            response.use { resp ->
                if (resp.isSuccessful) request.reportAcceptedModelRequest(config, ProviderType.OPENAI, body)
                if (!resp.isSuccessful) {
                    val code = resp.code
                    // v1.0.1: 429 切换 key 重试(多 key 场景);401/403 标记 key 失败
                    if (rotateCompletionKey(request, resp, keySwitchDepth)) {
                        Logger.i("OpenAIProvider", "completeText 429 限流,已切换到下一个 key,重试 ($keySwitchDepth/$MAX_KEY_SWITCHES)")
                        return@withContext completeTextImpl(request, keySwitchDepth + 1)
                    }
                    if (!request.singleAttempt && (code == 401 || code == 403)) {
                        markKeyFailed(hardBlock = true)
                    }
                    // L-OAI1: 用 readBodySafely 替代 runCatching
                    val errText = ProviderHttpSupport.readBodySafely(resp)
                    val msg = parseErrorMessage(code, errText)
                    Logger.w("OpenAIProvider", "completeText HTTP $code")
                    // v1.0.28: HTTP 400 时记录请求体和完整响应体,帮助诊断中转站参数错误
                    if (code == 400) {
                        logBadRequest(body)
                    }
                    // L-OAI11: 用自定义异常替代字符串前缀判断
                    throw OpenAIHttpException(code, msg, ProviderError.parseRetryAfter(response.header("Retry-After")))
                }
                // M-OAI6: body 可能为 null(虽然 OkHttp 实际几乎不为 null,但类型上 Nullable),统一做空安全
                val raw = resp.body?.string()
                    ?: throw ErrorCode.INVALID_RESPONSE.toProviderException("empty_body", resp.code)
                val customResponsePath = customConfig?.responsePath?.takeIf { it.isNotBlank() }
                if (customResponsePath != null) {
                    return@withContext parseCustomResponse(raw, customResponsePath)
                }
                val parsed = AppJson.decodeFromString<OpenAICompletionResponse>(raw)
                parsed.error?.let { throw checkNotNull(openAIStreamError(it).throwable) }
                val choice = parsed.choices.firstOrNull()
                    ?: throw ErrorCode.INVALID_RESPONSE.toProviderException("empty_choices")
                val msg = choice.message
                val text = msg?.refusal?.takeIf { it.isNotBlank() } ?: msg?.content.orEmpty()
                val reasoningContent = msg?.reasoningContent.orEmpty()
                val toolCalls = msg?.toolCalls?.map {
                    ToolCall(id = it.id, name = it.function.name, arguments = it.function.arguments)
                }
                // issue #9（v2.6.3 复测）: DeepSeek Flash 经常返回 "toolCalls=1 但 arguments 为空",
                // 经 sanitizer 降级为 {} 后 channel_reply 因缺 content 失败。
                // 这里把每个调用的参数形态记下来（长度，不记内容 —— 参数可能含用户名/剪贴板），
                // 用来区分「上游真给空」与「我们解析丢」：
                //   len=0        → 上游 arguments 字段缺失或空串
                //   raw="{}"    → 上游给的就是空对象
                //   其它          → 上游有内容，问题在后续环节
                if (!toolCalls.isNullOrEmpty()) {
                    logToolCallShape(toolCalls)
                }
                val finishReason = if (msg?.refusal != null) "refusal" else choice.finishReason
                if (msg == null && finishReason == null) {
                    throw ErrorCode.INVALID_RESPONSE.toProviderException("empty_message")
                }
                if (finishReason != "refusal" && finishReason != "content_filter" &&
                    !ChatStopReason.isLengthLimited(finishReason) &&
                    (
                        (ChatStopReason.isToolCallStop(finishReason) && toolCalls.isNullOrEmpty()) ||
                            toolCalls.orEmpty().any {
                                it.id.isBlank() || it.name.isBlank() || !isToolArgumentObject(it.arguments)
                            }
                        )
                ) {
                    throw ErrorCode.INVALID_RESPONSE.toProviderException("incomplete_tool_call")
                }
                Logger.d(
                    "OpenAIProvider",
                    "completeText OK: text=${text.length} chars, " +
                        "reasoning=${reasoningContent.length} chars, toolCalls=${toolCalls?.size ?: 0}",
                )
                ChatCompletion(
                    text = text,
                    finishReason = finishReason,
                    toolCalls = toolCalls.takeUnless {
                        finishReason == "refusal" || finishReason == "content_filter" ||
                            ChatStopReason.isLengthLimited(finishReason)
                    },
                    reasoningContent = reasoningContent.takeIf { it.isNotBlank() },
                    usageTokens = parsed.usage?.toUsageTokens(),
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            call.cancel()
            throw e
        } catch (t: Throwable) {
            if (request.abortSignal.aborted) {
                Logger.d("OpenAIProvider", "completeText aborted by user")
            } else if (t is ProviderException) {
                // L-OAI11: 已记录的 HTTP 错误,不重复 log
            } else {
                Logger.w("OpenAIProvider", "completeText failure: cause=${t.javaClass.simpleName}")
            }
            throw t
        } finally {
            abortListener.close()
            if (request.abortSignal.aborted) call.cancel()
        }
    }

    private fun parseCustomResponse(raw: String, responsePath: String): ChatCompletion {
        val parsedJson = AppJson.parseToJsonElement(raw)
        val text = extractTextFromElement(
            ProviderTemplateEngine.extractByPath(parsedJson, responsePath),
        ) ?: throw ErrorCode.INVALID_RESPONSE.toProviderException("empty_custom_response")
        return ChatCompletion(text = text)
    }

    private fun logToolCallShape(toolCalls: List<ToolCall>) {
        // 不记 name 原文：模型有时把整句台词塞进函数名，那里面可能夹着用户内容。
        val shape = toolCalls.joinToString(", ") { tc ->
            val nameValid = ToolCallSanitizer.isValidName(tc.name)
            "nameLen=${tc.name.length},valid=$nameValid,argsLen=${tc.arguments.length}" +
                if (tc.arguments.trim() == "{}") ",emptyObj" else ""
        }
        Logger.i("OpenAIProvider", "completeText toolCalls 参数形态: $shape")
    }

    private fun logBadRequest(body: String) {
        Logger.w("OpenAIProvider", "completeText 400 请求摘要: ${describeRequestBody(body)}")
    }

    private fun baseUrl(): String = config.resolvedBaseUrl()

    /**
     * v2.6.1: baseUrl 是否指向 ChatGPT 订阅的 Codex 后端。
     */
    private fun isCodexUrl(url: String): Boolean = url.contains("chatgpt.com/backend-api/codex", ignoreCase = true)

    /**
     * v2.6.1: 是否按 Codex 后端协议处理。
     *
     * Codex 预设把 codex 段放在 baseUrl(`https://chatgpt.com/backend-api/codex`),
     * responsesPath 保持默认 `/responses`;也有用户把完整路径写进 responsesPath。
     * 任一命中即按 Codex 协议处理,否则请求会缺 store=false / stream=true 而被上游 400。
     */
    private fun isCodexBackend(): Boolean = openAIConfig.responsesPath.contains("codex", ignoreCase = true) || isCodexUrl(baseUrl())

    /**
     * v2.6.1: 解析模型列表响应,兼容 Codex 后端的 `{models:[{slug}]}` 形态。
     *
     * Codex /codex/models 返回 `{"models":[{"slug":"gpt-5.4"}]}`,
     * 与标准 OpenAI `{data:[{id}]}` 不同;此处统一归一为 [OpenAIModelInfo]。
     */
    private fun parseModelList(raw: String): List<OpenAIModelInfo> {
        val root = runCatching { AppJson.parseToJsonElement(raw) }.getOrNull() as? JsonObject
        val models = root?.get("models") as? JsonArray
        return if (models != null) {
            models.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val slug = (obj["slug"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                    ?: (obj["id"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                OpenAIModelInfo(id = slug)
            }
        } else {
            AppJson.decodeFromString<OpenAIModelsResponse>(raw).data.orEmpty()
        }
    }

    /**
     * Resolve the configured Chat Completions path for both OpenAI and Custom
     * specific configurations.
     *
     * Custom providers use [ProviderSpecificConfig.Custom] to carry their
     * path, so reading only [openAIConfig] silently discarded that setting
     * and could make a healthy `/models` check followed by a chat HTTP 404.
     */
    private fun chatCompletionsPath(): String {
        val configured = when (val specific = config.specific) {
            is ProviderSpecificConfig.Custom -> specific.chatCompletionsPath
            is ProviderSpecificConfig.OpenAI -> specific.chatCompletionsPath
            else -> ProviderSpecificConfig.OpenAI().chatCompletionsPath
        }.trim()
        return when {
            configured.isBlank() -> "/chat/completions"
            configured.startsWith("/") -> configured
            else -> "/$configured"
        }
    }

    /**
     * 拉取上游模型列表。
     *
     * GET {resolvedBaseUrl()}/models(resolvedBaseUrl 已含 /v1),
     * Bearer 鉴权,解析 data[].id。返回的每个 Model 的 id/name 均为上游 id,
     * contextWindow 用 [ModelContextWindowRegistry] 兜底(上游不返回该字段)。
     *
     * [config] 形参允许传入未保存的编辑值(如临时改的 apiKey/baseUrl)。
     *
     * v1.80 (H-OAI2): 显式 catch CancellationException 并 call.cancel(),
     *   否则 OkHttp Call 会继续阻塞 IO 线程最长 300s(readTimeout),导致协程取消后线程仍被占用。
     *
     * v1.132 优化:
     *  - OpenRouter: 解析 context_length / max_completion_tokens / pricing,
     *    动态注册到 [ModelContextWindowRegistry](三层元信息叠加);
     *    并附加 HTTP-Referer / X-Title 归因头
     *  - 过滤异常条目:id 等于 provider 自身 id 的伪模型(过滤 DeepSeek 伪模型)
     *  - 按 id 去重,保留首个
     *  - 按 id 字母序排序,便于用户查找
     *  - 使用独立短超时 client(30s connect + 30s read),避免 listModels 卡顿占用 chat 长连接资源
     *  - 401/403 不 fallback,直接抛错(凭证问题不掩盖,按错误分级处理)
     *
     * v1.0.8 (7.3 / 7.5):
     *  - 服务端 capabilities 多字段名解析:支持 supports_tool_calls / function_calling /
     *    supports_vision / image_input / multimodal / supports_streaming / stream 等字段名,
     *    覆盖不同中转站 / 聚合服务的命名差异。
     *  - fetchModels 瀑布流错误分级日志:在 listModels 入口 / 命中层 / 失败层均记录 Logger,
     *    便于排查"为什么没拉到模型"。
     *  - 401/403 直接抛错(不 fallback);404 / 网络错误也抛错但分类标签不同,
     *    由调用方(ProviderSection.fetchModels)走 URL 多策略补全兜底。
     */
    override suspend fun listModels(config: ProviderConfig): List<Model> = withContext(Dispatchers.IO) {
        val resolvedBaseUrl = config.resolvedBaseUrl()
        // v1.0.18: 免费模型 provider(SiliconFlow + 用户未填 key)不调远程 /models,
        //   直接返回预设的免费模型清单(对齐 FreeModelConfig.FREE_MODEL_IDS)。
        //   避免因无 apiKey 调远程返回 401 / 403,让用户在 SiliconFlow 供应商页面看到
        //   预填的 GLM-4-9B / Qwen3-8B 即可用。用户填 key 后 isFreeProvider 返回 false,
        //   走原远程拉取逻辑解锁全部模型。
        if (FreeModelConfig.isFreeProvider(
                config.id,
                resolvedBaseUrl,
                config.apiKey,
                config.hiddenFromSettings,
            )
        ) {
            Logger.i("OpenAIProvider", "listModels: SiliconFlow 免费模型 provider(未填 key),返回预设 ${config.models.size} 个模型")
            return@withContext config.models
        }
        val url = resolvedBaseUrl.trimEnd('/') + "/models"
        // v2.6.1: Codex 后端的模型目录端点带必填查询参数 client_version。
        val isCodexModels = isCodexUrl(resolvedBaseUrl)
        val targetUrl = if (isCodexModels) "$url?client_version=$CODEX_CLIENT_VERSION" else url
        // P2-3: 识别 Ollama 服务(baseUrl host 含 "ollama" 或端口 11434),
        //   命中时对每个模型调用 OllamaVisionInferrer 推断 supportsVision/supportsTools。
        val isOllama = isOllamaEndpoint(resolvedBaseUrl)
        // v1.0.8 (7.5): 入口日志 — 记录目标 URL / providerId / 是否 ollama,
        //   方便从日志中追溯 fetchModels 瀑布流走到了哪一层。
        Logger.i("OpenAIProvider", "listModels: GET ${sanitizeUrl(url)}" + if (isOllama) " (ollama)" else "")

        // v1.0.8 (7.5): 凭证预检 — allowMissingApiKey=false 时 apiKey 为空直接抛错,
        //   避免发无意义的 401 请求浪费一次网络往返。
        if (!config.allowMissingApiKey && config.apiKey.isBlank()) {
            Logger.w("OpenAIProvider", "listModels: apiKey 为空,跳过请求(providerId=${config.id})")
            throw OpenAIHttpException(401, ErrorCode.INVALID_RESPONSE.toMessage("model_list_missing_key", 401))
        }

        val builder = Request.Builder()
            .url(targetUrl)
            // B-27: 多 key 时 config.apiKey 含逗号/换行,直接写入会污染 Authorization 头导致 401。
            //     改用 effectiveApiKey() 取单个有效 key(与 chat/embedding 请求同模式)。
            .apply { effectiveApiKey().takeIf(String::isNotBlank)?.let { header("Authorization", "Bearer $it") } }
            .header("Accept", "application/json")
            .apply { requestHeadersFor(null).forEach { (k, v) -> header(k, v) } }
        // v1.132: OpenRouter 归因头(OpenRouter 官方推荐)
        // 上报应用名 + 来源,既符合 OpenRouter 排名榜规则,也避免被识别为匿名流量
        if (url.contains("openrouter.ai")) {
            builder.header("HTTP-Referer", "https://github.com/zer0/muse")
                .header("X-Title", "Muse")
        }
        val httpRequest = builder.get().build()
        // v1.132: listModels 使用独立短超时 client(30s),与 chat 长超时分离
        val listClient = httpClient.newBuilder()
            .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(45, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        // H-OAI2: 仿 completeText 模式,显式 catch CancellationException + call.cancel()
        val call = listClient.newCall(httpRequest)
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    // L-OAI1: 用 readBodySafely 替代 runCatching
                    val contentType = resp.header("Content-Type").orEmpty()
                    val errText = ProviderHttpSupport.readBodySafely(resp)
                    val htmlHint = openAiHtmlEndpointHint(contentType, errText)
                    val errMsg = htmlHint ?: (
                        ErrorCode.INVALID_RESPONSE.toMessage("model_list_fetch", resp.code) +
                            ProviderError.safeErrorDetail(errText)?.let { ": $it" }.orEmpty()
                        )
                    // v1.0.8 (7.5): 错误分级日志 — 401/403 鉴权问题 vs 404/5xx 网络问题分别记录
                    val category = when (resp.code) {
                        401, 403 -> "auth_failed"
                        404 -> "endpoint_not_found"
                        in 500..599 -> "server_error"
                        else -> "http_error"
                    }
                    Logger.w("OpenAIProvider", "listModels 失败 [$category] HTTP ${resp.code}: $errMsg")
                    // L-OAI16: 用 OpenAIHttpException 替代通用 RuntimeException,
                    //   保留 HTTP code 作为类型信息(与 completeText 一致),便于上层区分错误来源。
                    throw OpenAIHttpException(resp.code, errMsg)
                }
                // M-OAI6: body 空安全
                val contentType = resp.header("Content-Type").orEmpty()
                val raw = resp.body?.string()
                    ?: throw ErrorCode.INVALID_RESPONSE.toProviderException("model_list_empty", resp.code)
                openAiHtmlEndpointHint(contentType, raw)?.let { hint ->
                    throw OpenAIHttpException(resp.code, hint)
                }
                val models = try {
                    // v2.6.1: 兼容 Codex 后端的 {models:[{slug}]} 形态。
                    parseModelList(raw)
                } catch (error: kotlinx.serialization.SerializationException) {
                    throw ProviderException(
                        ProviderError.Unknown(
                            httpCode = resp.code,
                            displayMessage = "The models endpoint returned invalid JSON. Verify the OpenAI-compatible API base URL.",
                            cause = error,
                        ),
                    )
                }
                // v1.0.8 (7.5): 成功日志 — 记录上游返回的模型数量,便于排查"返回 0 个模型"场景
                Logger.i("OpenAIProvider", "listModels 成功: 上游返回 ${models.size} 个模型")
                // v1.132: 去重 + 过滤 + 排序 + 元信息丰富
                val seen = HashSet<String>()
                models.asSequence()
                    // 过滤空 id 与伪模型(id == provider id,如 deepseek API 偶发返回 "deepseek")
                    .filter { it.id.isNotBlank() && it.id != config.id }
                    // 按 id 去重,保留首个(防止上游返回重复)
                    .filter { seen.add(it.id) }
                    .map { m ->
                        // v1.132: OpenRouter/Together 的 context_length 透传并注册到全局表
                        // v1.0.8 修正:context_window 与 max_completion_tokens 语义不同,
                        // 后者仅用于 maxOutputTokens,不再作为 contextWindow 兜底。
                        val contextLength = m.context_length
                        if (contextLength != null && contextLength > 0) {
                            ModelContextWindowRegistry.register(m.id, contextLength)
                        }
                        // v1.0.8: 统一解析服务端 capabilities + modalities,构造 input/outputModalities。
                        // 优先级: 服务端显式声明 > Ollama 推断 > 默认 text-only。
                        // v1.0.8 (7.3): 扩展多字段名解析 — 不同中转站用不同字段名声明能力,
                        //  这里把所有可能的别名都纳入匹配,提升兼容性。
                        //  例如 OpenRouter 用 "tools",部分中转用 "supports_tool_calls",
                        //  Anthropic 兼容层用 "function_calling",Ollama 用 "tool_call" 等。
                        val capabilitySet = m.capabilities
                            ?.map { it.trim().lowercase() }
                            ?.toSet()
                            ?: emptySet()
                        val modalitySet = m.modalities
                            ?.map { it.trim().lowercase() }
                            ?.toSet()
                            ?: emptySet()

                        // v1.0.8 (7.3): 视觉输入能力 — 支持的字段名变体
                        //  vision / image / image_input / supports_vision / multimodal / image_input_enabled
                        val serverVision = capabilitySet.contains("vision") ||
                            capabilitySet.contains("image") ||
                            capabilitySet.contains("image_input") ||
                            capabilitySet.contains("supports_vision") ||
                            capabilitySet.contains("multimodal") ||
                            modalitySet.contains("image")
                        // v1.0.8 (7.3): 音频输入 — audio / audio_input / supports_audio
                        val serverAudio = capabilitySet.contains("audio") ||
                            capabilitySet.contains("audio_input") ||
                            capabilitySet.contains("supports_audio") ||
                            modalitySet.contains("audio")
                        // v1.0.8 (7.3): 视频输入 — video_input / video / supports_video_input
                        val serverVideoIn = capabilitySet.contains("video_input") ||
                            capabilitySet.contains("video") ||
                            capabilitySet.contains("supports_video_input") ||
                            modalitySet.contains("video")
                        // 视频输出 — video_output / video_generation / supports_video_output
                        val serverVideoOut = capabilitySet.contains("video_output") ||
                            capabilitySet.contains("video_generation") ||
                            capabilitySet.contains("supports_video_output")
                        // 图片输出 — image_generation / image_output / dall-e / supports_image_output
                        val serverImageOut = capabilitySet.contains("image_generation") ||
                            capabilitySet.contains("image_output") ||
                            capabilitySet.contains("dall-e") ||
                            capabilitySet.contains("supports_image_output")
                        // v1.0.8 (7.3): 工具调用 — 支持的字段名变体
                        //  tools / tool_call / tool_calls / function_call / function_calling /
                        //  supports_tool_calls / supports_tools / function_calling_enabled
                        val serverTools = capabilitySet.contains("tools") ||
                            capabilitySet.contains("tool_call") ||
                            capabilitySet.contains("tool_calls") ||
                            capabilitySet.contains("function_call") ||
                            capabilitySet.contains("function_calling") ||
                            capabilitySet.contains("supports_tool_calls") ||
                            capabilitySet.contains("supports_tools") ||
                            capabilitySet.contains("function_calling_enabled")
                        // v1.0.8 (7.3): 推理能力 — reasoning / reasoning_ability / supports_reasoning
                        val serverReasoning = capabilitySet.contains("reasoning") ||
                            capabilitySet.contains("reasoning_ability") ||
                            capabilitySet.contains("supports_reasoning")
                        // v1.0.8 (7.3): 流式输出字段名(streaming / stream / supports_streaming)
                        //  目前仅在注释中列出,不影响 Model.supportsStreaming(默认 true)。
                        //  如需根据上游声明禁用流式,可在此判断后写入 Model.supportsStreaming = false。

                        val inferredVision = isOllama && !serverVision &&
                            OllamaVisionInferrer.inferSupportsVision(m.id)
                        val inferredTools = isOllama && !serverTools &&
                            OllamaVisionInferrer.inferSupportsTools(m.id)

                        val supportsVision = serverVision || inferredVision
                        val supportsVideoOut = serverVideoOut
                        val abilities = buildSet {
                            if (serverTools || inferredTools) add(ModelAbility.TOOL)
                            if (serverReasoning) add(ModelAbility.REASONING)
                        }

                        val inputModalities = buildSet {
                            add("text")
                            if (supportsVision || serverAudio || serverVideoIn) {
                                if (supportsVision) add("image")
                                if (serverAudio) add("audio")
                                if (serverVideoIn) add("video")
                            }
                        }
                        val outputModalities = buildSet {
                            add("text")
                            if (serverImageOut) add("image")
                            if (supportsVideoOut) add("video")
                        }

                        // 审计修复 (用户反馈): DeepSeek 官方 API 模型名归一化 — listModels
                        // 返回带日期/大小写变体(如 DeepSeek-V4-Flash-0731),UI 保存该 id 后
                        // 请求时 400。此处归一化到官方 API 接受的规范名,让 UI 与请求都一致。
                        val effectiveId = normalizeDeepSeekModelId(m.id, resolvedBaseUrl)
                        val rawModel = Model(
                            id = effectiveId,
                            name = effectiveId,
                            providerId = config.id,
                            // 优先用上游 context_length,其次查注册表(刚 register 的会被命中)
                            contextWindow = contextLength ?: ModelContextWindowRegistry.lookup(effectiveId),
                            // v1.132: 透传 max_completion_tokens 作为 maxOutputTokens
                            maxOutputTokens = m.max_completion_tokens ?: m.top_provider?.max_completion_tokens,
                            // v1.0.8: 视觉/视频/工具/推理能力(服务端优先,推断兜底)
                            supportsVision = supportsVision,
                            supportsVideo = supportsVideoOut,
                            abilities = abilities,
                            inputModalities = inputModalities,
                            outputModalities = outputModalities,
                        )
                        // v1.0.8: 用 registry 再补全一次能力/模态,覆盖服务端未声明的场景
                        //  (内部会做中转站误标检测,详见 ModelRegistry.enhanceModel)
                        ModelRegistry.enhanceModel(rawModel)
                    }
                    // 按 id 字母序排序,便于用户查找
                    .sortedBy { it.id.lowercase() }
                    .toList()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            call.cancel()
            throw e
        } catch (e: java.io.IOException) {
            // v1.0.8 (7.5): 网络错误日志 — 记录具体 IOException 类型,便于排查 DNS / TLS / 超时
            Logger.w("OpenAIProvider", "listModels 网络错误: ${e.javaClass.simpleName} - ${e.message}")
            throw e
        }
    }

    /**
     * P2-3: 判断 baseUrl 是否为 Ollama 服务。
     *
     * Ollama 默认端口 11434,用户也可能用自定义主机名(如 "ollama.local"),
     * 或在 baseUrl 中显式包含 "ollama" 标识。命中任一即按 Ollama 处理,
     * 触发 [OllamaVisionInferrer] 推断。
     *
     * 注意: 仅用于能力推断分支,不影响请求构造与协议兼容性。
     */
    private fun isOllamaEndpoint(baseUrl: String): Boolean {
        val lower = baseUrl.lowercase()
        return lower.contains(":11434") || lower.contains("ollama")
    }

    /**
     * B3-05: 按 Custom 配置渲染请求体。
     *  - requestTemplate 非空时替换 {{model}} / {{messages}} / {{stream}} / {{prompt}} 等占位符
     *  - customBody 非空时合并到最终 JSON 顶层(模板与默认请求体均生效)
     */
    private fun renderCustomRequestBody(defaultBody: String, request: ChatRequest, effectiveModel: String, stream: Boolean): String {
        val template = customConfig?.requestTemplate?.takeIf { it.isNotBlank() }
        val body = if (template != null) {
            val defaultElement = runCatching { AppJson.parseToJsonElement(defaultBody) }.getOrNull() as? JsonObject
            val variables = mutableMapOf<String, JsonElement>(
                "model" to JsonPrimitive(effectiveModel),
                "stream" to JsonPrimitive(stream),
                "messages" to (defaultElement?.get("messages") ?: JsonArray(emptyList())),
            )
            request.messages.lastOrNull { it.role == MessageRole.USER }?.let {
                variables["prompt"] = JsonPrimitive(it.content)
            }
            val systemText = request.messages.filter { it.role == MessageRole.SYSTEM }
                .joinToString("\n\n") { it.content }
            if (systemText.isNotBlank()) variables["system"] = JsonPrimitive(systemText)
            defaultElement?.get("tools")?.let { variables["tools"] = it }
            defaultElement?.get("temperature")?.let { variables["temperature"] = it }
            defaultElement?.get("max_tokens")?.let { variables["max_tokens"] = it }
            ProviderTemplateEngine.renderRequestTemplate(template, variables)
        } else {
            defaultBody
        }
        return mergeCustomBody(body, stream, template != null)
    }

    /** B3-05: 把 customBody 的顶层字段合并进最终请求 JSON。 */
    private fun mergeCustomBody(body: String, stream: Boolean, templated: Boolean): String {
        val extras = customBody
        val enforceResponseMode = !config.requestPolicy.streamReplies
        if (extras.isEmpty() && !enforceResponseMode && !templated) return body
        val element = runCatching { AppJson.parseToJsonElement(body) }.getOrNull()
        val obj = (element as? JsonObject)?.toMutableMap() ?: return body
        obj.putAll(extras)
        // 模板和自定义字段可能覆盖已经清洗的历史。只处理消息本身，保留工具参数中的同名键。
        if (templated || "messages" in extras) {
            val messages = obj["messages"] as? JsonArray
            var cleaned: MutableList<JsonElement>? = null
            messages?.forEachIndexed { index, element ->
                val message = element as? JsonObject ?: return@forEachIndexed
                if (message["role"] == JsonPrimitive("assistant") && (message["tool_calls"] as? JsonArray)?.isEmpty() == true) {
                    val copy = cleaned ?: messages.toMutableList().also { cleaned = it }
                    copy[index] = JsonObject(message - "tool_calls")
                }
            }
            cleaned?.let { obj["messages"] = JsonArray(it) }
            if (cleaned == null && extras.isEmpty() && !enforceResponseMode) return body
        }
        if (enforceResponseMode) {
            obj["stream"] = JsonPrimitive(stream)
            if (!stream) obj.remove("stream_options")
        }
        return AppJson.encodeToString(JsonObject.serializer(), JsonObject(obj))
    }

    /** B3-05: 把提取到的 JSON 元素转成可读文本(primitive / array / object 常见文本字段)。 */
    private fun extractTextFromElement(element: JsonElement?): String? {
        return when (element) {
            null -> null
            is JsonPrimitive -> element.content.takeIf { it.isNotBlank() }
            is JsonArray -> element.mapNotNull { extractTextFromElement(it) }
                .joinToString("\n")
                .takeIf { it.isNotBlank() }
            is JsonObject -> {
                for (key in listOf("content", "text", "markdown", "value")) {
                    val child = element[key] ?: continue
                    val text = extractTextFromElement(child)
                    if (!text.isNullOrBlank()) return text
                }
                null
            }
        }
    }

    private fun rotateCompletionKey(request: ChatRequest, response: Response, depth: Int): Boolean =
        mayRotateAfterRateLimit(request, response) && depth < MAX_KEY_SWITCHES && switchToNextKey()

    private fun chatCompletionsReasoningEffort(request: ChatRequest, effectiveReasoningLevel: io.zer0.ai.core.ReasoningLevel): String? {
        // v1.138: 思考等级优化 — 避免简单问题模型过度思考。
        // - AUTO: 不发 reasoning_effort(让服务端自行决定)
        // - OFF: 仅 OpenAI 官方 API(api.openai.com)发 "minimal"(o1/o3 系列最小推理);
        //        第三方中转站不发("minimal" 是 OpenAI 专有值,中转站不识别会返回 400)
        // - LOW/MEDIUM/HIGH/XHIGH: 显式发送对应 effort
        val isOpenAIOfficial = baseUrl().contains("api.openai.com")
        return when (effectiveReasoningLevel) {
            io.zer0.ai.core.ReasoningLevel.AUTO -> null
            io.zer0.ai.core.ReasoningLevel.OFF ->
                if (request.model.supportsReasoning() && isOpenAIOfficial) "minimal" else null
            else -> effectiveReasoningLevel.effort
        }
    }

    internal fun buildRequestBody(request: ChatRequest, stream: Boolean = true): String {
        // v1.0.7: UTILITY 模式强制关思考
        //  utility 路径(memory 摘要 / fact 抽取 / 视觉辅助等后台短文本任务)无需思考链,
        //  强制 effectiveReasoningLevel = OFF 以省 token + 降延迟。
        val effectiveReasoningLevel = if (request.mode == ChatRequestMode.UTILITY) {
            io.zer0.ai.core.ReasoningLevel.OFF
        } else {
            request.reasoningLevel
        }
        val effort = chatCompletionsReasoningEffort(request, effectiveReasoningLevel)
        // compat 派生:按 type + baseUrl + modelId 三层匹配,决定是否注入 reasoning_effort / tools。
        // 用 effectiveModelId(已剥离 stripModelPrefix)作为 modelId,反映真正发给 API 的 model。
        // H-COMPAT1: 仅在最明显的参数注入点加判断,不重构请求构造主体逻辑。
        val effectiveModel = effectiveModelId(request.model.id)
        val compat: ProviderCompat = config.resolvedCompat(request.model.id)
        // v1.0.5: Provider 出口兜底 — 先对 UIMessage 列表做 Provider 无关的通用清理
        //  (stripOrphanToolMessages 删孤儿 TOOL 消息 / stripNativeMediaAttachmentMarkers
        //   清理冗余图片标记),再做协议翻译。统一 payload 规范化。
        val normalizedMessages = ProviderPayloadNormalizer.normalizeMessages(
            request.messages,
            request.model,
            config.reasoningReplayIdentity(request.model.id, ProviderType.OPENAI),
        )
        // v1.0.7: Provider Prompt Patches — 注入厂商专属 system prompt 补丁
        //  (当前仅 DeepSeek 推理模型输出契约)
        //  UTILITY 模式下 effectiveReasoningLevel=OFF,ProviderPromptPatches 内部会跳过注入
        val promptPatches = ProviderPromptPatches.getProviderPromptPatches(
            model = request.model,
            baseUrl = baseUrl(),
            thinkingFormat = compat.thinkingFormat,
            reasoningLevel = effectiveReasoningLevel,
        )
        val messagesWithPatches = injectSystemPromptPatches(normalizedMessages, promptPatches)
        // 先完成 schema 清洗再决定 tool_choice。此前这里根据 request.tools 判断,
        // 但非法/不兼容 schema 可能被 toOpenAISafely() 全部过滤,最终发出
        // tool_choice=required 且 tools 缺失的请求,导致 MCP 请求直接 400。
        val allowTools = request.model.allowsToolCalling(compat.supportsToolCalling)
        val openAiTools = if (allowTools) {
            request.tools?.mapNotNull { it.toOpenAISafely() }
                ?.distinctBy { it.function.name }
                ?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        val reasoningSupport = request.model.effectiveCapability(io.zer0.ai.core.ModelEditField.REASONING)
        val payload = OpenAIRequest(
            model = effectiveModel,
            messages = messagesWithPatches.map { it.toOpenAI(request.model, compat, carriesTools = !openAiTools.isNullOrEmpty()) },
            temperature = request.temperature,
            top_p = request.topP,
            // v1.0.2 修复 HTTP 400: max_tokens 范围校验,0/负值视为未设置。
            // 部分 OpenAI 兼容中转站严格校验 max_tokens >= 1,直接发 0 会返回 400 invalid_request_error。
            // null 会被 kotlinx.serialization 忽略,不写入请求体,让上游用默认值。
            max_tokens = request.maxTokens?.takeIf { it > 0 },
            stream = stream,
            // compat.supportsToolCalling=false 时强制不发 tools(如 deepseek-reasoner / o1-mini)
            // v1.0.4 修复 HTTP 400 "Tool names must be unique":按 function.name 防御性去重,
            // 即使上游(ToolRegistry + SkillExecutor)漏过同名工具,这里也能拦截,
            // 防止 DeepSeek 等严格校验工具名唯一性的 API 返回 400。
            // v1.0.5: stripEmptyTools — 空 tools 列表改为 null,避免序列化出
            //  `"tools": []` 被严格中转站拒绝。
            tools = openAiTools,
            tool_choice = if (allowTools && !openAiTools.isNullOrEmpty()) {
                request.toolChoice
            } else {
                null
            },
            // compat.supportsReasoningEffort=false 时强制不发 reasoning_effort
            //   (如 DeepSeek / Zhipu / Gemini OpenAI 兼容层,各自用 reasoning_content / thinking 字段)
            // v1.0.5: stripDisabledReasoningEffort — 值为 false/none/off 时视为未启用,
            //   改为 null 不发送。
            // v1.0.7: thinkingFormat != null 时也不发 reasoning_effort
            //   (改走对应厂商扩展字段,如 thinking / enable_thinking / chat_template_kwargs)
            reasoning_effort = if (compat.supportsReasoningEffort && compat.thinkingFormat == null &&
                reasoningSupport != io.zer0.ai.registry.CapabilitySupport.UNSUPPORTED
            ) {
                effort?.takeIf { !isDisabledReasoningEffort(it) }
            } else {
                null
            },
        )
        Logger.d(
            "OpenAIProvider",
            "request contract | stream=$stream | mode=${request.mode} | " +
                "toolsIn=${request.tools?.size ?: 0} | toolsOut=${payload.tools?.size ?: 0} | " +
                "compatTools=${compat.supportsToolCalling} | model=$effectiveModel",
        )
        // v1.0.7: thinkingFormat 注入 — 按厂商扩展字段构造思考参数
        // 按 thinkingFormat 9 种格式映射请求体字段。
        // 实现:先序列化 OpenAIRequest 为 JsonObject,再按 thinkingFormat 追加/修改字段。
        // UTILITY 模式下 effectiveReasoningLevel=OFF,injectThinkingFormat 会写入 disabled
        val thinkingFormat = compat.thinkingFormat.takeUnless {
            reasoningSupport == io.zer0.ai.registry.CapabilitySupport.UNSUPPORTED
        }
        val defaultBody = if (thinkingFormat == null) {
            AppJson.encodeToString(payload)
        } else {
            injectThinkingFormat(payload, thinkingFormat, effectiveReasoningLevel)
        }
        // A5: Chat Completions 流式 usage — 标准 OpenAI 协议(thinkingFormat==null)注入
        // stream_options.include_usage,使末 chunk 携带 usage(choices 为空数组)。
        // 厂商扩展协议(thinkingFormat != null,如 DeepSeek/Kimi/Qwen/Zhipu)不注入,
        // 避免严格中转站对未知字段返回 400;此类端点拿不到流式 usage,上层回退本地估算。
        val bodyWithUsage = if (stream && thinkingFormat == null) {
            val element = runCatching { AppJson.parseToJsonElement(defaultBody) }.getOrNull()
            val obj = (element as? JsonObject)?.toMutableMap()
            if (obj != null) {
                obj["stream_options"] = buildJsonObject { put("include_usage", JsonPrimitive(true)) }
                AppJson.encodeToString(JsonObject.serializer(), JsonObject(obj))
            } else {
                defaultBody
            }
        } else {
            defaultBody
        }
        return renderCustomRequestBody(bodyWithUsage, request, effectiveModel, stream)
    }

    /**
     * v1.0.7: 按 [ThinkingFormat] 注入厂商扩展思考字段。
     *
     * 按 thinkingFormat 9 种格式实现:
     *  - [ThinkingFormat.DEEPSEEK]:不发任何思考参数(服务端默认开,仅消费流式 reasoning_content)
     *  - [ThinkingFormat.KIMI]:`thinking: {type: "enabled"|"disabled", keep: false}`
     *  - [ThinkingFormat.QWEN]:`enable_thinking: bool` + 可选 `thinking_budget: int`(HIGH/XHIGH 时发)
     *  - [ThinkingFormat.QWEN_CHAT_TEMPLATE]:`chat_template_kwargs: {enable_thinking: bool}`
     *  - [ThinkingFormat.ZHIPU]:`thinking: {type: "enabled"|"disabled", clear_thinking: false}`
     *  - [ThinkingFormat.OPENROUTER]:`reasoning: {effort: "low"|"medium"|"high"}`
     *  - [ThinkingFormat.VOLCENGINE]:`thinking: {type: "enabled"|"disabled"}`
     *  - [ThinkingFormat.LONGCAT]:`thinking: {type: "enabled"|"disabled"}`
     *  - [ThinkingFormat.ANTHROPIC]:OpenAIProvider 不消费(AnthropicProvider 自身处理原生 thinking 块)
     *
     * @param payload 原始 OpenAIRequest(已含 messages/tools/stream 等标准字段)
     * @param format thinkingFormat 枚举值(非 null)
     * @param level 推理等级(决定 enabled/disabled + effort 值)
     * @return 注入思考字段后的 JSON 字符串
     */
    private fun injectThinkingFormat(payload: OpenAIRequest, format: ThinkingFormat, level: io.zer0.ai.core.ReasoningLevel): String {
        // 先把 OpenAIRequest 序列化为 JsonObject
        val jsonElement = AppJson.encodeToJsonElement(OpenAIRequest.serializer(), payload)
        val baseObj = jsonElement as? kotlinx.serialization.json.JsonObject
            ?: return AppJson.encodeToString(payload)
        val baseMap = baseObj.toMutableMap()

        // 推理开关:OFF → disabled,AUTO → enabled(让服务端自行决定深度),其他 → enabled
        val thinkingEnabled = level != io.zer0.ai.core.ReasoningLevel.OFF

        when (format) {
            ThinkingFormat.DEEPSEEK -> {
                // DeepSeek 不发任何思考参数(服务端默认开 R1 思考)
                // reasoning_content 已在流式 delta 中解析,无需请求体控制
            }
            ThinkingFormat.KIMI -> {
                // 月之暗面 Kimi:thinking: {type: "enabled"|"disabled", keep: false}
                // keep=false 表示不保留思考链在最终响应中(节省 tokens)
                baseMap["thinking"] = buildJsonObject {
                    put("type", if (thinkingEnabled) "enabled" else "disabled")
                    put("keep", false)
                }
            }
            ThinkingFormat.QWEN -> {
                // Qwen3:enable_thinking: bool + 可选 thinking_budget: int
                baseMap["enable_thinking"] = JsonPrimitive(thinkingEnabled)
                if (thinkingEnabled && level.budgetTokens != null && level.budgetTokens > 0) {
                    baseMap["thinking_budget"] = JsonPrimitive(level.budgetTokens)
                }
            }
            ThinkingFormat.QWEN_CHAT_TEMPLATE -> {
                // 阿里 Qwen3-Coder:chat_template_kwargs: {enable_thinking: bool}
                // (Qwen3-Coder 用 chat_template 协议,enable_thinking 必须嵌在 chat_template_kwargs 内)
                baseMap["chat_template_kwargs"] = buildJsonObject {
                    put("enable_thinking", thinkingEnabled)
                }
            }
            ThinkingFormat.ZHIPU -> {
                // 智谱 GLM-Z1:thinking: {type: "enabled"|"disabled", clear_thinking: false}
                // clear_thinking=false 表示不清除思考链(保留在响应中)
                baseMap["thinking"] = buildJsonObject {
                    put("type", if (thinkingEnabled) "enabled" else "disabled")
                    put("clear_thinking", false)
                }
            }
            ThinkingFormat.OPENROUTER -> {
                // OpenRouter 聚合中转:reasoning: {effort: "low"|"medium"|"high"}
                // (Chat Completions 协议扩展,与 Responses API 的 reasoning 不同)
                if (thinkingEnabled && level.effort != null) {
                    // OpenRouter 不接受 "minimal",OFF 时不发 reasoning 字段
                    val openRouterEffort = when (level) {
                        io.zer0.ai.core.ReasoningLevel.LOW -> "low"
                        io.zer0.ai.core.ReasoningLevel.MEDIUM -> "medium"
                        io.zer0.ai.core.ReasoningLevel.HIGH, io.zer0.ai.core.ReasoningLevel.XHIGH -> "high"
                        else -> null // AUTO/OFF 不发
                    }
                    openRouterEffort?.let {
                        baseMap["reasoning"] = buildJsonObject {
                            put("effort", it)
                        }
                    }
                }
            }
            ThinkingFormat.VOLCENGINE -> {
                // 火山引擎 Doubao Thinking:thinking: {type: "enabled"|"disabled"}
                baseMap["thinking"] = buildJsonObject {
                    put("type", if (thinkingEnabled) "enabled" else "disabled")
                }
            }
            ThinkingFormat.LONGCAT -> {
                // 美团 LongCat:thinking: {type: "enabled"|"disabled"}
                baseMap["thinking"] = buildJsonObject {
                    put("type", if (thinkingEnabled) "enabled" else "disabled")
                }
            }
            ThinkingFormat.ANTHROPIC -> {
                // Anthropic 原生 thinking 块 — OpenAIProvider 不消费
                // (AnthropicProvider 自身走原生 Messages API,不经过此路径)
            }
        }

        return AppJson.encodeToString(kotlinx.serialization.json.JsonObject(baseMap))
    }

    /**
     * v1.0.5: 判断 reasoning_effort 值是否为"已禁用"语义。
     *
     * false / null / 空串 / "none" / "off" / "disabled" 均视为已禁用,不应发送给 API。
     */
    private fun isDisabledReasoningEffort(value: String?): Boolean {
        if (value == null) return true
        val normalized = value.lowercase()
        return normalized.isEmpty() || normalized == "none" || normalized == "off" || normalized == "disabled" || normalized == "false"
    }

    /**
     * L-OAI14: 解析 [parametersJsonSchema] 失败时跳过该工具并记录警告,
     *   避免单个工具的非法 schema 导致整个请求失败(其他工具仍可正常调用)。
     */
    private fun ToolDefinition.toOpenAISafely(): OpenAITool? = try {
        OpenAITool(
            function = OpenAIToolFunction(
                name = name,
                description = description,
                parameters = AppJson.decodeFromString(JsonElement.serializer(), parametersJsonSchema),
            ),
        )
    } catch (t: Throwable) {
        if (t is kotlin.coroutines.cancellation.CancellationException) throw t
        Logger.w(
            "OpenAIProvider",
            "工具 '$name' 的 parametersJsonSchema 解析失败,跳过该工具: ${t.message}",
        )
        null
    }

    /**
     * Phase 8.6: UIMessage -> OpenAIMessage。
     *
     * 多模态处理:
     *  - 无图片:imageBase64List 为空 -> content = JsonPrimitive(text)(纯字符串)
     *  - 有图片:imageBase64List 非空 -> content = JsonArray([
     *      {type:"text", text:"..."},
     *      {type:"image_url", image_url:{url:"data:image/jpeg;base64,..."}}
     *    ])(OpenAI Vision 协议)
     *
     * M-OAI5: 图片 mime type 从 base64 头部 magic bytes 推断。
     * L-OAI7: assistant + tool_calls 时 content 为空传 JsonNull 而非空串。
     *
     * v1.0.5: 防御性视觉过滤 — 当 [model] 不支持视觉输入时,即使消息携带图片
     *  也走纯文本路径(丢弃 imageBase64List),避免向纯文本模型发送图片触发 400。
     *  这是 Provider 出口的最后一道防线,正常情况下 ChatViewModel 的视觉辅助路由
     *  应已在调用 streamChat 前清空图片(由 VisionBridge.prepare 注入描述后清空)。
     *  此过滤仅用于兜底:历史消息残留图片 / 调用方遗漏清空等异常场景。
     */
    private fun UIMessage.toOpenAI(model: Model, compat: ProviderCompat? = null, carriesTools: Boolean = false): OpenAIMessage =
        OpenAIMessage(
            role = when (role) {
                MessageRole.SYSTEM -> "system"
                MessageRole.USER -> "user"
                MessageRole.ASSISTANT -> "assistant"
                MessageRole.TOOL -> "tool"
            },
            content = if (imageBase64List.none(String::isNotBlank) || role != MessageRole.USER || !model.supportsVisionInput()) {
                // v1.0.5: 模型不支持视觉但消息携带图片时,丢弃图片走纯文本路径(防御性)
                if (imageBase64List.isNotEmpty() && !model.supportsVisionInput()) {
                    Logger.w(
                        "OpenAIProvider",
                        "toOpenAI: 模型 ${model.id} 不支持视觉,丢弃 ${imageBase64List.size} 张图片(防御性过滤)",
                    )
                }
                // v1.0.2 修复 HTTP 400: assistant + tool_calls 时 content 为空,改传空字符串而非 JsonNull。
                // 按兼容实践:assistant + tool_calls 时 content 规范化为空字符串。
                // 将 null/undefined content 规范化为 "" 空字符串,避免 OpenAI 兼容协议(尤其严格的中转站)
                // 拒绝 content: null 的 assistant 消息。原 L-OAI7 传 JsonNull 在部分中转站会触发 400。
                // OpenAI 兼容协议也要求 content 为空字符串而非 null。
                if (role == MessageRole.ASSISTANT && !toolCalls.isNullOrEmpty() && content.isBlank()) {
                    JsonPrimitive("")
                } else {
                    JsonPrimitive(content)
                }
            } else {
                buildJsonArray {
                    if (content.isNotBlank()) add(buildJsonObject {
                        put("type", "text")
                        put("text", content)
                    })
                    imageBase64List.filter(String::isNotBlank).forEach { b64 ->
                        // M-OAI5: 从 magic bytes 推断 mime type
                        val mimeType = inferMimeType(b64)
                        add(
                            buildJsonObject {
                                put("type", "image_url")
                                put(
                                    "image_url",
                                    buildJsonObject {
                                        put("url", "data:$mimeType;base64,$b64")
                                    },
                                )
                            },
                        )
                    }
                }
            },
            toolCalls = toolCalls?.takeIf { it.isNotEmpty() }?.map { it.toOpenAI() },
            toolCallId = toolCallId,
            // v1.0.7: 历史推理回放 — 按 reasoningReplayContract.carrier/policy 决定是否注入 reasoning_content
            reasoningContent = computeReasoningContentForReplay(compat, carriesTools),
        )

    /**
     * v1.0.7: 计算历史推理回放的 reasoning_content 值。
     *
     * 仅当 compat.reasoningReplayContract.carrier == REASONING_CONTENT 时考虑注入
     * (Kimi / DeepSeek / MiMo / Zhipu Chat Completions 协议)。
     *
     * policy 决策:
     *  - [ReasoningReplayPolicy.NONE]:不注入(返回 null)
     *  - [ReasoningReplayPolicy.PRESERVE]:始终注入(若 reasoning 非空)
     *  - [ReasoningReplayPolicy.REQUIRE_TOOL_CALL]:ASSISTANT 消息且请求带 tools 时注入。
     *    v1.0.81: 对齐 DeepSeek 官方 thinking mode 协议 — 带 tools 的请求后续所有 assistant
     *    消息都必须回传 reasoning_content 字段(即使空也传空字符串,不能省略),否则 400。
     *    无 tools 的普通对话不发,避免污染上下文。
     *
     * 其他 carrier(REASONING_ITEMS / REASONING_DETAILS / THINKING_BLOCKS / THOUGHT_SIGNATURE)
     * 不通过此函数处理 — 它们走 Responses API / OpenRouter / Anthropic / Gemini 各自路径。
     *
     * v2.6.14: 来源守卫 —— `thinkingSignature` / `thinkingEncryptedContent` 非空说明该思考块
     * 由签名型协议产出（Anthropic thinking block 的 signature_delta、OpenAI Responses 的
     * reasoning item id / encrypted_content），不可能由 `reasoning_content` 协议的模型生成。
     * 此时不把思考文本当 reasoning_content 发出，只按协议要求决定是否留空字符串占位。
     */
    private fun UIMessage.computeReasoningContentForReplay(compat: ProviderCompat?, carriesTools: Boolean): String? {
        val contract = compat?.reasoningReplayContract ?: return null
        if (contract.carrier != ReasoningCarrier.REASONING_CONTENT) return null
        // v2.6.14: 签名型协议产出的思考块不能经 reasoning_content 回放（跨协议泄漏）。
        val hasForeignProvenance = !thinkingSignature.isNullOrBlank() || !thinkingEncryptedContent.isNullOrBlank()
        val replayable = if (hasForeignProvenance || !openAIConfig.includeHistoryReasoning) null else reasoning
        return when (contract.policy) {
            ReasoningReplayPolicy.NONE -> null
            ReasoningReplayPolicy.PRESERVE -> replayable?.takeIf { it.isNotBlank() }
            ReasoningReplayPolicy.REQUIRE_TOOL_CALL -> {
                if (role != MessageRole.ASSISTANT) return null
                // v1.0.81: 对齐 DeepSeek 官方 thinking mode 协议 — 当请求带 tools 参数时，
                // 后续所有请求里的历史 assistant 消息都必须回传 reasoning_content 字段，
                // 即使那一轮模型没有产出 reasoning / 没有调用工具，否则 API 返回 400：
                // "The reasoning_content in the thinking mode must be passed back to the API"。
                // 空 reasoning 时传空字符串而非 null（字段必须存在），无 tools 时保持 null 节省 token。
                if (carriesTools) {
                    // v2.5.3: 只有协议要求字段必存在（requiresNonEmptyReasoning）时才发空串占位；
                    // Qwen/Doubao 等容忍缺省的协议空串省略，节省 token。
                    if (contract.requiresNonEmptyReasoning) replayable.orEmpty() else replayable?.takeIf { it.isNotBlank() }
                } else {
                    replayable?.takeIf { it.isNotBlank() }
                }
            }
        }
    }

    /**
     * v1.0.7: 把 Provider Prompt Patches 注入到 messages 列表。
     *
     * 注入策略:
     *  - patches 为空:原样返回(不复制,零开销)
     *  - 已有 system 消息:把 patches 追加到**第一条** system 消息的 content 末尾(用双换行分隔)
     *    (避免新增多条 system 消息,部分中转站对 system 消息数量有严格校验)
     *  - 无 system 消息:在列表开头插入一条新的 system 消息(content = patches 拼接)
     *
     * 注:本函数只处理 Chat Completions 协议(messages 数组);
     *   Responses API 的 instructions 字段在 [buildResponsesRequestPayload] 中单独处理。
     */
    private fun injectSystemPromptPatches(messages: List<UIMessage>, patches: List<String>): List<UIMessage> {
        if (patches.isEmpty()) return messages
        val patchText = patches.joinToString("\n\n")
        val firstSystemIdx = messages.indexOfFirst { it.role == MessageRole.SYSTEM }
        return if (firstSystemIdx >= 0) {
            // 追加到第一条 system 消息末尾
            messages.toMutableList().also { list ->
                val orig = list[firstSystemIdx]
                list[firstSystemIdx] = orig.copy(
                    content = orig.content + "\n\n" + patchText,
                )
            }
        } else {
            // 无 system 消息,在开头插入一条
            listOf(
                UIMessage(role = MessageRole.SYSTEM, content = patchText),
            ) + messages
        }
    }

    private fun ToolCall.toOpenAI(): OpenAIToolCall = OpenAIToolCall(
        id = id,
        function = OpenAIToolCallFunction(name = name, arguments = arguments),
    )

    /**
     * M-OAI5: 从 base64 头部 magic bytes 推断图片 MIME 类型。
     * - jpeg: 0xFFD8
     * - png:  0x89504E47
     * - gif:  0x47494638
     * - webp: 0x52494646
     * 回退 image/jpeg。
     */
    private fun inferMimeType(base64: String): String {
        return try {
            // 取前 8 个 base64 字符(6 字节)用于判断 magic bytes
            val prefix = base64.take(8).padEnd(8, '=')
            val bytes = java.util.Base64.getMimeDecoder().decode(prefix)
            when {
                bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "image/jpeg"
                bytes.size >= 4 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
                    bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte() -> "image/png"
                bytes.size >= 4 && bytes[0] == 0x47.toByte() && bytes[1] == 0x49.toByte() &&
                    bytes[2] == 0x46.toByte() && bytes[3] == 0x38.toByte() -> "image/gif"
                bytes.size >= 4 && bytes[0] == 0x52.toByte() && bytes[1] == 0x49.toByte() &&
                    bytes[2] == 0x46.toByte() && bytes[3] == 0x46.toByte() -> "image/webp"
                else -> "image/jpeg"
            }
        } catch (e: Exception) {
            "image/jpeg"
        }
    }

    /**
     * 解析错误消息。
     * M-OAI1: 用 classifyHttpCode 分类状态码。
     * M-OAI2: 消息截断(take 200)。
     * L-OAI10: 追加 detail.code 字段。
     * L-OAI11: 移除一次重复截断(原 safeBody=take(200) + msg.take(200) 两次截断)。
     */
    /** R-SEC-06: 400 排障只输出请求结构摘要,不落用户对话内容。 */
    private fun describeRequestBody(body: String): String {
        val parsed = runCatching { AppJson.decodeFromString(OpenAIRequest.serializer(), body) }.getOrNull()
        val bytes = body.toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val hashPrefix = digest.take(4).joinToString("") { "%02x".format(it) }
        return "model=${parsed?.model ?: "unknown"} " +
            "messages=${parsed?.messages?.size ?: -1} " +
            "tools=${parsed?.tools?.size ?: 0} " +
            "bodyBytes=${bytes.size} sha256=$hashPrefix"
    }
    private fun parseErrorMessage(code: Int, body: String): String {
        // M-OAI1: HTTP 状态码分类
        val category = ProviderHttpSupport.classifyHttpCode(code)
        // M-OAI3: 改用 resultOf(会重抛 CancellationException),替代 runCatching
        val detail = resultOf {
            AppJson.decodeFromString<OpenAIErrorBody>(body).error
        }.getOrNull()
        return buildString {
            append("HTTP ").append(code)
            category?.let { append(" [").append(it).append("]") }
            // 优先用解析出的 detail.message,回退到原始 body(统一在此处截断一次)
            // L-OAI11: 移除 safeBody=body.take(200) 的预先截断,仅在此处 take(200)
            val msg = detail?.message?.takeIf { it.isNotBlank() }
                ?: ProviderError.safeErrorDetail(body)
            msg?.let { append(": ").append(ProviderError.safeErrorDetail(it) ?: it.take(200)) }
            // L-OAI10: 追加 detail.code 字段
            detail?.code?.let { codeElem ->
                val codeStr = when (codeElem) {
                    is JsonPrimitive -> codeElem.content
                    else -> codeElem.toString()
                }
                if (codeStr.isNotBlank()) append(" [code=").append(codeStr).append("]")
            }
            detail?.type?.takeIf { it.isNotBlank() }?.let { append(" (").append(it).append(")") }
        }
    }

    // ════════════════════════════════════════════════════════════════════════════
    // v1.0.7: OpenAI Responses API 实现(/v1/responses 端点)
    //
    // 按 OpenAI 官方 Responses API 协议实现。
    // 与 Chat Completions API 的关键差异:
    //  - 请求体:messages → input;system role → instructions 顶层字段;
    //    max_tokens → max_output_tokens;新增 reasoning: {effort, summary}
    //  - 流式响应:event: response.output_text.delta + data: {delta: "..."},
    //    结束标记 response.completed(并发 data: [DONE])
    //  - 非流式响应:choices[0].message.content → output[] 数组,
    //    reasoning / function_call 都是 output 顶层 sibling(不在 message 内)
    // ════════════════════════════════════════════════════════════════════════════

    /**
     * v1.0.7: Responses API 流式实现。
     *
     * SSE 事件类型(按 Responses API 规范):
     *  - response.output_text.delta:正文增量 → ContentDelta
     *  - response.output_text.done:正文结束(text 兜底)
     *  - response.reasoning_summary_text.delta:推理摘要增量 → ReasoningDelta
     *  - response.function_call_arguments.delta:工具调用参数增量 → ToolCallDelta
     *  - response.output_item.added:新增 output item(如 function_call 起始,含 id+name)
     *  - response.completed:流结束(response 字段含最终 output 数组)→ Done
     *  - data: [DONE]:OpenAI 通用结束符 → Done
     *
     * C-35: 从 callbackFlow 改为 channelFlow(内部 channel 恒为 UNLIMITED,无需也不能传容量参数)。
     *   callbackFlow 内部 64 容量丢片问题与响应式 callbackFlow 同理(见 streamChatCompletions),
     *   改为显式无界内部 channel,OkHttp 回调线程 trySend 不再因容量满失败丢片。
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    // C-35: channelFlow 不接受 capacity 参数(其内部 channel 恒为 UNLIMITED,恰为所需语义)
    private fun streamChatResponses(request: ChatRequest): Flow<ChatStreamEvent> = channelFlow {
        val payload = buildResponsesRequestPayload(request, stream = true)
        val body = responsesHttpBody(payload, request.hasInlineImages())
        val url = baseUrl() + openAIConfig.responsesPath
        Logger.i("OpenAIProvider", "streamChatResponses: messages=${request.messages.size}")

        fun buildHttpRequest(): Request = Request.Builder()
            .url(url)
            // v1.0.18: 走免费模型 fallback(用户未填 key + SiliconFlow 白名单模型 → 用内置 key)
            .apply { resolveEffectiveApiKey(request.model.id).takeIf(String::isNotBlank)?.let { header("Authorization", "Bearer $it") } }
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .apply { requestHeadersFor(request.sessionId).forEach { (k, v) -> header(k, v) } }
            .post(generationBody(request, body))
            .build()

        var httpRequest = buildHttpRequest()
        val scope = this@channelFlow
        val requestStartAt = System.currentTimeMillis()
        var firstByteAt = 0L
        var firstDeltaAt = 0L

        val retryCount = AtomicInteger(0)
        val responseEventSource = if (request.singleAttempt || hasCustomGenerationTimeout) {
            EventSources.createFactory(generationClient(request, streaming = true))
        } else {
            sseFactory
        }
        val anyDeltaSent = AtomicBoolean(false)
        var refusalReceived = false
        var reasoningSent = false
        val imagesSent = mutableSetOf<String>()
        val textDeltas = ResponsesTextDeltas { delta ->
            anyDeltaSent.set(true)
            trySend(ChatStreamEvent.ContentDelta(delta))
        }
        fun emitImage(item: ResponsesOutputItem) {
            val image = item.image() ?: return
            if (imagesSent.add(item.id ?: image.imageBase64)) {
                anyDeltaSent.set(true)
                trySend(image)
            }
        }
        val functions = ResponsesFunctionCalls { delta ->
            anyDeltaSent.set(true)
            trySend(delta)
        }
        // v1.0.21: 防止 emitDoneWithStreamGuard 被双重执行
        val streamGuardDone = AtomicBoolean(false)
        val consumerClosed = AtomicBoolean(false)

        fun finishResponsesStream(terminal: ChatStreamEvent) {
            if (!streamGuardDone.compareAndSet(false, true)) return
            val finalEvent = if (request.abortSignal.aborted) {
                ChatStreamEvent.StreamInterrupted("用户已停止生成")
            } else {
                terminal
            }
            trySend(finalEvent)
            close()
        }

        fun emitDoneWithStreamGuard(finishReason: String) {
            val terminal = when {
                finishReason in setOf("refusal", "content_filter") && functions.hasCalls() ->
                    ChatStreamEvent.Error("服务拒绝完成这次回复")
                !functions.complete() -> invalidToolCompletion()
                else -> ChatStreamEvent.Done(finishReason)
            }
            finishResponsesStream(terminal)
        }

        val currentEventSource = AtomicReference<EventSource?>(null)
        val connectionGeneration = AtomicInteger(0)
        fun cancelCurrentEventSource() {
            connectionGeneration.incrementAndGet()
            currentEventSource.getAndSet(null)?.cancel()
        }
        fun installEventSource(eventSource: EventSource) {
            // newEventSource() starts its OkHttp Call before returning. If abort/collector
            // cancellation races that return, publish the source atomically and compensate by
            // cancelling it after publication when the request is already no longer active.
            val previous = currentEventSource.getAndSet(eventSource)
            if (previous != null && previous !== eventSource) previous.cancel()
            if (request.abortSignal.aborted || consumerClosed.get() || scope.isClosedForSend) {
                currentEventSource.compareAndSet(eventSource, null)
                eventSource.cancel()
            }
        }
        val abortListener = request.abortSignal.addAbortListener {
            // Cancel the active SSE connection immediately; all callbacks observe aborted
            // and therefore must not schedule fallback/reconnect work.
            cancelCurrentEventSource()
        }

        fun connect() {
            if (request.abortSignal.aborted || scope.isClosedForSend) {
                // A signal can already be aborted before collection starts. Close the producer
                // instead of entering awaitClose forever with no EventSource to trigger a callback.
                if (request.abortSignal.aborted) close()
                return
            }
            val myGeneration = connectionGeneration.incrementAndGet()
            val eventSource = responseEventSource.newChatEventSource(
                httpRequest,
                request,
                object : EventSourceListener() {
                    override fun onOpen(eventSource: EventSource, response: Response) {
                        if (myGeneration != connectionGeneration.get()) return
                        firstByteAt = System.currentTimeMillis()
                        if (response.isSuccessful) request.reportAcceptedModelRequest(config, ProviderType.OPENAI_RESPONSES, payload)
                        Logger.i("OpenAIProvider", "streamChatResponses TTFB: ${firstByteAt - requestStartAt}ms | url=${sanitizeUrl(url)}")
                        // v2.6.9 取证: 正常建流时的响应头基线。与 onFailure 的取证日志对比
                        // 就能看出失败时是不是 Content-Type 被网关摘掉(Invalid content-type: null)。
                        Logger.i(
                            "OpenAIProvider",
                            "[FORENSIC] streamChatResponses onOpen | url=${sanitizeUrl(url)} | " +
                                forensicResponseHead(response),
                        )
                        if (!response.isSuccessful) {
                            val code = response.code
                            if (mayRotateAfterRateLimit(request, response) && !anyDeltaSent.get() && retryCount.get() < MAX_RETRIES &&
                                !request.abortSignal.aborted && switchToNextKey()
                            ) {
                                Logger.i("OpenAIProvider", "streamChatResponses onOpen 429 限流,已切换 key,立即重试")
                                httpRequest = buildHttpRequest()
                                retryCount.incrementAndGet()
                                connectionGeneration.incrementAndGet()
                                eventSource.cancel()
                                scope.launch {
                                    if (!request.abortSignal.aborted && !scope.isClosedForSend) {
                                        connect()
                                    }
                                }
                                return
                            }
                            val errText = ProviderHttpSupport.readBodySafely(response)
                            val msg = parseErrorMessage(code, errText)
                            Logger.w("OpenAIProvider", "streamChatResponses onOpen HTTP $code")
                            if (!request.singleAttempt && (code == 401 || code == 403)) {
                                markKeyFailed(hardBlock = true)
                            }
                            trySend(
                                ChatStreamEvent.Error(
                                    msg,
                                    OpenAIHttpException(
                                        code,
                                        msg,
                                        ProviderError.parseRetryAfter(response.header("Retry-After")),
                                    ),
                                ),
                            )
                            close()
                            return
                        }
                    }

                    override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                        if (myGeneration != connectionGeneration.get()) return
                        if (request.abortSignal.aborted || streamGuardDone.get()) return
                        if (data == "[DONE]") {
                            finishResponsesStream(missingStreamTerminal())
                            return
                        }

                        var parseError: Throwable? = null
                        val event = resultOf {
                            AppJson.decodeFromString<ResponsesStreamEvent>(data)
                        }.onError { _, throwable -> parseError = throwable }.getOrNull()
                        if (event == null) {
                            val error = malformedStreamFrameError("OpenAI Responses", data, parseError)
                            Logger.w("OpenAIProvider", error.message)
                            finishResponsesStream(error)
                            return
                        }

                        if (firstDeltaAt == 0L && (event.delta != null || event.text != null)) {
                            firstDeltaAt = System.currentTimeMillis()
                            Logger.i(
                                "OpenAIProvider",
                                "streamChatResponses first delta: ${firstDeltaAt - requestStartAt}ms " +
                                    "(TTFB=${firstByteAt - requestStartAt}ms) | url=${sanitizeUrl(url)}",
                            )
                        }

                        when (event.type) {
                            "response.output_text.delta", "response.refusal.delta" -> {
                                if (event.type == "response.refusal.delta") refusalReceived = true
                                textDeltas.delta(event.output_index, event.content_index, event.delta)
                            }
                            "response.output_text.done", "response.refusal.done" -> {
                                if (event.type == "response.refusal.done") refusalReceived = true
                                textDeltas.finishPart(event.output_index, event.content_index, event.refusal ?: event.text)
                            }
                            "response.reasoning_summary_text.delta" -> {
                                event.delta?.takeIf { it.isNotEmpty() }?.let {
                                    anyDeltaSent.set(true)
                                    reasoningSent = true
                                    trySend(ChatStreamEvent.ReasoningDelta(it, isPublicSummary = true))
                                }
                            }
                            "response.function_call_arguments.delta" -> {
                                functions.arguments(event.item_id, event.delta, finished = false)
                            }
                            "response.function_call_arguments.done" -> {
                                functions.arguments(event.item_id, event.arguments, finished = true)
                            }
                            "response.output_item.added", "response.output_item.done" -> {
                                val raw = event.item as? JsonObject ?: return
                                val itemType = raw["type"]
                                val finished = event.type == "response.output_item.done"
                                if (itemType != JsonPrimitive("function_call") && (
                                        !finished ||
                                            itemType !in setOf(JsonPrimitive("image_generation_call"), JsonPrimitive("message"))
                                        )
                                ) {
                                    return
                                }
                                val item = runCatching {
                                    AppJson.decodeFromJsonElement(ResponsesOutputItem.serializer(), raw)
                                }.getOrElse {
                                    finishResponsesStream(malformedStreamFrameError("OpenAI Responses", data, it))
                                    return
                                }
                                functions.item(item, finished)
                                if (finished) emitImage(item)
                                if (finished && item.type == "message") {
                                    item.content.orEmpty().forEachIndexed { index, block ->
                                        if (block.type == "refusal") refusalReceived = true
                                        textDeltas.finishPart(event.output_index, index, block.visibleText())
                                    }
                                }
                            }
                            "response.failed", "response.cancelled", "error" -> {
                                val terminal = if (event.type == "response.cancelled") {
                                    ChatStreamEvent.StreamInterrupted("回复已取消")
                                } else {
                                    openAIStreamError(event.error ?: event.response?.error, event.code)
                                }
                                finishResponsesStream(terminal)
                            }
                            "response.completed", "response.incomplete" -> {
                                val response = event.response
                                val incomplete = event.type == "response.incomplete"
                                val expectedStatus = if (incomplete) "incomplete" else "completed"
                                if (response?.error != null) {
                                    finishResponsesStream(openAIStreamError(response.error))
                                    return
                                }
                                // Final snapshots may include executable calls, so validate the envelope first.
                                if (response == null || response.status != expectedStatus) {
                                    finishResponsesStream(malformedStreamFrameError("OpenAI Responses", data, null))
                                    return
                                }
                                if (!incomplete) {
                                    response.output.forEach {
                                        functions.item(it, finished = true)
                                        emitImage(it)
                                    }
                                }
                                val finishReason = when {
                                    incomplete -> response.incompleteDetails?.reason ?: "incomplete"
                                    refusalReceived || response.hasRefusal() -> "refusal"
                                    else -> expectedStatus
                                }
                                // A5: 最终 response 携带 usage(实测值) — 在 Done 前发出,
                                // 消费方(StreamRunState)累积最后非 null 一次
                                response.usage?.let { usage ->
                                    trySend(ChatStreamEvent.UsageDelta(usage.toUsageTokens()))
                                }
                                // B5-03: 从最终 output 提取 reasoning 签名/encrypted_content 供落库回放
                                val reasoningItem = response.output.firstOrNull { it.type == "reasoning" }
                                if (reasoningItem != null &&
                                    (!reasoningItem.id.isNullOrBlank() || !reasoningItem.encryptedContent.isNullOrBlank())
                                ) {
                                    trySend(
                                        ChatStreamEvent.ReasoningDelta(
                                            "",
                                            signature = reasoningItem.id,
                                            encryptedContent = reasoningItem.encryptedContent,
                                            origin = config.reasoningReplayIdentity(request.model.id, ProviderType.OPENAI_RESPONSES),
                                        ),
                                    )
                                }
                                if (!reasoningSent) {
                                    extractResponsesReasoning(response).takeIf { it.isNotBlank() }?.let {
                                        trySend(ChatStreamEvent.ReasoningDelta(it, isPublicSummary = true, isSnapshot = true))
                                    }
                                }
                                textDeltas.finishResponse(responsesOutputText(response))
                                if (request.nativeWebSearch) {
                                    val urls = response.output
                                        .flatMap { it.content.orEmpty() }
                                        .flatMap { it.annotations }
                                        .mapNotNull { it.url }
                                        .filter { it.startsWith("https://") || it.startsWith("http://") }
                                        .distinct()
                                    if (urls.isNotEmpty()) trySend(ChatStreamEvent.CitationDelta(urls))
                                }
                                if (incomplete && finishReason !in setOf("max_output_tokens", "content_filter")) {
                                    finishResponsesStream(ChatStreamEvent.StreamInterrupted("响应不完整"))
                                } else {
                                    emitDoneWithStreamGuard(finishReason)
                                }
                            }
                        }
                    }

                    override fun onClosed(eventSource: EventSource) {
                        if (myGeneration != connectionGeneration.get()) {
                            if (request.abortSignal.aborted) {
                                scope.trySend(ChatStreamEvent.StreamInterrupted("用户已停止生成"))
                                close()
                            } else if (consumerClosed.get() || scope.isClosedForSend) {
                                close()
                            }
                            return
                        }
                        finishResponsesStream(missingStreamTerminal())
                    }

                    override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                        if (myGeneration != connectionGeneration.get()) {
                            if (request.abortSignal.aborted) {
                                scope.trySend(ChatStreamEvent.StreamInterrupted("用户已停止生成", t))
                                close()
                            } else if (consumerClosed.get() || scope.isClosedForSend) {
                                close()
                            }
                            return
                        }
                        if (streamGuardDone.get() || consumerClosed.get() || scope.isClosedForSend) {
                            Logger.d("OpenAIProvider", "streamChatResponses onFailure: 流已完成或消费者已关闭,忽略收尾回调")
                            close()
                            return
                        }
                        if (request.abortSignal.aborted) {
                            Logger.d("OpenAIProvider", "streamChatResponses aborted by user")
                            trySend(ChatStreamEvent.StreamInterrupted("用户已停止生成", t))
                            close()
                            return
                        }
                        val code = response?.code ?: -1
                        val rotateLimitedKey = mayRotateAfterRateLimit(request, response) &&
                            !anyDeltaSent.get() && retryCount.get() < MAX_RETRIES && switchToNextKey()
                        // The caller owns the cooldown when no alternate credential is available.
                        if (!request.singleAttempt && shouldRetryResponsesFailure(
                                code = response?.code,
                                anyDeltaSent = anyDeltaSent.get(),
                                retryCount = retryCount.get(),
                                maxRetries = MAX_RETRIES,
                                aborted = request.abortSignal.aborted,
                            ) && (code != 429 || rotateLimitedKey)
                        ) {
                            val attempt = retryCount.incrementAndGet()
                            val backoffMs = if (rotateLimitedKey) {
                                0L
                            } else {
                                RETRY_BASE_DELAY_MS * (1 shl (attempt - 1)) + Random.nextLong(0, 200)
                            }
                            // R-AI-03: 重试前清掉连接池中的半开/空闲连接
                            ProviderHttpSupport.evictIdleConnections()
                            Logger.w(
                                "OpenAIProvider",
                                "streamChatResponses onFailure, retry $attempt/$MAX_RETRIES after ${backoffMs}ms: httpCode=$code",
                            )
                            connectionGeneration.incrementAndGet()
                            scope.launch {
                                delay(backoffMs)
                                if (!request.abortSignal.aborted && !scope.isClosedForSend) {
                                    connect()
                                }
                            }
                            return
                        }
                        val msg = response?.let {
                            if (it.code in 200..299) {
                                // 2xx 也可能是网关/中转站的 HTML 拦截页：先判 HTML 再退回原始异常，
                                // 否则用户只看到 okhttp-sse 的 "Invalid content-type: text/html"。
                                val body = runCatching { ProviderHttpSupport.readBodySafely(it) }.getOrNull().orEmpty()
                                explainSseHtmlFailure(it.header("Content-Type").orEmpty(), body, t?.message)
                                    ?: t?.message?.takeIf { m -> m.isNotBlank() }
                                    ?: ErrorCode.STREAM_INTERRUPTED.toMessage()
                            } else {
                                val bodyText = ProviderHttpSupport.readBodySafely(it)
                                parseErrorMessage(it.code, bodyText)
                            }
                        } ?: (t?.message ?: ErrorCode.NETWORK_ERROR.toMessage())
                        Logger.w("OpenAIProvider", "streamChatResponses failure: httpCode=$code cause=${t?.javaClass?.simpleName}")
                        // v1.0.15: 已收到部分内容时发 StreamInterrupted,让 UI 保留已收内容并提示网络中断(可自动重连)
                        val failure = if (code >= 400) {
                            OpenAIHttpException(
                                code,
                                msg,
                                ProviderError.parseRetryAfter(response?.header("Retry-After")),
                            )
                        } else {
                            t
                        }
                        if (anyDeltaSent.get()) {
                            trySend(ChatStreamEvent.StreamInterrupted(msg, failure))
                        } else {
                            trySend(ChatStreamEvent.Error(msg, failure))
                        }
                        close()
                    }
                },
            )
            installEventSource(eventSource)
        }

        connect()

        awaitClose {
            abortListener.close()
            // 只释放 HTTP 资源,不要把正常收尾标记成用户主动取消。
            consumerClosed.set(true)
            cancelCurrentEventSource()
        }
        // C-35: 内部 channel 已改为 channelFlow(capacity = UNLIMITED),trySend 不再因容量满丢片。
        //   下游 `.buffer(Channel.UNLIMITED)` 仅作用于生产者到收集者之间的下一级转发生效,
        //   无法修复 callbackFlow 内部 64 容量丢片问题(已由上方 channelFlow 显式容量根治)。
    }.flowOn(Dispatchers.IO).buffer(Channel.UNLIMITED)

    /**
     * v1.0.7: Responses API 非流式实现。
     *
     * 解析 output[] 数组,提取:
     *  - type="message" 的 content[].text(可见正文)
     *  - type="reasoning" 的 summary(推理内容,存入 reasoningContent)
     *  - type="function_call" 的 call_id/name/arguments(工具调用)
     */
    private suspend fun completeTextResponses(request: ChatRequest, keySwitchDepth: Int = 0): ChatCompletion = withContext(Dispatchers.IO) {
        // v2.6.1: Codex 后端强制 stream=true,非流式会被 400;故改走流式聚合。
        if (isCodexBackend()) return@withContext completeTextResponsesViaStream(request)
        val payload = buildResponsesRequestPayload(request, stream = false)
        val body = responsesHttpBody(payload, request.hasInlineImages())
        val url = baseUrl() + openAIConfig.responsesPath
        Logger.i("OpenAIProvider", "completeTextResponses: messages=${request.messages.size}")
        val httpRequest = Request.Builder()
            .url(url)
            // v1.0.18: 走免费模型 fallback(用户未填 key + SiliconFlow 白名单模型 → 用内置 key)
            .apply { resolveEffectiveApiKey(request.model.id).takeIf(String::isNotBlank)?.let { header("Authorization", "Bearer $it") } }
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .apply { requestHeadersFor(request.sessionId).forEach { (k, v) -> header(k, v) } }
            .post(generationBody(request, body))
            .build()

        val call = generationClient(request).newCall(httpRequest)
        val abortListener = request.abortSignal.addAbortListener { call.cancel() }
        try {
            val response = call.execute()
            response.use { resp ->
                if (resp.isSuccessful) request.reportAcceptedModelRequest(config, ProviderType.OPENAI_RESPONSES, payload)
                if (!resp.isSuccessful) {
                    val code = resp.code
                    if (rotateCompletionKey(request, resp, keySwitchDepth)) {
                        Logger.i("OpenAIProvider", "completeTextResponses 429 限流,已切换 key,重试 ($keySwitchDepth/$MAX_KEY_SWITCHES)")
                        return@withContext completeTextResponses(request, keySwitchDepth + 1)
                    }
                    if (!request.singleAttempt && (code == 401 || code == 403)) {
                        markKeyFailed(hardBlock = true)
                    }
                    val errText = ProviderHttpSupport.readBodySafely(resp)
                    val msg = parseErrorMessage(code, errText)
                    Logger.w("OpenAIProvider", "completeTextResponses HTTP $code")
                    throw OpenAIHttpException(code, msg, ProviderError.parseRetryAfter(response.header("Retry-After")))
                }
                val raw = resp.body?.string()
                    ?: throw ErrorCode.INVALID_RESPONSE.toProviderException("empty_body", resp.code)
                val parsed = AppJson.decodeFromString<ResponsesResult>(raw)
                if (parsed.error != null || parsed.status in setOf("failed", "cancelled", "queued", "in_progress")) {
                    throw checkNotNull(openAIStreamError(parsed.error).throwable)
                }
                val text = responsesOutputText(parsed)
                val reasoningContent = extractResponsesReasoning(parsed)
                val finishReason = parsed.incompleteDetails?.reason ?: when {
                    parsed.hasRefusal() -> "refusal"
                    else -> parsed.status
                }
                val incomplete = parsed.status == "incomplete"
                val toolCalls = extractResponsesToolCalls(parsed).takeUnless { incomplete || finishReason == "refusal" }
                val images = if (incomplete) emptyList() else parsed.output.mapNotNull { it.image() }
                val reasoningItem = parsed.output.firstOrNull { it.type == "reasoning" }
                if (parsed.status == null && text.isBlank() && parsed.output.isEmpty()) {
                    throw ErrorCode.INVALID_RESPONSE.toProviderException("empty_output")
                }
                if (incomplete && finishReason !in setOf("max_output_tokens", "content_filter")) {
                    throw ErrorCode.INVALID_RESPONSE.toProviderException("incomplete_output")
                }
                if (!incomplete && finishReason != "refusal" &&
                    toolCalls.orEmpty().size != parsed.output.count { it.type == "function_call" }
                ) {
                    throw ErrorCode.INVALID_RESPONSE.toProviderException("incomplete_tool_call")
                }
                Logger.d(
                    "OpenAIProvider",
                    "completeTextResponses OK: text=${text.length} chars, " +
                        "reasoning=${reasoningContent.length} chars, toolCalls=${toolCalls?.size ?: 0}",
                )
                ChatCompletion(
                    text = text,
                    // Responses API 的 incomplete 只是外层状态，具体截断原因在 details 中。
                    finishReason = finishReason,
                    images = images,
                    toolCalls = toolCalls,
                    reasoningContent = reasoningContent.takeIf { it.isNotBlank() },
                    isReasoningPublicSummary = true,
                    thinkingSignature = reasoningItem?.id,
                    thinkingEncryptedContent = reasoningItem?.encryptedContent,
                    reasoningOrigin = config.reasoningReplayIdentity(request.model.id, ProviderType.OPENAI_RESPONSES),
                    usageTokens = parsed.usage?.toUsageTokens(),
                    citationUrls = parsed.output.orEmpty()
                        .flatMap { it.content.orEmpty() }
                        .flatMap { it.annotations }
                        .mapNotNull { it.url }
                        .filter { it.startsWith("https://") || it.startsWith("http://") }
                        .distinct(),
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            call.cancel()
            throw e
        } catch (t: Throwable) {
            if (request.abortSignal.aborted) {
                Logger.d("OpenAIProvider", "completeTextResponses aborted by user")
            } else if (t is OpenAIHttpException) {
                // 已记录的 HTTP 错误
            } else {
                Logger.w("OpenAIProvider", "completeTextResponses failure: cause=${t.javaClass.simpleName}")
            }
            throw t
        } finally {
            abortListener.close()
            if (request.abortSignal.aborted) call.cancel()
        }
    }

    /**
     * v2.6.1: Codex 后端的非流式等价实现 —— 强制走流式后按事件聚合。
     *
     * Codex 后端拒绝 stream=false,故 completeText 场景改为消费 [streamChatResponses]
     * 并用 [io.zer0.ai.core.ChatEventReducer] 聚合,得到与普通非流式一致的 [ChatCompletion]。
     */
    private suspend fun completeTextResponsesViaStream(request: ChatRequest): ChatCompletion {
        val reducer = io.zer0.ai.core.ChatEventReducer()
        val images = mutableListOf<ChatStreamEvent.ImageDelta>()
        var completed = false
        var receivedOutput = false
        val stream = streamChatResponses(request)
        val timeout = config.requestPolicy.normalized().timeoutSeconds
        val boundedStream = if (timeout == null) stream else {
            stream.withIdleWatchdog(timeout * 1_000L, reportEarlyTimeoutAsError = true)
        }
        boundedStream.collect { event ->
            when (event) {
                is ChatStreamEvent.Error -> {
                    val failure = event.throwable
                    val error = (failure as? ProviderException)?.providerError
                        ?: if (failure == null) ProviderError.Unknown(displayMessage = event.message) else ProviderError.from(failure)
                    if (receivedOutput) throw ProviderPartialResponseException(error)
                    throw ProviderException(error)
                }
                is ChatStreamEvent.StreamInterrupted ->
                    throw ProviderPartialResponseException(ProviderError.Network(event.message, event.throwable))
                is ChatStreamEvent.Done -> completed = true
                is ChatStreamEvent.ImageDelta -> {
                    receivedOutput = true
                    images.add(event)
                }
                is ChatStreamEvent.ContentDelta,
                is ChatStreamEvent.ReasoningDelta,
                is ChatStreamEvent.ToolCallDelta,
                is ChatStreamEvent.CitationDelta,
                is ChatStreamEvent.FallbackNotice,
                -> receivedOutput = true
                is ChatStreamEvent.UsageDelta -> Unit
            }
            reducer.reduce(event)
        }
        if (!completed) {
            val failure = ErrorCode.STREAM_INTERRUPTED.toProviderException()
            if (receivedOutput) throw ProviderPartialResponseException(failure.providerError)
            throw failure
        }
        val result = reducer.toResult()
        return ChatCompletion(
            text = result.text,
            finishReason = result.finishReason,
            toolCalls = result.toolCalls.takeIf { it.isNotEmpty() },
            reasoningContent = result.reasoning,
            isReasoningPublicSummary = true,
            usageTokens = result.usage,
            thinkingSignature = result.thinkingSignature,
            thinkingEncryptedContent = result.thinkingEncryptedContent,
            reasoningOrigin = result.reasoningOrigin,
            citationUrls = result.citationUrls,
            images = images,
        )
    }

    /**
     * v1.0.7: 构造 Responses API 请求体。
     *
     * 转换规则:
     *  - SYSTEM 消息提取到 instructions 顶层字段(不入 input 数组)
     *  - USER/ASSISTANT/TOOL 消息转为 input 数组项
     *  - ASSISTANT 消息的 toolCalls 转为 function_call 项(顶层 sibling,不在 message 内)
     *  - TOOL 消息转为 function_call_output 项(用 toolCallId 作为 call_id)
     *  - 多模态 content 用 ResponsesInputItem.content(JsonElement)承载
     *
     * 推理配置:
     *  - reasoningLevel != OFF/AUTO 时,构造 reasoning: {effort} 字段
     *  - Responses API 没有通用的“关闭推理” effort 值;OFF 时省略 reasoning,
     *    让上游按其协议默认行为处理,避免把 OFF 错映射成仍会触发推理的 minimal
     *  - Codex 协议(responsesPath=/codex/responses)强制 store=false
     *
     * B5-03: REASONING_ITEMS 回放(encrypted_content 载体)。
     *  OpenAI Responses API 要求 reasoning item 携带 encrypted_content 才能跨轮完整回放
     *  思考链(服务端用加密负载校验思考链完整性),仅有 summary 文本不够。完整数据流:
     *   1. 解析侧:streamChatResponses(response.completed)/ completeTextResponses 从
     *      output[type=reasoning] 取 encrypted_content + id,经 ReasoningDelta 落库到
     *      UIMessage.thinkingEncryptedContent / thinkingSignature。
     *      注意:服务端仅在请求带 `include=["reasoning.encrypted_content"]` 时才返回该字段,
     *      故下方 payload 恒带此 include;否则 encrypted_content 为 null,本条回放不会触发。
     *   2. 请求侧:此处遍历 normalizedMessages,ASSISTANT 消息 thinkingEncryptedContent
     *      非空时,在该 message item 之前插入 type="reasoning" 的 input item
     *      (id + encrypted_content + 空 summary——summary 在 input 规范中为必填数组)。
     *  字段为空时(旧数据/非 reasoning 端点/未开启 thinking)完全保持现状,不插入该 item。
     */
    /**
     * v2.x（日志排障）: Responses API 组装时对一条消息的处置判定。
     *
     * 背景: Responses API 拒绝 content 为空的消息（HTTP 400 `Message content cannot be empty`）。
     * 空 assistant 消息（常见于工具轮或上次失败残留）一旦进入历史，会让之后**每一轮**都 400。
     */
    internal fun classifyResponsesMessage(msg: UIMessage): ResponsesMessageDisposition {
        if (!msg.content.isBlank()) return ResponsesMessageDisposition.KEEP
        val hasToolCalls = msg.role == MessageRole.ASSISTANT && !msg.toolCalls.isNullOrEmpty()
        val hasMedia = msg.imageBase64List.isNotEmpty() || msg.imageUrls.isNotEmpty()
        val hasToolOutput = !msg.toolCallId.isNullOrBlank()
        return when {
            // 带 toolCalls 的空 assistant: 保留消息（转 function_call），但不产生空 message item
            hasToolCalls -> ResponsesMessageDisposition.SKIP_MESSAGE_ITEM
            // 带图片的空消息: 内容靠 input_image 承载，保留
            hasMedia -> ResponsesMessageDisposition.KEEP
            // 工具结果消息（function_call_output）: 内容靠 call_id 承载，保留
            hasToolOutput -> ResponsesMessageDisposition.KEEP
            // 真正无内容的纯空消息: 整体跳过
            else -> ResponsesMessageDisposition.SKIP
        }
    }

    internal fun buildResponsesRequestPayload(request: ChatRequest, stream: Boolean): JsonObject {
        val effectiveModel = effectiveModelId(request.model.id)
        val normalizedMessages = ProviderPayloadNormalizer.normalizeMessages(
            request.messages,
            request.model,
            config.reasoningReplayIdentity(request.model.id, ProviderType.OPENAI_RESPONSES),
        )
        // v1.0.7: compat 派生(Responses API 路径,用于 ProviderPromptPatches 判定)
        val compat: ProviderCompat = config.resolvedCompat(request.model.id)
        // v1.0.7: UTILITY 模式强制关思考
        val effectiveReasoningLevel = if (request.mode == ChatRequestMode.UTILITY) {
            io.zer0.ai.core.ReasoningLevel.OFF
        } else {
            request.reasoningLevel
        }

        // 提取 system → instructions;其余消息转 input 项
        val instructionsBuilder = StringBuilder()
        val inputItems = mutableListOf<ResponsesInputItem>()
        for (msg in normalizedMessages) {
            if (msg.role == MessageRole.SYSTEM) {
                // SYSTEM 消息合并到 instructions(多条用换行分隔)
                if (instructionsBuilder.isNotEmpty()) instructionsBuilder.append("\n\n")
                instructionsBuilder.append(msg.content)
            } else {
                // v2.x（日志排障）: 空 content 消息不能进 Responses 的 message item ——
                // API 会直接 400 `Message content cannot be empty`。这类空 assistant 消息
                // 常由工具轮（content 为空、只有 toolCalls）或上一次失败残留产生，
                // 一旦进入历史会让之后**每一轮**都 400（自我复现的死循环），必须在组装阶段处理。
                //
                // 处理规则见 [classifyResponsesMessage]（v2.x 日志排障）:
                //  - 带 toolCalls 的空 assistant: 仍要保留（下面转 function_call），
                //    但不能为它再构造 content 为空的 message item —— 故只跳过 message item。
                //  - 完全无内容的纯空消息: 整体跳过。

                val hasToolCalls = msg.role == MessageRole.ASSISTANT && !msg.toolCalls.isNullOrEmpty()
                val wireMessage = if (msg.role == MessageRole.USER && request.model.supportsVisionInput()) {
                    msg.copy(imageBase64List = msg.imageBase64List.filter(String::isNotBlank), imageUrls = emptyList())
                } else {
                    msg.copy(imageBase64List = emptyList(), imageUrls = emptyList())
                }
                val disposition = classifyResponsesMessage(wireMessage)
                if (disposition == ResponsesMessageDisposition.SKIP) {
                    Logger.w(
                        "OpenAIProvider",
                        "buildResponsesRequestPayload: 跳过纯空消息(Responses 不接受空 content) | role=${msg.role}",
                    )
                    continue
                }
                val skipMessageItem = disposition == ResponsesMessageDisposition.SKIP_MESSAGE_ITEM
                // B5-03: OpenAI Responses 多轮 thinking 回放 — 在 assistant 消息前插入 reasoning item
                if (openAIConfig.includeHistoryReasoning && msg.role == MessageRole.ASSISTANT && !msg.thinkingEncryptedContent.isNullOrBlank()) {
                    inputItems.add(
                        ResponsesInputItem(
                            type = "reasoning",
                            id = msg.thinkingSignature,
                            encrypted_content = msg.thinkingEncryptedContent,
                            // input 规范的 reasoning item 要求 summary 为必填数组;
                            // 原始结构化摘要未单独持久化,按官方回放示例回填空数组。
                            summary = buildJsonArray { },
                        ),
                    )
                }
                if (!skipMessageItem) {
                    inputItems.add(wireMessage.toResponsesInputItem(request.model))
                }
                // ASSISTANT 消息的 toolCalls 转为 function_call 顶层 sibling
                if (msg.role == MessageRole.ASSISTANT && !msg.toolCalls.isNullOrEmpty()) {
                    msg.toolCalls.forEach { tc ->
                        inputItems.add(
                            ResponsesInputItem(
                                type = "function_call",
                                call_id = tc.id,
                                name = tc.name,
                                arguments = tc.arguments,
                            ),
                        )
                    }
                }
            }
        }

        // v1.0.7: Provider Prompt Patches — 追加到 instructions 末尾
        //  (Responses API 的 system prompt 走顶层 instructions 字段,不进 input 数组)
        //  UTILITY 模式下 effectiveReasoningLevel=OFF,ProviderPromptPatches 内部会跳过注入
        val promptPatches = ProviderPromptPatches.getProviderPromptPatches(
            model = request.model,
            baseUrl = baseUrl(),
            thinkingFormat = compat.thinkingFormat,
            reasoningLevel = effectiveReasoningLevel,
        )
        for (patch in promptPatches) {
            if (instructionsBuilder.isNotEmpty()) instructionsBuilder.append("\n\n")
            instructionsBuilder.append(patch)
        }

        val instructions = instructionsBuilder.toString().takeIf { it.isNotBlank() }

        // 推理配置:
        // Responses API 没有跨 Provider 通用的 OFF/disabled effort 值。
        // OFF 时省略 reasoning 配置,避免把“关闭深度思考”错误映射成 minimal
        // (minimal 仍可能启用推理);具体上游是否支持显式关闭由上游协议决定。
        val effort = when (effectiveReasoningLevel) {
            io.zer0.ai.core.ReasoningLevel.AUTO -> null
            io.zer0.ai.core.ReasoningLevel.OFF -> null
            else -> effectiveReasoningLevel.effort
        }
        val reasoningSupport = request.model.effectiveCapability(io.zer0.ai.core.ModelEditField.REASONING)
        val reasoning = if (reasoningSupport == io.zer0.ai.registry.CapabilitySupport.UNSUPPORTED) {
            null
        } else {
            effort?.let { ResponsesReasoningConfig(effort = it) }
        }

        // v2.6.1: Codex 协议强制 store=false。
        // 判定改为 baseUrl + responsesPath 双条件 —— Codex 预设把 codex 段放在 baseUrl
        // (https://chatgpt.com/backend-api/codex),responsesPath 仍是默认 /responses;
        // 旧实现只看 responsesPath 会漏判,请求不带 store 字段,上游回 400
        // "Store must be set to false"(真实用户实测)。
        val isCodex = isCodexBackend()
        val store = if (isCodex) false else null
        // A custom model is sent verbatim. Only the selected model goes through prefix stripping.
        val overrideModel = (customBody["model"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }
        val isGpt62Sol = (overrideModel?.content ?: effectiveModel).equals("gpt-6.2-sol", ignoreCase = true)

        val functionTools = request.tools.takeIf { request.model.allowsToolCalling(compat.supportsToolCalling) }
            ?.mapNotNull { it.toOpenAISafely() }
            ?.distinctBy { it.function.name }
        val responseTools = buildList {
            if (request.nativeWebSearch) add(ResponsesTool(type = "web_search_preview"))
            functionTools.orEmpty().forEach { tool ->
                add(
                    ResponsesTool(
                        type = "function",
                        name = tool.function.name,
                        description = tool.function.description,
                        parameters = tool.function.parameters,
                    ),
                )
            }
        }.takeIf { it.isNotEmpty() }
        val payload = ResponsesRequest(
            model = effectiveModel,
            input = inputItems,
            instructions = instructions,
            stream = stream,
            max_output_tokens = request.maxTokens?.takeIf { it > 0 },
            // Codex and GPT-6.2 Sol reject the temperature parameter in Responses.
            temperature = request.temperature.takeUnless { isCodex || isGpt62Sol },
            tools = responseTools,
            tool_choice = request.toolChoice?.takeIf { !functionTools.isNullOrEmpty() },
            reasoning = reasoning,
            store = store,
            // B5-03: 请求 encrypted_content,否则 reasoning item 无回放载体
            include = listOf("reasoning.encrypted_content"),
        )
        val json = AppJson.encodeToJsonElement(ResponsesRequest.serializer(), payload).jsonObject
        val enforceResponseMode = !config.requestPolicy.streamReplies
        if (customBody.isEmpty() && !enforceResponseMode) return json
        val fields = json.toMutableMap()
        fields.putAll(customBody)
        if (isGpt62Sol) fields.remove("temperature")
        if (enforceResponseMode) {
            fields["stream"] = JsonPrimitive(stream)
            if (!stream) fields.remove("stream_options")
        }
        return JsonObject(fields)
    }

    private fun ChatRequest.hasInlineImages(): Boolean = messages.any { it.imageBase64List.isNotEmpty() }

    /**
     * v1.0.7: UIMessage → ResponsesInputItem。
     *
     * Responses API 的 input 项与 Chat Completions 的 messages 项结构不同:
     *  - type="message"(普通消息),role + content
     *  - type="function_call"(assistant 工具调用,由 buildResponsesRequestPayload 单独构造)
     *  - type="function_call_output"(tool 消息回填,call_id + output)
     *
     * content 字段:
     *  - 纯文本:string(直接传 JsonPrimitive)
     *  - 多模态:JsonArray([{type:"input_text", text}, {type:"input_image", image_url}])
     *    (注意:Responses API 用 input_text / input_image,而非 Chat Completions 的 text / image_url)
     */
    private fun UIMessage.toResponsesInputItem(model: Model): ResponsesInputItem {
        // TOOL 消息转 function_call_output(回填工具结果)
        // v2.6.7 修复: 工具结果的字段名是 `output` 而非 `content`。
        // 旧实现用 content，服务端 schema 报 422 `input: missing field 'output'`，
        // 表现为「工具一执行完、回传结果那一轮必然失败」。
        if (role == MessageRole.TOOL) {
            return ResponsesInputItem(
                type = "function_call_output",
                call_id = toolCallId,
                output = JsonPrimitive(content),
            )
        }

        val roleStr = when (role) {
            MessageRole.USER -> "user"
            MessageRole.ASSISTANT -> "assistant"
            MessageRole.SYSTEM -> "system"
            MessageRole.TOOL -> "user" // 兜底(理论上不会到这里)
        }

        val images = if (role == MessageRole.USER && model.supportsVisionInput()) {
            imageBase64List.filter(String::isNotBlank)
        } else {
            emptyList()
        }
        val contentElement = if (images.isEmpty()) {
            JsonPrimitive(content)
        } else {
            buildJsonArray {
                if (content.isNotBlank()) add(buildJsonObject {
                    put("type", "input_text")
                    put("text", content)
                })
                images.forEach { b64 ->
                    val mimeType = inferMimeType(b64)
                    add(buildJsonObject {
                        put("type", "input_image")
                        put("image_url", "data:$mimeType;base64,$b64")
                        put("detail", "auto")
                    })
                }
            }
        }

        return ResponsesInputItem(
            type = "message",
            role = roleStr,
            content = contentElement,
        )
    }

    /**
     * v1.0.7: 从 ResponsesResult 提取可见正文。
     *
     * Only the reasoning channel receives summary text.
     */
    private fun extractResponsesReasoning(result: ResponsesResult): String {
        return result.output
            .filter { it.type == "reasoning" }
            .flatMap { it.summary?.let { s -> parseSummaryTexts(s) } ?: emptyList() }
            .filter { it.isNotBlank() }
            .joinToString("\n")
    }

    /** v1.0.7: 解析 reasoning item 的 summary 字段(JsonElement,可能是数组或字符串)。 */
    private fun parseSummaryTexts(summary: JsonElement): List<String> {
        return when (summary) {
            is kotlinx.serialization.json.JsonPrimitive -> listOf(summary.content)
            is kotlinx.serialization.json.JsonArray -> summary.mapNotNull { el ->
                (el as? kotlinx.serialization.json.JsonObject)
                    ?.get("text")?.let { (it as? JsonPrimitive)?.content }
            }
            else -> emptyList()
        }
    }

    /**
     * v1.0.7: 从 ResponsesResult 提取工具调用。
     *
     * output[] 中 type="function_call" 的项含 call_id / name / arguments。
     */
    private fun extractResponsesToolCalls(result: ResponsesResult): List<ToolCall>? {
        val calls = result.output
            .filter { it.type == "function_call" }
            .mapNotNull { item ->
                val callId = item.callId?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val name = item.name?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val arguments = item.arguments?.takeIf(::isToolArgumentObject) ?: return@mapNotNull null
                ToolCall(id = callId, name = name, arguments = arguments)
            }
        return calls.takeIf { it.isNotEmpty() }
    }

    private companion object {
        // L-OAI12: 移除 charset=utf-8(OpenAI / 中转普遍按 UTF-8 处理 application/json,
        //   且 OkHttp 对 application/json 默认即按 UTF-8 解码;显式 charset 在某些中转下
        //   反而被严格校验导致 415)。
        val JSON_MEDIA_TYPE = "application/json".toMediaType()

        // M-OAI3: 流式重连参数
        const val MAX_RETRIES = 3
        const val RETRY_BASE_DELAY_MS = 1000L
        private const val STREAM_TAIL_GRACE_MS = 1_200L
        val endpointFallbackNotice = ChatStreamEvent.FallbackNotice("当前请求方式不可用，已切换")

        // completeText 429 切换 key 最大次数,防止无限递归
        const val MAX_KEY_SWITCHES = 3

        /**
         * v2.6.1: Codex 后端 /codex/models 必填的 client_version。
         *
         * 服务端会校验该值:缺失或过低会返回空模型列表(不报错),
         * 导致测试连接与拉取模型双双失败。版本随官方客户端演进,官方提升门槛后再跟进。
         */
        const val CODEX_CLIENT_VERSION = "1.0.0"

        /** v2.6.1: Codex 请求的 User-Agent(标识调用方家族,不冒充官方 CLI)。 */
        const val CODEX_USER_AGENT = "muse/1.0 (Android; OpenAI Codex)"
    }
}

/**
 * L-OAI11: OpenAI HTTP 错误异常,携带状态码,替代字符串前缀判断。
 *
 * v1.0.27 Phase 5-A: 改为继承 [ProviderException],让消费端可通过
 * `(throwable as? ProviderException)?.providerError` 拿到类型化错误。
 */
/**
 * 2xx 之后 SSE 仍然失败时，把「上游返回了一页 HTML」翻译成用户能行动的原因。
 *
 * okhttp-sse 在 2xx + 非 event-stream 时只抛 `Invalid content-type: text/html; charset=utf-8`：
 * 用户既不知道这是网关拦截页，也不知道该改 Base URL 还是关掉 Responses 开关。
 * 只有确认是 HTML 才返回提示，其它 2xx 失败仍保留原始异常信息。
 */
internal fun explainSseHtmlFailure(contentType: String, body: String, throwableMessage: String?): String? {
    val looksHtml = contentType.contains("text/html", ignoreCase = true) ||
        throwableMessage.orEmpty().contains("Invalid content-type", ignoreCase = true)
    if (!looksHtml) return null
    val hint = openAiHtmlEndpointHint(contentType, body) ?: return null
    return hint + " （若该中转站只实现 /chat/completions，请把供应商类型改为 OpenAI 兼容并关闭 Responses API）"
}

internal fun openAiHtmlEndpointHint(contentType: String, body: String): String? {
    val prefix = body.trimStart().take(256).lowercase()
    val isHtml = contentType.contains("text/html", ignoreCase = true) ||
        prefix.startsWith("<!doctype html") || prefix.startsWith("<html") || prefix.startsWith("<head")
    if (!isHtml) return null
    return "The server returned an HTML page instead of OpenAI-compatible JSON. " +
        "NewAPI base URLs usually need the /v1 path; check the API base URL, proxy route, and web-protection page."
}

internal class OpenAIHttpException(
    val code: Int,
    message: String,
    retryAfterSec: Int? = null,
) : ProviderException(
    providerError = when {
        // v2.6.8: 402 / insufficient_quota —— 余额不足。必须在 InvalidRequest 之前判，
        // 否则用户会被引导去调参数（用户截图里正是这种误导）。
        code == 402 -> ProviderError.InsufficientQuota(httpCode = code, displayMessage = message)
        ProviderError.isInsufficientQuotaBody(message) ->
            ProviderError.InsufficientQuota(httpCode = code, displayMessage = message)
        code == 401 || code == 403 -> ProviderError.AuthError(httpCode = code, displayMessage = message)
        code == 400 || code == 413 || code == 422 || code == 404 ->
            ProviderError.InvalidRequest(httpCode = code, displayMessage = message)
        code == 429 -> ProviderError.RateLimit(httpCode = code, retryAfterSec = retryAfterSec, displayMessage = message)
        code in 500..599 -> ProviderError.ServerError(httpCode = code, displayMessage = message)
        else -> ProviderError.Unknown(httpCode = code, displayMessage = message)
    },
)

/**
 * v2.x: 找出"已命名、参数仍为空、且尚未发出 ToolCallDelta"的调用，作为无名参数续片的归位目标。
 *
 * 返回 null 的两种情况都表示**不能猜**：
 *  - 没有任何候选（参数可能还没开始到达）；
 *  - 有多个候选（并行的多个调用都在等参数，无法判断续片属于谁）。
 * 宁可保持原有行为（跳过该片并告警），也不要把参数接到错误的调用上。
 */
internal fun pendingArgsCandidate(accMap: Map<Int, ToolCallAccState>): Int? =
    accMap.filterValues { acc -> !acc.name.isNullOrBlank() && acc.args.length == 0 && !acc.hasEmitted }
        .keys
        .singleOrNull()

/** 空白函数名只是中转站续片；只有非空 id 或函数名才开启新的逻辑调用。 */
internal fun isNewToolCall(id: String?, name: String?): Boolean = !id.isNullOrBlank() || !name.isNullOrBlank()

internal data class ToolCallIndexAssignment(
    val localIndex: Int?,
    val nextLocalIndex: Int,
)

/**
 * Resolve a stable local index for one streamed provider index.
 *
 * A provider may repeat the function name on later fragments. Reusing the
 * existing API-index mapping prevents those fragments from becoming new
 * pseudo-calls with empty or incomplete arguments.
 */
internal fun assignToolCallLocalIndex(
    apiIndex: Int,
    id: String?,
    name: String?,
    indexMap: MutableMap<Int, Int>,
    nextLocalIndex: Int,
): ToolCallIndexAssignment {
    indexMap[apiIndex]?.let { existing ->
        return ToolCallIndexAssignment(existing, nextLocalIndex)
    }
    if (!isNewToolCall(id, name)) {
        return ToolCallIndexAssignment(null, nextLocalIndex)
    }
    indexMap[apiIndex] = nextLocalIndex
    return ToolCallIndexAssignment(nextLocalIndex, nextLocalIndex + 1)
}

/**
 * 选择无 id/无名参数续片的归属。
 *
 * 中转站可能把同一调用的参数拆成连续的新 index。优先沿用最近一个仍未闭合
 * 的已命名调用；没有顺序上下文时才接受唯一的"尚未发出首个 ToolCallDelta"候选。
 */
internal fun continuationTarget(accMap: Map<Int, ToolCallAccState>, activeLocalIndex: Int?, incomingName: String? = null): Int? {
    val active = activeLocalIndex?.let { index ->
        accMap[index]?.takeIf { acc ->
            !acc.name.isNullOrBlank() &&
                !acc.args.isValidJson() &&
                (incomingName.isNullOrBlank() || acc.name == incomingName)
        }?.let { index }
    }
    return when {
        active != null -> active
        !incomingName.isNullOrBlank() ->
            accMap
                .filterValues { acc ->
                    acc.name == incomingName && !acc.args.isValidJson()
                }
                .keys
                .singleOrNull()
        else -> pendingArgsCandidate(accMap)
    }
}

/**
 * v1.0.20: stream-guard 累积器 — 累积单个 tool_call 的 name / arguments / 是否已发送。
 *
 * 采用 `invalidToolCalls` 缓冲机制:
 *  - 流式中 name 可能为空(小模型生成空 name tool call),此时缓冲 arguments 不发送 ToolCallDelta
 *  - 若 name 在后续 delta 中到达,首次发送时一次性带上累积的 arguments(追赶)
 *  - 终止时仍缺少工具身份或参数不完整，由收尾检查产生错误。
 *
 * 线程安全:EventSource 回调串行触发(单线程),无需同步原语。
 */
internal class ToolCallAccState {
    /** 工具调用 id(首个 chunk 携带)。 */
    var id: String? = null

    /** 函数名(累积首个非空值;Done 时若仍为 null/blank 视为无效 tool call)。 */
    var name: String? = null

    /** 累积的 arguments（v1.0.81: 智能合并多 JSON 对象分片，杜绝拼接串）。 */
    val args: ToolCallArgsAccumulator = ToolCallArgsAccumulator()

    /** 是否已向下游发送过 ToolCallDelta(用于 name 来晚时的追赶发送)。 */
    var hasEmitted: Boolean = false
}
