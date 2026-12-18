package io.zer0.muse.ui.screen

import io.zer0.common.Hashing
import io.zer0.muse.data.knowledge.KnowledgeBodyIndexRow
import io.zer0.muse.data.knowledge.KnowledgeDocDao
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.rag.KnowledgeFolderBrowser
import io.zer0.muse.ui.knowledge.KnowledgeParsedArtifact
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn

private const val MAX_PASSAGES = 200
private const val CONTEXT_CHARS = 52

internal fun KnowledgeDocDao.observeKnowledgeBodyMatches(documentId: String, terms: List<String>) = combine(
    observeLibraryDocument(documentId),
    observeKnowledgeBodyIndex(documentId),
    observeKnowledgeBodyLibraryName(documentId),
) { document, index, libraryName ->
    listOfNotNull(document?.let { knowledgeBodyMatch(it, index, libraryName, terms) })
}.flowOn(Dispatchers.Default)

internal fun knowledgeBodyMatch(
    document: KnowledgeDocEntity,
    index: List<KnowledgeBodyIndexRow>,
    libraryName: String?,
    terms: List<String>,
): KnowledgeSearchMatch? {
    val activeIndex = index.filter { it.updatedAt == document.updatedAt && it.contentHash == document.contentHash }
    val sources = bodySources(document, activeIndex)
    if (terms.any { term ->
            !document.title.contains(term, ignoreCase = true) && sources.none { it.text.contains(term, ignoreCase = true) }
        }
    ) return null

    val version = listOf(
        document.id, document.kbId, document.createdAt.toString(), document.updatedAt.toString(),
        document.contentHash, terms.joinToString(" "),
    ).joinToString("\n")
    val hits = buildList {
        for (source in sources) {
            if (size >= MAX_PASSAGES) break
            val sourceVersion = "$version\n${source.key}\n${Hashing.sha256Hex(source.text)}"
            for ((offset, length) in bodyHitOffsets(source.text, terms, source.skip, MAX_PASSAGES - size)) {
                val start = (offset - CONTEXT_CHARS).coerceAtLeast(0)
                val end = (offset + length + CONTEXT_CHARS).coerceAtMost(source.text.length)
                val context = source.text.substring(start, end)
                val excerpt = context.trimStart()
                val prefixLength = if (start > 0) 1 else 0
                val focus = prefixLength + offset - start - (context.length - excerpt.length)
                val text = buildString {
                    if (prefixLength > 0) append('…')
                    append(excerpt.trimEnd())
                    if (end < source.text.length) append('…')
                }
                add(KnowledgeSearchPassage(
                    text = text,
                    locator = source.locator ?: source.inlineStart?.let { "text:${it + offset + 1}" },
                    jumpKey = Hashing.sha256Hex("$sourceVersion\n$offset"),
                    bodyOffset = source.inlineStart?.plus(offset),
                    matchedRange = focus until (focus + length),
                ))
            }
        }
    }
    val folder = KnowledgeFolderBrowser.folderPath(document)
    val path = listOfNotNull(libraryName, folder).filter(String::isNotBlank).joinToString(" / ")
    return KnowledgeSearchMatch(document.id, document.title, path, terms, hits)
}

private data class BodyMatchSource(
    val key: String,
    val text: String,
    val locator: String? = null,
    val inlineStart: Int? = null,
    val skip: Int = 0,
)

private fun bodySources(document: KnowledgeDocEntity, index: List<KnowledgeBodyIndexRow>): List<BodyMatchSource> {
    val artifact = KnowledgeParsedArtifact.read(document.metadataJson)
        ?.takeIf { KnowledgeParsedArtifact.matchesDocument(it, document) }
    val blocks = artifact?.blocks ?: KnowledgeParsedArtifact.readPdfLayout(document)?.let {
        KnowledgeParsedArtifact.restorePdfBlocks(it, document.content)
    }
    if (!blocks.isNullOrEmpty()) {
        var from = 0
        return blocks.mapIndexed { i, block ->
            val inlineStart = document.content.indexOf(block.text, startIndex = from).takeIf { it >= 0 }
            if (inlineStart != null) from = inlineStart + block.text.length
            BodyMatchSource("block:$i", block.text, KnowledgeParsedArtifact.locator(block), inlineStart)
        }
    }

    val inline = BodyMatchSource("inline", document.content, inlineStart = 0)
    val fullInline = document.content.isNotBlank() && document.contentHash.isNotBlank() &&
        Hashing.sha256Hex(document.content) == document.contentHash
    if (fullInline || index.isEmpty()) return listOf(inline)

    // Published chunks can overlap. Skip only a shared suffix from the preceding adjacent chunk.
    val chunks = index.mapIndexed { i, row ->
        val previous = index.getOrNull(i - 1)
        val sameLocation = previous?.locator == row.locator || row.locator?.startsWith("chunk:") == true
        val shared = if (previous != null && previous.ordinal + 1 == row.ordinal && sameLocation) {
            sharedChunkPrefix(previous.text, row.text)
        } else {
            0
        }
        BodyMatchSource(row.sourceKey, row.text, row.locator, skip = shared)
    }
    // Use preview only when the published body cannot represent its text at all.
    val covered = document.content.isBlank() || chunks.first().text.startsWith(document.content) ||
        document.content.startsWith(chunks.first().text.trim())
    return if (covered) chunks else listOf(inline) + chunks
}

private fun sharedChunkPrefix(previous: String, current: String): Int {
    val last = minOf(previous.length, current.length - 1, 256)
    return (last downTo 16).firstOrNull { overlap ->
        previous.regionMatches(previous.length - overlap, current, 0, overlap)
    } ?: 0
}

internal fun bodyHitOffsets(
    text: String,
    terms: List<String>,
    start: Int,
    limit: Int,
): List<Pair<Int, Int>> {
    val usableTerms = terms.filter(String::isNotEmpty)
    if (usableTerms.isEmpty() || limit <= 0) return emptyList()
    var next = start
    return buildList {
        while (size < limit) {
            val hit = usableTerms.asSequence().map { it to text.indexOf(it, startIndex = next, ignoreCase = true) }
                .filter { it.second >= 0 }
                .minWithOrNull(compareBy<Pair<String, Int>> { it.second }.thenByDescending { it.first.length })
                ?: break
            val (term, offset) = hit
            add(offset to term.length)
            next = offset + term.length
        }
    }
}
