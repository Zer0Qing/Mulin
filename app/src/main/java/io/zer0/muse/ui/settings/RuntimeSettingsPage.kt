package io.zer0.muse.ui.settings

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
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
import io.zer0.muse.runtime.ConfigDiff
import io.zer0.muse.runtime.RuntimeGeneration
import io.zer0.muse.runtime.RuntimeLocalCheck
import io.zer0.muse.runtime.RuntimeManager
import io.zer0.muse.runtime.RuntimeRecovery
import io.zer0.muse.runtime.RuntimeRecoveryState
import io.zer0.muse.runtime.checkLocalRuntime
import io.zer0.muse.runtime.RuntimeManifest
import io.zer0.muse.runtime.RuntimeState
import io.zer0.muse.runtime.RuntimeStore
import io.zer0.muse.runtime.RuntimeUpdate
import io.zer0.muse.runtime.RuntimeVersion
import io.zer0.muse.runtime.hasRollbackVersion
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.runtime.RuntimeCustomUrlDialog
import io.zer0.muse.ui.runtime.RuntimeRecoverySection
import io.zer0.muse.ui.runtime.RuntimeUpdateDialog
import io.zer0.muse.ui.runtime.RuntimeVersionPicker
import io.zer0.muse.util.launchSafely
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class RuntimeDiskDetails(
    val operation: RuntimeInstallOperation?,
    val hasRollback: Boolean,
    val hasFiles: Boolean,
    val generation: RuntimeGeneration?,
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
fun RuntimeSettingsPage(
    onBack: () -> Unit,
    onOpenTerminal: () -> Unit,
    initialTab: Int = 0,
    initialSpeechFilter: Boolean = false,
) {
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
    var checking by remember { mutableStateOf(false) }
    var lastCheck by remember { mutableStateOf<RuntimeLocalCheck?>(null) }
    var checkFailed by remember { mutableStateOf(false) }
    var maintenanceLabel by remember { mutableStateOf<Int?>(null) }
    var maintenanceError by remember { mutableStateOf<Int?>(null) }
    var showVersionPicker by remember { mutableStateOf(false) }
    var showOfflinePicker by rememberSaveable { mutableStateOf(false) }
    var removalRequest by remember { mutableStateOf<RuntimeSettingsAction?>(null) }
    var showRuntimeManagement by rememberSaveable { mutableStateOf(false) }
    var customUrlVersion by remember { mutableStateOf<RuntimeVersion?>(null) }
    var permittedUpdates by remember { mutableStateOf(emptySet<String>()) }
    var retainedBytes by remember { mutableStateOf(0L) }
    var updateOffer by remember { mutableStateOf<RuntimeUpdate?>(null) }
    var recoveryState by remember { mutableStateOf<RuntimeRecoveryState?>(null) }
    var recoveryDiff by remember { mutableStateOf<ConfigDiff?>(null) }
    var recoveryBusy by remember { mutableStateOf(false) }
    var recoveryTick by remember { mutableStateOf(0) }
    var showEnterSafeModeConfirm by remember { mutableStateOf(false) }
    var showRestoreLastGoodConfirm by remember { mutableStateOf(false) }
    val noUpdateMessage = stringResource(R.string.runtime_no_update)
    val installing = serviceActive || progress != null
    val busy = installing || maintenanceLabel != null || checking

    LaunchedEffect(showRuntimeManagement, busy, recoveryTick) {
        if (!showRuntimeManagement || busy) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            val snapshot = RuntimeRecovery.snapshot(context)
            snapshot to RuntimeRecovery.configDiff(context, snapshot)
        }
        recoveryState = loaded.first
        recoveryDiff = loaded.second
    }

    fun runRecovery(task: suspend () -> Unit) {
        if (recoveryBusy) return
        recoveryBusy = true
        scope.launch {
            try {
                task()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.w("RuntimeSettings", "Could not finish runtime recovery action", failure)
            } finally {
                recoveryBusy = false
                recoveryTick++
            }
        }
    }

    fun canModify(): Boolean = !RuntimeInstallStatus.serviceActive.value &&
        RuntimeInstallStatus.progress.value == null && maintenanceLabel == null && !checking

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

    val pickArchive = rememberRuntimeArchivePicker { uri, revision, sha ->
        if (uri != null) {
            if (revision == null || sha == null || !canModify()) {
                Toast.makeText(context, R.string.runtime_import_retry, Toast.LENGTH_LONG).show()
            } else {
                showRuntimeManagement = true
                runMaintenance(R.string.runtime_maintenance_importing, R.string.runtime_import_failed) {
                    val version = checkNotNull(manager.localVersion(revision, sha))
                    val archive = copySelectedArchive(context, uri, version)
                    var accepted = false
                    try {
                        accepted = RuntimeInstallService.startLocal(context, revision, archive, expectedSha256 = sha)
                        check(accepted)
                    } finally {
                        if (!accepted) withContext(Dispatchers.IO) { store.releaseImport(archive.absolutePath, null) }
                    }
                }
            }
        }
    }

    LaunchedEffect(manager, versionLoadAttempt, showVersionPicker, state) {
        if (!showVersionPicker) return@LaunchedEffect
        loadingVersions = true
        try {
            versions = manager.versions(offline = !hasDownloadNetwork(context))
            permittedUpdates = manager.permittedUpdates(versions)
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
                val id = RuntimeId.UBUNTU_NODE
                RuntimeDiskDetails(manager.operation(), manager.hasRollbackVersion(), store.hasInstallFiles(id), store.installedGeneration(id))
            }
        }
    }
    LaunchedEffect(showRuntimeManagement, busy, state) {
        if (showRuntimeManagement && !busy) {
            retainedBytes = withContext(Dispatchers.IO) {
                try {
                    store.retainedBytes(RuntimeId.UBUNTU_NODE)
                } catch (error: IOException) {
                    Logger.w("RuntimeSettings", "无法统计保留的版本大小", error)
                    0L
                }
            }
        }
    }
    LaunchedEffect(busy) {
        if (busy) {
            showVersionPicker = false
            showOfflinePicker = false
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
            RuntimeSettingsAction.RECHECK -> {
                showRuntimeManagement = true
                checking = true
                lastCheck = null
                checkFailed = false
                scope.launch {
                    try {
                        lastCheck = checkLocalRuntime(context, store)
                        checkFailed = lastCheck == null
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        Logger.w("RuntimeSettings", "Could not check the installed runtime")
                        checkFailed = true
                    } finally {
                        checking = false
                    }
                }
            }
            RuntimeSettingsAction.INSTALL, RuntimeSettingsAction.VERSIONS -> showVersionPicker = true
            RuntimeSettingsAction.OFFLINE -> showOfflinePicker = true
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
            RuntimeSettingsAction.RESUME -> {
                showRuntimeManagement = true
                RuntimeInstallService.startResume(context)
            }
            RuntimeSettingsAction.REPAIR -> {
                showRuntimeManagement = true
                RuntimeInstallService.startRepair(context)
            }
            RuntimeSettingsAction.ROLLBACK -> {
                showRuntimeManagement = true
                runMaintenance(R.string.runtime_maintenance_rollback, R.string.runtime_rollback_failed) {
                    withContext(Dispatchers.IO) { manager.rollback().getOrThrow() }
                }
            }
            RuntimeSettingsAction.UNINSTALL, RuntimeSettingsAction.CLEANUP -> removalRequest = action
            RuntimeSettingsAction.CANCEL -> Unit
        }
    }

    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_directory_runtime),
        onBack = onBack,
        headerActions = {
            if (state is RuntimeState.Ready) {
                MuseTactileButton(
                    icon = MuseIcons.terminal,
                    onClick = { onRuntimeAction(RuntimeSettingsAction.TERMINAL) },
                    contentDescription = stringResource(R.string.runtime_open_terminal),
                    enabled = !busy,
                )
            } else {
                MuseTactileButton(
                    icon = MuseIcons.moreHorizontal,
                    onClick = { showRuntimeManagement = true },
                    contentDescription = stringResource(R.string.ui106_system_manage_runtime),
                )
            }
        },
    ) {
        item(key = "resource_directory") {
            OfflineResourceDirectory(
                initialTab = initialTab,
                initialSpeechFilter = initialSpeechFilter,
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
            title = stringResource(R.string.ui106_system_manage_runtime),
            onDismissRequest = { showRuntimeManagement = false },
        ) {
            RuntimeManagementCard(
                state = state,
                progress = progress,
                serviceActive = serviceActive,
                maintenanceLabel = if (checking) R.string.ui107_system_runtime_check else maintenanceLabel,
                errorLabel = maintenanceError ?: R.string.runtime_install_failed.takeIf { error != null || failedOperation },
                canResume = phase != null && phase in resumablePhases,
                hasRollback = disk?.hasRollback == true,
                hasFiles = disk?.hasFiles == true,
                retainedBytes = retainedBytes,
                origin = disk?.generation?.origin,
                lastCheck = lastCheck?.takeIf { it.generation == disk?.generation },
                checkFailed = checkFailed,
                onAction = ::onRuntimeAction,
            )
            val snapshot = recoveryState
            val diff = recoveryDiff
            if (snapshot != null && diff != null) {
                RuntimeRecoverySection(
                    state = snapshot,
                    diff = diff,
                    busy = busy || recoveryBusy,
                    operation = disk?.operation,
                    onEnterSafeMode = { showEnterSafeModeConfirm = true },
                    onExitSafeMode = {
                        runRecovery {
                            val result = RuntimeRecovery.exitSafeModeByUser(context)
                            val message = if (result.trial.ok) {
                                context.getString(R.string.runtime_recovery_trial_ok)
                            } else {
                                context.getString(R.string.runtime_recovery_trial_failed, result.trial.detail)
                            }
                            withContext(Dispatchers.Main) {
                                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                    onRestoreLastGood = { showRestoreLastGoodConfirm = true },
                    onRollback = if (disk?.hasRollback == true && state != RuntimeState.NotInstalled) {
                        { if (canModify()) onRuntimeAction(RuntimeSettingsAction.ROLLBACK) }
                    } else {
                        null
                    },
                )
            }
        }
    }

    updateOffer?.takeUnless { busy }?.let { update ->
        RuntimeUpdateDialog(manager, update, onClose = { updateOffer = null })
    }

    removalRequest?.takeUnless { busy }?.let { action ->
        ConfirmDeleteDialog(
            title = stringResource(action.label),
            itemName = stringResource(R.string.onboarding_runtime_title),
            consequence = stringResource(R.string.runtime_remove_data_warning),
            confirmText = stringResource(action.label),
            onConfirm = {
                removalRequest = null
                runMaintenance(R.string.runtime_maintenance_uninstall, R.string.runtime_uninstall_failed) { manager.uninstall() }
            },
            onDismiss = { removalRequest = null },
        )
    }

    if (showOfflinePicker && !busy) {
        Ui106RuntimeArchiveSheet(
            manager = manager,
            onDismiss = { showOfflinePicker = false },
            onSelect = { version ->
                showOfflinePicker = false
                if (canModify()) pickArchive(version)
            },
        )
    }

    if (showVersionPicker && !busy) {
        RuntimeVersionPicker(
            versions = versions,
            currentRevision = (state as? RuntimeState.Ready)?.revision,
            loading = loadingVersions,
            permittedUpdates = permittedUpdates,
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
                    pickArchive(version)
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

    if (showEnterSafeModeConfirm) {
        MuseDialog(
            onDismissRequest = { showEnterSafeModeConfirm = false },
            title = stringResource(R.string.runtime_recovery_enter_confirm_title),
            content = {
                Text(
                    text = stringResource(R.string.runtime_recovery_enter_confirm_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmText = stringResource(R.string.runtime_recovery_confirm),
            onConfirm = {
                showEnterSafeModeConfirm = false
                runRecovery {
                    RuntimeRecovery.enterSafeModeByUser(context)
                    org.koin.core.context.GlobalContext.getOrNull()
                        ?.getOrNull<io.zer0.muse.mcp.McpRegistry>()
                        ?.resumeAfterSafeMode()
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, context.getString(R.string.runtime_recovery_entered), Toast.LENGTH_SHORT).show()
                    }
                }
            },
            dismissText = stringResource(R.string.runtime_recovery_cancel),
            onDismiss = { showEnterSafeModeConfirm = false },
        )
    }

    if (showRestoreLastGoodConfirm) {
        MuseDialog(
            onDismissRequest = { showRestoreLastGoodConfirm = false },
            title = stringResource(R.string.runtime_recovery_restore_confirm_title),
            content = {
                Text(
                    text = stringResource(R.string.runtime_recovery_restore_confirm_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmText = stringResource(R.string.runtime_recovery_confirm),
            onConfirm = {
                showRestoreLastGoodConfirm = false
                runRecovery {
                    val result = RuntimeRecovery.restoreLastKnownGoodByUser(context) {
                        withContext(Dispatchers.IO) { manager.rollback() }
                    }
                    val message = when {
                        !result.hadBaseline -> context.getString(R.string.runtime_recovery_restore_none)
                        !result.trial.ok -> context.getString(R.string.runtime_recovery_trial_failed, result.trial.detail)
                        result.manualReview.isNotEmpty() ->
                            context.getString(R.string.runtime_recovery_restored_with_review, result.manualReview.size)
                        result.pluginsUpdated == 0 && result.mcpUpdated == 0 && !result.runtimeRolledBack ->
                            context.getString(R.string.runtime_recovery_nothing_to_restore)
                        else -> context.getString(R.string.runtime_recovery_restored)
                    }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                    }
                }
            },
            dismissText = stringResource(R.string.runtime_recovery_cancel),
            onDismiss = { showRestoreLastGoodConfirm = false },
        )
    }
}

@Composable
internal fun rememberRuntimeArchivePicker(onResult: (Uri?, String?, String?) -> Unit): (RuntimeVersion) -> Unit {
    val context = LocalContext.current
    var localInstallRevision by rememberSaveable { mutableStateOf<String?>(null) }
    var localInstallSha by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val revision = localInstallRevision
        val sha = localInstallSha
        localInstallRevision = null
        localInstallSha = null
        onResult(uri, revision, sha)
    }
    return { version ->
        localInstallRevision = version.revision
        localInstallSha = version.archive.sha256
        val launched = picker.launchSafely(
            arrayOf("application/gzip", "application/x-gzip", "application/octet-stream"),
            context,
        )
        if (!launched) {
            localInstallRevision = null
            localInstallSha = null
        }
    }
}

private suspend fun copySelectedArchive(context: android.content.Context, uri: Uri, version: RuntimeManifest): File =
    withContext(Dispatchers.IO) {
        val directory = File(context.filesDir, "runtime/imports").apply { mkdirs() }
        if (!directory.isDirectory) throw IOException(context.getString(R.string.runtime_import_directory_error))
        if (java.nio.file.Files.isSymbolicLink(
                directory.toPath(),
            )
        ) {
            throw IOException(context.getString(R.string.runtime_import_directory_error))
        }
        val destination = File.createTempFile("import-" + version.revision + "-", ".tar.gz", directory)
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IOException(context.getString(R.string.runtime_import_read_error))
            input.use { source ->
                destination.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        copied += read
                        if (copied > version.archive.sizeBytes) throw IOException(context.getString(R.string.runtime_import_size_error))
                        output.write(buffer, 0, read)
                    }
                    if (copied != version.archive.sizeBytes) {
                        throw IOException(context.getString(R.string.runtime_import_size_error))
                    }
                }
            }
            destination
        } catch (error: Exception) {
            if (!destination.delete() && destination.exists()) Logger.w("RuntimeSettings", "无法删除未完成的导入副本")
            throw error
        }
    }
