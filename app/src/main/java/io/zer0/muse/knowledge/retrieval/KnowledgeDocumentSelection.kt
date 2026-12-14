package io.zer0.muse.knowledge.retrieval

import io.zer0.muse.data.knowledge.KnowledgeDocEntity

/** Keeps the saved identity independent of the display title and filename. */
object KnowledgeDocumentSelection {
    private val token = Regex("""【([^】\r\n]{1,160})】\[kb:([A-Za-z0-9_.:%+-]{1,600})(?:;([0-9]{1,9});([0-9]{1,9});([0-9a-f]{64}))?\]""")

    fun label(doc: KnowledgeDocEntity): String {
        val title = doc.title.replace('】', '］').replace(Regex("[\\r\\n]"), " ").take(160).ifBlank { doc.id }
        val encoded = java.net.URLEncoder.encode(doc.id, "UTF-8")
        return "【${title}】[kb:${encoded}]"
    }


    internal data class Passage(val docId: String, val start: Int, val end: Int, val version: String)

    internal fun passageLabel(doc: KnowledgeDocEntity, start: Int, end: Int, version: String): String =
        label(doc).dropLast(1) + ";$start;$end;$version]"

    internal fun passages(text: String): List<Passage> = labels(text).mapNotNull { match ->
        val start = match.groupValues[3].toIntOrNull() ?: return@mapNotNull null
        val end = match.groupValues[4].toIntOrNull() ?: return@mapNotNull null
        val id = ids(match.value).singleOrNull() ?: return@mapNotNull null
        Passage(id, start, end, match.groupValues[5])
    }.distinct().toList()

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

    internal fun applyToDraft(
        draft: String,
        additions: List<KnowledgeDocEntity>,
        removals: Set<String>,
    ): String {
        val remaining = if (removals.isEmpty()) draft else token.replace(draft) { match ->
            val id = ids(match.value).singleOrNull()
            if (id != null && id in removals) "" else match.value
        }
        val existing = ids(remaining).toHashSet()
        val appended = additions.filter { existing.add(it.id) }.map(::label)
        if (appended.isEmpty()) return remaining
        val labels = appended.joinToString(" ") + " "
        return if (remaining.isBlank()) labels else "$remaining\n$labels"
    }

    fun queryText(text: String): String = token.replace(text, " ")

    fun displayText(text: String): String = token.replace(text) { "@${it.groupValues[1]}" }
}
