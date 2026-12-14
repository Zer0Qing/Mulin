package io.zer0.muse.ui.artifact

import android.content.Context
import io.zer0.common.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.nio.file.Files

internal suspend fun writeArtifactExternalCopy(context: Context, fileName: String, bytes: ByteArray): File =
    writeArtifactExternalCopy(context, fileName) { it.write(bytes) }

internal suspend fun writeArtifactExternalCopy(
    context: Context,
    fileName: String,
    forSave: Boolean = false,
    write: suspend (OutputStream) -> Unit,
): File {
    var created: File? = null
    try {
        return withContext(Dispatchers.IO) {
            require(fileName.isNotBlank() && fileName != "." && fileName != ".." && fileName.none { it == '/' || it == '\\' })
            val cache = File(context.cacheDir, "artifact_open")
            check(cache.isDirectory || cache.mkdirs() || cache.isDirectory)
            // Receivers may read a granted URI after another export of the same title.
            val directory = Files.createTempDirectory(cache.toPath(), if (forSave) "save-" else "copy-").toFile()
            val file = File(directory, fileName)
            created = file
            file.outputStream().use { write(it) }
            file
        }
    } catch (error: Throwable) {
        created?.let { file -> withContext(NonCancellable + Dispatchers.IO) { removeCopy(file) } }
        throw error
    }
}

private fun removeCopy(file: File) {
    if ((file.exists() && !file.delete()) || file.parentFile?.delete() != true) {
        Logger.w("ArtifactExternalCopy", "无法清理产物副本")
    }
}

// 保存副本只属于本次选择器，分享和外部打开的副本仍由接收方异步读取。
internal suspend fun consumeArtifactSave(context: Context, path: String, consume: suspend (File) -> Unit) {
    try {
        withContext(Dispatchers.IO) { consume(checkedSaveFile(context, path)) }
    } finally {
        withContext(NonCancellable + Dispatchers.IO) {
            runCatching { removeCopy(checkedSaveFile(context, path)) }
                .onFailure { Logger.w("ArtifactExternalCopy", "无法清理保存副本", it) }
        }
    }
}

private fun checkedSaveFile(context: Context, path: String): File {
    val file = File(path).canonicalFile
    val directory = requireNotNull(file.parentFile)
    check(directory.parentFile == File(context.cacheDir, "artifact_open").canonicalFile && directory.name.startsWith("save-"))
    return file
}
