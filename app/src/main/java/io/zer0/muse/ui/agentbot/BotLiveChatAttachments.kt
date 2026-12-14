package io.zer0.muse.ui.agentbot

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import io.zer0.ai.core.AttachmentRef
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.ui.chat.ChatDocumentCoordinator
import io.zer0.muse.workspace.WorkspaceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal suspend fun importBotLiveAttachment(
    workspace: WorkspaceManager,
    context: Context,
    uri: Uri,
    generation: Long,
    isCurrent: suspend () -> Boolean,
    attach: (AttachmentRef) -> Unit,
): Boolean {
    if (uri.scheme != "content" || !isCurrent()) return false
    var stored: WorkspaceManager.FileImportResult.Success? = null
    var attached = false
    try {
        val attachment = withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                ?: context.getString(R.string.chat_doc_default_name)
            val mime = resolver.getType(uri) ?: "application/octet-stream"
            val target = ChatDocumentCoordinator.ATTACHMENT_DIR
            if (!isCurrent() || workspace.mkdir(target) is WorkspaceManager.OpResult.Error) return@withContext null
            val saved = workspace.importFile(uri, target, name) as? WorkspaceManager.FileImportResult.Success
                ?: return@withContext null
            stored = saved
            AttachmentRef(
                name = saved.relativePath.substringAfterLast('/'), mimeType = mime,
                size = saved.bytes, workspacePath = saved.relativePath,
            )
        } ?: return false
        if (!isCurrent()) return false
        attach(attachment)
        attached = true
        return true
    } finally {
        val unusedPath = stored?.relativePath
        if (!attached && unusedPath != null) {
            withContext(NonCancellable) {
                if (!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation) {
                    resultOf { workspace.delete(unusedPath) }.onError { _, error ->
                        Logger.w("BotLiveChat", "Could not remove an unfinished attachment: ${error?.javaClass?.simpleName}")
                    }
                }
            }
        }
    }
}
