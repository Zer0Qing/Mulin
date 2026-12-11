package io.zer0.muse.quicktask

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.computenode.HandoffFileTooLarge
import io.zer0.muse.computenode.HandoffSourceUnavailable
import io.zer0.muse.computenode.HandoffDocumentOperation
import io.zer0.muse.computenode.MaterialHandoff
import io.zer0.muse.computenode.MaterialHandoffService
import io.zer0.muse.computenode.MaterialHandoffStage
import io.zer0.muse.computenode.inspectHandoffSource
import io.zer0.muse.data.computenode.RemoteComputeNodeDao
import io.zer0.muse.intent.hasExternalShareGrant
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

@Composable
internal fun MaterialHandoffAction(material: QuickTaskInboxMaterial, store: QuickTaskStore, enabled: Boolean) {
    if (material.files.isEmpty()) return
    var visible by rememberSaveable(material.id) { mutableStateOf(false) }
    TaskTextButton(R.string.material_handoff_open, enabled) { visible = true }
    if (visible) {
        val originals = remember(material.id, material.files, store) {
            material.files.map { file ->
                HandoffOriginal(file.title, file.hash, file.size) { service, delivery ->
                    service.send(delivery) { store.readableOriginalBytes(material.id, file) }
                }
            }
        }
        MaterialHandoffDialog(material.id, originals, onClose = { visible = false })
    }
}

private data class HandoffOriginal(
    val title: String,
    val hash: String,
    val bytes: Int,
    val send: suspend (MaterialHandoffService, MaterialHandoff) -> MaterialHandoffStage,
)

@Composable
internal fun PickMaterialHandoffAction(enabled: Boolean) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    var selection by rememberSaveable { mutableStateOf<Uri?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { selection = it }
    TaskTextButton(R.string.material_handoff_choose, enabled) {
        picker.launchSafely(arrayOf("*/*"), context)
    }
    val uri = selection ?: return
    var original by remember(uri) { mutableStateOf<HandoffOriginal?>(null) }
    var failure by remember(uri) { mutableStateOf<Int?>(null) }
    LaunchedEffect(uri) {
        try {
            val open = { resolver.openInputStream(uri) }
            if (uri.scheme != ContentResolver.SCHEME_CONTENT || !context.hasExternalShareGrant(uri)) {
                throw HandoffSourceUnavailable()
            }
            val title = withContext(Dispatchers.IO) {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else ""
                }.orEmpty().filterNot(Char::isISOControl).trim().take(160)
            }
            val digest = inspectHandoffSource(open)
            original = HandoffOriginal(title, digest.sha256, digest.bytes) { service, delivery ->
                service.sendStream(delivery, open)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: HandoffFileTooLarge) {
            failure = R.string.material_handoff_too_large
        } catch (error: Exception) {
            Logger.w("MaterialHandoff", "Could not inspect selected original: ${error.javaClass.simpleName}")
            failure = R.string.quick_task_inbox_material_unavailable
        }
    }
    val file = original
    if (file != null) {
        MaterialHandoffDialog(
            materialId = "selected-file",
            originals = listOf(file),
            note = stringResource(R.string.material_handoff_selected_hint),
            onClose = { selection = null },
        )
    } else {
        MuseDialog(
            title = stringResource(R.string.material_handoff_open),
            onDismissRequest = { selection = null },
            dismissText = stringResource(R.string.common_close),
            onDismiss = { selection = null },
            content = { Text(stringResource(failure ?: R.string.material_handoff_inspecting)) },
        )
    }
}

