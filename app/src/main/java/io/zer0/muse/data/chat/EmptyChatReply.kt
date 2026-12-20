package io.zer0.muse.data.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage

internal fun UIMessage.isEmptyChatReply(): Boolean = role == MessageRole.ASSISTANT && content.isBlank() && reasoning.isNullOrBlank() &&
    io.zer0.muse.data.session.MessageMarkers.restartInterruption(reasoningReceiptJson) == null &&
    thinkingSignature.isNullOrBlank() && thinkingEncryptedContent.isNullOrBlank() &&
    mood.isNullOrBlank() && moodSkin.isNullOrBlank() && reflection.isNullOrBlank() &&
    imageBase64List.isEmpty() && imageUrls.isEmpty() && videoFileUri == null && voiceUri == null &&
    toolCalls.isNullOrEmpty() && toolCallInfo == null && callReceipt == null &&
    artifactIds.isEmpty() && attachments.isEmpty() && citationUrls.isEmpty() && ragCitations.isEmpty() &&
    translations.isEmpty() && quotedContent == null && reaction == null && !favorite
