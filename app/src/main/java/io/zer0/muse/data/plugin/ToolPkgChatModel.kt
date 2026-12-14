package io.zer0.muse.data.plugin

import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.UIMessage
import io.zer0.ai.core.hasProviderCredentials
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.SessionConfigSnapshot
import io.zer0.muse.privacy.PiiGuard
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

internal class ToolPkgChatModel(
    private val resolve: suspend (String, SessionConfigSnapshot?, AssistantEntity?) -> Route,
    private val protectPii: () -> Boolean,
    private val stream: suspend (Route, List<UIMessage>, String) -> Flow<ChatStreamEvent>,
) {
    constructor(settings: SettingsRepository, chat: ChatService) : this(
        { id, snapshot, assistant -> resolveRoute(settings, id, snapshot, assistant) },
        { settings.piiGuardEnabledCache },
        { route, messages, chatId ->
            chat.streamChat(
                messages = messages,
                model = route.model,
                providerConfig = route.provider,
                maxTokens = PluginModelBridge.MAX_TOKENS_CAP,
                reasoningLevel = ReasoningLevel.OFF,
                sessionId = chatId,
            )
        },
    )

    data class Route(val model: Model, val provider: ProviderConfig)

    suspend fun route(chatId: String, snapshot: SessionConfigSnapshot?, assistant: AssistantEntity?): Route =
        resolve(chatId, snapshot, assistant)

    suspend fun reply(
        route: Route,
        chatId: String,
        history: List<UIMessage>,
        assistant: AssistantEntity?,
        message: UIMessage,
        onDelta: suspend (String) -> Unit,
    ): String {
        val prompt = buildList {
            assistant?.systemPrompt?.takeIf(String::isNotBlank)?.let {
                add(UIMessage(role = MessageRole.SYSTEM, content = it))
            }
            addAll(history)
            add(message)
        }
        val protected = if (protectPii()) PiiGuard.HistoryMask().protect(prompt) else prompt
        return collectToolPkgChatReply(stream(route, protected, chatId), onDelta)
    }

    companion object {
        private suspend fun resolveRoute(
            settings: SettingsRepository,
            chatId: String,
            snapshot: SessionConfigSnapshot?,
            assistant: AssistantEntity?,
        ): Route {
            val explicitProvider = settings.sessionProviderOverridesFlow.first()[chatId]
            val explicitModel = settings.sessionModelOverridesFlow.first()[chatId]
            val model = settings.getSelectedModel()
            val providerId = explicitProvider ?: snapshot?.providerId ?: assistant?.providerId ?: model?.providerId
            val modelId = explicitModel ?: snapshot?.modelId ?: assistant?.modelId ?: model?.id
            val provider = providerId?.let { settings.getProviderById(it) }
            val configured = provider?.models?.firstOrNull {
                it.id == modelId && it.id !in provider.hiddenModelIds && provider.hasProviderCredentials(it.id)
            }
            check(provider != null && configured != null) { "No model is configured for this chat" }
            return Route(configured, provider)
        }
    }
}

internal suspend fun collectToolPkgChatReply(stream: Flow<ChatStreamEvent>, onDelta: suspend (String) -> Unit): String {
    val reply = StringBuilder()
    var done = false
    stream.collect { event ->
        when (event) {
            is ChatStreamEvent.ContentDelta -> if (event.delta.isNotEmpty()) {
                check(!done && reply.length + event.delta.length <= 8_192) { "Invalid chat reply length" }
                reply.append(event.delta)
                onDelta(event.delta)
            }
            is ChatStreamEvent.Done -> {
                check(event.finishReason !in setOf("tool", "tool_calls", "tool_call", "function_call", "content_filter")) {
                    "Chat model did not complete a text reply"
                }
                done = true
            }
            is ChatStreamEvent.FallbackNotice,
            is ChatStreamEvent.Error,
            is ChatStreamEvent.StreamInterrupted,
            is ChatStreamEvent.ToolCallDelta,
            -> error("Chat model did not complete a text reply")
            // Only the visible reply text crosses the package boundary.
            else -> Unit
        }
    }
    check(done && reply.isNotBlank()) { "Chat model returned no complete reply" }
    return reply.toString()
}