@Composable
private fun MaterialHandoffDialog(
    materialId: String,
    originals: List<HandoffOriginal>,
    note: String? = null,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val nodeDao = koinInject<RemoteComputeNodeDao>()
    val service = koinInject<MaterialHandoffService>()
    val scope = rememberCoroutineScope()
    val pairedNodes = remember(nodeDao) { nodeDao.observeAll() }
    val nodes by pairedNodes.collectAsStateWithLifecycle(initialValue = null)
    val available = nodes.orEmpty().filter { it.encryptedNodeToken.isNotBlank() }
    var nodeId by rememberSaveable { mutableStateOf<String?>(null) }
    var originalHash by rememberSaveable { mutableStateOf(originals.singleOrNull()?.hash) }
    val original = originals.firstOrNull { it.hash == originalHash }
    val node = available.firstOrNull { it.nodeId == nodeId }
    val delivery = remember(materialId, original, node) {
        if (original == null || node == null) {
            null
        } else {
            MaterialHandoff(materialId, original.title, original.hash, original.bytes, node)
        }
    }
    var active by remember { mutableStateOf<Job?>(null) }
    val running = active != null
    var stage by remember(delivery?.id) { mutableStateOf<MaterialHandoffStage?>(null) }
    var receiptLoaded by remember(delivery?.id) { mutableStateOf(false) }
    LaunchedEffect(delivery?.id) {
        if (delivery == null) return@LaunchedEffect
        stage = try {
            service.lastStage(delivery)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Logger.w("MaterialHandoff", "Could not read local receipt: ${failure.javaClass.simpleName}")
            MaterialHandoffStage.UNCONFIRMED
        }
        receiptLoaded = true
    }

    val checkReceipt = stage in setOf(
        MaterialHandoffStage.UNCONFIRMED,
        MaterialHandoffStage.DELIVERED,
        MaterialHandoffStage.CONFLICT,
    )
    val operation = delivery?.title?.let(HandoffDocumentOperation::forTitle)
    var showDocument by rememberSaveable { mutableStateOf(false) }
    if (showDocument && delivery != null && operation != null && stage == MaterialHandoffStage.DELIVERED) {
        MaterialDocumentDialog(service, delivery, operation, onClose = { showDocument = false })
        return
    }
    MuseDialog(
        title = stringResource(R.string.material_handoff_open),
        onDismissRequest = { if (!running) onClose() },
        confirmText = stringResource(if (checkReceipt) R.string.material_handoff_check else R.string.material_handoff_send),
        confirmEnabled = delivery != null && receiptLoaded && !running,
        onConfirm = {
            if (delivery != null && original != null && active == null) {
                val job = scope.launch(start = CoroutineStart.LAZY) {
                    try {
                        stage = if (checkReceipt) {
                            service.checkReceipt(delivery)
                        } else {
                            original.send(service, delivery)
                        }
                    } catch (cancelled: CancellationException) {
                        stage = MaterialHandoffStage.UNCONFIRMED
                        throw cancelled
                    } catch (failure: Exception) {
                        Logger.w("MaterialHandoff", "Could not finish handoff: ${failure.javaClass.simpleName}")
                        stage = MaterialHandoffStage.UNCONFIRMED
                    } finally {
                        active = null
                    }
                }
                active = job
                job.start()
            }
        },
        dismissText = stringResource(if (running) R.string.material_handoff_stop_waiting else R.string.common_close),
        onDismiss = { if (running) active?.cancel() else onClose() },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text(stringResource(R.string.material_handoff_file), style = MaterialTheme.typography.titleSmall)
                originals.forEach { file ->
                    val title = file.title.ifBlank { stringResource(R.string.material_handoff_file) }
                    val label = if (note == null) title else "$title · ${Formatter.formatShortFileSize(context, file.bytes.toLong())}"
                    HandoffChoice(label, file.hash == originalHash, !running) { originalHash = file.hash }
                }
                note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Text(stringResource(R.string.material_handoff_computer), style = MaterialTheme.typography.titleSmall)
                available.forEach { target ->
                    HandoffChoice(target.name.ifBlank { target.host }, nodeId == target.nodeId, !running) {
                        nodeId = target.nodeId
                    }
                }
                when {
                    nodes == null -> Text(stringResource(R.string.material_handoff_loading))
                    available.isEmpty() -> Text(stringResource(R.string.material_handoff_no_computers))
                }
                val shownStage = stage
                when {
                    running -> Text(stringResource(R.string.material_handoff_working))
                    shownStage == MaterialHandoffStage.DELIVERED && delivery != null ->
                        Text(stringResource(R.string.material_handoff_delivered, delivery.remotePath))
                    shownStage != null -> Text(stringResource(shownStage.description()))
                }
                if (shownStage == MaterialHandoffStage.DELIVERED && operation != null) {
                    val label = when (operation) {
                        HandoffDocumentOperation.INDEX -> R.string.handoff_document_index
                        HandoffDocumentOperation.COMPRESS -> R.string.handoff_document_compress
                    }
                    TaskTextButton(label, !running) { showDocument = true }
                }
            }
        },
    )
}

@Composable
private fun HandoffChoice(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    MuseChoiceRow(
        title = label,
        selected = selected,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
    )
}

private fun MaterialHandoffStage.description(): Int = when (this) {
    MaterialHandoffStage.UNCONFIRMED -> R.string.material_handoff_unconfirmed
    MaterialHandoffStage.MISSING -> R.string.material_handoff_missing
    MaterialHandoffStage.DELIVERED -> R.string.material_handoff_complete
    MaterialHandoffStage.REFUSED -> R.string.material_handoff_refused
    MaterialHandoffStage.CONFLICT -> R.string.material_handoff_conflict
    MaterialHandoffStage.UNSUPPORTED -> R.string.material_handoff_unsupported
    MaterialHandoffStage.SOURCE_MISSING -> R.string.quick_task_inbox_material_unavailable
    MaterialHandoffStage.PAIRING_CHANGED -> R.string.material_handoff_pairing_changed
    MaterialHandoffStage.TOO_LARGE -> R.string.material_handoff_too_large
    MaterialHandoffStage.BUSY -> R.string.material_handoff_busy
}
