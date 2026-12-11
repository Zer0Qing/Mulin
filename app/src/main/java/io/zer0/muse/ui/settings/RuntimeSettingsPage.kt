package io.zer0.muse.ui.settings

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.runtime.RuntimeId
import io.zer0.muse.runtime.RuntimeInstallOperation
import io.zer0.muse.runtime.RuntimeInstallPhase
import io.zer0.muse.runtime.RuntimeInstallService
import io.zer0.muse.runtime.RuntimeInstallStatus
import io.zer0.muse.runtime.RuntimeInstaller
import io.zer0.muse.runtime.RuntimeManager
import io.zer0.muse.runtime.RuntimeState
import io.zer0.muse.runtime.RuntimeStore
import io.zer0.muse.runtime.RuntimeUpdate
import io.zer0.muse.runtime.RuntimeVersion
import io.zer0.muse.runtime.hasRollbackVersion
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.runtime.RuntimeCustomUrlDialog
import io.zer0.muse.ui.runtime.RuntimeUpdateDialog
import io.zer0.muse.ui.runtime.RuntimeVersionPicker
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private data class RuntimeDiskDetails(
    val operation: RuntimeInstallOperation?,
    val hasRollback: Boolean,
    val hasFiles: Boolean,
)

private val resumablePhases = setOf(
    RuntimeInstallPhase.SELECTING,
    RuntimeInstallPhase.DOWNLOADING,
    RuntimeInstallPhase.PAUSED,
    RuntimeInstallPhase.VERIFYING,
    RuntimeInstallPhase.EXTRACTING,
    RuntimeInstallPhase.SELF_CHECKING,
    RuntimeInstallPhase.READY_TO_SWITCH,
    RuntimeInstallPhase.SWITCHING,
    RuntimeInstallPhase.FAILED_RETRYABLE,
    RuntimeInstallPhase.CANCELLED,
)

