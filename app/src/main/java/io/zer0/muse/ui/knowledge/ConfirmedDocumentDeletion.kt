package io.zer0.muse.ui.knowledge

import androidx.compose.runtime.mutableStateMapOf
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.rag.KnowledgeDocumentChanged
import io.zer0.muse.rag.RagService
import kotlinx.coroutines.flow.first

// One owner per ID across screen recreation. No document content survives the operation.
internal object PendingDocumentDeletes {
    private val active = mutableStateMapOf<String, Unit>()

    fun busy(id: String) = id in active

    suspend fun run(id: String, operation: suspend () -> Unit) {
        if (busy(id)) return
        active[id] = Unit
        try {
            operation()
        } finally {
            active.remove(id)
        }
    }
}

// The row captures the complete immutable entity when opening confirmation,
// including content for legacy documents that have no hash.
internal class ConfirmedDocumentDeletion(
    private val document: KnowledgeDocEntity,
    private val space: String,
    private val changedAt: Long,
    private val generation: Long,
    private val subscription: KnowledgeDocumentLoad,
    private val request: Int,
    private val settings: SettingsRepository,
    private val service: RagService,
) {
    private suspend fun current(): Boolean =
        settings.currentSpaceIdFlow.first() == space && settings.currentSpaceChangedAtFlow.first() == changedAt &&
            subscription.writable(request) && !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation

    suspend fun deleteDocument(id: String) {
        val db = service.knowledgeDb ?: throw KnowledgeDocumentChanged()
        if (id != document.id || !current()) throw KnowledgeDocumentChanged()
        service.deleteDocumentIfAllowed(id) { row ->
            // This runs inside the same transaction as FTS, chunks, publication and document removal.
            if (row != document || db.knowledgeDocDao().getLibraryDocument(id) != document || !current()) {
                throw KnowledgeDocumentChanged()
            }
            true
        }
    }
}
