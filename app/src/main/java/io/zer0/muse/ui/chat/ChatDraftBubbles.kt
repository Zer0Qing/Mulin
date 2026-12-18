package io.zer0.muse.ui.chat

import io.zer0.ai.core.AttachmentRef
import io.zer0.ai.core.UIMessage
import io.zer0.ai.core.UserBubblePart
import io.zer0.muse.ui.common.media.unmatchedChatImages

internal data class ChatDraftSplitPreview(
    val recipient: String,
    val composer: ComposerDraftSnapshot,
    val bubbles: List<String>,
)

internal fun ChatUiState.currentComposerSnapshot() = ComposerDraftSnapshot(
    input = input,
    images = pendingImages,
    documents = pendingDocuments,
    replyingTo = replyingTo,
    replyQuoteOverride = replyQuoteOverride,
)

internal data class QueuedChatTurn(
    val text: String,
    val images: List<String>,
    val attachments: List<AttachmentRef>,
    val bubbles: List<UserBubblePart>,
)

internal fun assembleQueuedChatTurn(messages: List<PendingMessage>): QueuedChatTurn {
    val parts = messages.map { message ->
        UserBubblePart(
            content = message.outgoingText(),
            imageCount = message.images.size,
            attachmentCount = message.documents.size,
            replyToMessageId = message.replySource?.id?.toString(),
        )
    }
    return QueuedChatTurn(
        text = parts.joinToString("\n\n", transform = UserBubblePart::content),
        images = messages.flatMap(PendingMessage::images),
        attachments = messages.flatMap { it.documents.map(PendingDocument::toAttachmentRef) },
        bubbles = parts.takeIf { it.size > 1 }.orEmpty(),
    )
}

internal data class SentUserBubble(
    val body: String,
    val quote: String?,
    val replyToMessageId: String?,
    val images: List<String>,
    val attachments: List<AttachmentRef>,
)

internal fun UIMessage.hasUserBubbleText(): Boolean = userBubbles.size > 1 &&
    userBubbles.joinToString("\n\n", transform = UserBubblePart::content) == content

internal fun UIMessage.sentUserBubbles(
    displayBodies: Map<String, String> = emptyMap(),
    hiddenBodyText: String = "",
): List<SentUserBubble> = sentUserBubbles(displayBodies, hiddenBodyText, imageUrls)

internal fun UIMessage.sentUserBubbles(
    displayBodies: Map<String, String> = emptyMap(),
    hiddenBodyText: String = "",
    imageLinks: List<String>,
): List<SentUserBubble> {
    if (!hasUserBubbleText()) return emptyList()
    val expectedImages = userBubbles.sumOf(UserBubblePart::imageCount)
    val links = imageLinks.filter(String::isNotBlank)
    val hasEncodedSlots = expectedImages == imageBase64List.size
    val storedSlots = if (hasEncodedSlots) imageBase64List else imageLinks + unmatchedChatImages(imageBase64List, links)
    val extraLinks = if (hasEncodedSlots) unmatchedChatImages(links, storedSlots) else emptyList()
    // Extra links have no segment indices; keep the stored slots on their original segments.
    val firstImageSegment = userBubbles.indexOfFirst { it.imageCount > 0 }.coerceAtLeast(0)
    var imageStart = 0
    var attachmentStart = 0
    val bubbles = userBubbles.mapIndexed { index, part ->
        if (part.imageCount !in 0..(storedSlots.size - imageStart) ||
            part.attachmentCount !in 0..(attachments.size - attachmentStart)
        ) {
            return emptyList()
        }
        val imageEnd = imageStart + part.imageCount
        val attachmentEnd = attachmentStart + part.attachmentCount
        val visible = io.zer0.muse.knowledge.retrieval.KnowledgeDocumentSelection.displayText(part.content)
        val (quote, body) = parseQuotedContent(visible)
        SentUserBubble(
            body = displayBodies[part.content]?.ifBlank { hiddenBodyText }
                ?: io.zer0.muse.transformer.InternalMarkupSanitizer.stripCardState(body),
            quote = quote,
            replyToMessageId = part.replyToMessageId,
            images = extraLinks.takeIf { index == firstImageSegment }.orEmpty() +
                storedSlots.subList(imageStart, imageEnd).filter(String::isNotBlank),
            attachments = attachments.subList(attachmentStart, attachmentEnd),
        ).also {
            imageStart = imageEnd
            attachmentStart = attachmentEnd
        }
    }
    return bubbles.takeIf { imageStart == storedSlots.size && attachmentStart == attachments.size }.orEmpty()
}
