package io.zer0.muse.ui.chat

// Splitting a Markdown block can change how its continuation lines are parsed.
private val structuredChatText = Regex(
    """(?m)^(?: {0,3}(?:#{1,6}[ \t]|>|[-+*][ \t]|\d{1,9}[.)][ \t]|\||\[[^\]\r\n]+]:|(?:\*[ \t]*){3,}$|(?:_[ \t]*){3,}$|(?:-[ \t]*){3,}$|=+[ \t]*$)|\t| {4})""",
)
private val richChatText = Regex("""(?i)```|~~~|!\[|\[\[|</?[a-z][a-z0-9:_-]*(?=[\s/>])|<!--|\$\$""")
private val inlineMarkdownSpan =
    Regex(
        """(`+)(?!`)[\s\S]+?(?<!`)\1(?!`)|\*\*[^*]+\*\*|(?<!\*)\*[^*\r\n]+\*(?!\*)|__[^_]+__|~~[^~]+~~|(?<!\w)_[^_\r\n]+_(?!\w)|(?<!\$)\$[^$\r\n]+\$(?!\$)""",
    )
private val chatUrl = Regex("""(?i)(?:[a-z][a-z0-9+.-]*://|mailto:|www\.)[^\s<>"“”‘’「」『』【】、。！？；，…]+""")
private val abbreviation = Regex("""(?i)(?:\b(?:mr|mrs|ms|mx|dr|prof|sr|jr|st|vs|e\.g|i\.e|т\.\s*[едп]|г|ул)|\b[A-Z])\.$""")
private const val TERMINATORS = ".!?。！？…‼⁉؟۔।॥"
private const val QUOTE_CLOSERS = "\"'”’»›」』〞\uFF02\uFF07"
private val delimiters = mapOf(
    '(' to ')', '[' to ']', '{' to '}', '（' to '）', '［' to '］', '｛' to '｝',
    '【' to '】', '〔' to '〕', '〈' to '〉', '《' to '》', '「' to '」', '『' to '』',
    '〖' to '〗', '〘' to '〙', '〚' to '〛', '“' to '”', '‘' to '’', '«' to '»',
    '‹' to '›', '〝' to '〞', '"' to '"', '\'' to '\'', '＂' to '＂', '＇' to '＇',
)

/** Keeps every UTF-16 code unit, including separators and leading or trailing whitespace. */
fun splitChatBubbleText(text: String): List<String> {
    if (text.isBlank() || structuredChatText.containsMatchIn(text) || richChatText.containsMatchIn(text)) return listOf(text)

    val spans = inlineMarkdownSpan.findAll(text).iterator()
    var span = if (spans.hasNext()) spans.next() else null
    val urls = chatUrl.findAll(text).iterator()
    var url = if (urls.hasNext()) urls.next() else null
    val segments = mutableListOf<String>()
    val closers = ArrayDeque<Char>()
    var start = 0
    var index = 0
    var terminalInsideQuote = false
    while (index < text.length) {
        while (span != null && span.range.first < index) span = if (spans.hasNext()) spans.next() else null
        while (url != null && url.range.first < index) url = if (urls.hasNext()) urls.next() else null
        val current = text[index]
        if (current == '\\' && index + 1 < text.length) {
            terminalInsideQuote = false
            index += 2
            continue
        }
        if (span?.range?.first == index) {
            terminalInsideQuote = false
            index = span.range.last + 1
            continue
        }
        if (url?.range?.first == index) {
            terminalInsideQuote = false
            // Leave a final sentence period and the enclosing Markdown delimiter to the scanner.
            val token = url.value.trimEnd('.', ')', ']', '}')
            index += token.length
            continue
        }
        var sentenceEnd = false
        val apostropheInWord = current in "'’" && text.getOrNull(index - 1)?.isLetterOrDigit() == true &&
            (text.getOrNull(index + 1)?.isLetterOrDigit() == true || closers.lastOrNull() != current)
        if (current == closers.lastOrNull() && !apostropheInWord) {
            closers.removeLast()
            terminalInsideQuote = terminalInsideQuote && current in QUOTE_CLOSERS
            sentenceEnd = terminalInsideQuote && closers.isEmpty()
        } else if (!apostropheInWord && current in delimiters) {
            closers.addLast(delimiters.getValue(current))
            terminalInsideQuote = false
        } else if (current in TERMINATORS && isChatSentencePunctuation(text, index)) {
            sentenceEnd = closers.isEmpty()
            terminalInsideQuote = !sentenceEnd
        } else if ((current == '\n' || current == '\r') && closers.isEmpty()) {
            sentenceEnd = true
        } else if (!current.isWhitespace()) {
            terminalInsideQuote = false
        }

        index++
        if (!sentenceEnd) continue
        val end = separatorEnd(text, index)
        val next = text.getOrNull(end)
        if (next != null && next !in ",，;；:：)]}）】》、" && text.substring(start, index).isNotBlank()) {
            segments += text.substring(start, end)
            start = end
            index = end
        }
        terminalInsideQuote = false
    }
    if (start < text.length) segments += text.substring(start)
    return segments.ifEmpty { listOf(text) }
}

private fun isChatSentencePunctuation(text: String, index: Int): Boolean {
    val current = text[index]
    val previous = text.getOrNull(index - 1)
    val next = text.getOrNull(index + 1)
    if (current == '.' && next?.isLetterOrDigit() == true) {
        if (next in '0'..'9') return false
        // A period may touch the next CJK sentence, while ASCII dots join domains and identifiers.
        if (next < '\u2E80') return false
    }
    if (current == '.' && previous?.isLetter() == true && next != null &&
        abbreviation.containsMatchIn(text.substring((index - 12).coerceAtLeast(0), index + 1))
    ) {
        return false
    }
    return true
}

private fun separatorEnd(text: String, start: Int): Int {
    var index = start
    while (index < text.length) {
        val point = text.codePointAt(index)
        if (point == 0xFE0F || point == 0xFE0E || point == 0x200D || point in 0xE0020..0xE007F ||
            point in 0x1F000..0x1FAFF || point in 0x2600..0x27BF || point in 0x2300..0x23FF ||
            point.toChar() in TERMINATORS || Character.isWhitespace(point)
        ) {
            index += Character.charCount(point)
        } else {
            val variation = text.getOrNull(index + 1) == '\uFE0F'
            if (point.toChar() in "#*0123456789" && text.getOrNull(index + if (variation) 2 else 1) == '\u20E3') {
                index += if (variation) 3 else 2
            } else {
                return index
            }
        }
    }
    return index
}
