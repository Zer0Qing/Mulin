package io.zer0.muse.ui.common.media

import io.zer0.muse.data.session.isInlineJpegPayload

internal fun chatImageModels(encoded: List<String>, urls: List<String> = emptyList()): List<String> =
    if (encoded.isEmpty() && urls.isEmpty()) emptyList() else ChatImageModels(encoded, urls)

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
private class ChatImageModels(private val encoded: List<String>, private val urls: List<String>) : AbstractList<String>() {
    override val size: Int get() = urls.size + encoded.size

    override fun get(index: Int): String = if (index < urls.size) {
        val source = urls[index]
        embeddedChatImageModel(source) ?: source
    } else {
        displayChatImageModel(encoded[index - urls.size])
    }
}
