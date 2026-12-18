package io.zer0.muse.data.agentbot

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage

internal object BotCasualNearContext {
    const val READ_LIMIT = 25
    const val MAX_MESSAGES = 6
    private const val MAX_MESSAGE_CHARS = 500
    private const val MAX_TOTAL_CHARS = 1_800

    private val protectedText = Regex(
        """(?i)```|~~~|\[REDACTED\]|-----BEGIN |\b(?:bearer|password|passphrase|secret|credential|api[_ -]?key|private[_ -]?key|token)\s*[:=]|(?:密码|口令|密钥|令牌)\s*[:：=]""",
    )

    fun select(
        history: List<UIMessage>,
        visibleText: Map<String, String>,
        eligibleIds: Set<String>,
        requestId: String,
        question: String,
        taskRows: List<BotTaskEntity>,
    ): List<UIMessage> {
        val currentIndex = history.indexOfFirst { it.id.toString() == requestId && it.role == MessageRole.USER }
        if (currentIndex < 0) return emptyList()
        val ids = mutableSetOf<String>()
        val safe = history.take(currentIndex).mapNotNull { message ->
            val id = message.id.toString()
            val visible = visibleText[id] ?: return@mapNotNull null
            if (id !in eligibleIds || !ids.add(id) || message.role !in setOf(MessageRole.USER, MessageRole.ASSISTANT) ||
                message.toolCallInfo != null
            ) {
                return@mapNotNull null
            }
            val body = AgentReplyCompletion.displayText(message.content)
            if (body != AgentReplyCompletion.displayText(visible) || !isSafeEntry(message, question, taskRows)) {
                return@mapNotNull null
            }
            message to body
        }
        val usableUserIds = safe.filter { it.first.role == MessageRole.USER }.mapTo(hashSetOf()) { it.first.id.toString() }
        val chosen = mutableListOf<Pair<UIMessage, String>>()
        var total = 0
        for (entry in safe.asReversed()) {
            val (message, body) = entry
            if (message.role == MessageRole.ASSISTANT && message.parentMessageId !in usableUserIds) continue
            if (chosen.size >= MAX_MESSAGES || total + body.length > MAX_TOTAL_CHARS) break
            chosen += entry
            total += body.length
        }
        val chosenUsers = chosen.filter { it.first.role == MessageRole.USER }.mapTo(hashSetOf()) { it.first.id.toString() }
        return chosen.asReversed().mapNotNull { (message, body) ->
            if (message.role == MessageRole.ASSISTANT && message.parentMessageId !in chosenUsers) return@mapNotNull null
            UIMessage(id = message.id, role = message.role, content = body)
        }
    }

    internal fun isSafeEntry(message: UIMessage, question: String, tasks: List<BotTaskEntity>): Boolean {
        if (message.toolCallInfo != null) return false
        val body = AgentReplyCompletion.displayText(message.content)
        if (body.isBlank() || body.length > MAX_MESSAGE_CHARS || body == question.trim() || protectedText.containsMatchIn(body) ||
            !AgentReplyCompletion.isSafeContext(listOf(message))
        ) return false
        if (message.role == MessageRole.ASSISTANT) return true
        if (message.role != MessageRole.USER || BotLiveIntents.parse(body, tasks).command != BotLiveIntentKind.CHAT) return false
        return body.lineSequence().filter(String::isNotBlank).all { BotLiveIntents.parse(it, tasks).command == BotLiveIntentKind.CHAT }
    }
}
