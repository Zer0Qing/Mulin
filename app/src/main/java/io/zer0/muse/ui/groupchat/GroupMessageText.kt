package io.zer0.muse.ui.groupchat

import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.ui.chat.StickerMarkup
import io.zer0.muse.ui.chat.chatShareBody

internal fun groupMessageText(message: GroupChatMessageEntity): String =
    groupMessageText(message.body, message.senderType, message.messageType)

internal fun groupMessageText(content: String, senderType: String, messageType: String): String {
    val isUser = senderType == "user"
    val body = chatShareBody(content, isUser)
    return if (!isUser && messageType == "normal") {
        StickerMarkup.split(body).filterIsInstance<StickerMarkup.Segment.Text>().joinToString("\n\n") { it.text }
    } else {
        body
    }
}

internal fun selectedGroupMessageText(messages: List<GroupChatMessageEntity>, selected: Set<String>): String =
    messages.asSequence()
        .filter { it.id in selected }
        .mapNotNull { message ->
            groupMessageText(message).takeIf(String::isNotBlank)?.let { "${message.senderName}: $it" }
        }
        .joinToString("\n\n")
