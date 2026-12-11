package io.zer0.muse.knowledge.storage

import androidx.room.withTransaction
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.knowledge.KnowledgeBaseDao
import io.zer0.muse.data.knowledge.KnowledgeBaseEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.rag.KnowledgeRestoreInProgress
import java.io.Serializable
import java.util.UUID

internal data class KnowledgeLibraryEdit(
    val id: String = "kb-${UUID.randomUUID()}",
    val name: String? = null,
    val description: String = "",
    val generation: Long = ProcessWriteGate.generation,
) : Serializable

internal class KnowledgeLibraryChanged : IllegalStateException("The knowledge base has changed")

internal class KnowledgeLibraryUnavailable : IllegalStateException("The knowledge base no longer exists")

internal fun requireKnowledgeLibraryGeneration(generation: Long) {
    if (ProcessWriteGate.restoring) throw KnowledgeRestoreInProgress()
    if (generation != ProcessWriteGate.generation) throw KnowledgeLibraryChanged()
}

internal class KnowledgeLibraryEditor(
    private val database: MuseDb,
    private val dao: KnowledgeBaseDao,
) {
    suspend fun save(original: KnowledgeLibraryEdit, name: String, description: String) {
        val title = name.trim()
        val detail = description.trim()
        require(title.isNotEmpty())
        database.withTransaction {
            requireKnowledgeLibraryGeneration(original.generation)
            val now = System.currentTimeMillis()
            val id = original.id
            val current = dao.getById(id)
            if (current != null && current.name == title && current.description == detail) return@withTransaction
            if (original.name == null) {
                if (current != null) throw KnowledgeLibraryChanged()
                dao.upsert(
                    KnowledgeBaseEntity(
                        id = id,
                        name = title,
                        description = detail,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
            } else {
                if (current == null) throw KnowledgeLibraryUnavailable()
                if (current.name != original.name || current.description != original.description) {
                    throw KnowledgeLibraryChanged()
                }
                if (dao.updateDetails(id, title, detail, now) != 1) throw KnowledgeLibraryUnavailable()
            }
            requireKnowledgeLibraryGeneration(original.generation)
        }
    }
}
