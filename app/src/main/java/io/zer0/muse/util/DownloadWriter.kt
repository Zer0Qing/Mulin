package io.zer0.muse.util

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import io.zer0.common.Logger
import java.io.File
import java.io.IOException

internal class IncompleteDownload(cause: Throwable) : IOException(cause)

internal fun publishDownload(write: () -> Unit, publish: () -> Int, remove: () -> Boolean) {
    try {
        write()
        check(publish() == 1)
    } catch (failure: Exception) {
        val removed = runCatching { remove() }
            .onFailure { Logger.w("Downloads", "Cleanup failed", it) }.getOrDefault(false)
        if (!removed) throw IncompleteDownload(failure)
        throw failure
    }
}

@RequiresApi(Build.VERSION_CODES.Q)
internal fun writePendingDownload(resolver: ContentResolver, filename: String, mime: String, directory: String, bytes: ByteArray): Uri {
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, filename)
        put(MediaStore.Downloads.MIME_TYPE, mime)
        put(MediaStore.Downloads.RELATIVE_PATH, directory)
        put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
    publishDownload(
        write = { checkNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) } },
        publish = {
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        },
        remove = { resolver.delete(uri, null, null) == 1 },
    )
    return uri
}

internal fun writeUniqueDownload(directory: File, filename: String, bytes: ByteArray): File {
    require(File(filename).name == filename && filename !in setOf("", ".", ".."))
    check(directory.isDirectory || directory.mkdirs())
    val dot = filename.lastIndexOf('.').takeIf { it > 0 } ?: filename.length
    var file = File(directory, filename)
    var index = 1
    while (!file.createNewFile()) {
        file = File(directory, filename.take(dot) + "(" + index++ + ")" + filename.drop(dot))
    }
    publishDownload(write = { file.writeBytes(bytes) }, publish = { 1 }, remove = file::delete)
    return file
}
