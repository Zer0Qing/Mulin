package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.session.MessageMarkers
import io.zer0.muse.transformer.InternalMarkupSanitizer

internal data class AssistantMessageEditRequest(
    val source: UIMessage,
    val sessionId: String,
    val switchToken: Int,
    val storageGeneration: Long,
) {
    val initialText = editableReplyText(source)

    fun editedContent(input: String): String? = input.trim().takeIf { it.isNotBlank() && it != initialText.trim() }
}

internal fun canEditAssistantReply(message: UIMessage): Boolean =
    message.role == MessageRole.ASSISTANT && message.callReceipt == null && message.toolCallInfo == null &&
        message.toolCalls.isNullOrEmpty() && editableReplyText(message).isNotBlank()

private fun editableReplyText(message: UIMessage): String = MessageMarkers.stripTruncated(
    MessageMarkers.stripInterrupted(InternalMarkupSanitizer.displayContent(message.content)),
)
