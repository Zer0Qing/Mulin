package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.chat.isEmptyChatReply
import io.zer0.muse.data.session.MessageMarkers
import kotlin.uuid.Uuid

internal enum class ChatEndRequest { STOP, INTERJECT }

/** A heartbeat for another session must not settle an optimistic send or reopen a finished reply. */
internal fun observedChatStreaming(
    generationId: String?,
    live: ChatLiveReply?,
    storageGeneration: Long,
    acceptingSend: Boolean,
    current: Boolean,
): Boolean = when {
    generationId == null -> acceptingSend && current
    live == null -> true
    live.generationId != generationId -> current
    else -> live.storageGeneration == storageGeneration && live.stream.isStreaming && live.endRequest == null
}

/** One in-memory projection per running turn. Never used to submit a request or grant tool access. */
internal class ChatLiveReply(
    val generationId: String,
    val storageGeneration: Long,
    private val questionId: Uuid?,
    placeholder: UIMessage,
    initial: ChatStreamState,
) {
    @Volatile
    var endRequest: ChatEndRequest? = null
        private set

    @Volatile
    var saveFailed = false

    @Synchronized
    fun requestEnd(expectedGeneration: String?, reason: ChatEndRequest): Boolean {
        if (generationId != expectedGeneration || !stream.isStreaming || endRequest != null) return false
        endRequest = reason
        return true
    }

    fun settledPartial(partial: UIMessage?): UIMessage? = partial?.let {
        val receipt = MessageMarkers.clearRestartInterruption(it.reasoningReceiptJson)
        val prefix = MessageMarkers.continuationPrefix(it.content) ?: it.content
        val body = if (endRequest == ChatEndRequest.STOP) MessageMarkers.markInterrupted(prefix) else prefix
        it.copy(content = body, reasoningReceiptJson = receipt).takeUnless(UIMessage::isEmptyChatReply)
    }

    @Volatile
    var stream = initial
        private set

    @Volatile
    private var reply = placeholder

    @Synchronized
    fun updateStream(transform: (ChatStreamState) -> ChatStreamState) {
        val next = transform(stream)
        if (stream.isStreaming && (endRequest == null || !next.isStreaming)) stream = next
    }

    @Synchronized
    fun publish(id: Uuid, content: String, reasoning: String? = null, images: List<String>? = null) {
        if (!stream.isStreaming || endRequest != null) return
        val prior = reply.takeIf { it.id == id } ?: UIMessage(
            id = id,
            role = MessageRole.ASSISTANT,
            parentGroupId = placeholderParent,
            content = "",
        )
        reply = prior.copy(
            content = content,
            reasoning = reasoning ?: prior.reasoning,
            imageBase64List = images ?: prior.imageBase64List,
        )
    }

    private val placeholderParent = placeholder.parentGroupId ?: questionId?.toString()

    fun merge(messages: List<UIMessage>): List<UIMessage> {
        val latest = reply
        val question = messages.lastOrNull { it.role == MessageRole.USER }
        if (question != null && questionId != null && question.id != questionId) return messages
        val index = messages.indexOfFirst { it.id == latest.id && it.role == MessageRole.ASSISTANT }
        if (index < 0) {
            // Only attach a missing placeholder to the exact question on the selected branch.
            return if (question != null && question.id == questionId && messages.none { it.id == latest.id }) {
                messages + latest
            } else messages
        }
        val saved = messages[index]
        if (saved.content.length > latest.content.length) return messages
        return messages.toMutableList().apply {
            set(index, saved.copy(
                content = latest.content,
                reasoning = latest.reasoning ?: saved.reasoning,
                imageBase64List = latest.imageBase64List.ifEmpty { saved.imageBase64List },
            ))
        }
    }
}
