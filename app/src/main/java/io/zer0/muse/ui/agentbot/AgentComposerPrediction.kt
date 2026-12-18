package io.zer0.muse.ui.agentbot

import io.zer0.muse.data.agentbot.AgentReplyCompletion
import io.zer0.muse.data.agentbot.BotLiveIntentKind
import io.zer0.muse.data.agentbot.BotLiveIntents
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal data class AgentComposerPredictionTurn(
    val botId: String,
    val sessionId: String,
    val scopeGeneration: Long,
    val restoreGeneration: Long,
    val replyId: String,
)

internal data class AgentComposerPredictionLine(val id: String, val user: Boolean, val text: String)

internal data class AgentComposerPredictionContext(
    val turn: AgentComposerPredictionTurn,
    val lines: List<AgentComposerPredictionLine>,
)

internal data class AgentComposerPrediction(val turn: AgentComposerPredictionTurn, val text: String)

internal class AgentComposerPredictionState {
    var context: AgentComposerPredictionContext? = null
        private set
    var dismissed = false
        private set
    var prediction: AgentComposerPrediction? = null
        private set
    private var requested = false

    fun update(next: AgentComposerPredictionContext?, blocked: Boolean) {
        if (next != context) {
            if (next?.turn != context?.turn) requested = false
            dismissed = next != null && next.turn == context?.turn
            prediction = null
        }
        context = next
        if (blocked && next != null) {
            dismissed = true
            prediction = null
        }
    }

    fun canUse(expected: AgentComposerPredictionContext): Boolean = !dismissed && expected == context

    fun claim(expected: AgentComposerPredictionContext): Boolean {
        if (requested || !canUse(expected)) return false
        requested = true
        return true
    }

    fun publish(expected: AgentComposerPredictionContext, text: String): AgentComposerPrediction? {
        if (!requested || !canUse(expected)) return null
        return AgentComposerPrediction(expected.turn, text).also { prediction = it }
    }

    fun take(expected: AgentComposerPredictionContext, candidate: AgentComposerPrediction): String? {
        if (!canUse(expected) || prediction != candidate) return null
        update(expected, blocked = true)
        return candidate.text
    }
}

internal object AgentComposerPredictionContent {
    private const val MAX_LENGTH = 220
    private val multipleSentences = Regex("[.!?]\\s+\\S|[。！？][^\\s。！？.!?]|[\\r\\n\\u0085\\u2028\\u2029]")
    private val shellPrefix = Regex("^(adb|bash|cmd|curl|kubectl|powershell|sh|sudo|wget)\\s+", RegexOption.IGNORE_CASE)

    fun parse(raw: String): String? {
        val payload = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return null
        if (payload.keys != setOf("suggestion")) return null
        val value = (payload["suggestion"] as? JsonPrimitive)?.takeIf { it.isString } ?: return null
        val text = value.content.trim()
        val candidate = text.takeIf {
            it.isNotEmpty() && it.length <= MAX_LENGTH && it.any(Char::isLetter) &&
                it.first() !in "/!@$#-+>" && it.none(Char::isISOControl) &&
                '@' !in it && '`' !in it && !it.contains("://") && !multipleSentences.containsMatchIn(it) &&
                !shellPrefix.containsMatchIn(it) && AgentReplyCompletion.isSafeText(it)
        } ?: return null
        val intent = BotLiveIntents.parse(candidate, emptyList())
        val informational = intent.command == BotLiveIntentKind.CHAT || intent.command == BotLiveIntentKind.STATUS
        return candidate.takeIf { informational && !intent.requiresActionConfirmation }
    }
}
