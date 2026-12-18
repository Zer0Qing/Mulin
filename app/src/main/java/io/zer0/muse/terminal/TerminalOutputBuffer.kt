package io.zer0.muse.terminal

/**
 * 重新接入终端时先回放的有界输出快照。
 *
 * [sequence] 是此 generation 到目前为止产生的总字节数；快照之后的增量从这个位置继续。
 * [truncated] 表示更早的输出已经被有界缓冲丢弃。
 */
class TerminalSnapshot internal constructor(
    val generation: Long,
    val bytes: ByteArray,
    val sequence: Long,
    val truncated: Boolean,
    /** 离开查看期间新增的字节数；新观察者 attach 后清零。 */
    val unreadBytes: Long = 0L,
    /** 开始离开查看的时间；仍在观察时为 0。 */
    val detachedSince: Long = 0L,
    /** 最近一次收到输出的时间；尚无输出时为 0。 */
    val lastOutputAt: Long = 0L,
)

/**
 * 只保留最近 [capacity] 字节的环形缓冲，避免离开查看期间输出无限占用内存。
 */
internal class TerminalOutputBuffer(private val capacity: Int) {
    init {
        require(capacity > 0) { "TerminalOutputBuffer capacity must be positive" }
    }

    private val buffer = ByteArray(capacity)
    private var start = 0
    private var size = 0
    private var total = 0L
    private var lastOutputAt = 0L
    private var lastAppendAt = 0L

    val sequence: Long
        @Synchronized get() = total

    val latestOutputAt: Long
        @Synchronized get() = lastOutputAt

    /** 追加输出并返回追加后的 sequence。 */
    @Synchronized
    fun append(bytes: ByteArray): Long {
        if (bytes.isEmpty()) return total
        total += bytes.size
        val now = System.currentTimeMillis()
        if (now != lastAppendAt) {
            lastAppendAt = now
            lastOutputAt = now
        }
        var offset = 0
        var remaining = bytes.size
        if (remaining > capacity) {
            offset = remaining - capacity
            remaining = capacity
        }
        for (index in 0 until remaining) {
            if (size < capacity) {
                buffer[(start + size) % capacity] = bytes[offset + index]
                size++
            } else {
                buffer[start] = bytes[offset + index]
                start = (start + 1) % capacity
            }
        }
        return total
    }

    /** 取最近至多 [maxBytes] 字节。开头被截断到 UTF-8 中间时丢弃不完整的后续字节。 */
    @Synchronized
    fun snapshot(
        generation: Long,
        maxBytes: Int,
        unreadSince: Long = total,
        detachedSince: Long = 0L,
    ): TerminalSnapshot {
        val keep = minOf(size, maxBytes.coerceAtLeast(0))
        val out = ByteArray(keep)
        if (keep > 0) {
            val from = (start + size - keep) % capacity
            val first = minOf(keep, capacity - from)
            buffer.copyInto(out, 0, from, from + first)
            if (first < keep) buffer.copyInto(out, first, 0, keep - first)
        }
        var offset = 0
        while (offset < out.size && (out[offset].toInt() and UTF8_CONTINUATION_MASK) == UTF8_CONTINUATION) {
            offset++
        }
        val bytes = if (offset == 0) out else out.copyOfRange(offset, out.size)
        return TerminalSnapshot(
            generation,
            bytes,
            total,
            truncated = total > bytes.size,
            unreadBytes = (total - unreadSince).coerceAtLeast(0L),
            detachedSince = detachedSince,
            lastOutputAt = lastOutputAt,
        )
    }

    private companion object {
        const val UTF8_CONTINUATION_MASK = 0xC0
        const val UTF8_CONTINUATION = 0x80
    }
}
