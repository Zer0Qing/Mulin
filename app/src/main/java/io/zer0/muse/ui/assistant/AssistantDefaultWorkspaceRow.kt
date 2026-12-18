package io.zer0.muse.ui.assistant

import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.assistant.AssistantOpeningOwner
import io.zer0.muse.data.assistant.AssistantRepository
import kotlinx.coroutines.isActive
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.workspace.AssistantWorkspaceDirectoryOptions
import io.zer0.muse.workspace.WorkspaceManager
import io.zer0.muse.workspace.WorkspaceMountStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.util.UUID

private const val APPLICATION_WORKSPACE = ""
private const val GRANT_DIRECTORY = "#grant"
private const val UNAVAILABLE_DIRECTORY = "#unavailable"

@Composable
internal fun AssistantDefaultWorkspaceRow(
    owner: AssistantOpeningOwner,
    enabled: Boolean,
    repository: AssistantRepository,
) = key(owner, enabled, ProcessWriteGate.generation) {
    val generation = remember { ProcessWriteGate.generation }
    val assistantId = owner.id
    val createdAt = owner.createdAt
    val workspace: WorkspaceManager = koinInject()
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) revision++
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    var saving by remember { mutableStateOf(false) }
    val requestOwner = "$generation/$createdAt/$assistantId"
    var pendingOwner by rememberSaveable { mutableStateOf<String?>(null) }
    val choosingDirectory = pendingOwner == requestOwner
    fun current() = enabled && scope.isActive && !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation
    val state by produceState<AssistantWorkspaceDirectoryOptions?>(null, revision) {
        value = try {
            workspace.assistantDefaultDirectory(assistantId, createdAt)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w("AssistantWorkspace", "无法读取默认工作目录", error)
            null
        }
    }

    fun save(select: suspend () -> Boolean) {
        if (saving || !current()) return
        saving = true
        scope.launch {
            val saved = try {
                repository.withCurrentWorkspaceOwner(owner, generation) { current() && select() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("AssistantWorkspace", "无法选择默认工作目录", error)
                false
            } finally {
                saving = false
                revision++
            }
            if (!saved) MuseToast.show(resources.getString(R.string.common_save_failed))
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (!choosingDirectory) return@rememberLauncherForActivityResult
        pendingOwner = null
        if (uri == null) return@rememberLauncherForActivityResult
        save {
            val id = "dir-" + UUID.randomUUID().toString().replace("-", "").take(12)
            val label = DocumentsContract.getTreeDocumentId(uri).substringAfterLast('/').substringAfterLast(':')
                .ifBlank { resources.getString(R.string.assistant_workspace_title) }
            when (val registered = workspace.registerSafDirectory(uri, id, label)) {
                is WorkspaceMountStore.MountStoreResult.Success -> {
                    val mount = registered.mounts.singleOrNull { it.treeUri == uri.toString() }
                    mount != null && workspace.setAssistantDefaultDirectory(assistantId, createdAt, mount, ::current)
                }
                is WorkspaceMountStore.MountStoreResult.Error -> false
            }
        }
    }
    val data = state
    val selected = data?.selected
    val available = data?.available == true
    val selection = when {
        data == null || !available -> UNAVAILABLE_DIRECTORY
        selected == null -> APPLICATION_WORKSPACE
        else -> selected.mountId
    }
    val options = buildList {
        add(APPLICATION_WORKSPACE to stringResource(R.string.assistant_workspace_use_app))
        if (data == null || !available) {
            val label = if (data == null) stringResource(R.string.assistant_workspace_cannot_read)
                else stringResource(R.string.workspace_session_grant_lost)
            add(UNAVAILABLE_DIRECTORY to label)
        }
        data?.mounts?.forEach { mount ->
            if (!mount.system && mount.canList && mount.canRead) add(mount.id to mount.label)
        }
        add(GRANT_DIRECTORY to stringResource(
            if (data != null && !available) R.string.assistant_workspace_reauthorize else R.string.assistant_workspace_authorize,
        ))
    }
    MuseDropdown(
        label = stringResource(R.string.assistant_workspace_title),
        value = selection,
        options = options,
        useSelectionSemantics = true,
        enabled = enabled && data != null && !saving && !choosingDirectory,
        modifier = Modifier.padding(horizontal = MuseSpacing.md),
        onValueChange = { choice ->
            when (choice) {
                UNAVAILABLE_DIRECTORY -> Unit
                GRANT_DIRECTORY -> {
                    pendingOwner = requestOwner
                    try {
                        picker.launch(null)
                    } catch (error: android.content.ActivityNotFoundException) {
                        pendingOwner = null
                        Logger.w("AssistantWorkspace", "系统目录选择器不可用", error)
                        MuseToast.show(resources.getString(R.string.common_save_failed))
                    }
                }
                else -> save {
                    val selectedMount = data?.mounts?.singleOrNull { it.id == choice }
                    if (choice != APPLICATION_WORKSPACE && selectedMount == null) return@save false
                    workspace.setAssistantDefaultDirectory(assistantId, createdAt, selectedMount, ::current)
                }
            }
        },
    )
}
