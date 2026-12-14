package io.zer0.muse.ui.chat

import kotlin.uuid.Uuid

internal fun ChatUiState.afterMessageRemoval(removed: Set<Uuid>, removedTexts: Set<String>, allHistory: Boolean): ChatUiState {
    val resetReply = allHistory || replyingTo?.id in removed
    val history = if (allHistory) emptyList() else inputHistory.filterNot(removedTexts::contains)
    val exitHistory = inputHistoryIndex != null && (allHistory || history != inputHistory)
    val typed = if (exitHistory) inputHistoryDraft.orEmpty() else input
    return copy(
        input = typed,
        hasDraft = hasDraft && (!resetReply || typed.isNotBlank() || pendingImages.isNotEmpty() || pendingDocuments.isNotEmpty()),
        inputHistory = history,
        inputHistoryIndex = inputHistoryIndex.takeUnless { exitHistory },
        pinnedMessageContent = pinnedMessageContent.takeUnless { allHistory || pinnedMessageId in removed },
        sendQueue = sendQueue.map { item ->
            if (item.sessionId == effectiveChatSessionId(this) && (allHistory || item.replySource?.id in removed)) {
                item.copy(replySource = null, replyOverride = null)
            } else {
                item
            }
        },
        replyingTo = replyingTo.takeUnless { resetReply },
        replyQuoteOverride = replyQuoteOverride.takeUnless { resetReply },
    )
}
