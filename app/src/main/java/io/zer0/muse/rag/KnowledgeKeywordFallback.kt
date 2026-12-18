package io.zer0.muse.rag

import io.zer0.muse.knowledge.retrieval.allowsAssistantLookup
import io.zer0.common.resultOf
import io.zer0.muse.data.knowledge.KnowledgeChunkDao
import io.zer0.muse.data.knowledge.KnowledgeChunkEntity
import io.zer0.muse.data.knowledge.KnowledgeChunkFtsDao
import io.zer0.muse.data.knowledge.KnowledgeChunkFtsHit
import io.zer0.muse.data.knowledge.KnowledgeDocDao
import io.zer0.muse.data.knowledge.KnowledgeDocDao.Companion.escapeLikeQuery
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import kotlinx.coroutines.flow.first

/** A keyword-retrieved chunk with enough identity to produce a real citation. */
data class KeywordFallbackResult(
    val docId: String,
    val docTitle: String,
    val snippet: String,
    val chunkId: String = "",
    val chunkIndex: Int = 0,
    val score: Float = 0f,
    val isInternal: Boolean = false,
    val metadataJson: String = "{}",
    val createdAt: Long = 0L,
)

/** Keeps FTS and LIKE fallback behavior aligned with vector scope and metadata filters. */
object KnowledgeKeywordFallback {
    data class SearchDaos(
        val docDao: KnowledgeDocDao,
        val chunkDao: KnowledgeChunkDao,
        val ftsDao: KnowledgeChunkFtsDao,
    )

    suspend fun search(
        query: String,
        topK: Int,
        scopeDocIds: List<String>?,
        metadataFilter: VectorSearchService.MetadataFilter?,
        daos: SearchDaos,
        allowedAttachmentIds: Set<String> = emptySet(),
        assistantUse: Boolean = true,
    ): List<KeywordFallbackResult> {
        val cleanQuery = HybridSearchService.sanitizeQueryForRag(query)
        if (cleanQuery.isBlank() || topK <= 0 || scopeDocIds?.isEmpty() == true) return emptyList()
        val allowedIds = scopeDocIds?.toSet()
        val filter = metadataFilter?.takeUnless { it.isEmpty() }
        val indexedResults = searchIndexedChunks(cleanQuery, topK, allowedIds, filter, daos, allowedAttachmentIds, assistantUse)
        return if (indexedResults.isNotEmpty()) {
            indexedResults
        } else {
            searchDocuments(cleanQuery, topK, allowedIds, filter, daos, allowedAttachmentIds, assistantUse)
        }
    }

    private suspend fun searchIndexedChunks(
        query: String,
        topK: Int,
        allowedIds: Set<String>?,
        filter: VectorSearchService.MetadataFilter?,
        daos: SearchDaos,
        allowedAttachmentIds: Set<String>,
        assistantUse: Boolean,
    ): List<KeywordFallbackResult> {
        val ftsQuery = HybridSearchService.buildFtsQuery(query, matchAny = true)
        val limit = (topK * 8).coerceAtLeast(50)
        val hits = resultOf {
            if (allowedIds == null) {
                daos.ftsDao.searchBm25Visible(ftsQuery, allowedAttachmentIds.toList(), limit)
            } else {
                daos.ftsDao.searchBm25Scoped(ftsQuery, allowedIds.toList(), limit)
            }
        }
            .getOrNull()
            .orEmpty()
        val chunks = if (hits.isEmpty()) {
            emptyList()
        } else {
            resultOf { daos.chunkDao.getByIds(hits.map { it.chunkId }.distinct()) }
                .getOrNull()
                .orEmpty()
        }
        val chunkById = chunks.associateBy { it.id }
        val docs = if (chunks.isEmpty()) {
            emptyList()
        } else {
            resultOf { daos.docDao.getByIds(chunks.map { it.docId }.distinct()) }
                .getOrNull()
                .orEmpty()
        }
        val docById = docs.asSequence()
            .filter { it.isVisible(allowedIds, allowedAttachmentIds) && (!assistantUse || it.allowsAssistantLookup()) }
            .associateBy { it.id }

        return hits.mapNotNull { hit ->
            val result = resultForFtsHit(hit, chunkById, docById, filter) ?: return@mapNotNull null
            if (hit.score >= 0.0) {
                val relevance = HybridSearchService.computeLexicalRelevance(
                    query = query,
                    content = result.snippet,
                    title = result.docTitle,
                )
                if (relevance < minimumRelevance(query)) {
                    return@mapNotNull null
                }
                result.copy(score = relevance)
            } else {
                result
            }
        }.distinctBy { it.chunkId }.sortedByDescending { it.score }.take(topK)
    }

