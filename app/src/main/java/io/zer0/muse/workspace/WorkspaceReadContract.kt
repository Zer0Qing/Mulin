package io.zer0.muse.workspace

/** Keeps the offset, approximate revision, and continuation cursor outside the original text. */
object WorkspaceReadContract {
    private const val HEADER_RESERVE_CHARS = 192

    /** 总字符数未知时的哨兵值（分页读取时我们不去整读文件）。 */
    const val TOTAL_UNKNOWN = -1

    internal fun inlinePageLength(path: String, requestedLength: Int?, inlineLimit: Int): Int? {
        // A spilled page is only a preview and cannot safely advertise the original continuation.
        val available = inlineLimit - HEADER_RESERVE_CHARS - path.length
        if (available < 2) return null
        return (requestedLength?.takeIf { it > 0 } ?: available).coerceAtMost(available)
    }

    data class Meta(
        val displayPath: String,
        val revision: String,
        val offsetChars: Int,
        val returnedChars: Int,
        val totalChars: Int = TOTAL_UNKNOWN,
        val nextOffsetChars: Int? = null,
    ) {
        val endExclusive: Int get() = offsetChars + returnedChars

        val totalKnown: Boolean get() = totalChars >= 0
    }

    /** 正文前的说明行。 */
    fun header(meta: Meta): String {
        val scope = if (meta.totalKnown) {
            "chars ${meta.offsetChars}..${meta.endExclusive} of ${meta.totalChars}"
        } else {
            "chars ${meta.offsetChars}..${meta.endExclusive}"
        }
        val revision = meta.revision.takeIf { it.isNotBlank() }?.let { " | revision=$it" }.orEmpty()
        val continuation = meta.nextOffsetChars?.let { " | next_offset_chars=$it" }.orEmpty()
        return "--- ${meta.displayPath}$revision | $scope$continuation ---"
    }

    fun render(meta: Meta, content: String): String = header(meta) + "\n" + content

    private val ABSOLUTE_DOCUMENT_PATH =
        Regex("^([A-Za-z]:[\\\\/]|\\\\|/(Users|home|storage|sdcard|mnt|Volumes|private|var|tmp|data|etc|opt|root|media)(/|$))", RegexOption.IGNORE_CASE)

    /**
     * 文档里引用的绝对路径（`/Users/x/...`、`C:\...`、`\\host\share`）。
     *
     * 这类路径只在写它的那台设备上有意义，不能当作工作区路径自动打开或跨设备读取；
     * 调用方应提示改用工作区相对路径或挂载前缀。工作区自己的 `/notes.md` 不算。
     */
    fun isAbsoluteDocumentReference(path: String): Boolean {
        val trimmed = path.trim()
        return trimmed.length > 1 && ABSOLUTE_DOCUMENT_PATH.containsMatchIn(trimmed)
    }
}
