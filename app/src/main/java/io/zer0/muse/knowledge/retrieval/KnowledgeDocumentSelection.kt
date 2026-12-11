package io.zer0.muse.knowledge.retrieval

import io.zer0.muse.data.knowledge.KnowledgeDocEntity

/** Keeps the saved identity independent of the display title and filename. */
object KnowledgeDocumentSelection {
    private val token = Regex("""【([^】\r\n]{1,160})】\[kb:([A-Za-z0-9_.:%+-]{1,600})\]""")

    fun label(doc: KnowledgeDocEntity): String {
        val title = doc.title.replace('】', '］').replace(Regex("[\\r\\n]"), " ").take(160).ifBlank { doc.id }
        val encoded = java.net.URLEncoder.encode(doc.id, "UTF-8")
        return "【${title}】[kb:${encoded}]"
    }

    internal fun labels(text: String): Sequence<MatchResult> = token.findAll(text)

    fun ids(text: String): List<String> = labels(text).mapNotNull {
        io.zer0.common.resultOf { java.net.URLDecoder.decode(it.groupValues[2], "UTF-8") }.getOrNull()
    }.distinct().toList()

    /** Expands an edit on the hidden identifier to the entire label. */
    fun repairEdit(previous: String, edited: String): Pair<String, Int>? {
        if (previous == edited) return null
        val from = previous.commonPrefixWith(edited).length
        val sharedSuffix = previous.substring(from).commonSuffixWith(edited.substring(from)).length
        val previousEnd = previous.length - sharedSuffix
        val editedEnd = edited.length - sharedSuffix
        val replacement = edited.substring(from, editedEnd)
        val broken = labels(previous).filter { label ->
            val labelEnd = label.range.last + 1
            val titleStart = label.range.first + 1
            val titleEnd = titleStart + label.groupValues[1].length
            val touchesLabel = from < labelEnd && previousEnd > label.range.first
            val staysInTitle = from >= titleStart && previousEnd <= titleEnd &&
                replacement.none { it == '】' || it == '\n' || it == '\r' }
            touchesLabel && !staysInTitle
        }.toList()
        if (broken.isEmpty()) return null
        val start = minOf(from, broken.first().range.first)
        val end = maxOf(editedEnd, broken.last().range.last + 1 + edited.length - previous.length)
        return edited.replaceRange(start, end, replacement) to (start + replacement.length)
    }

    fun queryText(text: String): String = token.replace(text, " ")

    fun displayText(text: String): String = token.replace(text) { "@${it.groupValues[1]}" }
}
