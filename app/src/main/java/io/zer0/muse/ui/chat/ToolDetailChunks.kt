package io.zer0.muse.ui.chat

/**
 * 工具详情文本的预览截断与惰性分块边界。
 *
 * [preview] 与 [chunk] 共用 [safeBoundary]：不拆代理对，也不在组合标记、变体选择符、
 * 肤色修饰、ZWJ/ZWNJ、区域指示符对（旗帜）与 CRLF 中间切开。
 * [chunk] 的拼接结果与原文完全一致，超长单行按字符预算切块。
 */
internal object ToolDetailChunks {
    /** 折叠态预览字符数，超过即视为长结果。 */
    const val PREVIEW_CHARS = 500

    /** 展开态每块至多 40 行 / 4000 字符，配合有界视口限制单次排版规模。 */
    const val MAX_LINES_PER_CHUNK = 40
    const val MAX_CHARS_PER_CHUNK = 4000

    private const val ZWJ = '\u200D'
    private const val ZWNJ = '\u200C'

    fun isLongResult(result: String): Boolean = result.length > PREVIEW_CHARS

    /** 折叠态预览：在安全边界截断并补省略号；短文本原样返回。 */
    fun preview(result: String, limit: Int = PREVIEW_CHARS): String {
        if (result.length <= limit) return result
        val end = safeBoundary(result, limit)
        return result.substring(0, end) + "…"
    }

    /**
     * 返回不超过 [index] 的安全切分点（相对 [floor] 至少前进一个完整码点）。
     */
    fun safeBoundary(text: String, index: Int, floor: Int = 0): Int {
        val bounded = index.coerceIn(0, text.length)
        if (bounded <= floor || bounded == text.length) return bounded
        var end = bounded
        while (end > floor && isTrailingExtension(text, end)) end--
        if (end > floor) return end
        return (floor + Character.charCount(text.codePointAt(floor))).coerceAtMost(text.length)
    }

    /**
     * 把 [text] 切成有界分块：优先在换行处断开（每块至多 [maxLines] 行），
     * 单行超过 [maxChars] 时按字符预算切分并回退到安全边界。
     */
    fun chunk(
        text: String,
        maxLines: Int = MAX_LINES_PER_CHUNK,
        maxChars: Int = MAX_CHARS_PER_CHUNK,
    ): List<String> {
        if (text.isEmpty()) return emptyList()
        val charBudget = maxChars.coerceAtLeast(2)
        val lineBudget = maxLines.coerceAtLeast(1)
        val chunks = ArrayList<String>((text.length / charBudget) + 1)
        var start = 0
        while (start < text.length) {
            val windowEnd = minOf(text.length, start + charBudget)
            val window = scanWindow(text, start, windowEnd, lineBudget)
            val end = resolveChunkEnd(text, start, windowEnd, window, charBudget)
            chunks.add(text.substring(start, end))
            start = end
        }
        return chunks
    }

    /** 当前窗口内的断行信息：第 [lineBudget] 个换行之后的位置与窗口内最后一个换行之后的位置。 */
    private data class WindowBreaks(val lineCut: Int, val lastBreak: Int)

    /** 只扫描当前窗口（[start] until [end]），避免单行超长文本反复回扫到起点。 */
    private fun scanWindow(text: String, start: Int, end: Int, lineBudget: Int): WindowBreaks {
        var newlines = 0
        var lastBreak = -1
        var i = start
        while (i < end) {
            if (text[i] == '\n') {
                newlines++
                lastBreak = i + 1
                if (newlines == lineBudget) return WindowBreaks(lineCut = i + 1, lastBreak = lastBreak)
            }
            i++
        }
        return WindowBreaks(lineCut = -1, lastBreak = lastBreak)
    }

    /** 先按行数上限切；否则优先窗口后半段的换行；最后回退到安全字符边界。 */
    private fun resolveChunkEnd(
        text: String,
        start: Int,
        windowEnd: Int,
        window: WindowBreaks,
        charBudget: Int,
    ): Int {
        var end = when {
            window.lineCut > start -> window.lineCut
            windowEnd == text.length -> windowEnd
            window.lastBreak >= start + charBudget / 2 -> window.lastBreak
            else -> windowEnd
        }
        if (end < text.length) end = safeBoundary(text, end, floor = start)
        if (end <= start) {
            end = (start + Character.charCount(text.codePointAt(start))).coerceAtMost(text.length)
        }
        return end
    }

    /** 在 [index] 处切开是否会拆散一个字符簇。 */
    private fun isTrailingExtension(text: String, index: Int): Boolean {
        val before = text[index - 1]
        val at = text[index]
        if (before.isHighSurrogate() && at.isLowSurrogate()) return true
        if (before == ZWJ || before == ZWNJ || at == ZWJ || at == ZWNJ) return true
        if (before == '\r' && at == '\n') return true
        val codePoint = text.codePointAt(index)
        if (isGraphemeExtension(codePoint)) return true
        return isRegionalIndicator(codePoint) && isRegionalIndicator(text.codePointBefore(index))
    }

    private fun isRegionalIndicator(codePoint: Int): Boolean = codePoint in 0x1F1E6..0x1F1FF

    private fun isGraphemeExtension(codePoint: Int): Boolean = when (Character.getType(codePoint)) {
        Character.NON_SPACING_MARK.toInt(),
        Character.COMBINING_SPACING_MARK.toInt(),
        Character.ENCLOSING_MARK.toInt() -> true
        else -> codePoint in 0xFE00..0xFE0F ||
            codePoint in 0xE0100..0xE01EF ||
            codePoint in 0x1F3FB..0x1F3FF ||
            codePoint in 0xE0020..0xE007F
    }
}

/** 工具详情专属测试标记。 */
internal object ToolDetailTags {
    const val HEADER = "receipt-tool-header"
    const val CHUNK = "receipt-tool-chunk"
    const val DETAIL_ENTRY = "receipt-tool-detail-entry"
    const val SHEET_TITLE = "receipt-tool-sheet-title"
    const val COPY_ARGS = "receipt-tool-copy-args"
    const val COPY_RESULT = "receipt-tool-copy-result"
}
