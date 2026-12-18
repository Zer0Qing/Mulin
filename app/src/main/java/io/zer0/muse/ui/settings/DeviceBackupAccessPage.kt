package io.zer0.muse.ui.settings

import android.content.ContentResolver
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.backup.BackupService
import io.zer0.muse.backup.DeviceBackupAccessChange
import io.zer0.muse.backup.DeviceBackupInvitation
import io.zer0.muse.backup.DeviceBackupLocalView
import io.zer0.muse.backup.DeviceBackupPublicIdentity
import io.zer0.muse.backup.DeviceBackupPublishResult
import io.zer0.muse.backup.DeviceBackupRecoveryKit
import io.zer0.muse.backup.DeviceBackupVault
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.common.surface.destructiveItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.MuseMonoFontFamily
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.buffer
import okio.source

private enum class DeviceDocument { Request, Invitation, Recovery }

private sealed interface DeviceBackupPrompt {
    data object NewVault : DeviceBackupPrompt
    data class Authorize(val public: DeviceBackupPublicIdentity) : DeviceBackupPrompt
    data class Join(val invitation: DeviceBackupInvitation) : DeviceBackupPrompt
    data class ExportInvite(val invitation: DeviceBackupInvitation) : DeviceBackupPrompt
    data class Revoke(val fingerprint: String) : DeviceBackupPrompt
    data class Discard(val digest: String) : DeviceBackupPrompt
    data class Recovery(val kit: DeviceBackupRecoveryKit, val initialize: Boolean) : DeviceBackupPrompt
    data class Replace(val kit: DeviceBackupRecoveryKit) : DeviceBackupPrompt
}

private class DeviceBackupExport(val name: String, val content: ByteArray, val initializeWith: DeviceBackupRecoveryKit? = null)

