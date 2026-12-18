package io.zer0.muse.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.transformer.MoodSkinParser
import io.zer0.muse.ui.common.feedback.MuseToast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun messageCopyText(message: UIMessage): String {
    if (message.toolCallInfo != null) return ""
    val isUser = message.role == MessageRole.USER
    val body = chatShareBody(message.content, isUser)
    val quote = message.quotedContent?.takeIf { isUser && it.isNotBlank() } ?: return body
    return if (parseQuotedContent(body).first?.trim() == quote.trim()) body else buildQuotedContent(quote, body)
}

internal fun messageReasoningCopyText(message: UIMessage): String =
    if (message.role == MessageRole.ASSISTANT) MoodSkinParser.cleanForExport(message.reasoning.orEmpty()) else ""

internal fun selectedMessageCopyText(messages: List<UIMessage>, selectedIds: Set<String>, roleLabel: (MessageRole) -> String): String =
    messages.asSequence()
        .filter { it.id.toString() in selectedIds }
        .mapNotNull { message ->
            messageCopyText(message).takeIf(String::isNotBlank)?.let { "${roleLabel(message.role)}\n$it" }
        }
        .joinToString("\n\n")

internal suspend fun copyChatText(context: Context, text: String) {
    if (text.isBlank()) return
    val copied = resultOf {
        withContext(Dispatchers.IO) {
            val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
            val clip = ClipData.newPlainText(context.getString(R.string.app_name), text)
            clipboard.setPrimaryClip(clip)
        }
    }.onError { _, error -> Logger.w("ChatClipboard", "Could not copy chat text: " + error?.javaClass?.simpleName) }.isSuccess
    MuseToast.show(context.getString(if (copied) R.string.chat_copied_toast else R.string.chat_copy_failed))
}
