package io.zer0.muse.data.artifact

import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.session.MessageEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

internal fun artifactLibrarySearchPattern(query: String): String {
    if (query.isBlank()) return ""
    return buildString {
        append('*')
        query.trim().forEach { char ->
            when (char) {
                '*', '?', '[' -> append('[').append(char).append(']')
                else -> {
                    // SQLite LIKE folds ASCII only; include both cases for ordinary Unicode letters.
                    val variants = setOf(char, char.lowercaseChar(), char.uppercaseChar())
                    if (variants.size == 1) {
                        append(char)
                    } else {
                        append('[')
                        variants.forEach { append(it) }
                        append(']')
                    }
                }
            }
        }
        append('*')
    }
}

/**
 * Artifact 仓库:封装 [ArtifactDao],暴露同名的增删查方法。
 */
class ArtifactRepository(
    private val dao: ArtifactDao,
) {
    suspend fun upsert(entity: ArtifactEntity) = dao.upsert(entity)

    suspend fun delete(id: String): Boolean = dao.deleteById(id) == 1

    suspend fun rename(id: String, title: String): Boolean =
        dao.updateTitle(id = id, title = title, updatedAt = System.currentTimeMillis()) == 1

    fun observeBySession(sessionId: String): Flow<List<ArtifactEntity>> = dao.observeBySession(sessionId)

    suspend fun getByMessage(messageId: String): List<ArtifactEntity> = dao.getByMessage(messageId)

    fun observeByMessage(messageId: String): Flow<List<ArtifactEntity>> = dao.observeByMessage(messageId)

    fun observeByMessages(messageIds: List<String>): Flow<List<ArtifactEntity>> = dao.observeByMessages(messageIds)

    suspend fun getById(id: String): ArtifactEntity? = dao.getById(id)

    internal fun observeById(id: String): Flow<ArtifactEntity?> = dao.observeById(id)

    internal fun observeReplyVersions(id: String): Flow<List<ArtifactReplyVersion>> = dao.observeReplyVersions(id)

    internal suspend fun hasReplyVersion(anchorId: String, expected: ArtifactReplyVersion): Boolean =
        dao.observeReplyVersions(anchorId).first().any { it == expected }

    internal fun observeChecklists(): Flow<List<ArtifactEntity>> = dao.observeChecklists()

    internal suspend fun workspaceFileReferenceChanges(
        mountId: String,
        from: String,
        to: String,
        includesChildren: Boolean,
    ): List<WorkspaceArtifactReferenceUpdate> = dao.listWorkspaceArtifactReferences().mapNotNull { row ->
        val file = WorkspaceFileArtifact.decode(row.content) ?: return@mapNotNull null
        if (file.pendingMove != null) return@mapNotNull null
        val moved = file.afterMove(mountId, from, to, includesChildren) ?: return@mapNotNull null
        WorkspaceArtifactReferenceUpdate(row.id, row.content, moved.encode())
    }

    internal suspend fun updateWorkspaceFileReferences(updates: List<WorkspaceArtifactReferenceUpdate>) =
        dao.updateWorkspaceArtifactReferences(updates, System.currentTimeMillis())

    internal suspend fun updateWorkspaceFileReference(id: String, expected: String, file: WorkspaceFileArtifact): Boolean =
        dao.updateWorkspaceArtifactReference(id, expected, file.encode(), System.currentTimeMillis()) == 1

    internal suspend fun pendingWorkspaceFileReferences(): List<Pair<WorkspaceArtifactReferenceRow, WorkspaceFileArtifact>> =
        dao.listPendingWorkspaceArtifactReferences().mapNotNull { row ->
            WorkspaceFileArtifact.decode(row.content)?.takeIf { it.pendingMove != null }?.let { row to it }
        }

    internal suspend fun replyChecklist(sessionId: String, messageId: String): ArtifactEntity? =
        dao.getById(replyChecklistId(messageId))?.takeIf {
            it.sessionId == sessionId && it.messageId == messageId && it.type == CHECKLIST_ARTIFACT_TYPE
        }

    internal suspend fun hasLiveSource(sessionId: String, messageId: String): Boolean = dao.hasLiveSource(sessionId, messageId)

    internal suspend fun createChecklist(
        source: MessageEntity,
        title: String,
        items: List<ArtifactChecklistItem>,
        generation: Long,
    ): ArtifactEntity? {
        require(title.isNotBlank() && items.isNotEmpty() && items.all { it.text.isNotBlank() })
        val now = System.currentTimeMillis()
        val artifact = ArtifactEntity(
            id = replyChecklistId(source.id),
            sessionId = source.sessionId,
            messageId = source.id,
            type = CHECKLIST_ARTIFACT_TYPE,
            title = title,
            content = ArtifactChecklist(listOf(ArtifactChecklistVersion(now, items))).encode(),
            createdAt = now,
            updatedAt = now,
        )
        return dao.insertReplyArtifact(artifact, source.content, generation, reuseExisting = true)
    }

    internal suspend fun saveChecklistVersion(artifact: ArtifactEntity, items: List<ArtifactChecklistItem>): Boolean {
        if (items.isEmpty()) return false
        val checklist = ArtifactChecklist.decode(artifact.content) ?: return false
        if (checklist.versions.last().items == items) return dao.getById(artifact.id)?.content == artifact.content
        val now = System.currentTimeMillis()
        val updated = checklist.copy(versions = checklist.versions + ArtifactChecklistVersion(now, items))
        return dao.updateChecklistVersion(artifact.id, artifact.content, updated.encode(), now) == 1
    }

    internal suspend fun replyPresentation(sessionId: String, messageId: String): ArtifactEntity? =
        dao.getById(replyPresentationId(messageId))?.takeIf {
            it.sessionId == sessionId && it.messageId == messageId && it.type == PRESENTATION_ARTIFACT_TYPE
        }

    internal suspend fun createReplyPresentation(source: MessageEntity, deck: PresentationDeck, generation: Long): ArtifactEntity? {
        require(deck.isValid())
        val record = deck.asReplyArtifact(source.sessionId, source.id)
        return dao.insertReplyArtifact(record, source.content, generation, reuseExisting = false)
    }

    internal suspend fun savePresentation(artifact: ArtifactEntity, deck: PresentationDeck, generation: Long): ArtifactEntity? {
        check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
        require(artifact.type == PRESENTATION_ARTIFACT_TYPE && deck.isValid())
        val updated = artifact.copy(title = deck.title, content = deck.encode(), updatedAt = System.currentTimeMillis())
        val written = dao.updatePresentation(
            artifact.id,
            artifact.title,
            artifact.content,
            updated.title,
            updated.content,
            updated.updatedAt,
        )
        return updated.takeIf { written == 1 }
    }

    internal suspend fun saveMermaidCopy(
        source: ArtifactEntity,
        expectedContent: String?,
        title: String,
        content: String,
        generation: Long,
    ): Boolean {
        check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
        require(source.type.equals("mermaid", true) || source.language.equals("mermaid", true))
        require(content.isNotBlank() && content.length <= MERMAID_SOURCE_LIMIT)
        val id = mermaidCopyId(source.id)
        val now = System.currentTimeMillis()
        if (expectedContent != null) {
            return dao.updateMermaidCopy(id, expectedContent, content, now) == 1
        }
        if (source.id == id) return false
        return dao.insertIfMissing(
            source.copy(
                id = id,
                type = "mermaid",
                language = "mermaid",
                title = title,
                content = content,
                createdAt = now,
                updatedAt = now,
            ),
        ) != -1L
    }

    // v2.0.1: 产物中心 — 全量产物流
    fun observeAll(): Flow<List<ArtifactEntity>> = dao.observeAll()

    fun observeLibraryHasItems(): Flow<Boolean> = dao.observeLibraryHasItems()

    fun observeLibraryPage(query: String, category: String, limit: Int): Flow<List<ArtifactLibraryRow>> =
        dao.observeLibraryPage(query, category, limit)
}

internal const val MERMAID_SOURCE_LIMIT = 24_000
private const val MERMAID_COPY_PREFIX = "mermaid-edit:"

internal fun mermaidCopyId(sourceId: String): String =
    if (sourceId.startsWith(MERMAID_COPY_PREFIX)) sourceId else "$MERMAID_COPY_PREFIX$sourceId"
