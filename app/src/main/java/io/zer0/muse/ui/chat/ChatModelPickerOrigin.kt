package io.zer0.muse.ui.chat

internal data class ChatModelPickerOrigin(
    val sessionId: String,
    val isAgentMode: Boolean,
    val assistantId: String,
    val assistantCreatedAt: Long?,
    val switchToken: Int,
    val restoreGeneration: Long,
)
