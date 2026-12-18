package io.zer0.muse.backup

import android.graphics.BitmapFactory
import io.zer0.common.AppJson
import io.zer0.muse.data.session.MessageEntity
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File
import java.util.Base64

private const val MAX_SCOPED_IMAGE_BYTES = 384 * 1024
private const val MAX_SCOPED_IMAGE_PIXELS = 8_000_000L
private val imageList = ListSerializer(String.serializer())

internal fun MessageEntity.scopedImages(imageDirectory: File? = null): String {
    val inlineImages = imageBase64Json.takeUnless(String::isBlank)
        ?.let { AppJson.decodeFromString(imageList, it) }.orEmpty()
    val localImages = if (imageDirectory == null || imageUrlsJson.isBlank()) {
        emptyList()
    } else {
        AppJson.decodeFromString(imageList, imageUrlsJson).filter { it.startsWith("file://") }
    }
    val images = (inlineImages + localImages).distinct()
    val accepted = mutableListOf<String>()
    var remaining = MAX_SCOPED_IMAGE_BYTES
    for (entry in images) {
        val bytes = scopedImageBytes(entry, id, imageDirectory, remaining) ?: continue
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        val acceptedType = options.outMimeType in setOf("image/jpeg", "image/png", "image/webp", "image/gif")
        if (acceptedType && options.outWidth > 0 && options.outHeight > 0 &&
            options.outWidth.toLong() * options.outHeight <= MAX_SCOPED_IMAGE_PIXELS
        ) {
            remaining -= bytes.size
            accepted.add(Base64.getEncoder().encodeToString(bytes))
        }
    }
    return AppJson.encodeToString(imageList, accepted)
}

private fun scopedImageBytes(value: String, messageId: String, imageDirectory: File?, remaining: Int): ByteArray? {
    if (value.startsWith("file://")) {
        val root = imageDirectory?.canonicalFile ?: return null
        val source = File(value.removePrefix("file://")).canonicalFile
        if (source.parentFile != root || !source.name.startsWith("${messageId}_") || !source.name.endsWith(".bin") ||
            !source.isFile || source.length() !in 1L..remaining.toLong()
        ) return null
        return source.inputStream().use { input ->
            val buffer = ByteArray(remaining + 1)
            var used = 0
            while (used < buffer.size) {
                val count = input.read(buffer, used, buffer.size - used)
                if (count < 0) break
                used += count
            }
            buffer.copyOf(used).takeIf { used in 1..remaining }
        }
    }
    val encoded = if (value.startsWith("data:image/")) value.substringAfter(";base64,", "") else value
    if (encoded.isEmpty() || encoded.length > (remaining + 2) / 3 * 4) return null
    return try {
        Base64.getDecoder().decode(encoded).takeIf { it.isNotEmpty() && it.size <= remaining }
    } catch (ignored: IllegalArgumentException) {
        // An invalid legacy inline value carries no portable image.
        return null
    }
}
