package io.zer0.muse.knowledge.retrieval

import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.hasKnowledgeSelection
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.knowledge.domain.KnowledgeScope
import io.zer0.muse.rag.RagService
import io.zer0.muse.rag.SessionAttachment
import io.zer0.muse.rag.SessionAttachmentService
import io.zer0.muse.tools.ToolExecutionContext

/** The same host permission is applied to injection, search, list and reads. */
data class KnowledgeReadAccess(
    val scope: KnowledgeScope,
    val attachmentDocIds: Set<String> = emptySet(),
    val wholeLibraryIds: Set<String> = emptySet(),
) {
    val docIds: Set<String>?
        get() = when (scope) {
            KnowledgeScope.AllUserLibraries -> null
            is KnowledgeScope.Resolved -> scope.docIds
            KnowledgeScope.None, KnowledgeScope.Invalid, is KnowledgeScope.Failed -> emptySet()
        }

    fun allows(doc: KnowledgeDocEntity): Boolean = !doc.isInternal && doc.allowsAssistantLookup() &&
        (docIds?.contains(doc.id) != false) &&
        (
            doc.fileType != SessionAttachment.FILE_TYPE && !SessionAttachment.isSessionAttachmentDocId(doc.id) ||
                doc.id in attachmentDocIds
            )

    fun permitsDeletion(doc: KnowledgeDocEntity): Boolean =
        allows(doc) && doc.fileType != SessionAttachment.FILE_TYPE && !SessionAttachment.isSessionAttachmentDocId(doc.id)

    fun permitsLibraryDeletion(kbId: String): Boolean = kbId.isNotBlank() && kbId != "default" &&
        (scope == KnowledgeScope.AllUserLibraries || scope is KnowledgeScope.Resolved && kbId in wholeLibraryIds)

    fun narrowTo(selected: Collection<String>): KnowledgeReadAccess =
        copy(scope = KnowledgeScope.Resolved(selected.filter { docIds?.contains(it) != false }.toSet()), wholeLibraryIds = emptySet())

    companion object {
        val Denied = KnowledgeReadAccess(KnowledgeScope.None)
    }
}

suspend fun RagService.resolveReadAccess(
    assistant: AssistantEntity?,
    repository: AssistantRepository?,
    attachmentDocIds: Set<String> = emptySet(),
): KnowledgeReadAccess {
    var wholeLibraries = emptySet<String>()
    val scope = when {
        assistant == null -> KnowledgeScope.AllUserLibraries
        !assistant.enabled -> KnowledgeScope.None
        !assistant.hasKnowledgeSelection -> KnowledgeScope.AllUserLibraries
        repository == null -> KnowledgeScope.Invalid
        else -> {
            val libraries = repository.parseKnowledgeBaseIds(assistant)
            val folders = repository.parseKnowledgeFolderScopes(assistant)
            wholeLibraries = if (folders.isEmpty()) {
                libraries.toSet()
            } else {
                folders.filter { it.second.isBlank() }.map { it.first }.toSet()
            }
            if (libraries.isEmpty() && folders.isEmpty()) {
                KnowledgeScope.Invalid
            } else {
                resolveBindingScope(libraries, folders)
            }
        }
    }
    val restricted = if (scope is KnowledgeScope.Resolved) {
        KnowledgeScope.Resolved(assistantLookupIds(scope.docIds))
    } else {
        scope
    }
    return KnowledgeReadAccess(restricted, attachmentDocIds, wholeLibraries)
}

class KnowledgeToolAccess(
    private val assistants: AssistantRepository,
    private val rag: RagService,
    private val attachments: SessionAttachmentService,
) {
    // Approval and the turn snapshot must both survive a fresh binding check at the write boundary.
    internal suspend fun allowsDeletion(context: ToolExecutionContext, permitted: (KnowledgeReadAccess) -> Boolean): Boolean {
        if (context.knowledgeAccess?.let(permitted) == false) return false
        val assistant = context.assistantId?.let { assistants.getById(it) } ?: return false
        return permitted(rag.resolveReadAccess(assistant, assistants))
    }

    suspend fun resolve(context: ToolExecutionContext?): KnowledgeReadAccess {
        if (context == null) return KnowledgeReadAccess.Denied
        val snapshot = context.knowledgeAccess
        val assistant = context.assistantId?.let { assistants.getById(it) }
        if (context.assistantId != null && assistant?.enabled != true) return KnowledgeReadAccess.Denied
        if (assistant == null && snapshot == null) return KnowledgeReadAccess.Denied
        val attachmentIds = context.sessionId?.let { attachments.authorizedAttachmentDocIds(it) }.orEmpty()
        val current = rag.resolveReadAccess(assistant, assistants, attachmentIds)
        val ids = snapshot?.docIds
        val resolved = if (ids == null) current else current.narrowTo(ids)
        return if (snapshot == null) resolved else resolved.copy(
            attachmentDocIds = resolved.attachmentDocIds.intersect(snapshot.attachmentDocIds),
            wholeLibraryIds = resolved.wholeLibraryIds.intersect(snapshot.wholeLibraryIds),
        )
    }
}
