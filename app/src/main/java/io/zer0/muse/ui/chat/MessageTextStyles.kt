package io.zer0.muse.ui.chat

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import io.zer0.muse.ui.theme.moodSkinEffectStyle

/**
 * 消息文本样式辅助函数。
 *
 * 从 MessageBubble.kt 拆出，集中处理 mood 内联特效与搜索高亮，
 * 避免继续膨胀消息气泡单体文件。
 */

/** B6-02: 把 [glow]/[big]/[shake] 等内联特效转成 AnnotatedString 样式。 */
internal fun buildMoodSkinAnnotated(text: String, readableStyle: (SpanStyle) -> SpanStyle = { it }): AnnotatedString {
    val regex = Regex("""\[(glow|big|huge|whisper|red|shake|blur|glitch)\]([\s\S]*?)\[/\1\]""", RegexOption.IGNORE_CASE)
    val matches = regex.findAll(text).toList()
    if (matches.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        var last = 0
        for (m in matches) {
            append(text, last, m.range.first)
            withStyle(readableStyle(moodSkinEffectStyle(m.groupValues[1].lowercase()))) {
                append(m.groupValues[2])
            }
            last = m.range.last + 1
        }
        append(text, last, text.length)
    }
}

/** 功能1: 构建带高亮的 AnnotatedString。 */
@Composable
internal fun buildHighlightedText(text: String, query: String): AnnotatedString = buildHighlightedText(
    text,
    query,
    SpanStyle(background = MaterialTheme.colorScheme.primaryContainer, color = MaterialTheme.colorScheme.onPrimaryContainer),
)

internal fun buildHighlightedText(text: String, query: String, highlightStyle: SpanStyle): AnnotatedString {
    if (query.isBlank()) return AnnotatedString(text)
    return buildAnnotatedString {
        var start = 0
        while (true) {
            // Search the original string so Unicode case mapping cannot shift the match offsets.
            val index = text.indexOf(query, startIndex = start, ignoreCase = true)
            if (index < 0) {
                append(text, start, text.length)
                break
            }
            val end = index + query.length
            append(text, start, index)
            withStyle(highlightStyle) { append(text, index, end) }
            start = end
        }
    }
}
