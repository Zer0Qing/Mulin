package io.zer0.muse.data.assistant

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class AvatarDraft(val file: File, val extension: String)

internal sealed interface AvatarPreparation {
    data class Ready(val draft: AvatarDraft) : AvatarPreparation
    data object Unreadable : AvatarPreparation
    data object TooLarge : AvatarPreparation
}

internal object AvatarStorage {
    private const val TAG = "AssistantAvatar"
    internal const val MAX_AVATAR_MIB = 10
    private const val MAX_AVATAR_BYTES = MAX_AVATAR_MIB * 1024L * 1024L
    private const val VALIDATION_SIDE = 512
    private const val AVATAR_DIR = "avatars"
    private val managedName = Regex("assistant_[A-Za-z0-9_ -]+\\.(?:jpg|jpeg|png|webp|gif|heic|avif|bmp)")

    suspend fun prepare(context: Context, uri: Uri): AvatarPreparation {
        return try {
            val input = context.contentResolver.openInputStream(uri) ?: return AvatarPreparation.Unreadable
            input.use { prepare(context.cacheDir, it) }
        } catch (error: IOException) {
            Logger.w(TAG, "Could not read the selected avatar", error)
            AvatarPreparation.Unreadable
        } catch (error: SecurityException) {
            Logger.w(TAG, "Selected avatar is no longer accessible", error)
            AvatarPreparation.Unreadable
        }
    }

    internal suspend fun prepare(cacheDir: File, input: InputStream): AvatarPreparation {
        val directory = File(cacheDir, "assistant_avatar_drafts")
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create an avatar preview directory" }
        val file = File.createTempFile("preview_", ".image", directory)
        var prepared = false
        try {
            var count = 0L
            val context = currentCoroutineContext()
            file.outputStream().use { output ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    context.ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    count += read
                    if (count > MAX_AVATAR_BYTES) return AvatarPreparation.TooLarge
                    output.write(buffer, 0, read)
                }
            }
            val extension = validateImage(file) ?: return AvatarPreparation.Unreadable
            prepared = true
            return AvatarPreparation.Ready(AvatarDraft(file, extension))
        } catch (error: OutOfMemoryError) {
            Logger.w(TAG, "Could not decode the selected avatar", error)
            return AvatarPreparation.Unreadable
        } finally {
            if (!prepared) removeFile(file)
        }
    }

    fun promote(context: Context, draft: AvatarDraft): String {
        val directory = File(context.filesDir, AVATAR_DIR)
        val image = File(directory, "assistant_${UUID.randomUUID()}.${draft.extension}")
        AtomicFileStore.write(image) { output ->
            draft.file.inputStream().use { it.copyTo(output) }
        }
        return image.absolutePath
    }

    fun managedFile(context: Context, path: String): File? {
        val absolute = if (path.startsWith("file://")) Uri.parse(path).path.orEmpty() else path
        val file = File(absolute)
        if (!file.isAbsolute) return null
        return try {
            val directory = File(context.filesDir, AVATAR_DIR).canonicalFile
            val canonical = file.canonicalFile
            file.absoluteFile.takeIf {
                file.parentFile?.canonicalFile == directory && canonical.parentFile == directory &&
                    canonical.name == file.name && managedName.matches(file.name)
            }
        } catch (error: IOException) {
            Logger.w(TAG, "Could not verify avatar file ownership", error)
            null
        }
    }

    fun removeFile(file: File) {
        try {
            if (file.exists() && !file.delete()) Logger.w(TAG, "Could not clean up an unused avatar file")
        } catch (error: SecurityException) {
            Logger.w(TAG, "Cleanup of an unused avatar file was denied", error)
        }
    }

    private fun validateImage(file: File): String? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (longest / sample > VALIDATION_SIDE) sample *= 2
        val decoded = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        decoded.recycle()
        return when (bounds.outMimeType) {
            "image/png" -> "png"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            "image/heif", "image/heic" -> "heic"
            "image/avif" -> "avif"
            "image/bmp", "image/x-ms-bmp" -> "bmp"
            else -> "jpg"
        }
    }
}
