package io.zer0.muse.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.FileObserver
import io.zer0.common.Logger
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.serialization.json.Json
import java.io.DataInputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import kotlin.uuid.Uuid

internal class DailyBriefingImages(private val directory: File) {
    fun first(messageId: String, stored: String): BriefingImageRef? {
        for ((slot, value) in references(stored).withIndex()) {
            val bytes = read(messageId, slot, value) ?: continue
            if (imageOptions(bytes) != null) return BriefingImageRef(slot, digest(bytes))
        }
        return null
    }

    fun load(messageId: String, stored: String, reference: BriefingImageRef): Bitmap? {
        val value = references(stored).getOrNull(reference.slot) ?: return null
        val bytes = read(messageId, reference.slot, value) ?: return null
        if (digest(bytes) != reference.digest) return null
        val options = imageOptions(bytes) ?: return null
        var sample = 1
        while (maxOf(options.outWidth, options.outHeight) / sample > MAX_PREVIEW_EDGE) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = sample
        })
    }

    fun changes(messageId: String): Flow<Unit> = callbackFlow {
        val observer = object : FileObserver(
            directory.absolutePath,
            FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO or FileObserver.MOVED_FROM or
                FileObserver.DELETE or FileObserver.DELETE_SELF or FileObserver.MOVE_SELF or FileObserver.ATTRIB,
        ) {
            override fun onEvent(event: Int, path: String?) {
                if (path == null || path.startsWith(messageId + "_")) trySend(Unit)
            }
        }
        observer.startWatching()
        awaitClose { observer.stopWatching() }
    }

    private fun references(stored: String): List<String> =
        runCatching { Json.decodeFromString<List<String>>(stored) }.getOrElse {
            Logger.w("DailyBriefingImages", "Could not read the message image references", it)
            emptyList()
        }

    private fun read(messageId: String, slot: Int, value: String): ByteArray? = runCatching {
        val file = ownedBriefingImage(directory, messageId, slot, value) ?: return null
        val length = file.length()
        if (length !in 1L..MAX_FILE_BYTES.toLong()) return null
        DataInputStream(Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS)).use { stream ->
            ByteArray(length.toInt()).also { stream.readFully(it) }.takeIf { stream.read() == -1 }
        }
    }.getOrElse {
        Logger.w("DailyBriefingImages", "Could not read a local briefing image", it)
        null
    }

    private fun imageOptions(bytes: ByteArray): BitmapFactory.Options? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        return options.takeIf {
            it.outMimeType in SUPPORTED_MIME_TYPES &&
                it.outWidth in 1..MAX_INPUT_EDGE && it.outHeight in 1..MAX_INPUT_EDGE
        }
    }

    private fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        const val MAX_FILE_BYTES = 16 * 1024 * 1024
        const val MAX_INPUT_EDGE = 16_384
        const val MAX_PREVIEW_EDGE = 1_600
        val SUPPORTED_MIME_TYPES = setOf("image/jpeg", "image/png", "image/webp", "image/gif")
    }
}

internal fun ownedBriefingImage(directory: File, messageId: String, slot: Int, value: String): File? {
    if (Uuid.parseOrNull(messageId) == null || slot < 0 || !value.startsWith("file://")) return null
    val file = File(value.removePrefix("file://"))
    val name = Regex("${Regex.escape(messageId)}_${slot}(?:_[0-9a-f]{8})?[.]bin")
    if (!file.isAbsolute || file.parentFile != directory.absoluteFile || !name.matches(file.name) ||
        Files.isSymbolicLink(directory.toPath()) || Files.isSymbolicLink(file.toPath())
    ) return null
    return file.canonicalFile.takeIf { it.parentFile == directory.canonicalFile && it.isFile && it.canRead() }
}
