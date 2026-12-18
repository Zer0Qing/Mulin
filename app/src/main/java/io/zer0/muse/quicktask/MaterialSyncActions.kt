package io.zer0.muse.quicktask

import android.content.ClipData
import android.content.ClipboardManager
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.computenode.MATERIAL_SYNC_DIGEST
import io.zer0.muse.computenode.MaterialSyncBinding
import io.zer0.muse.computenode.MaterialSyncCoordinator
import io.zer0.muse.computenode.MaterialSyncOutgoing
import io.zer0.muse.computenode.MaterialSyncReview
import io.zer0.muse.computenode.MaterialSyncSendState
import io.zer0.muse.computenode.MaterialSyncTransferIssue
import io.zer0.muse.data.computenode.RemoteComputeNodeDao
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.destructiveItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MuseMonoFontFamily
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun MaterialSyncSendAction(material: QuickTaskInboxMaterial, receipt: QuickTaskReceipt?, enabled: Boolean) {
    if (receipt?.sample == true) return
    var open by rememberSaveable(material.id, receipt?.id) { mutableStateOf(false) }
    TaskTextButton(R.string.material_sync_send, enabled) { open = true }
    if (!open) return

    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val service = koinInject<MaterialSyncCoordinator>()
    val nodes = pairedRelayNodes()
    var nodeId by rememberSaveable { mutableStateOf<String?>(null) }
    var fingerprint by rememberSaveable { mutableStateOf("") }
    var ownFingerprint by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<Int?>(null) }
    val node = nodes.firstOrNull { it.nodeId == nodeId } ?: nodes.singleOrNull().takeIf { nodeId == null }
    val recipient = normalizeMaterialSyncFingerprint(fingerprint)
    val self = recipient != null && recipient == ownFingerprint
    val generation = remember { ProcessWriteGate.generation }
    val dismiss = { if (!busy) open = false }
    LaunchedEffect(service) {
        resultOf { service.fingerprint() }.onSuccess { ownFingerprint = it }.onError { _, _ -> issue = R.string.material_sync_failed }
    }

    MuseDialog(
        title = stringResource(R.string.material_sync_send),
        onDismissRequest = dismiss,
        onDismiss = dismiss,
        confirmText = stringResource(R.string.material_sync_enqueue),
        confirmEnabled = enabled && !busy && node != null && ownFingerprint != null && recipient != null && !self,
        onConfirm = {
            if (node != null && recipient != null && !self && !busy) {
                busy = true
                issue = null
                scope.launch {
                    try {
                        resultOf { service.enqueue(node, recipient, material.id, receipt?.id, generation) }
                            .onSuccess { queued ->
                                open = false
                                val message = when (queued.state) {
                                    MaterialSyncSendState.Delivered -> R.string.material_sync_delivered
                                    MaterialSyncSendState.PairingChanged -> R.string.material_sync_pairing_changed
                                    MaterialSyncSendState.Pending -> queued.issue?.resource() ?: R.string.material_sync_enqueued
                                }
                                MuseToast.show(resources.getString(message))
                            }
                            .onError { _, _ -> issue = R.string.material_sync_failed }
                    } finally {
                        busy = false
                    }
                }
            }
        },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text(material.label, style = MaterialTheme.typography.titleSmall)
                receipt?.draft?.title?.takeIf(String::isNotBlank)?.let { Text(it) }
                if (nodes.isEmpty()) {
                    Text(stringResource(R.string.material_sync_no_nodes))
                } else {
                    MuseDropdown(
                        value = node?.nodeId.orEmpty(),
                        onValueChange = { if (!busy) nodeId = it },
                        label = stringResource(R.string.material_sync_node),
                        options = nodes.map { it.nodeId to it.relayLabel() },
                    )
                    val fingerprintError = when {
                        self -> R.string.material_sync_same_device
                        fingerprint.isNotBlank() && recipient == null -> R.string.material_sync_bad_fingerprint
                        else -> null
                    }
                    MuseTextField(
                        value = fingerprint,
                        onValueChange = { fingerprint = it.take(112) },
                        label = { Text(stringResource(R.string.material_sync_recipient)) },
                        supportingText = { Text(stringResource(fingerprintError ?: R.string.material_sync_recipient_hint)) },
                        modifier = Modifier.fillMaxWidth(),
                        isError = fingerprintError != null,
                        singleLine = true,
                        enabled = !busy,
                    )
                }
                if (busy) Text(stringResource(R.string.quick_task_reading))
                issue?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}

