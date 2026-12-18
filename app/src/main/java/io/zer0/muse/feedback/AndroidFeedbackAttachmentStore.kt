package io.zer0.muse.feedback

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.content.FileProvider
import io.zer0.common.Logger
import io.zer0.muse.debug.DebugLogStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.buffer
import okio.source
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID

class AndroidFeedbackAttachmentStore(context: Context) : FeedbackAttachmentRepository {
    private val appContext = context.applicationContext
    private val directory = File(appContext.filesDir, "feedback_attachments")
    private val mailDirectory = File(appContext.cacheDir, "feedback_mail")

    suspend fun importImage(uri: Uri): ImageImportResult = withContext(Dispatchers.IO) {
        val bytes = try {
            appContext.contentResolver.openInputStream(uri)?.source()?.buffer()?.use { source ->
                source.readByteArray(minOf(sourceSize(source), FeedbackLimits.MAX_SCREENSHOT_BYTES + 1))
            }
        } catch (error: IOException) {
            Logger.w(TAG, "A selected feedback image could not be read: ${error.javaClass.simpleName}")
            null
        } catch (error: SecurityException) {
            Logger.w(TAG, "A selected feedback image was inaccessible")
            null
        } ?: return@withContext ImageImportResult.Rejected(ImageRejectReason.UNREADABLE)
        if (bytes.size > FeedbackLimits.MAX_SCREENSHOT_BYTES) {
            return@withContext ImageImportResult.Rejected(ImageRejectReason.TOO_LARGE)
        }

        val image = detectImageType(bytes) ?: return@withContext ImageImportResult.Rejected(ImageRejectReason.UNSUPPORTED)
        val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, dimensions)
        if (dimensions.outWidth <= 0 || dimensions.outHeight <= 0) {
            return@withContext ImageImportResult.Rejected(ImageRejectReason.UNSUPPORTED)
        }
        val id = UUID.randomUUID().toString()
        val attachment = store(bytes, FeedbackAttachmentKind.SCREENSHOT, "screenshot-${id.take(8)}.${image.extension}", image.mimeType)
            ?: return@withContext ImageImportResult.Rejected(ImageRejectReason.UNREADABLE)
        ImageImportResult.Added(attachment)
    }

    // Request at most one byte past the limit before allocating the image buffer.
    private fun sourceSize(source: okio.BufferedSource): Long {
        source.request(FeedbackLimits.MAX_SCREENSHOT_BYTES + 1)
        return source.buffer.size
    }

    suspend fun createDebugLogSnapshot(): DebugLogAttachResult = withContext(Dispatchers.IO) {
        if (!Logger.enabled) return@withContext DebugLogAttachResult.Disabled
        val entries = DebugLogStore.getAll()
        if (entries.isEmpty()) return@withContext DebugLogAttachResult.Empty
        val snapshot = FeedbackDebugLogExporter.build(entries)
            ?: return@withContext DebugLogAttachResult.TooLarge
        val attachment = store(snapshot.encodeToByteArray(), FeedbackAttachmentKind.DEBUG_LOG, "debug-log.txt", "text/plain")
            ?: return@withContext DebugLogAttachResult.Failed
        DebugLogAttachResult.Added(attachment)
    }

    override suspend fun verify(attachment: FeedbackAttachment): Boolean = withContext(Dispatchers.IO) {
        try {
            verifiedBytes(attachment) != null
        } catch (error: IOException) {
            Logger.w(TAG, "Feedback attachment verification failed: ${error.javaClass.simpleName}")
            false
        }
    }

    override suspend fun openInput(attachment: FeedbackAttachment): InputStream? = withContext(Dispatchers.IO) {
        fileFor(attachment)?.takeIf { it.isFile }?.let(::FileInputStream)
    }

    suspend fun readPreview(attachment: FeedbackAttachment): ByteArray? = withContext(Dispatchers.IO) {
        try {
            verifiedBytes(attachment)
        } catch (error: IOException) {
            Logger.w(TAG, "Feedback attachment preview unavailable: ${error.javaClass.simpleName}")
            null
        }
    }

    private fun verifiedBytes(attachment: FeedbackAttachment): ByteArray? {
        val limit = when (attachment.kind) {
            FeedbackAttachmentKind.SCREENSHOT -> FeedbackLimits.MAX_SCREENSHOT_BYTES
            FeedbackAttachmentKind.DEBUG_LOG -> FeedbackLimits.MAX_DEBUG_LOG_BYTES
        }
        if (attachment.sizeBytes !in 1..limit) return null
        val file = fileFor(attachment)?.takeIf { it.isFile && it.length() == attachment.sizeBytes } ?: return null
        return file.source().buffer().use { source ->
            val bytes = source.readByteArray(attachment.sizeBytes)
            bytes.takeIf { source.exhausted() && feedbackSha256(it) == attachment.sha256 }
        }
    }

    override suspend fun delete(attachment: FeedbackAttachment) = withContext(Dispatchers.IO) {
        fileFor(attachment)?.let { file ->
            if (file.exists() && !file.delete()) Logger.w(TAG, "Could not remove a feedback attachment")
        }
        Unit
    }

    override suspend fun cleanup(keepStorageNames: Set<String>) = withContext(Dispatchers.IO) {
        directory.listFiles()?.forEach { file ->
            if (file.isFile && file.name !in keepStorageNames && !file.delete()) {
                Logger.w(TAG, "Could not remove an unused feedback attachment")
            }
        }
        cleanMailCopies()
    }

    internal suspend fun prepareMailCopies(files: List<FeedbackAttachment>): FeedbackMailCopies? = withContext(Dispatchers.IO) {
        cleanMailCopies()
        // A mail client can open the attachments after the draft has changed or been cleared.
        val share = File(mailDirectory, UUID.randomUUID().toString())
        try {
            check(share.mkdirs())
            val uris = files.map { attachment ->
                val bytes = checkNotNull(verifiedBytes(attachment))
                val target = File(share, File(attachment.fileName).name)
                target.writeBytes(bytes)
                FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", target)
            }
            FeedbackMailCopies(share, uris)
        } catch (error: Exception) {
            Logger.w(TAG, "Could not prepare feedback attachments for mail: ${error.javaClass.simpleName}")
            share.deleteRecursively()
            null
        }
    }

    internal suspend fun discardMailCopies(copies: FeedbackMailCopies) = withContext(Dispatchers.IO) {
        if (!copies.directory.deleteRecursively()) Logger.w(TAG, "Could not remove unused feedback mail copies")
    }

    internal data class FeedbackMailCopies(val directory: File, val uris: List<Uri>)

    private fun cleanMailCopies() {
        val expiry = System.currentTimeMillis() - MAIL_COPY_LIFETIME_MILLIS
        mailDirectory.listFiles()?.filter { it.lastModified() < expiry }?.forEach { it.deleteRecursively() }
    }

    private fun fileFor(attachment: FeedbackAttachment): File? =
        attachment.storageName.takeIf(STORAGE_NAME::matches)?.let { File(directory, it) }

    private fun store(bytes: ByteArray, kind: FeedbackAttachmentKind, fileName: String, mimeType: String): FeedbackAttachment? {
        val id = UUID.randomUUID().toString()
        val storageName = "$id.${fileName.substringAfterLast('.')}"
        val target = File(directory, storageName)
        val temporary = File(directory, ".$storageName.tmp")
        return try {
            directory.mkdirs()
            FileOutputStream(temporary).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            if (!temporary.renameTo(target)) throw IOException("Attachment rename failed")
            FeedbackAttachment(id, kind, fileName, mimeType, bytes.size.toLong(), feedbackSha256(bytes), storageName)
        } catch (error: IOException) {
            Logger.w(TAG, "Could not store a feedback attachment: ${error.javaClass.simpleName}")
            temporary.delete()
            null
        }
    }

    private fun detectImageType(bytes: ByteArray): ImageType? {
        if (
            bytes.size >= 33 && bytes.hasAt(0, PNG_START) && bytes.hasAt(12, "IHDR".encodeToByteArray()) &&
            bytes.hasAt(bytes.size - PNG_END.size, PNG_END)
        ) return ImageType("png", "image/png")
        if (
            bytes.size >= 4 && bytes.hasAt(0, JPEG_START) && bytes.hasAt(bytes.size - JPEG_END.size, JPEG_END)
        ) return ImageType("jpg", "image/jpeg")
        if (
            bytes.size >= 16 && bytes.hasAt(0, "RIFF".encodeToByteArray()) && bytes.hasAt(8, "WEBP".encodeToByteArray()) &&
            java.nio.ByteBuffer.wrap(bytes, 4, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int.toLong() + 8 == bytes.size.toLong() &&
            WEBP_TYPES.any { bytes.hasAt(12, it) }
        ) return ImageType("webp", "image/webp")
        return null
    }

    private fun ByteArray.hasAt(start: Int, value: ByteArray): Boolean =
        value.indices.all { this[start + it] == value[it] }

    private data class ImageType(val extension: String, val mimeType: String)

    private companion object {
        const val TAG = "FeedbackAttachments"
        const val MAIL_COPY_LIFETIME_MILLIS = 24 * 60 * 60 * 1000L
        val STORAGE_NAME = Regex("[0-9a-f-]{36}\\.(png|jpg|webp|txt)")
        val PNG_START = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        val PNG_END = byteArrayOf(0x49, 0x45, 0x4e, 0x44, 0xae.toByte(), 0x42, 0x60, 0x82.toByte())
        val JPEG_START = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())
        val JPEG_END = byteArrayOf(0xff.toByte(), 0xd9.toByte())
        val WEBP_TYPES = listOf("VP8 ", "VP8L", "VP8X").map { it.encodeToByteArray() }
    }
}
