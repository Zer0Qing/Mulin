package io.zer0.muse.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRegex
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.transformer.RegexRulePreview
import io.zer0.muse.transformer.RegexTransformer
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class ChatRegexSource(val id: Uuid, val role: MessageRole, val content: String, val hasSeparateQuote: Boolean) {
    constructor(message: UIMessage) : this(message.id, message.role, message.content, message.quotedContent != null)
}

@Composable
internal fun rememberChatRegexDisplay(
    sessionId: String?,
    assistant: AssistantEntity?,
    messages: List<UIMessage>,
    streamingMessageId: Uuid?,
): Map<ChatRegexSource, String> {
    val rulesJson = assistant?.regexRulesJson.orEmpty()
    val rules = remember(rulesJson) { RegexTransformer.parseRulesFromJson(rulesJson).filter { it.enabled && it.visualOnly } }
    if (rules.isEmpty() || sessionId == null) return emptyMap()
    val results = remember(sessionId, assistant?.id, rulesJson) { mutableStateMapOf<ChatRegexSource, String>() }
    val checked = remember(sessionId, assistant?.id, rulesJson) { mutableSetOf<ChatRegexSource>() }
    val sources = remember(messages, streamingMessageId) {
        messages.mapNotNull { message ->
            if (message.id == streamingMessageId || message.content.isEmpty() || message.content.length > RegexRulePreview.MAX_DISPLAY_CHARS) return@mapNotNull null
            when (message.role) {
                MessageRole.USER, MessageRole.ASSISTANT -> ChatRegexSource(message)
                MessageRole.SYSTEM, MessageRole.TOOL -> null
            }
        }
    }
    LaunchedEffect(sources, sessionId, assistant?.id, rulesJson) {
        withContext(Dispatchers.Main.immediate) {
            val current = sources.toHashSet()
            results.keys.retainAll(current)
            checked.retainAll(current)
            for (source in sources.asReversed()) {
                if (source !in checked) {
                    replacementDisplayBody(source, rules)?.let { results[source] = it }
                    checked.add(source)
                }
            }
        }
    }
    return results
}

internal fun Map<ChatRegexSource, String>.bodyOf(message: UIMessage): String? =
    if (isEmpty()) null else get(ChatRegexSource(message))

internal suspend fun replacementDisplayBody(source: ChatRegexSource, rules: List<AssistantRegex>): String? {
    val scope = when (source.role) {
        MessageRole.USER -> "user"
        MessageRole.ASSISTANT -> "assistant"
        MessageRole.SYSTEM, MessageRole.TOOL -> return null
    }
    if (rules.none { it.enabled && it.visualOnly && (it.affectingScope == scope || it.affectingScope == "both") }) return null
    val body = withContext(Dispatchers.Default) {
        if (source.role == MessageRole.USER) {
            val unquoted = if (source.hasSeparateQuote) source.content else parseQuotedContent(source.content).second
            InternalMarkupSanitizer.stripCardState(unquoted)
        } else {
            InternalMarkupSanitizer.displayContent(source.content)
        }
    }
    return RegexRulePreview.display(rules, body, scope).takeIf { it != body }
}
