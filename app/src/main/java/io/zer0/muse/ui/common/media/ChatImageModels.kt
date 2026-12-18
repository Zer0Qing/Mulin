package io.zer0.muse.ui.common.media

import io.zer0.muse.data.session.isInlineJpegPayload
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.CharBuffer
import java.util.Locale

internal fun chatImageModels(encoded: List<String>, urls: List<String> = emptyList()): List<String> =
    if (encoded.isEmpty() && urls.isEmpty()) emptyList() else ChatImageModels(encoded, urls)

internal fun mergedChatImageModels(
    encoded: List<String>,
    urls: List<String>,
    trailingUrls: List<String> = emptyList(),
): List<String> {
    val links = urls.filter(String::isNotBlank)
    val supplement = unmatchedChatImages(encoded, links).filter(String::isNotBlank)
    if (trailingUrls.isEmpty()) return chatImageModels(supplement, links)
    val trailing = unmatchedChatImages(trailingUrls.distinct(), links + supplement)
    return ChatImageModels(supplement, links, trailing)
}

// Match copies across the two columns. Repeated slots within one column still represent separate selections.
internal fun unmatchedChatImages(images: List<String>, mirrors: List<String>): List<String> {
    if (images.isEmpty() || mirrors.isEmpty()) return images
    val counts = mirrors.groupingBy(::chatImageIdentity).eachCount().toMutableMap()
    return images.filter { image ->
        val key = chatImageIdentity(image)
        val count = counts[key] ?: return@filter true
        if (count == 1) counts.remove(key) else counts[key] = count - 1
        false
    }
}

private fun chatImageIdentity(value: String): CharBuffer {
    val comma = if (value.startsWith("data:image/", ignoreCase = true)) value.indexOf(',') else -1
    val wrapped = comma >= 0 && value.regionMatches(comma - 7, ";base64", 0, 7, ignoreCase = true)
    val start = when {
        wrapped -> comma + 1
        value.startsWith("file:///") -> "file://".length
        else -> 0
    }
    // Compare payloads without allocating data URIs or copying the usual unwrapped base64 strings.
    if ((wrapped || value.startsWith("/9j/") || value.startsWith("iVBORw0KGgo")) &&
        (value.indexOf('\n', start) >= 0 || value.indexOf('\r', start) >= 0)
    ) {
        return CharBuffer.wrap(value.substring(start).replace("\n", "").replace("\r", ""))
    }
    return CharBuffer.wrap(value, start, value.length)
}

internal fun localChatImageSlots(urls: List<String>, filesDir: File, cacheDir: File): List<String> =
    urls.map { source ->
        source.takeIf {
            it.startsWith("data:image/", ignoreCase = true) || it.isInlineJpegPayload() ||
                isManagedChatImage(it, filesDir, cacheDir)
        }.orEmpty()
    }

internal fun localChatImageSupplements(encoded: List<String>, filesDir: File, cacheDir: File): List<String> =
    encoded.filter { source ->
        source.isInlineJpegPayload() || (!source.startsWith('/') && ':' !in source) ||
            source.startsWith("data:image/", ignoreCase = true) || isManagedChatImage(source, filesDir, cacheDir)
    }

private val chatImageExtensions = setOf("jpg", "jpeg", "png", "webp", "gif")

private fun isManagedChatImage(source: String, filesDir: File, cacheDir: File): Boolean {
    val file = when {
        source.startsWith("file:///") -> {
            val uri = try {
                URI.create(source)
            } catch (error: IllegalArgumentException) {
                return false // Invalid paths cannot be verified as managed images.
            }
            if (uri.authority != null || uri.query != null || uri.fragment != null) return false
            File(uri)
        }
        source.startsWith('/') -> File(source)
        else -> return false
    }
    return try {
        val canonical = file.canonicalFile
        val parent = canonical.parentFile ?: return false
        val filesRoot = filesDir.canonicalFile
        val extension = canonical.extension.lowercase(Locale.ROOT)
        val imageFile = extension in chatImageExtensions
        if (parent == File(filesRoot, "muse_images")) imageFile || extension == "bin"
        else imageFile && (parent == File(filesRoot, "media_studio/images") || parent == cacheDir.canonicalFile)
    } catch (error: IOException) {
        false // A path that cannot be resolved cannot be verified as a managed image.
    }
}

private const val JPEG_DATA_URI = "data:image/jpeg;base64,"

internal fun embeddedChatImageModel(value: String): String? =
    if (value.isInlineJpegPayload()) {
        JPEG_DATA_URI + value
    } else {
        value.takeIf { it.startsWith("data:image/", ignoreCase = true) }
    }

private fun displayChatImageModel(value: String): String = embeddedChatImageModel(value) ?: when {
    value.isBlank() || value.startsWith('/') || value.startsWith("data:", ignoreCase = true) ||
        value.startsWith("file:", ignoreCase = true) || "://" in value -> value
    value.startsWith("iVBORw0KGgo") -> "data:image/png;base64,$value"
    else -> JPEG_DATA_URI + value
}

// Defer allocating the data URI to the thumbnail or pager that displays it.
private class ChatImageModels(
    private val encoded: List<String>,
    private val urls: List<String>,
    private val trailingUrls: List<String> = emptyList(),
) : AbstractList<String>() {
    override val size: Int get() = urls.size + encoded.size + trailingUrls.size

    override fun get(index: Int): String = when {
        index < urls.size -> urls[index].let { embeddedChatImageModel(it) ?: it }
        index < urls.size + encoded.size -> displayChatImageModel(encoded[index - urls.size])
        else -> trailingUrls[index - urls.size - encoded.size]
    }
}
