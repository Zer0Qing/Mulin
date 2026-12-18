package io.zer0.muse.ui.memory

import android.content.Context
import android.util.AtomicFile
import io.zer0.common.Hashing
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.knowledge.KnowledgeDocTitleRow
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.knowledge.domain.KnowledgeScope
import io.zer0.muse.knowledge.retrieval.KnowledgeReadAccess
import io.zer0.muse.knowledge.retrieval.resolveReadAccess
import io.zer0.muse.rag.RagService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileNotFoundException

@Serializable
internal data class MemoryKnowledgeLink(
    val assistantId: String,
    val spaceId: String,
    val experienceId: String,
    val documentId: String,
    val version: String,
) {
    fun belongsTo(assistantId: String, spaceId: String, experienceId: String): Boolean =
        this.assistantId == assistantId && this.spaceId == spaceId && this.experienceId == experienceId
}

internal data class MemoryKnowledgeReference(val link: MemoryKnowledgeLink, val title: String)

internal class MemoryKnowledgeLinks(
    context: Context,
    private val db: MuseDb,
    private val assistants: AssistantRepository,
    private val rag: RagService,
) {
    private val storage = AtomicFile(File(context.noBackupFilesDir, "memory-knowledge-links.json"))
    private val docs = db.knowledgeDocDao()
    val accessChanges = db.invalidationTracker.createFlow(
        "knowledge_docs", "knowledge_v2_docs", "knowledge_folders", "assistants",
    )

    suspend fun choices(assistantId: String, query: String): List<KnowledgeDocTitleRow> = withContext(Dispatchers.IO) {
        val access = access(assistantId)
        val ids = docs.getDocTitles().asSequence()
            .filter { it.title.contains(query.trim(), ignoreCase = true) && access.docIds?.contains(it.id) != false }
            .map { it.id }.toList()
        buildList {
            for (batch in ids.chunked(SQL_BATCH)) {
                val titles = docs.getVisibleDocumentTitles(batch).associateBy { it.id }
                addAll(batch.mapNotNull(titles::get).take(CHOICE_LIMIT - size))
                if (size == CHOICE_LIMIT) break
            }
        }
    }

    suspend fun references(assistantId: String, spaceId: String, experienceId: String): List<MemoryKnowledgeReference> =
        withContext(Dispatchers.IO) {
            lock.withLock { read() }.filter { it.belongsTo(assistantId, spaceId, experienceId) }.mapNotNull { link ->
                resolve(link)?.let { MemoryKnowledgeReference(link, it.title) }
            }
        }

    suspend fun prepare(assistantId: String, spaceId: String, experienceId: String, documentId: String): MemoryKnowledgeLink? =
        withContext(Dispatchers.IO) {
            val doc = authorizedDoc(assistantId, documentId) ?: return@withContext null
            MemoryKnowledgeLink(assistantId, spaceId, experienceId, documentId, version(doc))
        }

    suspend fun link(link: MemoryKnowledgeLink, isCurrent: suspend () -> Boolean): Boolean = update { previous ->
        if (!isCurrent() || resolve(link) == null) return@update null
        previous.filterNot { it.belongsTo(link.assistantId, link.spaceId, link.experienceId) && it.documentId == link.documentId } + link
    }

    suspend fun unlink(link: MemoryKnowledgeLink, isCurrent: suspend () -> Boolean): Boolean = update { previous ->
        if (!isCurrent()) return@update null
        previous - link
    }

    suspend fun resolve(link: MemoryKnowledgeLink): KnowledgeDocEntity? = withContext(Dispatchers.IO) {
        authorizedDoc(link.assistantId, link.documentId)?.takeIf { version(it) == link.version }
    }

    private suspend fun authorizedDoc(assistantId: String, documentId: String): KnowledgeDocEntity? {
        val read = access(assistantId)
        return docs.getLibraryDocument(documentId)?.takeIf(read::allows)
    }

    private suspend fun access(assistantId: String): KnowledgeReadAccess {
        val assistant = assistants.getById(assistantId)?.takeIf { it.enabled } ?: return KnowledgeReadAccess.Denied
        val read = rag.resolveReadAccess(assistant, assistants)
        check(read.scope !is KnowledgeScope.Failed)
        return read
    }

    private suspend fun version(doc: KnowledgeDocEntity): String {
        val mirror = db.knowledgeV2Dao().getDoc(doc.id)?.currentRevisionId.orEmpty()
        val bodyHash = doc.contentHash.ifBlank { Hashing.sha256Hex(doc.content) }
        return Hashing.sha256Hex(listOf(mirror, doc.kbId, doc.filePath, doc.fileType, bodyHash).joinToString("\u0000"))
    }

    private fun read(): List<MemoryKnowledgeLink> {
        val bytes = try {
            storage.readFully()
        } catch (error: FileNotFoundException) {
            if (storage.baseFile.exists()) throw error
            return emptyList()
        }
        return Json.decodeFromString<List<MemoryKnowledgeLink>>(bytes.decodeToString())
    }

    private suspend fun update(transform: suspend (List<MemoryKnowledgeLink>) -> List<MemoryKnowledgeLink>?): Boolean =
        withContext(Dispatchers.IO) {
            val generation = ProcessWriteGate.generation
            lock.withLock {
                if (ProcessWriteGate.restoring) return@withLock false
                val current = read()
                val next = transform(current) ?: return@withLock false
                if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withLock false
                if (current == next) return@withLock true
                val output = storage.startWrite()
                try {
                    output.write(Json.encodeToString(next).encodeToByteArray())
                    storage.finishWrite(output)
                    true
                } catch (error: Exception) {
                    storage.failWrite(output)
                    throw error
                }
            }
        }

    private companion object {
        val lock = Mutex()
        const val SQL_BATCH = 400
        const val CHOICE_LIMIT = 50
    }
}
