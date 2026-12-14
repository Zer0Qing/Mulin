package io.zer0.muse.data.plugin

import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.ChatEventReducer
import io.zer0.ai.core.ChatRequestMode
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelContextWindowRegistry
import io.zer0.ai.core.NormalizedChatResult
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.ToolDefinition
import io.zer0.ai.core.UIMessage
import io.zer0.ai.core.hasProviderCredentials
import io.zer0.common.Logger
import io.zer0.muse.data.ModelRequestCapture
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.routing.UtilityModelRouter
import io.zer0.muse.data.routing.UtilityTier
import io.zer0.muse.data.stats.UsageRecorder
import io.zer0.muse.data.stats.UsageSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect

/**
 * 插件调用模型的唯一通道（`model_call`）。
 *
 * 刻意**复用**既有的模型路由与 `UTILITY` 请求通道，不新建第二条出口：
 * 第二条出口意味着第二份计费、第二份限流、第二份日志，而那三件事迟早只有一份生效。
 *
 * 边界：
 *  - 走 `UTILITY` + `ReasoningLevel.OFF`：这是"插件请帮我把这段改写一下"级别的活，
 *    不是新一轮对话，不该开思考链、不该进任何会话历史；
 *  - 模型选择跟辅助模型路由（小工具档），拿不到时回落主对话模型 —— 与子代理同一套回落规则；
 *  - **单次执行内的总成本由该插件的超时预算封顶**：桥接调用本身是串行的，
 *    而每次桥接又受 [PluginHostApi.MAX_BRIDGE_CALLS] 限制，所以不需要再造一个计数器
 *    去管"调了几次模型"——重复实现一个已经有主的约束，只会多一处会漂移的真相。
 */
