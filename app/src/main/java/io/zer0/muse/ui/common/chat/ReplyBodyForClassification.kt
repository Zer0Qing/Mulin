package io.zer0.muse.ui.common.chat

import io.zer0.muse.data.session.MessageMarkers
import io.zer0.muse.data.session.hasVisibleReplyCodePoint
import io.zer0.muse.data.session.isInvisibleReplyCodePoint
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.transformer.MoodSkinParser
import io.zer0.muse.transformer.isEscapedReplyMarker
import io.zer0.muse.transformer.markdownReplyLiterals
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode

private val internalToken = Regex(
    """(?is)<!--.*?(?:-->|\z)|([<\[])(/?)\s*([a-z][a-z0-9_-]*)(?=[\s/>\]]|\z)""" +
        """((?:\s+[^<>\[\]\r\n]*?)?)[ \t]*(/)?([>\]]|(?=\r|\n|\z))""",
)
private val otherHiddenContainers = setOf("analysis", "reasoning", "draft", "scratchpad")
private val invisibleHtml = Regex(
    """(?i)</?(?:br|wbr)\s*/?>|&(?:nbsp|ensp|emsp|thinsp|shy|zwnj|zwj|zerowidthspace|lrm|rlm);""",
)
private val numericEntity = Regex("""&#(?:([0-9]{1,7})|[xX]([0-9a-fA-F]{1,6}));""")

internal fun replyBodyForClassification(rawText: String): String {
    val withoutHiddenMarkup = hideInternalMarkupAndProtectLiterals(rawText)
    val display = InternalMarkupSanitizer.stripForDisplay(withoutHiddenMarkup)
    val withoutInvisibleHtml = invisibleHtml.replace(MoodSkinParser.stripInlineEffects(display), " ")
    val body = numericEntity.replace(withoutInvisibleHtml) { entity ->
        val codePoint = entity.groups[1]?.value?.toIntOrNull() ?: entity.groupValues[2].toIntOrNull(16)
        when {
            codePoint == null || !Character.isValidCodePoint(codePoint) -> entity.value
            isInvisibleReplyCodePoint(codePoint) -> " "
            else -> String(Character.toChars(codePoint))
        }
    }
    return MessageMarkers.continuationPrefix(body.trimInvisibleEnd()) ?: body
}

private data class MarkdownLiteral(val start: Int, val end: Int, val hasContent: Boolean)

private fun markdownLiterals(text: String): List<MarkdownLiteral> = markdownReplyLiterals(text).mapNotNull { node ->
    markdownLiteralContent(node, text)?.let { MarkdownLiteral(node.startOffset, node.endOffset, it) }
}

private fun markdownLiteralContent(node: ASTNode, text: String): Boolean? = when (node.type) {
    MarkdownElementTypes.CODE_SPAN -> text.substring(node.startOffset, node.endOffset)
        .trim('`').let(::hasVisibleReplyCodePoint)
    MarkdownElementTypes.CODE_BLOCK, MarkdownElementTypes.CODE_FENCE -> node.children.any {
        (it.type == MarkdownTokenTypes.CODE_FENCE_CONTENT || it.type == MarkdownTokenTypes.CODE_LINE) &&
            hasVisibleReplyCodePoint(text.substring(it.startOffset, it.endOffset))
    }
    MarkdownElementTypes.INLINE_LINK, MarkdownElementTypes.IMAGE -> true
    else -> null // Other Markdown nodes are classified by their visible text instead of being protected literals.
}

private data class HiddenTag(val bracket: String, val name: String)

private fun hideInternalMarkupAndProtectLiterals(text: String): String {
    val literalIterator = markdownLiterals(text).iterator()
    val tokenIterator = internalToken.findAll(text).iterator()
    var literal = literalIterator.nextOrNull()
    var token = tokenIterator.nextOrNull()
    val hidden = ArrayDeque<HiddenTag>()
    return buildString {
        var offset = 0
        while (literal != null || token != null) {
            val currentLiteral = literal
            val currentToken = token
            if (currentLiteral != null && (currentToken == null || currentLiteral.start <= currentToken.range.first)) {
                literal = literalIterator.nextOrNull()
                if (currentLiteral.start < offset || hidden.isNotEmpty()) continue
                append(text, offset, currentLiteral.start)
                // The body is classified by presence only. Keep literal tags and punctuation out of sanitization.
                append(if (currentLiteral.hasContent) 'x' else ' ')
                offset = currentLiteral.end
                while (token != null && token.range.first < offset) token = tokenIterator.nextOrNull()
            } else if (currentToken != null) {
                token = tokenIterator.nextOrNull()
                if (currentToken.range.first < offset || !currentToken.isHiddenToken()) continue
                if (hidden.isEmpty()) append(text, offset, currentToken.range.first)
                if (hidden.isEmpty() && text.isEscapedReplyMarker(currentToken.range.first)) {
                    append('x')
                } else {
                    updateHiddenTags(hidden, currentToken)
                }
                offset = currentToken.range.last + 1
            }
        }
        if (hidden.isEmpty()) append(text, offset, text.length)
    }
}

private fun <T> Iterator<T>.nextOrNull(): T? = if (hasNext()) next() else null

private fun MatchResult.isHiddenToken(): Boolean {
    if (value.startsWith("<!--")) return true
    val name = groupValues[3].lowercase()
    return name in otherHiddenContainers || InternalMarkupSanitizer.TAG_MARKER_REGEX.matches("<$name")
}

private fun updateHiddenTags(hidden: ArrayDeque<HiddenTag>, token: MatchResult) {
    if (token.value.startsWith("<!--")) return
    val bracket = token.groupValues[1]
    val tag = HiddenTag(bracket, token.groupValues[3].lowercase())
    val expectedEnd = if (bracket == "<") ">" else "]"
    val complete = token.groupValues[6] == expectedEnd
    // A nested close cannot expose the remainder of an outer container.
    if (token.groupValues[2] == "/") {
        if (complete && hidden.lastOrNull() == tag) hidden.removeLast()
    } else if (!complete || token.groupValues[5] != "/") {
        hidden.addLast(tag)
    }
}

private fun String.trimInvisibleEnd(): String {
    var end = length
    while (end > 0) {
        val point = codePointBefore(end)
        if (!isInvisibleReplyCodePoint(point)) break
        end -= Character.charCount(point)
    }
    return substring(0, end)
}
