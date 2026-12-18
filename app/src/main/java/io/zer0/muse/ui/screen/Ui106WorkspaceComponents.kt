package io.zer0.muse.ui.screen

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.ui.artifact.DocPreviewDialog
import io.zer0.muse.ui.common.MuseFloatingActionItem
import io.zer0.muse.ui.common.MuseFloatingActionMenu
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseMenuActionRow
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.titleSmallStrong
import io.zer0.muse.workspace.WorkspaceFileKind
import io.zer0.muse.workspace.WorkspaceManager
import io.zer0.muse.workspace.WorkspacePreviewTooLarge
import org.json.JSONArray
import org.json.JSONException

internal class Ui106StoredIds(context: Context, private val key: String) {
    private val preferences = context.getSharedPreferences("ui106_workspace", Context.MODE_PRIVATE)
    var ids by mutableStateOf(read())
        private set

    fun promote(id: String) = update((listOf(id) + ids.filterNot { it == id }).take(HISTORY_LIMIT))

    fun toggle(id: String) = update(if (id in ids) ids - id else ids + id)

    fun removePathTree(path: String) {
        val children = path.trimEnd('/') + "/"
        update(ids.filterNot { it == path || it.startsWith(children) })
    }

    fun movePathTree(from: String, to: String) {
        update(ids.map { path ->
            when {
                path == from -> to
                path.startsWith("$from/") -> to + path.removePrefix(from)
                else -> path
            }
        }.distinct())
    }

    private fun update(next: List<String>) {
        if (next == ids) return
        ids = next
        preferences.edit().putString(key, JSONArray(next).toString()).apply()
    }

    private fun read(): List<String> {
        val raw = preferences.getString(key, "[]").orEmpty()
        return try {
            val stored = JSONArray(raw)
            List(stored.length()) { stored.getString(it) }
        } catch (error: JSONException) {
            Logger.w("Ui106Workspace", "无法读取本地界面历史，忽略无效记录", error)
            emptyList()
        }
    }

    private companion object {
        const val HISTORY_LIMIT = 6
    }
}

internal val ui106WorkspaceMediaKinds = setOf(
    WorkspaceFileKind.IMAGE,
    WorkspaceFileKind.AUDIO,
    WorkspaceFileKind.VIDEO,
    WorkspaceFileKind.ARCHIVE,
    WorkspaceFileKind.EXECUTABLE,
)

internal suspend fun ui106FindRecentFile(
    manager: WorkspaceManager,
    paths: List<String>,
    parentPath: (String) -> String,
): WorkspaceManager.WorkspaceEntry? {
    val listings = mutableMapOf<String, List<WorkspaceManager.WorkspaceEntry>>()
    for (path in paths) {
        val parent = parentPath(path)
        val entries = listings.getOrPut(parent) {
            val listing = resultOf { manager.listDir(parent) }
                .onError { _, error -> Logger.w("Ui106Workspace", "无法确认最近文件是否可访问", error) }
                .getOrNull()
            (listing as? WorkspaceManager.ListResult.Success)?.entries.orEmpty()
        }
        val entry = entries.singleOrNull { !it.isDirectory && it.relativePath == path }
        if (entry != null && manager.findMount(entry.mountId)?.canRead == true) return entry
        if (entry == null) manager.missingTextHistoryEntry(path)?.let { return it }
    }
    return null
}

@Composable
internal fun Ui106WorkspaceHeading(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmallStrong,
        modifier = modifier.semantics { heading() },
    )
}

