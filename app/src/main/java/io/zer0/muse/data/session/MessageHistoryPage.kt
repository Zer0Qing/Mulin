package io.zer0.muse.data.session

import io.zer0.ai.core.UIMessage

internal data class MessageHistoryCursor(val sequence: Long, val createdAt: Long, val messageId: String)

internal data class MessageHistoryPage(val messages: List<UIMessage>, val older: MessageHistoryCursor?)

internal data class MessageContextPage(
    val messages: List<UIMessage>,
    val older: MessageHistoryCursor?,
    val newer: MessageHistoryCursor?,
)

data class MessageSearchText(
    val id: String,
    val content: String,
    val sequence: Long,
    val createdAt: Long,
) {
    internal fun cursor() = MessageHistoryCursor(sequence, createdAt, id)
}

internal fun MessageEntity.historyCursor() = MessageHistoryCursor(
    commitSeq.takeIf { it > 0 } ?: seq,
    createdAt,
    id,
)
