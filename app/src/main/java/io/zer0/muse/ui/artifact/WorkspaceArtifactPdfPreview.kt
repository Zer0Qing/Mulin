package io.zer0.muse.ui.artifact

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.workspace.WorkspaceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun rememberWorkspaceArtifactPdfExport(workspace: WorkspaceManager): (WorkspaceManager.ArtifactPdfSnapshot) -> Unit {
    val context = LocalContext.current.applicationContext
    val appScope: CoroutineScope = koinInject()
    var pending by remember { mutableStateOf<WorkspaceManager.ArtifactPdfSnapshot?>(null) }
    var saving by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { destination ->
        val snapshot = pending
        pending = null
        if (destination == null) return@rememberLauncherForActivityResult
        if (snapshot == null) {
            MuseToast.show(context.getString(R.string.workspace_export_failed))
            return@rememberLauncherForActivityResult
        }
        saving = true
        MuseToast.show(context.getString(R.string.workspace_export_saving))
        appScope.launch {
            try {
                val message = when (workspace.exportArtifactPdf(snapshot, destination)) {
                    WorkspaceManager.FileExportResult.SAVED -> R.string.workspace_export_saved
                    WorkspaceManager.FileExportResult.FAILED -> R.string.workspace_export_failed
                    WorkspaceManager.FileExportResult.INCOMPLETE -> R.string.workspace_export_incomplete
                }
                MuseToast.show(context.getString(message))
            } finally {
                saving = false
            }
        }
    }
    return save@{ snapshot ->
        if (pending != null || saving) return@save
        pending = snapshot
        runCatching { picker.launch(snapshot.file.fileName) }.onFailure { error ->
            pending = null
            Logger.w("WorkspaceArtifactPdf", "无法打开 PDF 保存位置", error)
            MuseToast.show(context.getString(R.string.workspace_export_failed))
        }
    }
}