@Composable
internal fun Ui106WorkspaceCreate(enabled: Boolean, onFile: () -> Unit, onFolder: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(enabled) {
        if (!enabled) expanded = false
    }
    Box {
        MuseTactileButton(
            icon = MuseIcons.plus,
            contentDescription = stringResource(R.string.ui106_workspace_create),
            enabled = enabled,
            onClick = { expanded = true },
        )
        if (expanded && enabled) {
            MuseFloatingActionMenu(
                items = listOf(
                    MuseFloatingActionItem(
                        "workspace_create_folder", MuseIcons.folder, stringResource(R.string.workspace_new_folder),
                        onClick = {
                            expanded = false
                            onFolder()
                        },
                    ),
                    MuseFloatingActionItem(
                        "workspace_create_file", MuseIcons.fileText, stringResource(R.string.workspace_new_file),
                        onClick = {
                            expanded = false
                            onFile()
                        },
                    ),
                ),
                onDismiss = { expanded = false },
            )
        }
    }
}

@Composable
internal fun Ui106WorkspaceRecent(
    entry: WorkspaceManager.WorkspaceEntry,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    MuseSurface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = MuseShapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.md),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                Text(
                    text = stringResource(R.string.ui106_workspace_recent_file),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(entry.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val folder = entry.relativePath.substringBeforeLast('/', "")
                if (folder.isNotEmpty()) {
                    Text(
                        folder,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(
                MuseIcons.clock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
            )
        }
    }
}

@Composable
internal fun Ui106WorkspaceArtifacts(onClick: () -> Unit) {
    MuseSurface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.small,
        color = MaterialTheme.colorScheme.surface,
    ) {
        Row(
            modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget).padding(horizontal = MuseSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            Icon(MuseIcons.fileText, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconMedium))
            Text(
                stringResource(R.string.artifact_center_title),
                modifier = Modifier.weight(1f).padding(vertical = MuseSpacing.sm),
                style = MaterialTheme.typography.titleSmall,
            )
            Icon(MuseIcons.chevronRight, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconSmall))
        }
    }
}

@Composable
internal fun Ui106WorkspacePdfPreview(
    manager: WorkspaceManager,
    entry: WorkspaceManager.WorkspaceEntry,
    onDismiss: () -> Unit,
    onLoaded: () -> Unit,
    onSaveCopy: () -> Unit,
    onOpenFileActions: (() -> Unit)? = null,
) {
    androidx.compose.runtime.key(entry.listKey) {
        val result by produceState<Result<ByteArray>?>(null) {
            value = manager.readPdfPreview(entry)
        }
        val failure = result?.exceptionOrNull()
        val bytes = result?.getOrNull()
        if (bytes != null) {
            LaunchedEffect(Unit) { onLoaded() }
            DocPreviewDialog(
                fileName = entry.name,
                loadBytes = { bytes },
                onDismiss = onDismiss,
                onOpenFileActions = onOpenFileActions,
            )
        } else {
            MuseDialog(
                onDismissRequest = onDismiss,
                title = entry.name,
                content = {
                    if (failure == null) {
                        MuseSpinner(size = MuseIconSizes.iconMedium)
                    } else {
                        Text(
                            text = failure.message ?: stringResource(R.string.common_load_failed),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                },
                confirmText = stringResource(R.string.workspace_export),
                onConfirm = onSaveCopy.takeIf { failure is WorkspacePreviewTooLarge },
                dismissText = stringResource(R.string.common_close),
                onDismiss = onDismiss,
            )
        }
    }
}

@Composable
internal fun Ui106WorkspaceAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    destructive: Boolean = false,
) {
    MuseMenuActionRow(
        text = label,
        icon = icon,
        enabled = true,
        contentColor = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
        onClick = onClick,
    )
}
@Composable
internal fun Ui106WorkspaceParent(name: String, path: String?, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MuseIconSizes.touchTarget)
            .clickable(
                onClickLabel = stringResource(R.string.workspace_open_parent),
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Icon(
            imageVector = MuseIcons.folderOpen,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(MuseIconSizes.iconMedium),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmallStrong, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (path != null && path != name) {
                Text(
                    path,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.StartEllipsis,
                )
            }
        }
        Icon(
            imageVector = MuseIcons.arrowLeft,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(MuseIconSizes.iconSmall),
        )
    }
}
