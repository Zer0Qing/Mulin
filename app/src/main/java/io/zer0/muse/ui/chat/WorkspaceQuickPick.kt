package io.zer0.muse.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.zer0.muse.R
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.screen.mountDisplayName
import io.zer0.muse.ui.screen.workspaceDirectoryLabelRes
import io.zer0.muse.ui.theme.MuseCornerRadius
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.workspace.WorkspaceManager
import io.zer0.muse.workspace.WorkspaceMount

@Composable
private fun workspacePickTitle(path: String, mounts: Map<String, WorkspaceMount>): String {
    val normalized = WorkspacePickStack.normalize(path)
    if (normalized.isEmpty()) return stringResource(R.string.workspace_title)
    if (normalized.endsWith(':')) {
        val mountId = normalized.removeSuffix(":")
        val mount = mounts[mountId] ?: return mountId
        return mountDisplayName(
            mount,
            mainLabel = stringResource(R.string.workspace_title),
            toolOutputsLabel = stringResource(R.string.workspace_tool_outputs),
        )
    }
    val name = normalized.substringAfterLast('/')
    val label = workspaceDirectoryLabelRes(name)
    return if (label == null) name else stringResource(label)
}

/** 可下钻的条目：只要文件夹，且跳过 `.` 开头的隐藏目录（不是给用户挑的）。 */
internal fun workspacePickFolders(entries: List<WorkspaceManager.WorkspaceEntry>): List<WorkspaceManager.WorkspaceEntry> =
    entries.filter { it.isDirectory && !it.name.startsWith(".") }

/**
 * 从工作区根目录下钻，沿用目录列表对挂载和相对路径的处理。
 */
@Composable
internal fun WorkspaceQuickPickDialog(
    onOpen: ((String) -> Unit)? = null,
    onDismiss: () -> Unit,
    sessionId: String? = null,
    onSelectFile: ((String) -> Unit)? = null,
) {
    val manager: WorkspaceManager = org.koin.compose.koinInject()
    val pickingFile = onSelectFile != null
    var editScope by remember(sessionId) { mutableStateOf(false) }
    var showTemplates by remember(sessionId) { mutableStateOf(false) }
    val stack = remember { WorkspacePickStack() }
    var path by remember { mutableStateOf(WorkspacePickStack.ROOT) }
    val canGoBack = stack.canGoBack
    val goBack: () -> Unit = {
        if (stack.back()) path = stack.current else onDismiss()
    }
    var entries by remember(path, sessionId, pickingFile) { mutableStateOf<List<WorkspaceManager.WorkspaceEntry>?>(null) }
    var failure by remember(path, sessionId, pickingFile) { mutableStateOf<String?>(null) }
    var mounts by remember { mutableStateOf<Map<String, WorkspaceMount>>(emptyMap()) }

    LaunchedEffect(path, sessionId, pickingFile) {
        if (mounts.isEmpty()) {
            mounts = manager.mounts().associateBy { it.id }
        }
        val scope = if (pickingFile) manager.sessionMountIds(sessionId) else null
        when (val result = manager.listDir(path, scope)) {
            is WorkspaceManager.ListResult.Success -> {
                entries = if (pickingFile) {
                    result.entries.filterNot { it.name.startsWith('.') }
                } else {
                    workspacePickFolders(result.entries)
                }
            }

            is WorkspaceManager.ListResult.Error -> {
                entries = emptyList()
                failure = result.message
            }
        }
    }

    if (editScope && !sessionId.isNullOrBlank()) {
        io.zer0.muse.ui.workspace.SessionWorkspaceScopeDialog(sessionId, onDismiss = { editScope = false }, manager = manager)
        return
    }
    if (showTemplates) {
        io.zer0.muse.ui.plugin.ToolPkgTemplateGallery(
            kind = io.zer0.muse.data.plugin.ToolPkgTemplates.Kind.PROJECT,
            sessionId = sessionId,
            onProject = { created -> onOpen?.invoke(created) },
            onDismiss = { showTemplates = false },
        )
        return
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnBackPress = false),
    ) {
        BackHandler(onBack = goBack)
        Surface(
            shape = RoundedCornerShape(MuseCornerRadius.CARD.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            LazyColumn {
                item {
                    MuseListItem(
                        onClick = goBack.takeIf { canGoBack },
                        leadingContent = if (canGoBack) {
                            {
                                Icon(
                                    imageVector = MuseIcons.arrowLeft,
                                    contentDescription = stringResource(R.string.action_back),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                                )
                            }
                        } else {
                            null
                        },
                        headlineContent = {
                            Text(workspacePickTitle(path, mounts))
                        },
                        supportingContent = {
                            Text(stringResource(if (pickingFile) R.string.chat_artifact_choose_file else R.string.workspace_pick_hint))
                        },
                    )
                }
                if (!pickingFile && !sessionId.isNullOrBlank()) {
                    item {
                        MuseListItem(
                            onClick = { editScope = true },
                            headlineContent = { Text(stringResource(R.string.workspace_session_scope)) },
                        )
                    }
                }
                if (!pickingFile && onOpen != null && path == WorkspacePickStack.ROOT) {
                    item {
                        MuseListItem(
                            onClick = { showTemplates = true },
                            headlineContent = { Text(stringResource(R.string.toolpkg_template_projects)) },
                        )
                    }
                }
                val visibleEntries = entries
                if (visibleEntries == null) {
                    item { MuseListItem(headlineContent = { MuseSpinner() }) }
                } else if (visibleEntries.isEmpty()) {
                    item {
                        val message = when {
                            failure != null -> R.string.workspace_pick_failed
                            pickingFile -> R.string.chat_artifact_choose_empty
                            else -> R.string.workspace_pick_empty
                        }
                        MuseListItem(
                            headlineContent = { Text(stringResource(message)) },
                            supportingContent = failure?.let { { Text(it) } },
                        )
                    }
                }
                items(visibleEntries.orEmpty(), key = { it.relativePath }) { entry ->
                    MuseListItem(
                        onClick = {
                            if (entry.isDirectory) {
                                stack.enter(WorkspacePickStack.normalize(entry.relativePath))
                                path = stack.current
                            } else {
                                onSelectFile?.invoke(entry.relativePath)
                            }
                        },
                        leadingContent = {
                            Icon(
                                imageVector = if (entry.isDirectory) MuseIcons.folder else MuseIcons.fileText,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(MuseIconSizes.iconMedium),
                            )
                        },
                        headlineContent = {
                            Text(if (entry.isDirectory) workspacePickTitle(entry.relativePath, mounts) else entry.name)
                        },
                    )
                }
                if (onOpen != null) {
                    item {
                        MuseListItem(
                            onClick = { onOpen(path) },
                            leadingContent = {
                                Icon(
                                    imageVector = MuseIcons.folderOpen,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                                )
                            },
                            headlineContent = { Text(stringResource(R.string.workspace_pick_open_here)) },
                        )
                    }
                }
                item {
                    MuseListItem(
                        onClick = onDismiss,
                        headlineContent = { Text(stringResource(R.string.common_cancel)) },
                    )
                }
            }
        }
    }
}
