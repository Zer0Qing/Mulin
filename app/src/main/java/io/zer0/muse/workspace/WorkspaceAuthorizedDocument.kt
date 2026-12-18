package io.zer0.muse.workspace

import android.content.Context
import android.net.Uri
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.muse.doc.DocumentParser
import io.zer0.muse.doc.OfficePreviewFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal object WorkspaceAuthorizedDocument {
    private const val MAX_SOURCE_BYTES = 10L * 1024 * 1024
    private val parser by lazy { DocumentParser() }

    suspend fun text(
        context: Context, uri: Uri, file: WorkspaceFileVersion, sessionId: String, assistantId: String,
        stillAuthorized: suspend () -> Boolean,
    ): String? {
        val office = OfficePreviewFormat.from(file.name, file.mimeType)
        val extension = office?.extension ?: if (file.name.endsWith(".pdf", ignoreCase = true)) "pdf" else return null
        if (file.bytes !in 1L..MAX_SOURCE_BYTES) return null
        val job = currentCoroutineContext()
        return try {
            WorkspaceSessionTempFiles.forContext(context).use(assistantId, sessionId, file.identity, extension) { copy, current ->
                if (!current() || !stillAuthorized()) return@use null
                val source = context.contentResolver.openInputStream(uri) ?: return@use null
                source.use { input ->
                    copy.outputStream().use { output ->
                        copyWorkspaceStream(input, output, MAX_SOURCE_BYTES) {
                            job.ensureActive()
                            if (!current()) throw WorkspaceIoException("会话已切换")
                        }
                    }
                }
                if (!current() || !stillAuthorized() || Hashing.sha256Hex(copy) != file.sha256) return@use null
                val frozen = Uri.fromFile(copy)
                val result = if (office == null) parser.parseResult(frozen, context) else {
                    parser.parseOfficePreview(frozen, office, context) { job.ensureActive() }
                }
                if (!current() || !stillAuthorized()) return@use null
                result.onError { _, error -> Logger.w("WorkspaceDocument", "Could not extract text from the authorized file", error) }
                    .getOrNull()?.takeIf(String::isNotBlank)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w("WorkspaceDocument", "无法读取授权文件的临时副本", error)
            null
        }
    }
}
