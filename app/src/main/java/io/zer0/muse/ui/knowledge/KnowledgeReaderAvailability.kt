package io.zer0.muse.ui.knowledge

import io.zer0.muse.knowledge.ingest.ParseCoverage

internal enum class KnowledgeReaderParse { PENDING, NO_TEXT, FAILED, PARTIAL, READY }

internal enum class KnowledgeReaderIndex { PENDING, RUNNING, FAILED, FAILED_WITH_INDEX, READY }

internal enum class KnowledgeReaderNext { REPLACE_SOURCE, BUILD_INDEX, INDEX_PROGRESS, INDEX_RESULT, SEARCH_BODY }

internal data class KnowledgeReaderAvailability(
    val parsing: KnowledgeReaderParse,
    val indexing: KnowledgeReaderIndex,
    val next: KnowledgeReaderNext,
)

internal fun knowledgeReaderAvailability(
    coverage: ParseCoverage?,
    hasStoredText: Boolean,
    chunkCount: Int,
    brokenIndex: Boolean,
    indexingDocument: Boolean,
    failedIndexAttempt: Boolean,
): KnowledgeReaderAvailability {
    val parsing = when (coverage) {
        ParseCoverage.NO_TEXT -> KnowledgeReaderParse.NO_TEXT
        ParseCoverage.FAILED -> KnowledgeReaderParse.FAILED
        ParseCoverage.PARTIAL -> KnowledgeReaderParse.PARTIAL
        ParseCoverage.COMPLETE, null -> if (hasStoredText || chunkCount > 0) {
            KnowledgeReaderParse.READY
        } else {
            KnowledgeReaderParse.PENDING
        }
    }
    val usableIndex = chunkCount > 0 && !brokenIndex && when (parsing) {
        KnowledgeReaderParse.PARTIAL, KnowledgeReaderParse.READY -> true
        KnowledgeReaderParse.PENDING, KnowledgeReaderParse.NO_TEXT, KnowledgeReaderParse.FAILED -> false
    }
    val indexing = when {
        indexingDocument -> KnowledgeReaderIndex.RUNNING
        failedIndexAttempt && usableIndex -> KnowledgeReaderIndex.FAILED_WITH_INDEX
        failedIndexAttempt || brokenIndex -> KnowledgeReaderIndex.FAILED
        usableIndex -> KnowledgeReaderIndex.READY
        else -> KnowledgeReaderIndex.PENDING
    }
    val next = when {
        indexingDocument -> KnowledgeReaderNext.INDEX_PROGRESS
        usableIndex -> KnowledgeReaderNext.SEARCH_BODY
        failedIndexAttempt -> KnowledgeReaderNext.INDEX_RESULT
        !hasStoredText || parsing == KnowledgeReaderParse.NO_TEXT || parsing == KnowledgeReaderParse.FAILED ->
            KnowledgeReaderNext.REPLACE_SOURCE
        else -> KnowledgeReaderNext.BUILD_INDEX
    }
    return KnowledgeReaderAvailability(parsing, indexing, next)
}

internal enum class KnowledgeReaderIndexMethod { KEYWORDS, ON_DEVICE, CLOUD, UNKNOWN }

internal fun knowledgeReaderIndexMethod(embeddingModel: String): KnowledgeReaderIndexMethod = when {
    // Keyword imports publish searchable chunks without an embedding model key.
    embeddingModel.isBlank() || embeddingModel == "embed:local_keyword" -> KnowledgeReaderIndexMethod.KEYWORDS
    embeddingModel.startsWith("embed:local_onnx:") -> KnowledgeReaderIndexMethod.ON_DEVICE
    embeddingModel.startsWith("embed:cloud:") -> KnowledgeReaderIndexMethod.CLOUD
    else -> KnowledgeReaderIndexMethod.UNKNOWN
}
