package io.zer0.muse.ui.artifact

import androidx.compose.runtime.Composable
import io.zer0.muse.ui.workspace.rememberWorkspaceExport
import io.zer0.muse.workspace.WorkspaceManager

@Composable
internal fun rememberWorkspaceArtifactPdfExport(workspace: WorkspaceManager): (WorkspaceManager.ArtifactPdfSnapshot) -> Unit {
    val export = rememberWorkspaceExport(workspace, sessionId = null, pdfOnly = true)
    return { snapshot -> export(snapshot.file.path, snapshot.file.fileName, snapshot) }
}
