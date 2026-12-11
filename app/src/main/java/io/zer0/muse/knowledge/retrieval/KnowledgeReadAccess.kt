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
) {
    val docIds: Set<String>?
        get() = when (scope) {
            KnowledgeScope.AllUserLibraries -> null
            is KnowledgeScope.Resolved -> scope.docIds
            KnowledgeScope.None, KnowledgeScope.Invalid, is KnowledgeScope.Failed -> emptySet()
        }

    fun allows(doc: KnowledgeDocEntity): Boolean =
        !doc.isInternal &&
            (docIds?.contains(doc.id) != false) &&
            (doc.fileType != SessionAttachment.FILE_TYPE && !SessionAttachment.isSessionAttachmentDocId(doc.id) ||
                doc.id in attachmentDocIds)

    fun narrowTo(selected: Collection<String>): KnowledgeReadAccess =
        copy(scope = KnowledgeScope.Resolved(selected.filter { docIds?.contains(it) != false }.toSet()))

    companion object {
        val Denied = KnowledgeReadAccess(KnowledgeScope.None)
    }
}

suspend fun RagService.resolveReadAccess(
    assistant: AssistantEntity?,
    repository: AssistantRepository?,
    attachmentDocIds: Set<String> = emptySet(),
): KnowledgeReadAccess {
    val scope = when {
        assistant == null -> KnowledgeScope.AllUserLibraries
        !assistant.hasKnowledgeSelection -> KnowledgeScope.AllUserLibraries
        repository == null -> KnowledgeScope.Invalid
        else -> {
            val libraries = repository.parseKnowledgeBaseIds(assistant)
            val folders = repository.parseKnowledgeFolderScopes(assistant)
            if (libraries.isEmpty() && folders.isEmpty()) KnowledgeScope.Invalid
            else resolveBindingScope(libraries, folders)
        }
    }
    return KnowledgeReadAccess(scope, attachmentDocIds)
}

class KnowledgeToolAccess(
    private val assistants: AssistantRepository,
    private val rag: RagService,
    private val attachments: SessionAttachmentService,
) {
    suspend fun resolve(context: ToolExecutionContext?): KnowledgeReadAccess {
        if (context == null) return KnowledgeReadAccess.Denied
        context.knowledgeAccess?.let { return it }
        val assistant = context.assistantId?.let { assistants.getById(it) } ?: return KnowledgeReadAccess.Denied
        val attachmentIds = context.sessionId?.let { attachments.authorizedAttachmentDocIds(it) }.orEmpty()
        return rag.resolveReadAccess(assistant, assistants, attachmentIds)
    }
}
