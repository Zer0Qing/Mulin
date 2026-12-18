package io.zer0.muse.data.groupchat

data class GroupChatRevisionSource(
    val id: String,
    val senderId: String,
    val body: String,
    val timestamp: Long,
)

data class GroupChatRevisionLine(
    val senderName: String,
    val body: String,
    val senderType: String,
    val messageType: String,
)
