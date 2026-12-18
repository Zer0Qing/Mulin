package io.zer0.muse.ui.workspace

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.workspace.WorkspaceManager
import io.zer0.muse.workspace.WorkspaceExportSelection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import org.koin.compose.koinInject
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

private val activeExports = AtomicInteger()

@Composable
internal fun rememberWorkspaceFileExport(workspace: WorkspaceManager, sessionId: String? = null): (String, String) -> Unit {
    val export = rememberWorkspaceExport(workspace, sessionId, pdfOnly = false)
    return { path, name -> export(path, name, null) }
}

@Composable
internal fun rememberWorkspaceExport(
    workspace: WorkspaceManager, sessionId: String?, pdfOnly: Boolean,
): (String, String, WorkspaceManager.ArtifactPdfSnapshot?) -> Unit {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val appScope: CoroutineScope = koinInject()
    val pickerScope = rememberCoroutineScope()
    var preparing by remember { mutableStateOf(false) }
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    // PDF bytes stay out of saved state. A lost snapshot must never fall back to reopening the path.
    var pendingPdf by remember { mutableStateOf<WorkspaceManager.ArtifactPdfSnapshot?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val snapshot = pendingPdf
        pendingPdf = null
        val request = pending
        pending = null
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val source = request?.let {
            runCatching { Json.decodeFromString<WorkspaceManager.ExportSource>(it) }.onFailure { error ->
                Logger.w("WorkspaceFileExport", "无法恢复导出来源", error)
            }.getOrNull()
        }
        val selection = source?.let { WorkspaceExportSelection.fromResult(it, result) }
        if (selection == null || (pdfOnly && snapshot == null) || (!pdfOnly && selection.source.sessionId != sessionId)) {
            MuseToast.show(localizedResources.getString(R.string.workspace_export_incomplete))
            return@rememberLauncherForActivityResult
        }
        val appContext = context.applicationContext
        activeExports.incrementAndGet()
        MuseToast.show(localizedResources.getString(R.string.workspace_export_saving))
        // Selecting a destination commits the export even if the preview closes.
        appScope.launch {
            val outcome = when {
                snapshot == null -> workspace.exportToNewDocument(selection)
                // Reject an invalidated preview before opening the target. Later interruptions can leave partial bytes.
                !workspace.canSendArtifactPdf(snapshot) -> WorkspaceManager.FileExportResult.FAILED
                else -> workspace.exportArtifactPdf(snapshot, selection)
            }
            val message = when (outcome) {
                WorkspaceManager.FileExportResult.SAVED -> R.string.workspace_export_saved
                WorkspaceManager.FileExportResult.FAILED -> R.string.workspace_export_failed
                WorkspaceManager.FileExportResult.INCOMPLETE -> R.string.workspace_export_incomplete
                WorkspaceManager.FileExportResult.CONFLICT -> R.string.workspace_export_conflict
            }
            MuseToast.show(appContext.getString(message))
        }.invokeOnCompletion { error ->
            activeExports.decrementAndGet()
            if (error != null) MuseToast.show(appContext.getString(R.string.workspace_export_incomplete))
        }
    }
    return export@{ path, name, pdf ->
        if (!workspace.canExportFiles) {
            MuseToast.show(localizedResources.getString(R.string.workspace_export_unavailable))
            return@export
        }
        if (preparing || pending != null) return@export
        if (activeExports.get() > 0) {
            MuseToast.show(localizedResources.getString(R.string.workspace_export_saving))
            return@export
        }
        preparing = true
        pickerScope.launch {
            try {
                val source = if (pdfOnly) pdf?.exportSource else workspace.prepareFileExport(path, sessionId)
                if (source == null) {
                    MuseToast.show(localizedResources.getString(R.string.workspace_export_failed))
                    return@launch
                }
                val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = if (pdfOnly) "application/pdf" else mime ?: "application/octet-stream"
                    putExtra(Intent.EXTRA_TITLE, name)
                }
                val picker = requireNotNull(
                    context.packageManager.queryIntentActivities(
                        intent, PackageManager.MATCH_SYSTEM_ONLY or PackageManager.MATCH_DEFAULT_ONLY,
                    ).firstOrNull()?.activityInfo,
                )
                intent.setClassName(picker.packageName, picker.name)
                pending = Json.encodeToString(WorkspaceManager.ExportSource.serializer(), source)
                pendingPdf = pdf
                launcher.launch(intent)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                pending = null
                pendingPdf = null
                Logger.w("WorkspaceFileExport", "无法打开系统保存位置", error)
                MuseToast.show(localizedResources.getString(R.string.workspace_export_failed))
            } finally {
                preparing = false
            }
        }
    }
}
