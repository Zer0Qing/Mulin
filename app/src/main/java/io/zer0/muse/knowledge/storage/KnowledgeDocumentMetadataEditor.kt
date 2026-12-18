package io.zer0.muse.knowledge.storage

import androidx.room.withTransaction
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.knowledge.KnowledgeDocDao
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.rag.KnowledgeFolderBrowser

internal class KnowledgeDocumentMetadataEditor(
    private val database: MuseDb,
    private val dao: KnowledgeDocDao,
) {
    enum class Outcome { SAVED, CHANGED, UNAVAILABLE, RESTORING }

    suspend fun rename(original: KnowledgeDocEntity, title: String, generation: Long): Outcome =
        edit(original.id, original.kbId, generation) { current ->
            when (current.title) {
                title -> Outcome.SAVED
                original.title -> outcomeOf(dao.updateTitle(current.id, title, System.currentTimeMillis()))
                else -> Outcome.CHANGED
            }
        }

    suspend fun move(original: KnowledgeDocEntity, folder: String, generation: Long): Outcome =
        edit(original.id, original.kbId, generation) { current ->
            when (KnowledgeFolderBrowser.folderPath(current)) {
                folder -> Outcome.SAVED
                KnowledgeFolderBrowser.folderPath(original) -> {
                    val metadata = KnowledgeFolderBrowser.withFolderPath(current, folder).metadataJson
                    outcomeOf(dao.updateMetadata(current.id, metadata, System.currentTimeMillis()))
                }
                else -> Outcome.CHANGED
            }
        }

    suspend fun applyCover(target: KnowledgeCoverTarget, fileName: String?, generatedFrom: KnowledgeDocEntity? = null): Outcome =
        edit(target.documentId, target.libraryId, target.generation) { current ->
            val currentCover = KnowledgeDocumentCover.fileName(current)
            when {
                currentCover == fileName -> Outcome.SAVED
                currentCover != target.previousFileName -> Outcome.CHANGED
                generatedFrom != null && !hasSameCoverInput(current, generatedFrom) -> Outcome.CHANGED
                else -> outcomeOf(
                    dao.updateMetadata(
                        current.id,
                        KnowledgeDocumentCover.update(current.metadataJson, fileName),
                        System.currentTimeMillis(),
                    ),
                )
            }
        }

    private fun hasSameCoverInput(current: KnowledgeDocEntity, original: KnowledgeDocEntity): Boolean =
        current.title == original.title && current.contentHash == original.contentHash &&
            current.content == original.content && current.filePath == original.filePath

    private suspend fun edit(id: String, kbId: String, generation: Long, operation: suspend (KnowledgeDocEntity) -> Outcome): Outcome =
        database.withTransaction {
            if (ProcessWriteGate.restoring) return@withTransaction Outcome.RESTORING
            if (ProcessWriteGate.generation != generation) return@withTransaction Outcome.CHANGED
            val current = dao.getLibraryDocument(id)?.takeIf { it.kbId == kbId }
                ?: return@withTransaction Outcome.UNAVAILABLE
            if (ProcessWriteGate.restoring) return@withTransaction Outcome.RESTORING
            if (ProcessWriteGate.generation != generation) return@withTransaction Outcome.CHANGED
            operation(current)
        }

    private fun outcomeOf(rows: Int): Outcome = if (rows == 1) Outcome.SAVED else Outcome.UNAVAILABLE
}
