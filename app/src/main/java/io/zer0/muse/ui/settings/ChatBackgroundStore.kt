package io.zer0.muse.ui.settings

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.backup.BackupBinaryFiles
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.data.ChatBackgroundSelection
import io.zer0.muse.data.ChatBackgroundTarget
import io.zer0.muse.data.ChatBackgroundUpdate
import io.zer0.muse.data.SettingsRepository
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal enum class ChatBackgroundResult {
    SAVED, STALE, UNREADABLE, TOO_LARGE, FAILED,
}

internal object ChatBackgroundStore {
    private const val TAG = "ChatBackground"
    internal const val MAX_IMAGE_MIB = 32
    private const val MAX_IMAGE_BYTES = MAX_IMAGE_MIB * 1024L * 1024L
    private const val MAX_SIDE = 1920
    private const val JPEG_QUALITY = 82

    suspend fun update(
        context: Context,
        settings: SettingsRepository,
        selection: ChatBackgroundSelection,
        image: Uri?,
    ): ChatBackgroundResult = withContext(Dispatchers.IO) {
        var replacement: File? = null
        var committed = false
        try {
            if (image != null) {
                val temp = File.createTempFile("chat_background_input_", ".image", context.cacheDir)
                try {
                    val copied = copyImage(context, image, temp)
                    if (copied != ChatBackgroundResult.SAVED) return@withContext copied
                    val bitmap = decodeImage(temp) ?: return@withContext ChatBackgroundResult.UNREADABLE
                    try {
                        currentCoroutineContext().ensureActive()
                        val random = UUID.randomUUID()
                        val target = File(
                            context.filesDir,
                            "${fileStem(selection.target)}_${random.mostSignificantBits.toULong()}${random.leastSignificantBits.toULong()}.jpg",
                        )
                        replacement = target
                        AtomicFileStore.write(target) { output ->
                            check(bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)) {
                                "Could not encode the chat background"
                            }
                        }
                    } finally {
                        bitmap.recycle()
                    }
                } finally {
                    deleteFile(temp)
                }
            }
            currentCoroutineContext().ensureActive()
            // Publishing the reference and collecting the previous file finish even when the screen closes.
            withContext(NonCancellable) {
                val path = replacement?.let { Uri.fromFile(it).toString() }
                when (val update = settings.updateChatBackground(selection, path)) {
                    is ChatBackgroundUpdate.Applied -> {
                        committed = true
                        if (!ProcessWriteGate.restoring && ProcessWriteGate.generation == selection.generation) {
                            discardPrevious(context.filesDir, selection.previous, update.referencedPaths)
                        }
                        ChatBackgroundResult.SAVED
                    }
                    ChatBackgroundUpdate.Stale -> ChatBackgroundResult.STALE
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: OutOfMemoryError) {
            Logger.w(TAG, "Could not allocate a background bitmap", error)
            ChatBackgroundResult.UNREADABLE
        } catch (error: Exception) {
            Logger.w(TAG, "Could not update the chat background", error)
            ChatBackgroundResult.FAILED
        } finally {
            if (!committed) replacement?.let(::deleteFile)
        }
    }

    private suspend fun copyImage(context: Context, image: Uri, destination: File): ChatBackgroundResult {
        return try {
            val source = context.contentResolver.openInputStream(image) ?: return ChatBackgroundResult.UNREADABLE
            var total = 0L
            val coroutineContext = currentCoroutineContext()
            source.use { input ->
                destination.outputStream().use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > MAX_IMAGE_BYTES) return ChatBackgroundResult.TOO_LARGE
                        output.write(buffer, 0, read)
                    }
                }
            }
            ChatBackgroundResult.SAVED
        } catch (error: SecurityException) {
            Logger.w(TAG, "Image access was revoked", error)
            ChatBackgroundResult.UNREADABLE
        } catch (error: java.io.FileNotFoundException) {
            Logger.w(TAG, "The selected image is no longer available", error)
            ChatBackgroundResult.UNREADABLE
        }
    }

    private fun decodeImage(file: File): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return try {
                decodeWithOrientation(file)
            } catch (error: IOException) {
                Logger.w(TAG, "Android could not decode the selected background", error)
                null
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (longest / sample > MAX_SIDE * 2) sample *= 2
        val bitmap = BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: return null
        val (width, height) = boundedSize(bitmap.width, bitmap.height)
        if (width == bitmap.width && height == bitmap.height) return bitmap
        return try {
            Bitmap.createScaledBitmap(bitmap, width, height, true)
        } finally {
            bitmap.recycle()
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun decodeWithOrientation(file: File): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            val (width, height) = boundedSize(info.size.width, info.size.height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize(width, height)
        }

    private fun boundedSize(width: Int, height: Int): Pair<Int, Int> {
        val ratio = minOf(1f, MAX_SIDE.toFloat() / maxOf(width, height))
        return (width * ratio).roundToInt().coerceAtLeast(1) to (height * ratio).roundToInt().coerceAtLeast(1)
    }

    internal fun fileStem(target: ChatBackgroundTarget): String = when (target) {
        ChatBackgroundTarget.Default -> "chat_background"
        ChatBackgroundTarget.Dark -> "chat_background_dark"
        is ChatBackgroundTarget.Assistant -> "chat_bg_assistant_${Hashing.sha256Hex(target.id)}"
        is ChatBackgroundTarget.Conversation -> "chat_bg_session_${Hashing.sha256Hex(target.id)}"
    }

    internal fun discardPrevious(filesDir: File, previous: String?, references: List<String>) {
        if (previous == null) return
        try {
            val root = filesDir.canonicalFile
            val file = managedFile(root, previous) ?: return
            if (references.none { managedFile(root, it) == file }) deleteFile(file)
        } catch (error: IOException) {
            Logger.w(TAG, "Could not check the previous background file", error)
        } catch (error: SecurityException) {
            Logger.w(TAG, "Could not access the previous background file", error)
        }
    }

    private fun managedFile(root: File, path: String): File? {
        val source = if (path.startsWith("file://")) Uri.parse(path).path ?: return null else path
        val file = File(source)
        if (!file.isAbsolute || !BackupBinaryFiles.isAllowedRootBackground(file.name)) return null
        val canonical = file.canonicalFile
        return canonical.takeIf { file.parentFile?.canonicalFile == root && it.parentFile == root && it.name == file.name }
    }

    private fun deleteFile(file: File) {
        try {
            if (file.exists() && !file.delete()) Logger.w(TAG, "Could not remove an unused background file")
        } catch (error: SecurityException) {
            Logger.w(TAG, "Could not access an unused background file", error)
        }
    }
}
