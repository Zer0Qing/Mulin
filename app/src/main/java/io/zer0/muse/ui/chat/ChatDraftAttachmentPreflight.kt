package io.zer0.muse.ui.chat

import io.zer0.muse.data.artifact.WorkspaceFileArtifact
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal suspend fun draftAttachmentsAreReadable(
    documents: List<PendingDocument>,
    isReadable: suspend (WorkspaceFileArtifact) -> Boolean,
): Boolean {
    for (document in documents.distinctBy(PendingDocument::workspacePath)) {
        val path = document.workspacePath?.takeIf(String::isNotBlank) ?: continue
        currentCoroutineContext().ensureActive()
        val file = WorkspaceFileArtifact(path, document.name, document.mimeType, document.sizeBytes)
        if (!isReadable(file)) return false
    }
    currentCoroutineContext().ensureActive()
    return true
}
