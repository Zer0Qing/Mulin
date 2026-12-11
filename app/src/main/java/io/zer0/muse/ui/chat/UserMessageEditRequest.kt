package io.zer0.muse.ui.chat

import io.zer0.ai.core.UIMessage
import io.zer0.muse.transformer.InternalMarkupSanitizer

internal data class UserMessageEditRequest(
    val source: UIMessage,
    val sessionId: String,
    val switchToken: Int,
    val storageGeneration: Long,
) {
    private val visibleContent = InternalMarkupSanitizer.displayContent(source.content)
    private val parsed = parseQuotedContent(visibleContent)
    val quote: String? = source.quotedContent ?: parsed.first
    val initialText: String = parsed.second

    fun editedContent(input: String): String? {
        val text = input.trim()
        if (text == initialText.trim()) return null
        val hasAttachment = source.attachments.isNotEmpty() || source.imageBase64List.isNotEmpty() ||
            source.imageUrls.isNotEmpty() || !source.videoFileUri.isNullOrBlank() || !source.voiceUri.isNullOrBlank()
        if (text.isBlank() && !hasAttachment) return null
        return quote?.let { buildQuotedContent(it, text) } ?: text
    }
}