@Composable
fun RuntimeSettingsPage(onBack: () -> Unit, onOpenTerminal: () -> Unit, initialTab: Int = 0) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by RuntimeInstallStatus.state.collectAsStateWithLifecycle()
    val progress by RuntimeInstallStatus.progress.collectAsStateWithLifecycle()
    val serviceActive by RuntimeInstallStatus.serviceActive.collectAsStateWithLifecycle()
    val error by RuntimeInstallStatus.lastError.collectAsStateWithLifecycle()
    val store = remember(context) { RuntimeStore(context) }
    val manager = remember(context, store) { RuntimeManager(context, store, RuntimeInstaller(context, store)) }
    var versions by remember { mutableStateOf<List<RuntimeVersion>>(emptyList()) }
    var loadingVersions by remember { mutableStateOf(true) }
    var versionLoadAttempt by remember { mutableStateOf(0) }
    var disk by remember { mutableStateOf<RuntimeDiskDetails?>(null) }
    var maintenanceLabel by remember { mutableStateOf<Int?>(null) }
    var maintenanceError by remember { mutableStateOf<Int?>(null) }
    var showVersionPicker by remember { mutableStateOf(false) }
    var removalRequest by remember { mutableStateOf<RuntimeSettingsAction?>(null) }
    var showRuntimeManagement by remember { mutableStateOf(false) }
    var customUrlVersion by remember { mutableStateOf<RuntimeVersion?>(null) }
    var localInstallRevision by remember { mutableStateOf<String?>(null) }
    var updateOffer by remember { mutableStateOf<RuntimeUpdate?>(null) }
    val noUpdateMessage = stringResource(R.string.runtime_no_update)
    val installing = serviceActive || progress != null
    val busy = installing || maintenanceLabel != null

    fun canModify(): Boolean = !RuntimeInstallStatus.serviceActive.value &&
        RuntimeInstallStatus.progress.value == null && maintenanceLabel == null

    fun runMaintenance(label: Int, errorLabel: Int, action: suspend () -> Unit) {
        if (!canModify()) return
        maintenanceLabel = label
        maintenanceError = null
        RuntimeInstallStatus.begin()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                try {
                    action()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Logger.w("RuntimeSettings", "Could not finish runtime maintenance", failure)
                    maintenanceError = errorLabel
                    showRuntimeManagement = true
                } finally {
                    withContext(Dispatchers.IO) { RuntimeInstallStatus.refresh(context) }
                    maintenanceLabel = null
                }
            }
        }
    }

    val localArchivePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val version = versions.firstOrNull { it.revision == localInstallRevision }
        localInstallRevision = null
        if (uri != null && version != null) {
            runMaintenance(R.string.runtime_maintenance_importing, R.string.runtime_import_failed) {
                val archive = copySelectedArchive(context, uri, version)
                RuntimeInstallService.startLocal(context, version.revision, archive)
            }
        }
    }

    LaunchedEffect(manager, versionLoadAttempt, showVersionPicker) {
        if (!showVersionPicker) return@LaunchedEffect
        loadingVersions = true
        try {
            versions = manager.versions()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Logger.w("RuntimeSettings", "Could not load available runtime versions", failure)
            versions = emptyList()
        } finally {
            loadingVersions = false
        }
    }
    LaunchedEffect(context) { withContext(Dispatchers.IO) { RuntimeInstallStatus.refresh(context) } }
    LaunchedEffect(manager, busy, state, error) {
        if (!busy) {
            disk = withContext(Dispatchers.IO) {
                RuntimeDiskDetails(manager.operation(), manager.hasRollbackVersion(), store.hasInstallFiles(RuntimeId.UBUNTU_NODE))
            }
        }
    }
    LaunchedEffect(busy) {
        if (busy) {
            showVersionPicker = false
            removalRequest = null
            customUrlVersion = null
            if (installing) maintenanceError = null
        }
    }

    fun onRuntimeAction(action: RuntimeSettingsAction) {
        if (action == RuntimeSettingsAction.CANCEL) {
            if (RuntimeInstallStatus.serviceActive.value) RuntimeInstallService.cancel(context)
            return
        }
        if (!canModify()) return
        showRuntimeManagement = false
        when (action) {
            RuntimeSettingsAction.TERMINAL -> onOpenTerminal()
            RuntimeSettingsAction.INSTALL, RuntimeSettingsAction.VERSIONS -> showVersionPicker = true
            RuntimeSettingsAction.UPDATE -> {
                showRuntimeManagement = true
                runMaintenance(R.string.runtime_checking_update, R.string.runtime_check_update_failed) {
                    updateOffer = manager.checkForUpdate()
                    if (updateOffer == null) {
                        Toast.makeText(context, noUpdateMessage, Toast.LENGTH_SHORT).show()
                    } else {
                        showRuntimeManagement = false
                    }
                }
            }
            RuntimeSettingsAction.RESUME -> RuntimeInstallService.startResume(context)
            RuntimeSettingsAction.REPAIR -> RuntimeInstallService.startRepair(context)
            RuntimeSettingsAction.ROLLBACK -> runMaintenance(R.string.runtime_maintenance_rollback, R.string.runtime_rollback_failed) {
                withContext(Dispatchers.IO) { manager.rollback().getOrThrow() }
            }
            RuntimeSettingsAction.UNINSTALL, RuntimeSettingsAction.CLEANUP -> removalRequest = action
            RuntimeSettingsAction.CANCEL -> Unit
        }
    }

    SettingsSubPageScaffold(
        title = stringResource(R.string.offline_resources_title),
        onBack = onBack,
    ) {
        item(key = "resource_directory") {
            OfflineResourceDirectory(
                initialTab = initialTab,
                onManageRuntime = { showRuntimeManagement = true },
                onOpenRuntimeVersions = { showVersionPicker = true },
            )
        }
    }

    if (showRuntimeManagement) {
        val phase = disk?.operation?.phase
        val failedOperation = !installing &&
            (phase == RuntimeInstallPhase.FAILED_RETRYABLE || phase == RuntimeInstallPhase.FAILED_PERMANENT)
        MuseSelectionSheet(
            title = stringResource(R.string.resource_action_manage),
            onDismissRequest = { showRuntimeManagement = false },
        ) {
            RuntimeManagementCard(
                state = state,
                progress = progress,
                serviceActive = serviceActive,
                maintenanceLabel = maintenanceLabel,
                errorLabel = maintenanceError ?: R.string.runtime_install_failed.takeIf { error != null || failedOperation },
                canResume = phase != null && phase in resumablePhases,
                hasRollback = disk?.hasRollback == true,
                hasFiles = disk?.hasFiles == true,
                onAction = ::onRuntimeAction,
            )
        }
    }

    updateOffer?.takeUnless { busy }?.let { update ->
        RuntimeUpdateDialog(manager, update, onClose = { updateOffer = null })
    }

    removalRequest?.takeUnless { busy }?.let { action ->
        ConfirmDeleteDialog(
            title = stringResource(action.label),
            itemName = stringResource(R.string.offline_resources_runtime),
            consequence = stringResource(R.string.runtime_uninstall_consequence),
            confirmText = stringResource(action.label),
            onConfirm = {
                removalRequest = null
                runMaintenance(R.string.runtime_maintenance_uninstall, R.string.runtime_uninstall_failed) { manager.uninstall() }
            },
            onDismiss = { removalRequest = null },
        )
    }

    if (showVersionPicker && !busy) {
        RuntimeVersionPicker(
            versions = versions,
            currentRevision = (state as? RuntimeState.Ready)?.revision,
            loading = loadingVersions,
            onRetry = { versionLoadAttempt++ },
            onDismiss = { showVersionPicker = false },
            onInstallRemote = { version ->
                showVersionPicker = false
                if (state is RuntimeState.Ready) {
                    runMaintenance(R.string.runtime_checking_update, R.string.runtime_check_update_failed) {
                        updateOffer = manager.checkForUpdate(selected = version)
                        if (updateOffer == null) Toast.makeText(context, noUpdateMessage, Toast.LENGTH_SHORT).show()
                    }
                } else if (canModify()) {
                    RuntimeInstallService.startSelected(context, version.revision)
                }
            },
            onInstallLocal = { version ->
                showVersionPicker = false
                if (canModify()) {
                    localInstallRevision = version.revision
                    localArchivePicker.launchSafely(
                        arrayOf("application/gzip", "application/x-gzip", "application/octet-stream"),
                        context,
                    )
                }
            },
            onInstallCustom = { version ->
                showVersionPicker = false
                if (canModify()) customUrlVersion = version
            },
        )
    }

    customUrlVersion?.takeUnless { busy }?.let { version ->
        RuntimeCustomUrlDialog(
            version = version,
            onDismiss = { customUrlVersion = null },
            onInstall = { url, sha256 ->
                customUrlVersion = null
                if (canModify()) RuntimeInstallService.startCustomUrl(context, version.revision, url, sha256)
            },
        )
    }
}

private suspend fun copySelectedArchive(context: android.content.Context, uri: Uri, version: RuntimeVersion): File =
    withContext(Dispatchers.IO) {
        val directory = File(context.filesDir, "runtime/imports").apply { mkdirs() }
        if (!directory.isDirectory) throw IOException("无法创建本地归档目录")
        val destination = File(directory, "import-${version.revision}-${System.currentTimeMillis()}.tar.gz")
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IOException("无法读取所选文件")
            input.use { source ->
                destination.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        copied += read
                        if (copied > version.archive.sizeBytes) throw IOException("本地归档大于所选版本的声明大小")
                        output.write(buffer, 0, read)
                    }
                    if (copied != version.archive.sizeBytes) {
                        throw IOException("本地归档大小不匹配：$copied/${version.archive.sizeBytes} bytes")
                    }
                }
            }
            destination
        } catch (error: Exception) {
            destination.delete()
            throw error
        }
    }
