package io.zer0.muse.ui.workspace

import android.app.Activity
import android.content.Intent
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.workspace.WorkspaceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

private val activeExports = AtomicInteger()

@Composable
internal fun rememberWorkspaceFileExport(workspace: WorkspaceManager, sessionId: String? = null): (String, String) -> Unit {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val appScope: CoroutineScope = koinInject()
    var sourcePath by rememberSaveable { mutableStateOf<String?>(null) }
    var sourceSessionId by rememberSaveable { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val source = sourcePath
        val session = sourceSessionId
        sourcePath = null
        sourceSessionId = null
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val destination = result.data?.data
        if (source == null || destination == null) {
            MuseToast.show(localizedResources.getString(R.string.workspace_export_failed))
            return@rememberLauncherForActivityResult
        }
        val appContext = context.applicationContext
        activeExports.incrementAndGet()
        MuseToast.show(localizedResources.getString(R.string.workspace_export_saving))
        // Selecting a destination commits the export even if the preview closes.
        appScope.launch {
            val message = when (workspace.exportToNewDocument(source, destination, session)) {
                WorkspaceManager.FileExportResult.SAVED -> R.string.workspace_export_saved
                WorkspaceManager.FileExportResult.FAILED -> R.string.workspace_export_failed
                WorkspaceManager.FileExportResult.INCOMPLETE -> R.string.workspace_export_incomplete
            }
            MuseToast.show(appContext.getString(message))
        }.invokeOnCompletion { activeExports.decrementAndGet() }
    }
    return export@{ path, name ->
        if (sourcePath != null) return@export
        if (activeExports.get() > 0) {
            MuseToast.show(localizedResources.getString(R.string.workspace_export_saving))
            return@export
        }
        val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mime ?: "application/octet-stream"
            putExtra(Intent.EXTRA_TITLE, name)
        }
        sourcePath = path
        sourceSessionId = sessionId
        runCatching { launcher.launch(intent) }.onFailure { error ->
            sourcePath = null
            sourceSessionId = null
            Logger.w("WorkspaceFileExport", "无法打开系统保存位置", error)
            MuseToast.show(localizedResources.getString(R.string.workspace_export_failed))
        }
    }
}
