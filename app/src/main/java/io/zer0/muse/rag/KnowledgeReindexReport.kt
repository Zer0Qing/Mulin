package io.zer0.muse.rag

import java.io.FileNotFoundException

internal enum class KnowledgeIndexIssue {
    DocumentChanged, LibraryUnavailable, Restoring, SourceChanged, SourceMissing, Embedding, KeywordRepair;

    companion object {
        fun from(error: Throwable): KnowledgeIndexIssue = when (error) {
            is KnowledgeDocumentChanged -> DocumentChanged
            is io.zer0.muse.knowledge.storage.KnowledgeLibraryUnavailable -> LibraryUnavailable
            is KnowledgeRestoreInProgress -> Restoring
            is KnowledgeSourceChanged -> SourceChanged
            is KnowledgeSourceUnavailable, is SecurityException, is FileNotFoundException -> SourceMissing
            else -> Embedding
        }
    }
}

internal data class KnowledgeReindexFailure(
    val documentId: String,
    val title: String,
    val issue: KnowledgeIndexIssue,
    val diagnostic: String,
)

internal data class KnowledgeReindexReport(
    val total: Int,
    val failures: List<KnowledgeReindexFailure> = emptyList(),
    val internalFailures: Int = 0,
) {
    val succeeded: Int get() = total - failures.size
}
