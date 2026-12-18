package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCall
import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.UIMessage
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.chat.PendingToolCallStore.PendingToolCall
import io.zer0.muse.data.session.SessionRepository
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal const val FEEDBACK80_SCHEDULE = "scheduled_task_create"

internal data class Feedback80Receipt(val callId: String, val name: String, val cron: String? = null) {
    val arguments = buildJsonObject {
        put("name", name)
        put("prompt", "Synthetic reminder")
        cron?.let {
            put("interval", "cron")
            put("cron_expr", it)
            put("action_type", "notify")
        }
    }.toString()
    val result = "Saved fixture receipt for $name."
    val call = ToolCall(callId, FEEDBACK80_SCHEDULE, arguments)

    fun row(owner: UIMessage) = feedback80ToolRow(owner, FEEDBACK80_SCHEDULE, arguments, result)

    fun completedRecord(sessionId: String, createdAt: Long) = PendingToolCall(
        chatId = sessionId,
        toolCallId = callId,
        toolName = FEEDBACK80_SCHEDULE,
        arguments = arguments,
        createdAt = createdAt,
        executionState = PendingToolCallStore.COMPLETED,
        result = result,
    )
}

internal data class Feedback80History(
    val question: UIMessage,
    val replies: List<UIMessage>,
    val firstTool: UIMessage,
    val lastTools: List<UIMessage>,
) {
    val messageIds = (listOf(question, firstTool) + replies + lastTools).map { it.id }.toSet()
}

internal const val FEEDBACK80_PLAN_ID = "fixture-plan"
internal const val FEEDBACK80_REASONING = "The first version only checked the input and recorded a tool result."

internal suspend fun SessionRepository.seedFeedback80History(sessionId: String): Feedback80History {
    val question = UIMessage(role = MessageRole.USER, content = "Which sample reminders were prepared?")
    val initialReceipt = Feedback80Receipt("history-initial", "History initial")
    val original = UIMessage(
        role = MessageRole.ASSISTANT,
        content = "",
        reasoning = FEEDBACK80_REASONING,
        toolCalls = listOf(initialReceipt.call),
        parentGroupId = question.id.toString(),
        variantCount = 5,
    )
    val replies = listOf(
        original,
        original.retry(1, "The sample reminders were reviewed."),
        original.retry(2, "The sample reminders were checked again."),
        original.retry(3, "Both sample reminders were ready for review."),
        original.retry(4, "Both sample reminder receipts are ready."),
    )
    val final = replies.last()
    val firstTool = initialReceipt.row(original)
    val lastTools = listOf(
        feedback80ToolRow(
            final, "task_plan", """{"title":"Review sample reminders","steps":[{"title":"Review both receipts"}]}""",
            """{"planId":"$FEEDBACK80_PLAN_ID"}""",
        ),
        feedback80ToolRow(
            final, "update_plan_step", """{"planId":"$FEEDBACK80_PLAN_ID","stepIndex":0,"status":"done"}""",
            "The fixture plan is complete.",
        ),
        Feedback80Receipt("history-a", "History morning").row(final),
        Feedback80Receipt("history-b", "History evening").row(final),
    )

    val rows = listOf(question, original, firstTool) + replies.subList(1, 4) + lastTools + final
    val start = System.currentTimeMillis()
    rows.forEachIndexed { index, row -> appendMessage(sessionId, row.copy(createdAt = start + index)) }
    return Feedback80History(question, replies, firstTool, lastTools)
}

internal fun feedback80ToolMessage(receipts: List<Feedback80Receipt>): String {
    val calls = receipts.map { receipt ->
        """{"id":${JsonPrimitive(receipt.callId)},"type":"function","function":{"name":"$FEEDBACK80_SCHEDULE","arguments":${JsonPrimitive(receipt.arguments)}}}"""
    }
    return """{"role":"assistant","content":"","tool_calls":${calls.joinToString(",", "[", "]")}}"""
}

private fun UIMessage.retry(index: Int, text: String) = UIMessage(
    role = MessageRole.ASSISTANT,
    content = text,
    variantGroupId = id.toString(),
    variantIndex = index,
    variantCount = variantCount,
    parentGroupId = parentGroupId,
)

private fun feedback80ToolRow(owner: UIMessage, name: String, arguments: String, result: String) =
    UIMessage(
        role = MessageRole.ASSISTANT,
        content = "",
        parentMessageId = owner.id.toString(),
        toolCallInfo = ToolCallInfo(name, arguments, result, isSuccess = true),
    )
