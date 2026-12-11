package io.zer0.muse.rag

import io.zer0.muse.data.knowledge.KnowledgeDocEntity

internal const val KNOWLEDGE_DOCUMENT_PREVIEW_CHARS = 500_000

internal fun KnowledgeDocEntity.hasCompleteStoredBody(): Boolean =
    if (contentHash.isNotBlank()) {
        contentHash == RagService.computeContentHash(content)
    } else {
        content.length < KNOWLEDGE_DOCUMENT_PREVIEW_CHARS
    }

internal class KnowledgeDocumentChanged : IllegalStateException("The document has changed or was removed")
internal class KnowledgeSourceChanged : IllegalStateException("The source changed. Import the updated file to use it.")
internal class KnowledgeSourceUnavailable : IllegalStateException("The original document could not be read")
internal class KnowledgeRestoreInProgress : IllegalStateException("Backup restore is in progress")
