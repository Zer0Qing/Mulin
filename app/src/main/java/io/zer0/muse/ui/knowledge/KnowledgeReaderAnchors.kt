package io.zer0.muse.ui.knowledge

import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.knowledge.ingest.ParsedBlock
import io.zer0.muse.ui.screen.KnowledgeSearchPassage

private const val PAGE_SIZE = 12_000
private const val MATCH_CONTEXT = 80
private const val MAX_MATCHES = 60
internal const val KNOWLEDGE_READER_MAX_NOTE = 120
internal const val KNOWLEDGE_READER_MAX_SELECTION = 2_000

private val readerHeading = Regex("""(?m)^[ \t]{0,3}#{1,6}[ \t]+(.+)$""")
private val readerBreak = Regex("""\n[ \t]*\n+""")

internal data class KnowledgeReaderAnchor(val offset: Int, val end: Int, val label: String? = null, val locator: String? = null)

internal data class KnowledgeReaderText(
    val parsed: ParsedPdfContent,
    val bodyStart: Int?,
    val pages: List<Int>,
    val anchors: List<KnowledgeReaderAnchor>,
) {
    val body: String get() = parsed.body

    fun pageAt(offset: Int): Int {
        val index = pages.binarySearch(offset)
        return if (index >= 0) index else (-index - 2).coerceAtLeast(0)
    }

    fun pageText(page: Int): String = body.substring(pages[page], pages.getOrElse(page + 1) { body.length })

    fun markIsCurrent(mark: KnowledgeReaderMark) =
        mark.start in body.indices && mark.end in (mark.start + 1)..body.length &&
            mark.end - mark.start <= KNOWLEDGE_READER_MAX_SELECTION &&
            body[mark.start].isLowSurrogate().not() &&
            (mark.end == body.length || !body[mark.end].isLowSurrogate()) &&
            (mark.paragraphDigest.isBlank() ||
                io.zer0.muse.annotation.DocumentAnnotationAndArtifactContract.paragraphDigestAt(body, mark.start) == mark.paragraphDigest)

    fun locate(excerpt: String, locator: String?, inlineOffset: Int? = null): Int? {
        val needle = excerpt.removePrefix("…").removeSuffix("…").trim()
        if (needle.isEmpty()) return null
        val words = needle.split(Regex("\\s+"))
        val pattern = Regex(words.joinToString("""\s+""", transform = Regex::escape))
        val anchor = locator?.let { key -> anchors.singleOrNull { it.locator == key } }
        val storedOffset = inlineOffset ?: locator?.takeIf { it.startsWith("text:") }
            ?.substringAfter(':')?.toIntOrNull()?.minus(1)
        if (storedOffset != null && bodyStart != null) {
            val hit = storedOffset - bodyStart
            if (hit in body.indices) {
                val windowStart = (hit - needle.length).coerceAtLeast(0)
                val windowEnd = (hit + needle.length).coerceAtMost(body.length)
                val nearby = pattern.findAll(body.substring(windowStart, windowEnd))
                    .filter { hit - windowStart in it.range }.take(2).toList().singleOrNull()
                if (nearby != null) return hit
            }
        }
        val range = locator?.let(::citationCharacterRange)
        val start = anchor?.offset ?: bodyStart?.let { range?.first?.minus(1)?.minus(it) }
        val end = anchor?.end ?: bodyStart?.let { range?.last?.minus(it) }
        if (start != null && end != null && start in body.indices && end in (start + 1)..body.length) {
            return pattern.findAll(body.substring(start, end)).take(2).toList().singleOrNull()?.range?.first?.plus(start)
        }
        return pattern.findAll(body).take(2).toList().singleOrNull()?.range?.first
    }

    fun locateMatch(passage: KnowledgeSearchPassage): IntRange? {
        val match = passage.matchedRange ?: return null
        val excerpt = passage.text.removePrefix("…").removeSuffix("…").trim()
        if (excerpt.isEmpty()) return null
        val excerptStart = passage.text.indexOf(excerpt)
        val start = match.first - excerptStart
        val end = match.last + 1 - excerptStart
        if (start !in excerpt.indices || end !in (start + 1)..excerpt.length) return null

        val storedOffset = passage.bodyOffset ?: passage.locator?.takeIf { it.startsWith("text:") }
            ?.substringAfter(':')?.toIntOrNull()?.minus(1)
        if (storedOffset != null && bodyStart != null) {
            val hit = storedOffset - bodyStart
            if (body.startsWith(excerpt, hit - start)) return hit until (hit + end - start)
        }

        // Chunk excerpts may normalize whitespace. Capture the chosen term inside its surrounding text.
        val prefix = readerExcerptPattern(excerpt.substring(0, start))
        val term = readerExcerptPattern(excerpt.substring(start, end))
        val suffix = readerExcerptPattern(excerpt.substring(end))
        val pattern = Regex("$prefix($term)$suffix")
        fun findUnique(from: Int, to: Int): IntRange? {
            val captured = pattern.findAll(body.substring(from, to)).take(2).toList().singleOrNull()
                ?.groups?.get(1)?.range ?: return null
            return (captured.first + from)..(captured.last + from)
        }

        val anchor = passage.locator?.let { key -> anchors.singleOrNull { it.locator == key } }
        return if (anchor != null) findUnique(anchor.offset, anchor.end) else findUnique(0, body.length)
    }

    fun search(query: String): List<Ui106ReaderMatch> {
        val tokens = query.trim().split(Regex("\\s+")).filter(String::isNotBlank).distinct().take(12)
        if (tokens.isEmpty()) return emptyList()
        val pattern = Regex(tokens.joinToString("|", transform = Regex::escape), RegexOption.IGNORE_CASE)
        return pattern.findAll(body).take(MAX_MATCHES).map { match ->
            val start = (match.range.first - MATCH_CONTEXT).coerceAtLeast(0).safeOffset(body)
            val end = (match.range.last + 1 + MATCH_CONTEXT).coerceAtMost(body.length).safeOffset(body)
            val text = buildString {
                if (start > 0) append('…')
                append(body, start, end)
                if (end < body.length) append('…')
            }
            val locator = anchors.lastOrNull { match.range.first in it.offset until it.end && it.locator != null }?.locator
            val prefixLength = if (start > 0) 1 else 0
            val focus = match.range.first - start + prefixLength
            val passage = KnowledgeSearchPassage(text, locator, matchedRange = focus until (focus + match.value.length))
            Ui106ReaderMatch(passage, tokens, match.range.first)
        }.toList()
    }
}