@Composable
internal fun MaterialSyncInboxAction(library: QuickTaskLibrary, enabled: Boolean, onImported: (MaterialPackageImport) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    TaskTextButton(R.string.material_sync_title, enabled) { open = true }
    if (open) {
        MaterialSyncInboxDialog(library, onClose = { open = false }, onImported = { result ->
            open = false
            onImported(result)
        })
    }
}

@Composable
private fun MaterialSyncInboxDialog(library: QuickTaskLibrary, onClose: () -> Unit, onImported: (MaterialPackageImport) -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val service = koinInject<MaterialSyncCoordinator>()
    val nodes = pairedRelayNodes()
    val index by service.updates.collectAsStateWithLifecycle()
    val pendingAcknowledgements by service.acknowledgements.collectAsStateWithLifecycle(initialValue = emptyList())
    var fingerprint by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<Int?>(null) }
    var review by remember { mutableStateOf<MaterialSyncReview?>(null) }
    var stop by remember { mutableStateOf<MaterialSyncOutgoing?>(null) }

    fun runAction(error: Int = R.string.material_sync_failed, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        issue = null
        scope.launch {
            try {
                resultOf { block() }.onError { _, failure ->
                    issue = if (failure is QuickTaskInboxFull) R.string.quick_task_inbox_full else error
                }
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(service) {
        runAction {
            service.snapshot()
            fingerprint = service.fingerprint()
        }
    }

    val candidate = review
    if (candidate != null) {
        MuseDialog(
            title = stringResource(R.string.material_package_import),
            content = {
                MaterialPackageReviewContent(candidate.archive, library)
                issue?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            },
            confirmText = stringResource(R.string.material_package_import),
            confirmEnabled = !busy,
            onDismissRequest = {
                if (!busy) {
                    review = null
                    issue = null
                }
            },
            onConfirm = {
                runAction(R.string.material_package_import_failed) {
                    when (val result = service.confirm(candidate, candidate.archive.signerFingerprint)) {
                        is MaterialSyncImportResult.Imported -> {
                            if (result.value.keptLocalVersion) MuseToast.show(resources.getString(R.string.material_package_conflict))
                            onImported(result.value)
                        }
                        MaterialSyncImportResult.AlreadyImported -> {
                            review = null
                            MuseToast.show(resources.getString(R.string.material_sync_already_imported))
                        }
                    }
                }
            },
        )
        return
    }

    val stopping = stop
    if (stopping != null) {
        MuseDialog(
            title = stringResource(R.string.material_sync_stop),
            content = { Text(stringResource(R.string.material_sync_stop_detail)) },
            confirmText = stringResource(R.string.material_sync_stop),
            destructive = true,
            onDismissRequest = { stop = null },
            onConfirm = {
                stop = null
                runAction { service.stopSending(stopping.id) }
            },
        )
        return
    }

    MuseDialog(
        title = stringResource(R.string.material_sync_title),
        onDismissRequest = onClose,
        onDismiss = onClose,
        dismissText = stringResource(R.string.common_close),
        confirmText = stringResource(R.string.material_sync_refresh),
        confirmEnabled = !busy && index != null,
        onConfirm = { runAction { service.runCycle() } },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
                fingerprint?.let { own ->
                    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                        Text(stringResource(R.string.material_sync_own), style = MaterialTheme.typography.titleSmall)
                        SelectionContainer { Text(own.chunked(4).joinToString(" "), fontFamily = MuseMonoFontFamily) }
                        TaskTextButton(R.string.common_copy) {
                            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Mulin", own))
                        }
                    }
                }
                if (busy) Text(stringResource(R.string.material_sync_working))
                issue?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                val current = index
                if (nodes.isEmpty()) Text(stringResource(R.string.material_sync_no_nodes))
                if (nodes.isNotEmpty() && current != null) {
                    CardGroup(title = { Text(stringResource(R.string.material_sync_receive)) }) {
                        nodes.forEach { node ->
                            val binding = MaterialSyncBinding.from(node)
                            val receiving = binding in current.watched
                            val receiveIssue = current.receiveIssues[binding.pairing]
                            val changed = current.watched.any { it.nodeId == binding.nodeId && it != binding }
                            switchItem(
                                title = node.relayLabel(),
                                checked = receiving,
                                subtitle = if (changed) {
                                    stringResource(R.string.material_sync_pairing_changed)
                                } else {
                                    receiveIssue?.let { stringResource(it.resource()) }
                                },
                                onCheckedChange = { enabled ->
                                    runAction {
                                        if (enabled) {
                                            service.watch(
                                                node,
                                            )
                                        } else {
                                            service.unwatch(binding)
                                        }
                                    }
                                },
                                key = node.nodeId,
                                enabled = !busy,
                            )
                        }
                    }
                }
                if (pendingAcknowledgements.isNotEmpty()) Text(stringResource(R.string.material_sync_ack_pending))
                val incoming = current?.incoming.orEmpty()
                if (incoming.isNotEmpty()) {
                    CardGroup(title = { Text(stringResource(R.string.material_sync_incoming)) }) {
                        incoming.forEach { delivery ->
                            val matching = nodes.firstOrNull { delivery.binding.matches(it) }
                            navigationItem(
                                title = matching?.relayLabel() ?: stringResource(R.string.material_sync_pairing_changed),
                                subtitle = stringResource(
                                    R.string.material_sync_sender_size,
                                    delivery.receipt.sender.take(12),
                                    Formatter.formatShortFileSize(context, delivery.receipt.bytes),
                                ),
                                key = delivery.id,
                                enabled = matching != null && !busy,
                                onClick = { runAction(R.string.material_package_invalid) { review = service.review(delivery) } },
                            )
                        }
                    }
                } else if (current?.watched?.isNotEmpty() == true && !busy) {
                    Text(stringResource(R.string.material_sync_empty), style = MaterialTheme.typography.bodySmall)
                }
                val outgoing = current?.outgoing.orEmpty()
                if (outgoing.isNotEmpty()) {
                    CardGroup(title = { Text(stringResource(R.string.material_sync_outgoing)) }) {
                        outgoing.asReversed().forEach { item ->
                            val state = when (item.state) {
                                MaterialSyncSendState.Pending -> item.issue?.resource() ?: R.string.material_sync_waiting
                                MaterialSyncSendState.Delivered -> R.string.material_sync_delivered
                                MaterialSyncSendState.PairingChanged -> R.string.material_sync_pairing_changed
                            }
                            item(
                                key = item.id,
                                headlineContent = { Text(item.label.ifBlank { item.delivery.receipt.sha256.take(12) }) },
                                supportingContent = {
                                    Text(stringResource(state))
                                    nodes.firstOrNull { item.delivery.binding.matches(it) }?.let { Text(it.relayLabel()) }
                                },
                                trailingContent = if (item.state == MaterialSyncSendState.Delivered) {
                                    null
                                } else {
                                    { TaskTextButton(R.string.material_sync_stop, !busy) { stop = item } }
                                },
                            )
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun pairedRelayNodes(): List<RemoteComputeNodeEntity> {
    val dao = koinInject<RemoteComputeNodeDao>()
    val nodes by remember(dao) { dao.observeAll() }.collectAsStateWithLifecycle(initialValue = emptyList())
    return nodes.filter { it.encryptedNodeToken.isNotBlank() }
}

internal fun normalizeMaterialSyncFingerprint(raw: String): String? =
    raw.filterNot { it.isWhitespace() || it == ':' || it == '-' }.lowercase().takeIf { it.matches(MATERIAL_SYNC_DIGEST) }

private fun RemoteComputeNodeEntity.relayLabel(): String = name.ifBlank { host.ifBlank { nodeId } }

private fun MaterialSyncTransferIssue.resource(): Int = when (this) {
    MaterialSyncTransferIssue.Unavailable -> R.string.material_sync_unavailable
    MaterialSyncTransferIssue.Disabled -> R.string.material_sync_disabled
    MaterialSyncTransferIssue.Unsupported -> R.string.material_sync_unsupported
    MaterialSyncTransferIssue.Conflict -> R.string.material_sync_conflict
    MaterialSyncTransferIssue.MissingArchive -> R.string.material_sync_missing_archive
}