@Composable
internal fun DeviceBackupAccessPage(backupService: BackupService, includeSecrets: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var vault by remember { mutableStateOf<DeviceBackupVault?>(null) }
    var view by remember { mutableStateOf<DeviceBackupLocalView?>(null) }
    var busy by remember { mutableStateOf(false) }
    var restoring by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<Int?>(null) }
    var prompt by remember { mutableStateOf<DeviceBackupPrompt?>(null) }
    var importing by rememberSaveable { mutableStateOf<DeviceDocument?>(null) }
    var export by remember { mutableStateOf<DeviceBackupExport?>(null) }
    var showRestore by remember { mutableStateOf(false) }
    var managingDevice by rememberSaveable { mutableStateOf<String?>(null) }
    var fingerprintExpanded by rememberSaveable { mutableStateOf(false) }
    var recoveryForRestore by remember { mutableStateOf<DeviceBackupRecoveryKit?>(null) }

    suspend fun publish(store: DeviceBackupVault, digest: String) {
        status = when (backupService.publishDeviceBackup(store, digest)) {
            is DeviceBackupPublishResult.Published -> R.string.cloud_backup_backup_success
            DeviceBackupPublishResult.Conflicted -> R.string.device_backup_conflict
            DeviceBackupPublishResult.ConditionalWriteUnavailable -> R.string.device_backup_preconditions
            DeviceBackupPublishResult.SnapshotNotVerified,
            DeviceBackupPublishResult.ManifestNotVerified,
            DeviceBackupPublishResult.HeadNotVerified,
            -> R.string.device_backup_pending_error
        }
    }

    fun runAction(error: Int = R.string.device_backup_action_failed, block: suspend (DeviceBackupVault) -> Unit) {
        if (busy) return
        busy = true
        status = null
        scope.launch {
            try {
                resultOf {
                    val store = vault ?: backupService.deviceBackupVault().also { vault = it }
                    backupService.checkDeviceTarget(store)
                    view = store.localView()
                    block(store)
                }.onError { _, _ -> status = error }
                vault?.let { store -> resultOf { store.localView() }.onSuccess { view = it } }
            } finally {
                busy = false
            }
        }
    }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val output = export
        export = null
        if (uri != null && output == null) {
            status = R.string.device_backup_document_failed
        } else if (uri != null && output != null) {
            runAction(R.string.device_backup_document_failed) { store ->
                try {
                    withContext(Dispatchers.IO) {
                        requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(output.content) }
                        val readBack = context.contentResolver.readBackupDocument(uri)
                        try {
                            check(readBack.contentEquals(output.content))
                        } finally {
                            readBack.fill(0)
                        }
                    }
                    output.initializeWith?.let { kit -> publish(store, backupService.prepareDeviceBackup(store, kit, includeSecrets)) }
                    if (output.initializeWith == null) status = R.string.device_backup_document_saved
                } finally {
                    output.content.fill(0)
                }
            }
        }
        output?.content?.takeIf { uri == null }?.fill(0)
    }

    fun saveDocument(document: DeviceBackupExport) {
        export = document
        save.launch(document.name)
    }

    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val kind = importing
        importing = null
        if (uri != null && kind != null) {
            runAction(R.string.device_backup_document_failed) { store ->
                val bytes = withContext(Dispatchers.IO) { context.contentResolver.readBackupDocument(uri) }
                try {
                    prompt = when (kind) {
                        DeviceDocument.Request -> DeviceBackupPrompt.Authorize(DeviceBackupPublicIdentity.decodeRequest(bytes))
                        DeviceDocument.Invitation -> DeviceBackupPrompt.Join(
                            AppJson.decodeFromString<DeviceBackupInvitation>(
                                bytes.decodeToString(throwOnInvalidSequence = true),
                            ),
                        )
                        DeviceDocument.Recovery -> DeviceBackupRecoveryKit.decode(bytes).let { kit ->
                            DeviceBackupPrompt.Recovery(kit, store.canInitialize(kit))
                        }
                    }
                } finally {
                    bytes.fill(0)
                }
            }
        }
    }

    fun openDocument(kind: DeviceDocument) {
        importing = kind
        open.launch(arrayOf("application/json", "application/octet-stream", "text/plain"))
    }

    fun refresh() = runAction(R.string.device_backup_refresh_failed) { store ->
        if (view?.manifest != null) store.refresh()
    }

    LaunchedEffect(Unit) { refresh() }

    BackHandler { if (!restoring) onBack() }
    val local = view
    val pending = local?.pendingDigest
    val canStart = local != null && pending == null && !busy
    val recipients = local?.manifest?.devices.orEmpty().filterNot { it.identity.fingerprint == local?.fingerprint }
    SettingsSubPageScaffold(
        title = stringResource(R.string.device_backup_title),
        onBack = { if (!restoring) onBack() },
    ) {
        item("device_status") {
            val lastStatus = status
            val summary = when {
                busy -> R.string.device_backup_working
                local == null && lastStatus != null -> lastStatus
                local?.authorized == false && local.manifest != null -> R.string.device_backup_revoked
                local?.authorized == true -> R.string.device_backup_ready
                local == null -> R.string.settings_backup_preview_reading
                else -> R.string.device_backup_setup
            }
            CardGroup {
                content(key = "device_access_status") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        Text(
                            stringResource(summary),
                            style = MaterialTheme.typography.titleMedium,
                            color = if (summary == R.string.device_backup_revoked || (local == null && lastStatus != null)) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        )
                        status?.takeIf { it != summary }?.let { message ->
                            val completed = message == R.string.device_backup_document_saved ||
                                message == R.string.cloud_backup_backup_success
                            Text(
                                stringResource(message),
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (completed) MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
                navigationItem(
                    title = stringResource(R.string.device_backup_refresh),
                    icon = MuseIcons.refresh,
                    titleMaxLines = Int.MAX_VALUE,
                    enabled = !busy,
                    onClick = ::refresh,
                )
                if (local != null) {
                    navigationItem(
                        title = stringResource(R.string.device_backup_this_device),
                        icon = MuseIcons.key,
                        expanded = fingerprintExpanded,
                        titleMaxLines = Int.MAX_VALUE,
                        onClick = { fingerprintExpanded = !fingerprintExpanded },
                    )
                    if (fingerprintExpanded) {
                        content {
                            Column(Modifier.padding(MusePaddings.cardInner)) {
                                BackupFingerprint(local.fingerprint)
                            }
                        }
                    }
                }
            }
        }
        if (pending != null) {
            item("device_pending") {
                CardGroup(title = { Text(stringResource(R.string.device_backup_pending)) }) {
                    actionItem(
                        stringResource(R.string.device_backup_resume),
                        onClick = { runAction { publish(it, pending) } },
                        enabled = !busy,
                    )
                }
            }
        }
        item("device_actions") {
            CardGroup {
                if (local?.authorized == true) {
                    navigationItem(
                        title = stringResource(R.string.cloud_backup_backup_now),
                        icon = MuseIcons.cloudUpload,
                        titleMaxLines = Int.MAX_VALUE,
                        enabled = canStart,
                        onClick = {
                            runAction { store ->
                                publish(
                                    store,
                                    backupService.prepareDeviceBackup(store, DeviceBackupAccessChange.Refresh, includeSecrets),
                                )
                            }
                        },
                    )
                    navigationItem(
                        title = stringResource(R.string.cloud_backup_restore_latest),
                        icon = MuseIcons.cloudDownload,
                        titleMaxLines = Int.MAX_VALUE,
                        enabled = !busy,
                        onClick = { showRestore = true },
                    )
                    navigationItem(
                        stringResource(R.string.device_backup_add),
                        onClick = { openDocument(DeviceDocument.Request) },
                        enabled = canStart,
                    )
                } else {
                    if (local?.manifest == null) {
                        navigationItem(
                            stringResource(R.string.device_backup_enable),
                            onClick = { prompt = DeviceBackupPrompt.NewVault },
                            enabled = canStart,
                        )
                    }
                    navigationItem(
                        stringResource(R.string.device_backup_join),
                        onClick = { openDocument(DeviceDocument.Invitation) },
                        enabled = canStart,
                    )
                    navigationItem(stringResource(R.string.device_backup_export_request), onClick = {
                        runAction { store ->
                            saveDocument(
                                DeviceBackupExport(
                                    "muse-device-request.json",
                                    AppJson.encodeToString(store.publicIdentity()).encodeToByteArray(),
                                ),
                            )
                        }
                    }, enabled = canStart)
                }
                if (includeSecrets) item(headlineContent = { Text(stringResource(R.string.settings_backup_include_secrets)) })
                navigationItem(
                    stringResource(R.string.device_backup_use_recovery),
                    icon = MuseIcons.key,
                    titleMaxLines = Int.MAX_VALUE,
                    onClick = { openDocument(DeviceDocument.Recovery) },
                    enabled = canStart,
                )
            }
        }
        if (local?.authorized == true && recipients.isNotEmpty()) {
            item("authorized_recipients") {
                CardGroup(title = { Text(stringResource(R.string.device_backup_authorized_device)) }) {
                    recipients.forEach { recipient ->
                        val fingerprint = recipient.identity.fingerprint
                        navigationItem(
                            key = fingerprint,
                            title = fingerprint,
                            icon = MuseIcons.shield,
                            titleMaxLines = Int.MAX_VALUE,
                            enabled = !busy,
                            onClick = { managingDevice = fingerprint },
                        )
                    }
                }
            }
        }
        if (pending != null) {
            item("discard_pending") {
                CardGroup {
                    destructiveItem(
                        title = stringResource(R.string.device_backup_discard),
                        onClick = { prompt = DeviceBackupPrompt.Discard(pending) },
                        enabled = !busy,
                    )
                }
            }
        }
    }

    managingDevice?.takeIf { fingerprint -> recipients.any { it.identity.fingerprint == fingerprint } }
        ?.takeIf { local?.authorized == true }?.let { fingerprint ->
            val closeManagement = { managingDevice = null }
            MuseDialog(
                title = stringResource(R.string.device_backup_authorized_device),
                onDismissRequest = closeManagement,
                onDismiss = closeManagement,
                dismissText = stringResource(R.string.common_close),
                content = {
                    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                        BackupFingerprint(fingerprint)
                        CardGroup {
                            navigationItem(
                                title = stringResource(R.string.device_backup_export_invite),
                                icon = MuseIcons.upload,
                                titleMaxLines = Int.MAX_VALUE,
                                enabled = !busy,
                                onClick = {
                                    closeManagement()
                                    runAction { store ->
                                        prompt = DeviceBackupPrompt.ExportInvite(store.createInvitation(fingerprint))
                                    }
                                },
                            )
                            destructiveItem(
                                title = stringResource(R.string.device_backup_revoke),
                                enabled = canStart,
                                onClick = {
                                    closeManagement()
                                    prompt = DeviceBackupPrompt.Revoke(fingerprint)
                                },
                            )
                        }
                    }
                },
            )
        }

    val closePrompt = { prompt = null }
    when (val action = prompt) {
        null -> Unit
        DeviceBackupPrompt.NewVault -> DeviceBackupConfirmation(
            R.string.device_backup_enable,
            R.string.device_backup_recovery_file,
            R.string.device_backup_save_recovery,
            null,
            closePrompt,
        ) {
            runAction { store ->
                val kit = store.newRecoveryKit()
                check(store.canInitialize(kit))
                saveDocument(DeviceBackupExport("muse-backup-recovery.json", kit.encode(), kit))
            }
        }
        is DeviceBackupPrompt.Authorize -> DeviceBackupConfirmation(
            R.string.device_backup_add,
            R.string.device_backup_compare_request,
            R.string.device_backup_authorize,
            action.public.fingerprint,
            closePrompt,
        ) {
            val change = DeviceBackupAccessChange.Authorize(action.public, action.public.fingerprint)
            runAction { store -> publish(store, backupService.prepareDeviceBackup(store, change, includeSecrets)) }
        }
        is DeviceBackupPrompt.Join -> DeviceBackupConfirmation(
            R.string.device_backup_join,
            R.string.device_backup_compare_invite,
            R.string.device_backup_join,
            action.invitation.manifestSha256,
            closePrompt,
        ) {
            runAction { store -> store.acceptInvitation(action.invitation, action.invitation.manifestSha256) }
        }
        is DeviceBackupPrompt.ExportInvite -> DeviceBackupConfirmation(
            R.string.device_backup_export_invite,
            R.string.device_backup_share_invite,
            R.string.common_save,
            action.invitation.manifestSha256,
            closePrompt,
        ) {
            saveDocument(DeviceBackupExport("muse-device-invitation.json", AppJson.encodeToString(action.invitation).encodeToByteArray()))
        }
        is DeviceBackupPrompt.Revoke -> DeviceBackupConfirmation(
            R.string.device_backup_revoke,
            R.string.device_backup_revoke_confirm,
            R.string.device_backup_revoke,
            action.fingerprint,
            closePrompt,
            destructive = true,
        ) {
            runAction { store ->
                publish(
                    store,
                    backupService.prepareDeviceBackup(store, DeviceBackupAccessChange.Revoke(action.fingerprint), includeSecrets),
                )
            }
        }
        is DeviceBackupPrompt.Discard -> DeviceBackupConfirmation(
            R.string.device_backup_discard,
            R.string.device_backup_discard_confirm,
            R.string.device_backup_discard,
            null,
            closePrompt,
            destructive = true,
        ) {
            runAction(R.string.device_backup_discard_failed) { store -> store.discardPending(action.digest) }
        }
        is DeviceBackupPrompt.Recovery -> if (action.initialize) {
            DeviceBackupConfirmation(
                R.string.device_backup_enable,
                R.string.device_backup_recovery_resume,
                R.string.device_backup_enable,
                null,
                closePrompt,
            ) { runAction { store -> publish(store, backupService.prepareDeviceBackup(store, action.kit, includeSecrets)) } }
        } else {
            MuseDialog(
                title = stringResource(R.string.device_backup_use_recovery),
                onDismissRequest = closePrompt,
                onDismiss = closePrompt,
                content = {
                    CardGroup {
                        actionItem(stringResource(R.string.settings_backup_preview_title), onClick = {
                            prompt = null
                            recoveryForRestore = action.kit
                            showRestore = true
                        })
                        actionItem(stringResource(R.string.device_backup_replace), onClick = {
                            prompt = DeviceBackupPrompt.Replace(action.kit)
                        })
                    }
                },
            )
        }
        is DeviceBackupPrompt.Replace -> DeviceBackupConfirmation(
            R.string.device_backup_replace,
            R.string.device_backup_replace_confirm,
            R.string.device_backup_replace,
            local?.fingerprint,
            closePrompt,
            destructive = true,
        ) {
            runAction { store -> publish(store, store.prepareRecovery(action.kit)) }
        }
    }

    if (showRestore) {
        CloudBackupImportPreview(
            request = recoveryForRestore?.vaultId,
            latest = true,
            backupService = backupService,
            prepare = { backupService.prepareDeviceCloudImport(checkNotNull(vault), recoveryForRestore) },
            onDismiss = {
                showRestore = false
                if (recoveryForRestore != null) refresh()
                recoveryForRestore = null
            },
            onRestore = { prepared, choice ->
                showRestore = false
                recoveryForRestore = null
                busy = true
                restoring = true
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        resultOf {
                            backupService.checkDeviceTarget(checkNotNull(vault))
                            backupService.importPrepared(context, prepared, choice)
                        }
                            .onSuccess { (sessions, messages) ->
                                if (choice.selective != null) {
                                    MuseToast.show(scopedBackupReceipt(resources, backupService.lastImportSummary))
                                } else {
                                    MuseToast.show(resources.getString(R.string.cloud_backup_restore_success, sessions, messages))
                                }
                            }
                            .onError { _, error ->
                                Logger.w("DeviceBackupAccess", "Could not restore the verified backup", error)
                                status = if (error is io.zer0.muse.backup.BackupRestoreChanged) {
                                    R.string.ui107_backup_restore_changed
                                } else {
                                    R.string.cloud_backup_restore_failed_desc
                                }
                            }
                    } finally {
                        prepared.close()
                        busy = false
                        restoring = false
                        vault?.let { store -> resultOf { store.localView() }.onSuccess { view = it } }
                    }
                }
            },
        )
    }
}

@Composable
private fun DeviceBackupConfirmation(
    title: Int,
    detail: Int,
    action: Int,
    fingerprint: String?,
    onDismiss: () -> Unit,
    destructive: Boolean = false,
    onConfirm: () -> Unit,
) {
    MuseDialog(
        title = stringResource(title),
        onDismissRequest = onDismiss,
        onDismiss = onDismiss,
        content = {
            Column(Modifier.padding(MusePaddings.tightGap), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text(stringResource(detail), style = MaterialTheme.typography.bodyMedium)
                fingerprint?.let { BackupFingerprint(it) }
            }
        },
        confirmText = stringResource(action),
        destructive = destructive,
        onConfirm = {
            onDismiss()
            onConfirm()
        },
    )
}

@Composable
private fun BackupFingerprint(value: String) {
    SelectionContainer {
        Text(value.chunked(4).joinToString(" "), fontFamily = MuseMonoFontFamily, style = MaterialTheme.typography.bodySmall)
    }
}

private fun ContentResolver.readBackupDocument(uri: Uri): ByteArray = requireNotNull(openInputStream(uri)).source().buffer().use { source ->
    require(!source.request(8193L))
    source.readByteArray()
}