    private fun resultForFtsHit(
        hit: KnowledgeChunkFtsHit,
        chunksById: Map<String, KnowledgeChunkEntity>,
        docsById: Map<String, KnowledgeDocEntity>,
        filter: VectorSearchService.MetadataFilter?,
    ): KeywordFallbackResult? = chunksById[hit.chunkId]?.let { chunk ->
        docsById[chunk.docId]?.takeIf { doc ->
            filter == null || filter.matches(doc.id, doc.title, chunk.metadataJson, chunk.createdAt)
        }?.let { doc ->
            KeywordFallbackResult(
                docId = doc.id,
                docTitle = doc.title,
                snippet = chunk.content.take(MAX_SNIPPET_CHARS),
                chunkId = chunk.id,
                chunkIndex = chunk.chunkIndex,
                score = (-hit.score).toFloat(),
                metadataJson = chunk.metadataJson,
                createdAt = chunk.createdAt,
            )
        }
    }

    private suspend fun searchDocuments(
        query: String,
        topK: Int,
        allowedIds: Set<String>?,
        filter: VectorSearchService.MetadataFilter?,
        daos: SearchDaos,
        allowedAttachmentIds: Set<String>,
        assistantUse: Boolean,
    ): List<KeywordFallbackResult> {
        val fallbackDocs = resultOf {
            if (allowedIds == null) {
                daos.docDao.search(escapeLikeQuery(query)).first()
            } else {
                allowedIds.chunked(900).flatMap { daos.docDao.getByIds(it) }
            }
        }.getOrNull().orEmpty()
        val publicDocs = fallbackDocs.asSequence()
            .filter { it.isVisible(allowedIds, allowedAttachmentIds) && (!assistantUse || it.allowsAssistantLookup()) }
            .filter { doc ->
                allowedIds == null ||
                    doc.title.contains(query, ignoreCase = true) ||
                    doc.content.contains(query, ignoreCase = true) ||
                    HybridSearchService.computeLexicalRelevance(
                        query = query,
                        content = doc.content.take(2000),
                        title = doc.title,
                    ) >= HybridSearchService.MIN_UNSCORED_LEXICAL_RELEVANCE
            }
            .toList()
        val results = mutableListOf<KeywordFallbackResult>()
        for (doc in publicDocs) {
            resultForDocument(query, doc, filter, daos.chunkDao)?.let(results::add)
        }
        return results.sortedByDescending { it.score }.take(topK)
    }

    private suspend fun resultForDocument(
        query: String,
        doc: KnowledgeDocEntity,
        filter: VectorSearchService.MetadataFilter?,
        chunkDao: KnowledgeChunkDao,
    ): KeywordFallbackResult? {
        val docChunks = resultOf { chunkDao.getByDoc(doc.id) }.getOrNull().orEmpty()
        val matchingChunk = docChunks.asSequence()
            .filter { filter == null || filter.matches(doc.id, doc.title, it.metadataJson, it.createdAt) }
            .map { it to HybridSearchService.computeLexicalRelevance(query, it.content) }
            .filter { it.second >= minimumRelevance(query) }
            .maxByOrNull { it.second }
        if (matchingChunk != null) {
            val (chunk, score) = matchingChunk
            return KeywordFallbackResult(
                doc.id,
                doc.title,
                chunk.content.take(MAX_SNIPPET_CHARS),
                chunk.id,
                chunk.chunkIndex,
                score,
                metadataJson = chunk.metadataJson,
                createdAt = chunk.createdAt,
            )
        }
        if (filter != null) return null
        if (docChunks.isNotEmpty() && !doc.title.contains(query, ignoreCase = true)) return null
        val position = doc.content.indexOf(query, ignoreCase = true)
        if (position < 0 && !doc.title.contains(query, ignoreCase = true)) return null
        val start = (position - 100).coerceAtLeast(0)
        return KeywordFallbackResult(doc.id, doc.title, doc.content.drop(start).take(MAX_SNIPPET_CHARS))
    }

    private fun KnowledgeDocEntity.isVisible(allowedIds: Set<String>?, allowedAttachmentIds: Set<String>): Boolean =
        !isInternal && (allowedIds == null || id in allowedIds) &&
            ((fileType != SessionAttachment.FILE_TYPE && !SessionAttachment.isSessionAttachmentDocId(id)) || id in allowedAttachmentIds)

    private fun minimumRelevance(query: String): Float =
        if (query.any { it in '\u4E00'..'\u9FFF' }) 0.26f else HybridSearchService.MIN_UNSCORED_LEXICAL_RELEVANCE

    private const val MAX_SNIPPET_CHARS = 500
}
