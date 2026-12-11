package io.zer0.muse.data.session

import io.zer0.ai.core.CallReceipt
import io.zer0.ai.core.CallSpeaker
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.Logger

internal fun String.decodeCallReceipt(): CallReceipt? = try {
    AppJson.decodeFromString(CallReceipt.serializer(), this)
} catch (error: IllegalArgumentException) {
    Logger.w("LiveCall", "Could not read stored call receipt (${error.javaClass.simpleName}); showing its text")
    null
}

internal fun SessionEntity.canStoreCallReceipt(assistantId: String): Boolean =
    this.assistantId == assistantId && deletedAt == null && !archived && !isAgentSession && !externalA2aSession

internal fun CallReceipt.toHistoryMessage(): UIMessage = UIMessage(
    id = callId,
    role = MessageRole.ASSISTANT,
    content = toPlainText("You", "Assistant").takeIf(String::isNotBlank)?.let { "Voice call\n\n$it" }.orEmpty(),
    createdAt = endedAt,
    callReceipt = this,
)

internal fun CallReceipt.toPlainText(userLabel: String, assistantLabel: String): String = buildList {
    summary?.takeIf(String::isNotBlank)?.let { add(it) }
    turns.filter { it.text.isNotBlank() }.forEach { turn ->
        val speaker = when (turn.role) {
            CallSpeaker.USER -> userLabel
            CallSpeaker.ASSISTANT -> assistantLabel
        }
        add("$speaker: ${turn.text}")
    }
    outputs.forEach { output ->
        add((listOf(output.title) + output.items.map { "- $it" }).joinToString("\n"))
    }
}.joinToString("\n\n")
