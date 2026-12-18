package io.zer0.muse.ui.workspace

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.util.launchSafely
import io.zer0.muse.workspace.MountProvider
import io.zer0.muse.workspace.WorkspaceFileAccess
import io.zer0.muse.workspace.WorkspaceManager
import io.zer0.muse.workspace.WorkspaceMount
import io.zer0.muse.workspace.WorkspaceMountStore
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal sealed interface SessionScopeSavePlan {
    data object Unchanged : SessionScopeSavePlan

    data object Unrestricted : SessionScopeSavePlan

    data class Restricted(val mountIds: Set<String>) : SessionScopeSavePlan
}

internal fun planSessionScopeSave(
    restricted: Boolean,
    selected: Set<String>,
    initialAllowed: Set<String>?,
): SessionScopeSavePlan {
    val initialRestricted = initialAllowed != null
    val initialFolders = initialAllowed.orEmpty()
        .filterNot { it.startsWith(WorkspaceFileAccess.SCOPE_PREFIX) }
        .toSet()
    if (restricted == initialRestricted && selected == initialFolders) {
        return SessionScopeSavePlan.Unchanged
    }
    return if (restricted) SessionScopeSavePlan.Restricted(selected) else SessionScopeSavePlan.Unrestricted
}

@Composable
internal fun SessionWorkspaceScopeDialog(
    sessionId: String,
    onDismiss: () -> Unit,
    manager: WorkspaceManager = koinInject(),
    onManageWorkspace: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val mainLabel = stringResource(R.string.workspace_title)
    val toolOutputsLabel = stringResource(R.string.workspace_tool_outputs)
    val reauthFailedLabel = stringResource(R.string.workspace_session_reauth_failed)
    var mounts by remember(sessionId) { mutableStateOf<List<WorkspaceMount>?>(null) }
    var restricted by remember(sessionId) { mutableStateOf(false) }
    var selected by remember(sessionId) { mutableStateOf<Set<String>>(emptySet()) }
    var initialAllowed by remember(sessionId) { mutableStateOf<Set<String>?>(null) }
    var saving by remember(sessionId) { mutableStateOf(false) }
    var failed by remember(sessionId) { mutableStateOf(false) }
    var reauthFailed by remember(sessionId) { mutableStateOf(false) }
    var loadFailed by remember(sessionId) { mutableStateOf(false) }
    var loadAttempt by remember(sessionId) { mutableIntStateOf(0) }
    var reauthTarget by remember(sessionId) { mutableStateOf<WorkspaceMount?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(sessionId, manager, loadAttempt) {
        loadFailed = false
        resultOf {
            manager.sessionMountIds(sessionId) to manager.mounts()
        }.onSuccess { (allowed, allMounts) ->
            initialAllowed = allowed
            restricted = allowed != null
            selected = allowed.orEmpty()
                .filterNot { it.startsWith(WorkspaceFileAccess.SCOPE_PREFIX) }
                .intersect(allMounts.mapTo(mutableSetOf()) { it.id })
            mounts = allMounts
        }.onError { _, error ->
            Logger.w("SessionWorkspaceScope", "无法读取会话目录授权", error)
            loadFailed = true
        }
    }
    val reauthLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val target = reauthTarget
        reauthTarget = null
        if (uri == null || target == null) return@rememberLauncherForActivityResult
        saving = true
        reauthFailed = false
        scope.launch {
            val registered = resultOf { manager.registerSafDirectory(uri, target.id, target.label) }
            registered.onSuccess { result ->
                if (result is WorkspaceMountStore.MountStoreResult.Error) reauthFailed = true
            }.onError { _, error ->
                Logger.w("SessionWorkspaceScope", "无法重新授权目录", error)
                reauthFailed = true
            }
            resultOf { manager.mounts() }
                .onSuccess { mounts = it }
                .onError { _, error ->
                    Logger.w("SessionWorkspaceScope", "无法刷新目录列表", error)
                    reauthFailed = true
                }
            saving = false
        }
    }
    fun mountName(mount: WorkspaceMount): String = when (mount.id) {
        WorkspaceMount.MAIN_ID -> mainLabel
        WorkspaceMountStore.TOOL_OUTPUTS_MOUNT_ID -> toolOutputsLabel
        else -> mount.label
    }
    fun launchReauth(mount: WorkspaceMount) {
        if (saving) return
        reauthFailed = false
        reauthTarget = mount
        val initialUri = mount.treeUri?.takeIf(String::isNotBlank)?.let(Uri::parse)
        if (!reauthLauncher.launchSafely(initialUri, context, reauthFailedLabel)) {
            reauthTarget = null
        }
    }
    fun saveScope(ids: Set<String>?) {
        saving = true
        failed = false
        scope.launch {
            failed = !manager.replaceSessionMountScope(sessionId, ids)
            saving = false
            if (!failed) onDismiss()
        }
    }
    MuseDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = stringResource(R.string.workspace_session_scope),
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = mounts != null && !saving,
        onConfirm = {
            if (saving || mounts == null) return@MuseDialog
            when (val plan = planSessionScopeSave(restricted, selected, initialAllowed)) {
                SessionScopeSavePlan.Unchanged -> onDismiss()
                SessionScopeSavePlan.Unrestricted -> saveScope(null)
                is SessionScopeSavePlan.Restricted -> saveScope(plan.mountIds)
            }
        },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                MuseListItem(
                    headlineContent = { Text(stringResource(R.string.workspace_session_limit)) },
                    supportingContent = {
                        Text(
                            stringResource(
                                if (restricted) {
                                    R.string.workspace_session_limit_hint
                                } else {
                                    R.string.workspace_session_accessible_all
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    trailingContent = {
                        MuseSwitch(
                            contentDescription = stringResource(R.string.workspace_session_limit),
                            checked = restricted,
                            onCheckedChange = if (mounts != null && !saving) ({ restricted = it }) else null,
                        )
                    },
                )
                if (loadFailed) {
                    Text(
                        text = stringResource(R.string.workspace_session_load_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    MuseTextAction(
                        text = stringResource(R.string.workspace_session_retry),
                        onClick = { loadAttempt++ },
                        enabled = !saving,
                    )
                } else if (mounts == null) {
                    MuseSpinner()
                } else if (restricted) {
                    val allMounts = mounts.orEmpty()
                    val fileGrantCount = initialAllowed.orEmpty()
                        .count { it.startsWith(WorkspaceFileAccess.SCOPE_PREFIX) }
                    if (selected.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.workspace_session_accessible),
                            style = MaterialTheme.typography.titleSmall,
                        )
                    } else {
                        Text(
                            text = stringResource(
                                if (fileGrantCount > 0) {
                                    R.string.workspace_session_accessible_file_only
                                } else {
                                    R.string.workspace_session_accessible_none
                                },
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (fileGrantCount == 0 && onManageWorkspace != null) {
                            MuseTextAction(
                                text = stringResource(R.string.workspace_session_manage),
                                onClick = { if (!saving) onManageWorkspace() },
                                enabled = !saving,
                            )
                        }
                    }
                    if (fileGrantCount > 0) {
                        Text(
                            text = stringResource(R.string.workspace_session_file_grants, fileGrantCount),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (selected.isNotEmpty()) {
                            Text(
                                text = stringResource(R.string.workspace_session_file_replaced),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    allMounts.filter { it.id in selected }.forEach { mount ->
                        val needsReauth = mount.provider == MountProvider.SAF && !mount.canRead && !mount.removalPending
                        val rowClick: (() -> Unit)? = when {
                            saving -> null
                            needsReauth -> ({ launchReauth(mount) })
                            else -> ({ selected = selected - mount.id })
                        }
                        MuseListItem(
                            onClick = rowClick,
                            headlineContent = { Text(mountName(mount)) },
                            supportingContent = {
                                val status = when {
                                    mount.removalPending -> R.string.workspace_session_removal_pending
                                    !mount.canRead -> R.string.workspace_session_grant_lost
                                    mount.isReadOnly -> R.string.workspace_session_read_only
                                    else -> R.string.workspace_session_accessible
                                }
                                Text(
                                    text = stringResource(status),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (!mount.canRead && !mount.removalPending) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            },
                            trailingContent = when {
                                saving -> null
                                needsReauth -> {
                                    {
                                        MuseTextAction(
                                            text = stringResource(R.string.workspace_session_reauth),
                                            onClick = { launchReauth(mount) },
                                        )
                                    }
                                }
                                mount.removalPending -> null
                                else -> {
                                    {
                                        MuseTextAction(
                                            text = stringResource(R.string.workspace_session_remove),
                                            onClick = { selected = selected - mount.id },
                                            destructive = true,
                                        )
                                    }
                                }
                            },
                        )
                    }
                    val addable = allMounts.filter { it.id !in selected && !it.removalPending }
                    if (addable.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.workspace_session_available),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        addable.forEach { mount ->
                            val lost = !mount.canRead
                            val needsReauth = mount.provider == MountProvider.SAF && lost
                            val canAdd = mount.canRead
                            val rowClick: (() -> Unit)? = when {
                                saving -> null
                                needsReauth -> ({ launchReauth(mount) })
                                canAdd -> ({ selected = selected + mount.id })
                                else -> null
                            }
                            MuseListItem(
                                onClick = rowClick,
                                headlineContent = { Text(mountName(mount)) },
                                supportingContent = if (lost || mount.isReadOnly) {
                                    {
                                        Text(
                                            stringResource(
                                                if (lost) {
                                                    R.string.workspace_session_grant_lost
                                                } else {
                                                    R.string.workspace_session_read_only
                                                },
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (lost) {
                                                MaterialTheme.colorScheme.error
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                        )
                                    }
                                } else {
                                    null
                                },
                                trailingContent = when {
                                    saving -> null
                                    needsReauth -> {
                                        {
                                            MuseTextAction(
                                                text = stringResource(R.string.workspace_session_reauth),
                                                onClick = { launchReauth(mount) },
                                            )
                                        }
                                    }
                                    canAdd -> {
                                        {
                                            MuseTextAction(
                                                text = stringResource(R.string.workspace_session_allow),
                                                onClick = { selected = selected + mount.id },
                                            )
                                        }
                                    }
                                    else -> null
                                },
                            )
                        }
                    }
                }
                if (reauthFailed) {
                    Text(
                        text = stringResource(R.string.workspace_session_reauth_failed),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (failed) {
                    Text(
                        text = stringResource(R.string.workspace_session_save_failed),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
    )
}
