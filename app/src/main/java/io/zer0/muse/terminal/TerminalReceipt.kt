package io.zer0.muse.terminal

/** Retain bytes across reads so a UTF-8 character split between callbacks survives. */
internal class TerminalReceipt(
    val generation: Long,
    val command: String,
    val chatOrigin: TerminalChatOrigin?,
) {
    private val buffer = ByteArray(16_384)
    private var end = 0
    private var length = 0

    @Synchronized
    fun append(bytes: ByteArray) {
        val count = minOf(bytes.size, buffer.size)
        val first = minOf(count, buffer.size - end)
        bytes.copyInto(buffer, end, bytes.size - count, bytes.size - count + first)
        bytes.copyInto(buffer, 0, bytes.size - count + first)
        end = (end + count) % buffer.size
        length = minOf(buffer.size, length + count)
    }

    @Synchronized
    fun tail(currentGeneration: Long, currentChatOrigin: TerminalChatOrigin?): String? {
        if (generation != currentGeneration || chatOrigin == null || chatOrigin != currentChatOrigin) return null
        val start = (end - length + buffer.size) % buffer.size
        val bytes = ByteArray(length) { buffer[(start + it) % buffer.size] }
        return bytes.toString(Charsets.UTF_8).takeLast(4_000).dropWhile(Char::isLowSurrogate)
    }
}
