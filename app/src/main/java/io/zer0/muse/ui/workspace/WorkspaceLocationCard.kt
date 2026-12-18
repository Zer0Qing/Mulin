package io.zer0.muse.ui.workspace

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.findActivity
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseMonoFontFamily
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.workspace.WorkspaceLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WorkspaceLocationCard(root: File, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var moving by remember { mutableStateOf(false) }
    var confirmMove by remember { mutableStateOf(false) }
    var prepared by remember(context) { mutableStateOf(WorkspaceLocation.pendingChange(context)) }
    var reopen by remember { mutableStateOf(false) }
    val usingDownloads = root == WorkspaceLocation.downloadsRoot()
    val moveLabel = stringResource(
        if (usingDownloads) R.string.workspace_location_move_internal else R.string.workspace_location_move_downloads,
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MusePaddings.screen, vertical = MusePaddings.tightGap),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
    ) {
        Text(stringResource(R.string.workspace_location_title), style = MaterialTheme.typography.titleSmall)
        Text(
            text = stringResource(
                if (usingDownloads) R.string.workspace_location_downloads else R.string.workspace_location_internal,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = root.absolutePath,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = MuseMonoFontFamily),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            if (prepared != null || reopen) {
                MuseCapsuleButton(
                    text = stringResource(R.string.workspace_location_restart),
                    size = MuseButtonSize.Compact,
                    fillWidth = false,
                    onClick = {
                        context.findActivity()?.finishAffinity()
                        android.os.Process.killProcess(android.os.Process.myPid())
                    },
                )
            } else {
                MuseCapsuleButton(
                    text = moveLabel,
                    size = MuseButtonSize.Compact,
                    fillWidth = false,
                    enabled = !moving,
                    onClick = {
                        if (moving) return@MuseCapsuleButton
                        message = null
                        val previousMove = WorkspaceLocation.pendingChange(context)
                        when {
                            previousMove != null -> prepared = previousMove
                            !WorkspaceLocation.hasBroadStorageAccess(context) -> {
                                message = localizedResources.getString(R.string.workspace_location_need_permission)
                                WorkspaceLocation.requestBroadStorageAccessIntent(context)?.let { intent ->
                                    runCatching { context.startActivity(intent) }
                                        .onFailure { Logger.w("WorkspaceLocation", "无法打开授权设置", it) }
                                }
                            }
                            !usingDownloads && WorkspaceLocation.prefersDownloads(context) -> reopen = true
                            else -> confirmMove = true
                        }
                    },
                )
            }
            MuseCapsuleButton(
                text = stringResource(R.string.workspace_location_copy_path),
                variant = IosCapsuleButtonVariant.Secondary,
                size = MuseButtonSize.Compact,
                fillWidth = false,
                onClick = { copyWorkspaceLocation(context, root.absolutePath) },
            )
        }
        val move = prepared
        val feedback = when {
            moving -> stringResource(R.string.workspace_location_moving)
            move != null -> stringResource(R.string.workspace_location_moved, move.files)
            reopen -> stringResource(R.string.workspace_location_reopen)
            else -> message
        }
        if (feedback != null) {
            Text(
                text = feedback,
                style = MaterialTheme.typography.bodySmall,
                color = if (message != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (confirmMove) {
        MuseDialog(
            onDismissRequest = { confirmMove = false },
            title = moveLabel,
            content = { Text(stringResource(R.string.workspace_location_confirm)) },
            confirmText = moveLabel,
            onConfirm = {
                if (moving) return@MuseDialog
                confirmMove = false
                moving = true
                scope.launch {
                    try {
                        val result = withContext(Dispatchers.IO + NonCancellable) {
                            if (usingDownloads) {
                                WorkspaceLocation.migrateBackInternal(context)
                            } else {
                                WorkspaceLocation.migrateToDownloads(context)
                            }
                        }
                        when (result) {
                            is WorkspaceLocation.Migration.Moved -> prepared = result
                            is WorkspaceLocation.Migration.AlreadyThere -> reopen = true
                            is WorkspaceLocation.Migration.Failed -> {
                                message = localizedResources.getString(R.string.workspace_location_failed, result.reason)
                            }
                        }
                    } finally {
                        moving = false
                    }
                }
            },
        )
    }
}

private fun copyWorkspaceLocation(context: Context, path: String) {
    runCatching {
        val clipboard = requireNotNull(context.getSystemService(ClipboardManager::class.java))
        clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.workspace_location_title), path))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            MuseToast.show(context.getString(R.string.workspace_path_copied))
        }
    }.onFailure {
        Logger.w("WorkspaceLocation", "无法复制工作区路径", it)
        MuseToast.show(context.getString(R.string.workspace_location_copy_failed))
    }
}
