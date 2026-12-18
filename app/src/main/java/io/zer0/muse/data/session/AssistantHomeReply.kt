package io.zer0.muse.data.session

import androidx.datastore.preferences.core.longPreferencesKey
import io.zer0.muse.data.chat.rewrite.messageTextFromParts
import io.zer0.muse.transformer.MoodSkinParser
import io.zer0.muse.transformer.InternalMarkupSanitizer

data class HomeAssistantReplyRow(val id: String, val content: String, val hasMedia: Boolean)
data class HomeAssistantReplyPart(val messageId: String, val text: String)
data class HomeAssistantReadTarget(val id: String, val role: String)

internal fun HomeAssistantReplyRow.hasAssistantHomeReply(projectParts: Boolean, parts: Sequence<String> = emptySequence()): Boolean {
    val display = if (projectParts) messageTextFromParts(content, parts) else MoodSkinParser.extract(content, null).second
    return !MessageMarkers.isMissingVisibleReply(display) &&
        (hasMedia || InternalMarkupSanitizer.displayContent(display).isNotBlank())
}

internal val homeAssistantUnreadSince = longPreferencesKey("assistant_home_unread_since")
