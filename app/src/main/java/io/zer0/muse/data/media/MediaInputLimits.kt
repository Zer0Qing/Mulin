package io.zer0.muse.data.media

import java.io.InputStream
import java.io.OutputStream
import java.util.Base64

/** Read at most one byte beyond the budget to distinguish exact-size and oversized input. */
internal fun copyMediaWithinLimit(input: InputStream, output: OutputStream, limit: Long): Boolean {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var remaining = limit
    while (true) {
        val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining + 1).toInt())
        if (count < 0) return remaining < limit
        if (count > remaining) return false
        output.write(buffer, 0, count)
        remaining -= count
    }
}

internal fun base64MediaInput(source: String, offset: Int = 0): InputStream =
    Base64.getDecoder().wrap(object : InputStream() {
        private var index = offset

        override fun read(): Int {
            while (index < source.length) {
                val char = source[index++]
                if (char == ' ' || char == '\r' || char == '\n' || char == '\t') continue
                return char.code.coerceAtMost(255)
            }
            return -1
        }
    })
