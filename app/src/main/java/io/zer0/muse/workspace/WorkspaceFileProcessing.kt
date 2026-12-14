package io.zer0.muse.workspace

import android.content.Context
import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.artifact.WorkspaceFileArtifact
import io.zer0.muse.data.knowledge.KnowledgeBaseEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.knowledge.domain.KnowledgeJobState
import io.zer0.muse.knowledge.ingest.KnowledgeImportService
import io.zer0.muse.quicktask.QuickTaskAction
import io.zer0.muse.quicktask.QuickTaskDraft
import io.zer0.muse.quicktask.QuickTaskDrafts
import io.zer0.muse.quicktask.QuickTaskReceipt
import io.zer0.muse.quicktask.QuickTaskStatus
import io.zer0.muse.quicktask.QuickTaskStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class WorkspaceFileProcessing(
    context: Context,
    private val manager: WorkspaceManager,
    private val database: MuseDb,
    private val imports: KnowledgeImportService,
) {
    private val tasks = QuickTaskStore(context.applicationContext)
    val libraries = database.knowledgeBaseDao().observeAll()

    fun supportsImport(file: WorkspaceFileVersion): Boolean = imports.supportsWorkspaceFile(file.name)

    suspend fun createTask(file: WorkspaceFileVersion, instructions: String): String = mutation.withLock {
        val generation = ProcessWriteGate.generation
        check(manager.isProcessingSourceCurrent(file))
        check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
        val id = taskId(file)
        val existing = tasks.library.first().receipts.firstOrNull { it.id == id }
        if (existing != null) return@withLock existing.id
        val requirements = instructions.lineSequence().map { it.trim().take(QuickTaskDrafts.ITEM_LIMIT) }
            .filter(String::isNotBlank).distinct().take(QuickTaskDrafts.MAX_ITEMS).toList()
        require(requirements.isNotEmpty())
        tasks.add(
            QuickTaskReceipt(
                id = id,
                action = QuickTaskAction.CHECKLIST,
                source = file.path.take(QuickTaskDrafts.SOURCE_LIMIT),
                draft = QuickTaskDraft(title = file.name, items = requirements),
                reminderMinutes = 0,
                savedRuleApplied = false,
                status = QuickTaskStatus.SAVED,
            ),
        )
    }

    suspend fun importIntoLibrary(source: WorkspaceManager.ProcessingSource, libraryId: String): String = mutation.withLock {
        val file = source.version
        check(manager.isProcessingSourceCurrent(file))
        imports.enqueueWorkspaceFile(source.uri, file.name, libraryId, importKey(file, libraryId), file.sha256) {
            manager.isProcessingSourceCurrent(file)
        }
    }

    suspend fun details(file: WorkspaceFileVersion, currentLibraries: List<KnowledgeBaseEntity>): WorkspaceProcessingDetails =
        withContext(Dispatchers.IO) {
            val receipt = tasks.library.first().receipts.firstOrNull { it.id == taskId(file) }
            val jobs = currentLibraries.mapNotNull { library ->
                val key = importKey(file, library.id)
                val job = database.knowledgeJobDao().getJob("job-workspace-$key") ?: return@mapNotNull null
                val doc = database.knowledgeDocDao().getLibraryDocument("doc-workspace-$key")?.takeIf {
                    it.kbId == library.id && it.filePath == "workspace-snapshot:$key"
                }
                val revision = doc?.let { document ->
                    database.knowledgeV2Dao().getDoc(document.id)?.let { indexed ->
                        database.knowledgeV2Dao().getRevision(indexed.currentRevisionId)
                    }?.takeIf { it.docId == document.id && it.contentHash == document.contentHash }
                }
                WorkspaceFileImport(library.name, KnowledgeJobState.valueOf(job.state), revision?.revisionNo, doc?.id)
            }
            WorkspaceProcessingDetails(receipt, jobs, artifactSource(file))
        }

    suspend fun authorizeDraft(file: WorkspaceFileVersion, decision: String, sessionId: String, assistantId: String): Boolean {
        val session = database.sessionDao().getById(sessionId) ?: return false
        if (session.assistantId != assistantId || session.deletedAt != null || session.isAgentSession) return false
        return manager.recordFileAccess(file, decision, sessionId)
    }

    suspend fun accessRecords(): List<WorkspaceAccessRecord> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        manager.recentFileAccess().take(100).map { access ->
            val session = access.sessionId?.let { database.sessionDao().getById(it) }?.takeIf { it.deletedAt == null }
            val recorded = access.stateAt(now)
            val state = if (recorded == WorkspaceFileAccessState.ACTIVE &&
                (session == null || !manager.isProcessingSourceVisible(access.file))
            ) WorkspaceFileAccessState.REVOKED else recorded
            WorkspaceAccessRecord(access, state, session?.title, session != null)
        }
    }

    private suspend fun artifactSource(file: WorkspaceFileVersion): WorkspaceConversationSource? {
        for (reference in database.artifactDao().listWorkspaceArtifactReferences()) {
            val artifact = WorkspaceFileArtifact.decode(reference.content) ?: continue
            if (artifact.path != file.path || artifact.contentSha256 != file.sha256 || artifact.pendingMove != null) continue
            val row = database.artifactDao().getById(reference.id) ?: continue
            val session = database.sessionDao().getById(row.sessionId) ?: continue
            if (session.deletedAt != null || !manager.isArtifactFileAvailable(artifact, session.id)) continue
            val message = database.messageDao().getById(session.id, row.messageId) ?: continue
            return WorkspaceConversationSource(session.id, message.id, row.title, row.createdAt)
        }
        return null
    }

    private fun taskId(file: WorkspaceFileVersion): String = "workspace-task-" + versionKey(file)

    private fun importKey(file: WorkspaceFileVersion, libraryId: String): String =
        Hashing.sha256Hex((versionKey(file) + "\n" + libraryId).encodeToByteArray())

    private fun versionKey(file: WorkspaceFileVersion): String =
        Hashing.sha256Hex(AppJson.encodeToString(WorkspaceFileVersion.serializer(), file).encodeToByteArray())

    private companion object {
        val mutation = Mutex()
    }
}

internal data class WorkspaceProcessingDetails(
    val receipt: QuickTaskReceipt?,
    val imports: List<WorkspaceFileImport>,
    val origin: WorkspaceConversationSource?,
)

internal data class WorkspaceFileImport(
    val library: String,
    val state: KnowledgeJobState,
    val revision: Int?,
    val documentId: String?,
)

internal data class WorkspaceConversationSource(
    val sessionId: String,
    val messageId: String,
    val title: String,
    val createdAt: Long,
)

internal data class WorkspaceAccessRecord(
    val access: WorkspaceFileAccess,
    val state: WorkspaceFileAccessState,
    val sessionTitle: String?,
    val sessionExists: Boolean,
)
