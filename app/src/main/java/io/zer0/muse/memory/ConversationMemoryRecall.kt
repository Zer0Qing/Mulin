package io.zer0.muse.memory

import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.memory.fact.FactStore
import io.zer0.memory.runtime.MemoryScopeKey
import io.zer0.muse.rag.EmbeddingService
import kotlin.math.sqrt

private const val MEMORY_VECTOR_CANDIDATES = 64
private const val MIN_MEMORY_COSINE = 0.55f

internal suspend fun recallConversationFacts(
    store: FactStore,
    scope: MemoryScopeKey,
    query: String,
    excludeLines: Set<String>,
    embedding: EmbeddingService?,
    localModelPath: String,
    limit: Int = 8,
): List<FactStore.Fact> = store.recallScopedFacts(scope, query, excludeLines, embedding, localModelPath, limit, recordUsage = true)

internal suspend fun FactStore.recallScopedFacts(
    scope: MemoryScopeKey,
    query: String,
    excludeLines: Set<String>,
    embedding: EmbeddingService?,
    localModelPath: String,
    limit: Int = 8,
    recordUsage: Boolean,
): List<FactStore.Fact> {
    val store = this
    if (query.isBlank() || limit <= 0) return emptyList()
    val lexical = resultOf {
        store.searchRelevantFacts(query, scope.scope, scope.spaceId, limit, recordUsage = false, excludeLines = excludeLines)
    }.onError { _, error ->
        Logger.w("ConversationMemory", "Lexical recall failed; semantic recall can still run", error)
    }.getOrNull().orEmpty()
    val semantic = if (embedding == null) {
        emptyList()
    } else {
        resultOf {
            if (!embedding.hasLocalMemoryEmbedding(localModelPath)) return@resultOf emptyList()
            val corpus = store.semanticRecallCandidates(scope.scope, scope.spaceId, MEMORY_VECTOR_CANDIDATES)
            val candidates = (lexical + corpus)
                .filterNot { it.fact.trim() in excludeLines }
                .distinctBy { it.id }
            if (candidates.isEmpty()) return@resultOf emptyList()
            val vectors = embedding.embedMemoryLocally(localModelPath, listOf(query) + candidates.map { it.fact })
            if (vectors == null || vectors.size != candidates.size + 1) return@resultOf emptyList()
            val queryVector = vectors.first()
            candidates.zip(vectors.drop(1)) { fact, vector -> fact to cosineSimilarity(queryVector, vector) }
                .filter { (_, score) -> score >= MIN_MEMORY_COSINE }
                .sortedByDescending { (_, score) -> score }
                .map { (fact, _) -> fact }
        }.onError { _, error ->
            Logger.w("ConversationMemory", "Semantic recall failed; keeping lexical matches", error)
        }.getOrNull().orEmpty()
    }
    return (semantic + lexical).distinctBy { it.id }.take(limit).also { selected ->
        if (recordUsage && selected.isNotEmpty() && !io.zer0.muse.tools.MemoryActions.readOnly(query)) {
            store.recordRelevantMemoryHits(selected)
        }
    }
}

private fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
    if (a.size != b.size || a.isEmpty()) return 0f
    var dot = 0.0
    var normA = 0.0
    var normB = 0.0
    for (i in a.indices) {
        val x = a[i].toDouble()
        val y = b[i].toDouble()
        dot += x * y
        normA += x * x
        normB += y * y
    }
    if (normA <= 0.0 || normB <= 0.0) return 0f
    val score = dot / sqrt(normA * normB)
    return if (score.isFinite()) score.toFloat() else 0f
}
