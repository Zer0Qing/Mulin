package io.zer0.muse.feedback

internal const val FEEDBACK_LOG_CHUNK_CHARS = 2048

/**
 * 反馈日志导出预览：先脱敏再分块展示。
 *
 * 导出与预览前移除密钥、令牌与带凭据的地址；聊天正文本身就不进该日志（见
 * [FeedbackDebugLogExporter]），因此诊断包不含原始聊天与密钥。
 */
internal data class FeedbackLogRedactionPreview(
    val chunks: List<String>,
    /** 命中的脱敏字段类别，按固定顺序；空表示原文本没有这些字段。 */
    val redactedFields: List<String>,
)

private val SECRET_FIELDS: List<Pair<Regex, String>> = listOf(
    Regex("(?i)bearer\\s+[A-Za-z0-9._~+/=-]{8,}") to "bearer",
    Regex("(?i)authorization\\s*[:=]\\s*[^\\s,;]+") to "authorization",
    Regex("(?i)(?:api[_-]?key|token|secret|password)\\s*[:=]\\s*[^\\s,;]+") to "credential",
    Regex("\\b(?:sk|pk|ak)-[A-Za-z0-9_-]{8,}") to "key",
    Regex("(?i)https?://[^\\s/@]+:[^\\s/@]+@[^\\s]+") to "url_credentials",
)

internal fun feedbackLogExportPreview(text: String): FeedbackLogRedactionPreview {
    var redacted = text
    val fields = linkedSetOf<String>()
    SECRET_FIELDS.forEach { (pattern, field) ->
        if (pattern.containsMatchIn(redacted)) {
            fields += field
            redacted = pattern.replace(redacted, "[redacted]")
        }
    }
    return FeedbackLogRedactionPreview(
        chunks = feedbackLogPreviewChunks(redacted),
        redactedFields = fields.toList(),
    )
}

internal fun feedbackLogPreviewChunks(text: String): List<String> = buildList {
    var start = 0
    while (start < text.length) {
        var end = minOf(text.length, start + FEEDBACK_LOG_CHUNK_CHARS)
        if (end < text.length) {
            // Keep ordinary log lines intact. Split very long lines without bisecting a surrogate pair.
            var newline = end - 1
            while (newline >= start && text[newline] != '\n') newline--
            if (newline >= start) {
                end = newline + 1
            } else if (Character.isHighSurrogate(text[end - 1]) && Character.isLowSurrogate(text[end])) {
                end--
            }
        }
        add(text.substring(start, end))
        start = end
    }
}
