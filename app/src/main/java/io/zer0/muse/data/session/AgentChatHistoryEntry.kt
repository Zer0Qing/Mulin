package io.zer0.muse.data.session

data class AgentChatHistoryEntry(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val lastMessagePreview: String,
)
