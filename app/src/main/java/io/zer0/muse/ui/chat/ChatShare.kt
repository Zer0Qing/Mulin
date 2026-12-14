package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.markdown.withoutNativeTaskCards
import io.zer0.muse.util.ShareIntentHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal data class ChatSessionExportRequest(
    val sessionId: String,
    val title: String,
    val switchToken: Int,
    val generation: Long,
    val selection: io.zer0.muse.data.chat.ConversationTree,
)

internal fun chatShareBody(content: String, isUser: Boolean): String = if (isUser) {
    InternalMarkupSanitizer.stripCardState(content)
} else {
    withoutNativeTaskCards(InternalMarkupSanitizer.exportContent(content)).trimEnd()
}

internal fun canForwardChatMessage(message: UIMessage, body: String): Boolean =
    (message.role == MessageRole.USER || message.role == MessageRole.ASSISTANT) &&
        message.toolCallInfo == null && message.toolCalls.isNullOrEmpty() && body.isNotBlank()

@Composable
internal fun rememberSingleMessageShare(messageId: String, body: String): () -> Unit = key(messageId, body) {
    // Keep the confirmation and its work bound to the original message version and screen.
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val label = stringResource(R.string.chat_share_message_text)
    var pendingFile by remember { mutableStateOf<ByteArray?>(null) }
    var preparing by remember { mutableStateOf(false) }

    fun confirmFileShare() {
        val bytes = pendingFile ?: return
        pendingFile = null
        preparing = true
        scope.launch {
            try {
                shareConfirmedMessageFile(context, bytes, label)
            } finally {
                preparing = false
            }
        }
    }

    if (pendingFile != null) {
        MuseDialog(
            onDismissRequest = { pendingFile = null },
            title = stringResource(R.string.ux91_shareone_file_title),
            content = {
                Text(
                    text = stringResource(R.string.ux91_shareone_file_scope),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            },
            confirmText = stringResource(R.string.ux91_shareone_choose_recipient),
            onConfirm = ::confirmFileShare,
        )
    }

    val share: () -> Unit = {
        if (!preparing && pendingFile == null && body.isNotBlank()) {
            preparing = true
            scope.launch {
                try {
                    val bytes = withContext(Dispatchers.IO) { body.encodeToByteArray() }
                    if (ShareIntentHelper.requiresFileForText(bytes.size)) {
                        pendingFile = bytes
                    } else {
                        shareChatMessageText(context, body, label)
                    }
                } finally {
                    preparing = false
                }
            }
        }
    }
    share
}

private suspend fun shareConfirmedMessageFile(context: Context, bytes: ByteArray, label: String) {
    resultOf {
        withContext(Dispatchers.IO) {
            val directory = File(context.cacheDir, "export").apply { mkdirs() }
            val file = File.createTempFile("Mulin-message-", ".txt", directory)
            var chooserStarted = false
            try {
                file.writeBytes(bytes)
                val intent = ShareIntentHelper.buildFileIntent(context, file, "text/plain", label)
                withContext(Dispatchers.Main.immediate) {
                    chooserStarted = ShareIntentHelper.tryStartChooser(context, intent, label)
                }
                chooserStarted
            } finally {
                // Keep a launched copy readable for the recipient. Remove failed or abandoned copies.
                if (!chooserStarted && !file.delete()) {
                    Logger.w("ChatShare", "Could not remove unused message share file")
                }
            }
        }
    }.onSuccess { chooserStarted ->
        if (!chooserStarted) MuseToast.show(context.getString(R.string.tool_share_failed))
    }.onError { _, error ->
        reportSharePreparationFailure(context, error)
    }
}

internal suspend fun shareChatMessageText(context: Context, text: String, label: String) {
    if (text.isBlank()) return
    resultOf {
        withContext(Dispatchers.IO) {
            ShareIntentHelper.buildTextOrFileIntent(context, "text/plain", text, label, "Mulin-message", "txt")
        }
    }.onSuccess { intent ->
        ShareIntentHelper.startChooserSafely(context, intent, label)
    }.onError { _, error ->
        reportSharePreparationFailure(context, error)
    }
}

private fun reportSharePreparationFailure(context: Context, error: Throwable?) {
    Logger.w("ChatShare", "Could not prepare chat message: " + error?.javaClass?.simpleName)
    MuseToast.show(context.getString(R.string.tool_share_failed))
}