class PluginModelBridge(
    private val chatService: ChatService,
    private val settings: SettingsRepository?,
    private val usageRecorder: UsageRecorder? = null,
) {

    /**
     * @return 模型输出文本。异常直接抛出，由调用方转成可读的桥接失败。
     */
    suspend fun complete(prompt: String, system: String?, maxTokens: Int): String {
        val messages = buildList {
            if (!system.isNullOrBlank()) add(UIMessage(role = MessageRole.SYSTEM, content = system))
            add(UIMessage(role = MessageRole.USER, content = prompt))
        }
        return completeTurns(messages, maxTokens, false)
    }

    internal suspend fun completeTurns(
        messages: List<UIMessage>,
        maxTokens: Int,
        thinking: Boolean,
        functionType: String? = null,
    ): String = completeModel(messages, maxTokens, thinking, functionType).text

    internal suspend fun completeToolPkgCall(
        messages: List<UIMessage>,
        maxTokens: Int,
        thinking: Boolean,
        functionType: String?,
        recordTokenUsage: Boolean,
    ): ChatCompletion = completeModel(
        messages,
        maxTokens,
        thinking,
        functionType,
        singleAttempt = true,
        recordTokenUsage = recordTokenUsage,
    )

    private suspend fun completeModel(
        messages: List<UIMessage>,
        maxTokens: Int,
        thinking: Boolean,
        functionType: String?,
        singleAttempt: Boolean = false,
        recordTokenUsage: Boolean = false,
    ): ChatCompletion {
        require(messages.size in 1..64 && messages.sumOf { it.content.length } <= MAX_PROMPT_CHARS)
        val routed = try {
            resolveModel(functionType)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (functionType != null) throw error
            Logger.w("PluginModelBridge", "Auxiliary model unavailable, using the existing default route", error)
            null
        }
        suspend fun request() = chatService.completeText(
            messages = messages,
            model = routed?.second,
            providerConfig = routed?.first,
            maxTokens = maxTokens,
            tools = null,
            reasoningLevel = if (thinking) ReasoningLevel.LOW else ReasoningLevel.OFF,
            mode = ChatRequestMode.UTILITY,
            utilityPurpose = io.zer0.ai.core.UtilityPurpose.PLUGIN,
            singleAttempt = singleAttempt,
        )
        val recorder = usageRecorder
        if (!recordTokenUsage || recorder == null) return request()
        val capture = ModelRequestCapture()
        val completion = capture.observe { request() }
        val route = capture.route()
        completion.usageTokens?.let { usage ->
            recorder.record(
                source = UsageSource.OTHER,
                modelId = route?.modelId ?: routed?.second?.id.orEmpty(),
                providerId = route?.providerId ?: routed?.first?.id.orEmpty(),
                promptTokens = usage.promptTokens,
                completionTokens = usage.completionTokens,
                reasoningTokens = usage.reasoningTokens,
                cachedTokens = usage.cachedTokens,
                cacheWriteTokens = usage.cacheWriteTokens,
            )
        }
        return completion
    }

    internal suspend fun streamTurns(
        messages: List<UIMessage>,
        maxTokens: Int,
        thinking: Boolean,
        functionType: String? = null,
        onDelta: suspend (String) -> Unit,
    ): String {
        require(messages.size in 1..64 && messages.sumOf { it.content.length } <= MAX_PROMPT_CHARS)
        val routed = resolveModel(functionType)
        var chars = 0
        var finishReason: String? = null
        var completed = false
        chatService.streamChat(
            messages = messages,
            model = routed?.second,
            providerConfig = routed?.first,
            maxTokens = maxTokens,
            tools = null,
            reasoningLevel = if (thinking) ReasoningLevel.LOW else ReasoningLevel.OFF,
            mode = ChatRequestMode.UTILITY,
            utilityPurpose = io.zer0.ai.core.UtilityPurpose.PLUGIN,
        ).collect { event ->
            when (event) {
                is ChatStreamEvent.ContentDelta -> {
                    chars += event.delta.length
                    require(chars <= MAX_OUTPUT_CHARS) { "Model response too long" }
                    if (event.delta.isNotEmpty()) onDelta(event.delta)
                }
                is ChatStreamEvent.Done -> {
                    completed = true
                    finishReason = event.finishReason
                }
                is ChatStreamEvent.Error -> {
                    (event.throwable as? CancellationException)?.let { throw it }
                    error("Plugin model request failed")
                }
                is ChatStreamEvent.StreamInterrupted -> error("Plugin model stream interrupted")
                else -> Unit
            }
        }
        check(completed) { "Plugin model stream ended before completion" }
        return finishReason ?: "stop"
    }

    private suspend fun resolveModel(functionType: String?) = when (functionType) {
        null, "TRANSLATION", "TITLE_GENERATION", "GREP" -> settings?.let { UtilityModelRouter(it).resolve(UtilityTier.SMALL) }
        "SUMMARY", "MEMORY", "ROLE_RESPONSE_PLANNER", "UI_CONTROLLER" ->
            settings?.let { UtilityModelRouter(it).resolve(UtilityTier.LARGE) }
        "CHAT" -> null
        else -> error("Unsupported model function: $functionType")
    }

    internal suspend fun privateRoute(function: String, sourceModel: Model?): PrivateRoute {
        val repo = requireNotNull(settings) { "Model configuration is unavailable" }
        val configured = resolveModel(function)
        val (provider, model) = configured ?: run {
            val selected = sourceModel ?: requireNotNull(repo.getPreferredModel()) { "No source model configured" }
            val owner = requireNotNull(repo.getProviderById(selected.providerId)) { "The source provider is unavailable" }
            check(owner.hasProviderCredentials(selected.id) && owner.models.any { it.id == selected.id }) {
                "The source model is unavailable"
            }
            owner to selected
        }
        val context = model.contextWindow?.takeIf { it > 0 } ?: ModelContextWindowRegistry.lookup(model.id)?.takeIf { it > 0 }
            ?: ToolPkgModelSnapshot.DEFAULT_CONTEXT_TOKENS
        return PrivateRoute(
            provider,
            model,
            ToolPkgModelSnapshot(
                context,
                model.maxOutputTokens?.coerceIn(1, MAX_TOKENS_CAP) ?: MAX_TOKENS_CAP,
            ),
        )
    }

    internal class PrivateRoute(
        private val provider: ProviderConfig,
        private val model: Model,
        val snapshot: ToolPkgModelSnapshot,
    ) {
        suspend fun stream(
            service: ChatService,
            usageRecorder: UsageRecorder?,
            messages: List<UIMessage>,
            tools: List<ToolDefinition>,
            budget: Int,
            onDelta: suspend (String) -> Unit,
        ): NormalizedChatResult {
            val reducer = ChatEventReducer()
            var done = false
            var chars = 0
            val startedAt = System.currentTimeMillis()
            service.streamChat(
                messages = messages,
                model = model,
                providerConfig = provider,
                maxTokens = budget,
                tools = tools.takeIf { it.isNotEmpty() },
                reasoningLevel = ReasoningLevel.OFF,
                mode = ChatRequestMode.UTILITY,
                utilityPurpose = io.zer0.ai.core.UtilityPurpose.PLUGIN,
            ).collect { event ->
                if (done && event !is ChatStreamEvent.UsageDelta) return@collect
                when (event) {
                    is ChatStreamEvent.ContentDelta -> {
                        chars += event.delta.length
                        check(chars <= MAX_PROMPT_CHARS) { "Subtask model response too long" }
                        if (event.delta.isNotEmpty()) onDelta(event.delta)
                    }
                    is ChatStreamEvent.ToolCallDelta -> {
                        chars += event.argumentsDelta?.length ?: 0
                        check(event.index in 0..63 && chars <= MAX_PROMPT_CHARS) { "Subtask model call exceeded limits" }
                    }
                    is ChatStreamEvent.Done -> done = true
                    is ChatStreamEvent.Error -> (event.throwable as? CancellationException)?.let { throw it }
                    else -> Unit
                }
                if (event !is ChatStreamEvent.ReasoningDelta && event !is ChatStreamEvent.ImageDelta) reducer.reduce(event)
            }
            val result = reducer.toResult()
            result.usage?.let { usage ->
                usageRecorder?.record(
                    source = UsageSource.OTHER,
                    modelId = model.id,
                    providerId = provider.id,
                    promptTokens = usage.promptTokens,
                    completionTokens = usage.completionTokens,
                    reasoningTokens = usage.reasoningTokens,
                    cachedTokens = usage.cachedTokens,
                    cacheWriteTokens = usage.cacheWriteTokens,
                    durationMs = System.currentTimeMillis() - startedAt,
                )
            }
            return if (done || result.error != null || result.interrupted) {
                result
            } else {
                result.copy(error = "Model stream ended before completion")
            }
        }
    }

    internal suspend fun streamPrivate(
        route: PrivateRoute,
        messages: List<UIMessage>,
        tools: List<ToolDefinition>,
        budget: Int,
        onDelta: suspend (String) -> Unit,
    ): NormalizedChatResult = try {
        route.stream(chatService, usageRecorder, messages, tools, budget, onDelta)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Logger.w("PluginModelBridge", "Scoped model stream failed: ${error.javaClass.simpleName}")
        NormalizedChatResult(error = "Scoped model stream failed")
    }

    companion object {
        /** 单次 `model_call` 的输入上限：超了要先让插件自己缩，而不是静默截断喂给模型。 */
        const val MAX_PROMPT_CHARS = 8 * 1024

        /** 输出回传给插件的上限。 */
        const val MAX_OUTPUT_CHARS = 4 * 1024

        /** 默认与封顶的输出长度：插件可以调小，不能调大过这个顶。 */
        const val DEFAULT_MAX_TOKENS = 512
        const val MAX_TOKENS_CAP = 2_048
    }
}
