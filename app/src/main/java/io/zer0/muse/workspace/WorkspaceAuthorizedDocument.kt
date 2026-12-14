package io.zer0.muse.workspace

import android.content.Context
import android.net.Uri
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.muse.doc.DocumentParser
import io.zer0.muse.doc.OfficePreviewFormat
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal object WorkspaceAuthorizedDocument {
    private const val MAX_SOURCE_BYTES = 10L * 1024 * 1024
    private val parser by lazy { DocumentParser() }

    suspend fun text(context: Context, uri: Uri, file: WorkspaceFileVersion): String? {
        val office = OfficePreviewFormat.from(file.name, file.mimeType)
        val extension = office?.extension ?: if (file.name.endsWith(".pdf", ignoreCase = true)) "pdf" else return null
        if (file.bytes !in 1L..MAX_SOURCE_BYTES) return null
        val job = currentCoroutineContext()
        val copy = File.createTempFile("read-authorized-", ".$extension", context.cacheDir)
        try {
            val source = context.contentResolver.openInputStream(uri) ?: return null
            source.use { input ->
                copy.outputStream().use { output -> copyWorkspaceStream(input, output, MAX_SOURCE_BYTES) { job.ensureActive() } }
            }
            if (Hashing.sha256Hex(copy) != file.sha256) throw WorkspaceIoException("The authorized file changed during the read")
            val frozen = Uri.fromFile(copy)
            val result = if (office == null) parser.parseResult(frozen, context) else {
                parser.parseOfficePreview(frozen, office, context) { job.ensureActive() }
            }
            return result.onError { _, error -> Logger.w("WorkspaceDocument", "Could not extract text from the authorized file", error) }
                .getOrNull()?.takeIf(String::isNotBlank)
        } finally {
            if (!copy.delete() && copy.exists()) Logger.w("WorkspaceDocument", "Could not remove the private parsing copy")
        }
    }
}
