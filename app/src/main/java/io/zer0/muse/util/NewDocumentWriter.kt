package io.zer0.muse.util

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseToast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.OutputStream

/** 仅用于系统创建文档返回的新目标，不能传入用户打开的原件。 */
internal suspend fun writeCreatedDocument(context: Context, uri: Uri, failure: Int, write: suspend (OutputStream) -> Unit): Int? {
    return saveCreatedDocument(context, uri, failure) {
        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { output ->
            write(output)
            currentCoroutineContext().ensureActive()
        }
    }
}

internal suspend fun saveCreatedDocument(context: Context, uri: Uri, failure: Int, write: suspend () -> Unit): Int? {
    val resolver = context.contentResolver
    var created = false
    return saveNewOutput(
        failure = failure,
        cleanup = { created && DocumentsContract.deleteDocument(resolver, uri) },
        onInterrupted = { MuseToast.show(context.getString(R.string.workspace_export_incomplete)) },
    ) {
        check(DocumentsContract.isDocumentUri(context, uri))
        // 系统契约要求新建目标。提供方明确返回非空原件时，禁止截断或清理它。
        val size = android.provider.OpenableColumns.SIZE
        val nonEmpty = runCatching {
            resolver.query(uri, arrayOf(size), null, null, null)?.use { row ->
                val column = row.getColumnIndex(size)
                column >= 0 && row.moveToFirst() && !row.isNull(column) && row.getLong(column) > 0
            }
        }.onFailure { Logger.w("NewDocument", "Provider does not expose the initial document size", it) }
            .getOrNull() == true
        check(!nonEmpty)
        created = true
        write()
    }
}

internal suspend fun saveNewOutput(failure: Int, cleanup: () -> Boolean, onInterrupted: () -> Unit, write: suspend () -> Unit): Int? {
    var committed = false
    var removed = false
    try {
        withContext(Dispatchers.IO) {
            write()
            // 完成关闭或发布后，即使切回主线程时被取消也要保留完整文件。
            committed = true
        }
    } catch (error: Exception) {
        if (!committed) {
            removed = withContext(NonCancellable + Dispatchers.IO) {
                runCatching { cleanup() }
                    .onFailure { Logger.w("NewDocument", "Unable to remove incomplete document", it) }
                    .getOrDefault(false)
            }
        }
        if (error is CancellationException) {
            if (!committed && !removed) onInterrupted()
            throw error
        }
        Logger.w("NewDocument", "Could not finish document", error)
        return if (removed) failure else R.string.workspace_export_incomplete
    }
    return null
}
