package io.zer0.muse.widget

internal enum class WidgetChatPreviewMode(val preferenceValue: String) {
    NAME_ONLY("name_only"),
    RECENT_REPLY("recent_reply");

    companion object {
        fun fromPreference(value: String?): WidgetChatPreviewMode =
            entries.firstOrNull { it.preferenceValue == value } ?: NAME_ONLY
    }
}

internal data class WidgetChatConfig(val assistantId: String, val mode: WidgetChatPreviewMode)

internal data class WidgetChatReplyTarget(val sessionId: String, val messageId: String)

internal data class WidgetChatClickTarget(val assistantId: String, val reply: WidgetChatReplyTarget?)

internal suspend fun resolveWidgetChatTarget(
    config: WidgetChatConfig,
    clickedAssistantId: String?,
    clickedReply: WidgetChatReplyTarget?,
    isReplyVisible: suspend (WidgetChatReplyTarget) -> Boolean,
): WidgetChatClickTarget? {
    if (clickedAssistantId != config.assistantId) return null
    val reply = clickedReply?.takeIf { config.mode == WidgetChatPreviewMode.RECENT_REPLY && isReplyVisible(it) }
    return WidgetChatClickTarget(config.assistantId, reply)
}
