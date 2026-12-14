package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.session.SearchResult

/** Carries assembler-owned spans to the request without interpreting tags in prompt text. */
internal class ChatMemoryPromptProjection private constructor(
    private val sessionId: String,
    private val spaceId: String,
    private val longTerm: BoundSpan?,
    private val recall: BoundSpan?,
    private val selection: ConversationRecallFormatter.Selection?,
) {
    class Draft {
        private var longTerm: Span? = null
        private var recall: Span? = null
        private var selection: ConversationRecallFormatter.Selection? = null

        fun recordLongTermPair(start: Int, original: String, replacement: String) {
            longTerm = Span(start, original, replacement)
        }

        fun recordRecall(start: Int, selected: ConversationRecallFormatter.Selection) {
            recall = Span(start, selected.render())
            selection = selected
        }

        fun bind(sessionId: String, spaceId: String?, systemMessages: List<UIMessage>): ChatMemoryPromptProjection? {
            if (spaceId.isNullOrBlank()) return null
            val staticSpan = longTerm?.bindTo(systemMessages.firstOrNull())
            val recallSpan = recall?.bindTo(systemMessages.getOrNull(1))
            if (staticSpan == null && recallSpan == null) return null
            return ChatMemoryPromptProjection(sessionId, spaceId, staticSpan, recallSpan, selection)
        }
    }

    fun reduce(
        sessionId: String,
        spaceId: String?,
        selectedHistory: List<UIMessage>,
        request: List<UIMessage>,
        firstSystemPrefix: String = "",
    ): List<UIMessage> {
        if (sessionId != this.sessionId || spaceId != this.spaceId) return request
        val outgoing = request.toMutableList()
        longTerm?.rewrite(outgoing, firstSystemPrefix)
        val recallSpan = recall
        val selected = selection
        if (recallSpan != null && selected != null) {
            val sourceRows = selectedHistory.groupBy { it.id.toString() }
            val visibleRows = request.groupBy { it.id.toString() }
            val retained = selected.items.filterNot { item ->
                item.hasFullText && item.source.sessionId == sessionId &&
                    item.source.matchesOriginal(sourceRows[item.source.messageId]?.singleOrNull()) &&
                    item.source.matchesOriginal(visibleRows[item.source.messageId]?.singleOrNull())
            }
            if (retained.size < selected.items.size) {
                recallSpan.rewrite(outgoing, firstSystemPrefix, ConversationRecallFormatter.Selection(retained).render())
            }
        }
        return if (outgoing == request) request else outgoing
    }

    private class Span(val start: Int, val original: String, val replacement: String = "") {
        fun bindTo(prompt: UIMessage?): BoundSpan? {
            if (prompt?.role != MessageRole.SYSTEM || original.isEmpty()) return null
            if (!prompt.content.regionMatches(start, original, 0, original.length)) return null
            return BoundSpan(prompt, this)
        }
    }

    private class BoundSpan(val prompt: UIMessage, val span: Span) {
        fun rewrite(messages: MutableList<UIMessage>, firstSystemPrefix: String, text: String = span.replacement) {
            val index = messages.indexOfFirst { it.id == prompt.id }
            if (index < 0 || messages.indexOfLast { it.id == prompt.id } != index) return
            val message = messages[index]
            val prefix = firstSystemPrefix.takeIf { index == 0 }.orEmpty()
            val prefixLength = when (message.content) {
                prompt.content -> 0
                prefix + prompt.content -> prefix.length
                else -> return
            }
            if (message.role != MessageRole.SYSTEM) return
            var start = prefixLength + span.start
            var end = start + span.original.length
            if (text.isEmpty()) {
                if (start - prefixLength >= SEPARATOR.length &&
                    message.content.regionMatches(start - SEPARATOR.length, SEPARATOR, 0, SEPARATOR.length)
                ) {
                    start -= SEPARATOR.length
                } else if (start == prefixLength && message.content.startsWith(SEPARATOR, end)) {
                    end += SEPARATOR.length
                }
            }
            val content = message.content.replaceRange(start, end, text)
            if (content.isBlank()) messages.removeAt(index) else messages[index] = message.copy(content = content)
        }
    }

    companion object {
        private const val SEPARATOR = "\n\n---\n\n"

        private fun SearchResult.matchesOriginal(message: UIMessage?): Boolean =
            message != null && message.role.name == role && message.createdAt == createdAt &&
                message.content == content && message.variantCount == 1 && message.variantIndex == 0 &&
                message.toolCalls.isNullOrEmpty() && message.toolCallId == null && message.toolCallInfo == null &&
                message.imageBase64List.isEmpty() && message.videoFileUri == null && message.attachments.isEmpty() &&
                message.artifactIds.isEmpty() && "[artifact:" !in content
    }
}