private fun readerExcerptPattern(text: String): String =
    Regex("""\s+""").split(text).joinToString("""\s+""", transform = Regex::escape)

internal fun buildKnowledgeReaderText(document: KnowledgeDocEntity, originalText: String): KnowledgeReaderText {
    val parsed = parsePdfStructuredContent(originalText, document.fileType)
    val body = parsed.body
    val bodyStart = when {
        originalText == body -> 0
        originalText.trimEnd().endsWith(body) -> originalText.trimEnd().length - body.length
        else -> null
    }
    val pages = buildList {
        add(0)
        var start = 0
        while (start + PAGE_SIZE < body.length) {
            val limit = start + PAGE_SIZE
            val newline = body.lastIndexOf('\n', limit).takeIf { it > start + PAGE_SIZE / 2 }
            start = (newline?.plus(1) ?: limit).safeOffset(body)
            add(start)
        }
    }
    val artifact = KnowledgeParsedArtifact.read(document.metadataJson)
        ?.takeIf { KnowledgeParsedArtifact.matchesDocument(it, document) }
    val blocks = artifact?.blocks ?: KnowledgeParsedArtifact.readPdfLayout(document)
        ?.let { KnowledgeParsedArtifact.restorePdfBlocks(it, originalText) }
    val anchors = verifiedBlockAnchors(body, blocks)
        ?: headingAnchors(body, parsed.outline)
        ?: paragraphAnchors(body)
    return KnowledgeReaderText(parsed, bodyStart, pages, anchors)
}

private fun verifiedBlockAnchors(body: String, blocks: List<ParsedBlock>?): List<KnowledgeReaderAnchor>? {
    if (blocks.isNullOrEmpty() || body != KnowledgeParsedArtifact.joinedText(blocks)) return null
    var offset = 0
    return blocks.mapIndexedNotNull { index, block ->
        val text = if (index == 0) block.text.trimStart() else block.text
        val start = offset
        val end = (start + text.length).coerceAtMost(body.length)
        offset += text.length + 1
        if (start >= end) return@mapIndexedNotNull null
        val locator = KnowledgeParsedArtifact.locator(block)
        KnowledgeReaderAnchor(start, end, locator = locator)
    }
}

private fun headingAnchors(body: String, outline: List<String>): List<KnowledgeReaderAnchor>? {
    val markdown = readerHeading.findAll(body).map { it.range.first to it.groupValues[1].trim() }.toList()
    val headings = markdown.ifEmpty {
        outline.mapNotNull { label ->
            val text = label.trim().trimStart('•', '-', '*').trim()
            if (text.isEmpty()) return@mapNotNull null
            val line = Regex("""(?m)^[ \t]*${Regex.escape(text)}[ \t]*$""")
            line.findAll(body).take(2).toList().singleOrNull()?.let { it.range.first to text }
        }.sortedBy { it.first }.distinctBy { it.first }
    }
    if (headings.isEmpty()) return null
    return headings.mapIndexed { index, (start, label) ->
        KnowledgeReaderAnchor(start, headings.getOrNull(index + 1)?.first ?: body.length, label)
    }
}

private fun paragraphAnchors(body: String): List<KnowledgeReaderAnchor> {
    if (body.isBlank()) return emptyList()
    val starts = listOf(0) + readerBreak.findAll(body).map { it.range.last + 1 }.filter { it < body.length }.toList()
    return starts.mapIndexed { index, offset ->
        KnowledgeReaderAnchor(offset, starts.getOrElse(index + 1) { body.length })
    }
}

internal fun readerSelectedMark(body: String, pageStart: Int, start: Int, end: Int, kind: KnowledgeReaderMarkKind): KnowledgeReaderMark? {
    if (start < 0 || end > body.length || start >= end) return null
    val selected = body.substring(start, end)
    val leading = selected.indexOfFirst { !it.isWhitespace() }
    if (leading < 0) return null
    val exclusiveEnd = selected.indexOfLast { !it.isWhitespace() } + 1
    val length = exclusiveEnd - leading
    if (length > KNOWLEDGE_READER_MAX_SELECTION || body[start + leading].isLowSurrogate() ||
        (start + exclusiveEnd < body.length && body[start + exclusiveEnd].isLowSurrogate())
    ) return null
    return KnowledgeReaderMark(pageStart + start + leading, pageStart + start + exclusiveEnd, kind)
}

private fun Int.safeOffset(body: String): Int =
    if (this in body.indices && body[this].isLowSurrogate()) this - 1 else this
