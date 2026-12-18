package io.zer0.ai.core

/**
 * 流式文本分片的 UTF-16 代理对边界缓冲。
 *
 * 合法代理对可能被上游拆到相邻两个分片里:末尾孤立的高代理项先暂存,
 * 等下一分片到达后再合并输出,避免把完整字符拆坏。分片内部真正未配对的
 * 代理项收敛为 U+FFFD;暂存项在终态由 [flush] 收敛,取消时不会写入任何内容。
 */
internal class SurrogateBoundaryBuffer {

    private var carry: Char? = null

    /** 是否存在等待下一分片的孤立高代理项。 */
    val hasPending: Boolean get() = carry != null

    /** 追加分片,返回当前已可安全输出的文本(不含末尾待定的高代理项)。 */
    fun append(delta: String): String {
        if (delta.isEmpty()) return ""
        val pending = carry
        carry = null
        val text = if (pending != null) pending + delta else delta
        return resolve(text)
    }

    /** 丢弃待定项(快照替换前使用)。 */
    fun clear() {
        carry = null
    }

    /** 终态收敛:仍有未配对的高代理项时返回一个 U+FFFD,否则返回空串。 */
    fun flush(): String {
        if (carry == null) return ""
        carry = null
        return REPLACEMENT.toString()
    }

    private fun resolve(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c.isHighSurrogate() -> {
                    if (i + 1 >= text.length) {
                        carry = c
                        break
                    }
                    val next = text[i + 1]
                    if (next.isLowSurrogate()) {
                        out.append(c).append(next)
                        i += 2
                    } else {
                        out.append(REPLACEMENT)
                        i += 1
                    }
                }
                c.isLowSurrogate() -> {
                    out.append(REPLACEMENT)
                    i += 1
                }
                else -> {
                    out.append(c)
                    i += 1
                }
            }
        }
        return out.toString()
    }

    private companion object {
        const val REPLACEMENT = '\uFFFD'
    }
}
