package io.zer0.muse.ui.knowledge

import android.content.Context
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.knowledge.retrieval.KnowledgeDocumentSelection
import io.zer0.muse.knowledge.retrieval.KnowledgeReadAccess
import io.zer0.muse.knowledge.retrieval.allowsAssistantLookup

internal suspend fun resolveGuardedReaderPassage(
    database: MuseDb?,
    context: Context,
    passage: KnowledgeDocumentSelection.Passage,
    access: KnowledgeReadAccess,
): String? {
    database ?: return null
    val source = readKnowledgeReaderSource(database, passage.docId, context) ?: return null
    if (source.version != passage.version || !access.allows(source.document)) return null
    val text = buildKnowledgeReaderText(source.document, source.originalText).body
    if (passage.start !in text.indices || passage.end <= passage.start || passage.end > text.length) return null
    val excerpt = text.substring(passage.start, passage.end).trim().take(2400)
    val current = database.knowledgeDocDao().getLibraryDocument(passage.docId)
    return excerpt.takeIf {
        it.isNotBlank() && current != null && current == source.document && current.allowsAssistantLookup() &&
            !ProcessWriteGate.restoring && source.generation == ProcessWriteGate.generation
    }
}
