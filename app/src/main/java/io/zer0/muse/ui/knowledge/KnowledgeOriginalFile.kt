package io.zer0.muse.ui.knowledge

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.net.toUri
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

internal enum class OriginalFileResult { Opened, Unavailable, NoViewer, Dismissed }

internal fun KnowledgeDocEntity.originalFileUri(context: Context): Uri? =
    filePath.toUri().takeIf {
        it.scheme == "content" && !it.authority.isNullOrBlank() && it.authority != "${context.packageName}.fileprovider"
    }

internal suspend fun openKnowledgeOriginal(
    context: Context,
    document: KnowledgeDocEntity,
    isCurrent: () -> Boolean,
    launch: (Intent) -> Unit = { context.startActivity(it) },
): OriginalFileResult {
    val uri = document.originalFileUri(context) ?: return OriginalFileResult.Unavailable
    val mimeType = withContext(Dispatchers.IO) {
        resultOf {
            val resolver = context.contentResolver
            checkNotNull(resolver.openInputStream(uri)).use { }
            resolver.getType(uri)?.takeUnless { it == "application/octet-stream" }
                ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(document.fileType.lowercase(Locale.ROOT))
                ?: "*/*"
        }
    }.onError { _, error -> Logger.w("KnowledgeOriginalFile", "Could not read the document source", error) }.getOrNull()
        ?: return OriginalFileResult.Unavailable
    if (!isCurrent()) return OriginalFileResult.Dismissed
    return try {
        launch(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        OriginalFileResult.Opened
    } catch (error: ActivityNotFoundException) {
        Logger.w("KnowledgeOriginalFile", "No activity can open the document", error)
        OriginalFileResult.NoViewer
    } catch (error: SecurityException) {
        Logger.w("KnowledgeOriginalFile", "The document grant is no longer available", error)
        OriginalFileResult.Unavailable
    }
}
