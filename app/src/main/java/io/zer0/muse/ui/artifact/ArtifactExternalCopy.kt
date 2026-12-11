package io.zer0.muse.ui.artifact

import android.content.Context
import io.zer0.common.Logger
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal suspend fun writeArtifactExternalCopy(context: Context, fileName: String, bytes: ByteArray): File =
    withContext(Dispatchers.IO) {
        require(fileName.isNotBlank() && fileName != "." && fileName != ".." && fileName.none { it == '/' || it == '\\' })
        val cache = File(context.cacheDir, "artifact_open")
        check(cache.isDirectory || cache.mkdirs() || cache.isDirectory)
        // Receivers may read a granted URI after another export of the same title.
        val directory = Files.createTempDirectory(cache.toPath(), "copy-").toFile()
        val file = File(directory, fileName)
        try {
            file.writeBytes(bytes)
            file
        } catch (error: IOException) {
            if ((file.exists() && !file.delete()) || !directory.delete()) {
                Logger.w("ArtifactExternalCopy", "无法清理未完成的产物副本")
            }
            throw error
        }
    }
