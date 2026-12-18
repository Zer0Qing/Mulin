package io.zer0.muse.ui.settings

import java.io.IOException
import java.io.InputStream

internal const val APPEARANCE_JSON_LIMIT_KIB = 128

internal class AppearanceJsonTooLarge : IOException()

internal fun readAppearanceJson(stream: InputStream): String {
    val limit = APPEARANCE_JSON_LIMIT_KIB * 1024
    val bytes = ByteArray(limit)
    var offset = 0
    while (offset < limit) {
        val count = stream.read(bytes, offset, limit - offset)
        if (count == -1) return String(bytes, 0, offset, Charsets.UTF_8)
        offset += count
    }
    if (stream.read() != -1) throw AppearanceJsonTooLarge()
    return String(bytes, Charsets.UTF_8)
}
