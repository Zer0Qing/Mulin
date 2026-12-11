package io.zer0.muse.ui.chat

import android.content.Context
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.markdown.withoutNativeTaskCards
import io.zer0.muse.util.ShareIntentHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class ChatSessionExportRequest(
    val sessionId: String,
    val title: String,
    val switchToken: Int,
    val generation: Long,
)

internal fun chatShareBody(content: String, isUser: Boolean): String = if (isUser) {
    InternalMarkupSanitizer.stripCardState(content)
} else {
    withoutNativeTaskCards(InternalMarkupSanitizer.exportContent(content)).trimEnd()
}

internal fun canForwardChatMessage(message: UIMessage, body: String): Boolean =
    (message.role == MessageRole.USER || message.role == MessageRole.ASSISTANT) &&
        message.toolCallInfo == null && message.toolCalls.isNullOrEmpty() && body.isNotBlank()

internal suspend fun shareChatMessageText(context: Context, text: String, label: String) {
    if (text.isBlank()) return
    resultOf {
        withContext(Dispatchers.IO) {
            ShareIntentHelper.buildTextOrFileIntent(context, "text/plain", text, label, "Mulin-message", "txt")
        }
    }.onSuccess { intent ->
        ShareIntentHelper.startChooserSafely(context, intent, label)
    }.onError { _, error ->
        Logger.w("ChatShare", "Could not prepare chat message: " + error?.javaClass?.simpleName)
        MuseToast.show(context.getString(R.string.tool_share_failed))
    }
}
