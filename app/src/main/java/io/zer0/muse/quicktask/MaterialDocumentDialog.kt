package io.zer0.muse.quicktask

import android.content.Context
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.computenode.HandoffDocumentOperation
import io.zer0.muse.computenode.HandoffDocumentStage
import io.zer0.muse.computenode.HandoffDocumentStatus
import io.zer0.muse.computenode.MaterialHandoff
import io.zer0.muse.computenode.MaterialHandoffService
import io.zer0.muse.computenode.MuseNodeException
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val handoffResultName = Regex("""muse-document-[a-f0-9-]{36}\.(md|pdf)""")

@Composable
internal fun MaterialDocumentDialog(
    service: MaterialHandoffService,
    delivery: MaterialHandoff,
    operation: HandoffDocumentOperation,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val savedNotice = stringResource(R.string.handoff_document_saved)
    val scope = rememberCoroutineScope()
    var status by remember(delivery.id, operation) { mutableStateOf<HandoffDocumentStatus?>(null) }
    var issue by remember(delivery.id, operation) { mutableStateOf<Int?>(null) }
    var busy by remember(delivery.id, operation) { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var prepared by rememberSaveable(delivery.id, operation) { mutableStateOf<String?>(null) }

    fun pendingFile(): File? = prepared?.takeIf(handoffResultName::matches)?.let { File(context.cacheDir, it) }

    fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        issue = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.w("MaterialDocument", "Document action failed: ${failure.javaClass.simpleName}")
                issue = documentError((failure as? MuseNodeException)?.serverCode)
            } finally {
                busy = false
            }
        }
    }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(operation.mime)) { uri ->
        val file = pendingFile()
        prepared = null
        if (file != null) {
            if (uri == null) {
                file.delete()
            } else {
                perform {
                    try {
                        writeDocument(context, uri, file)
                        MuseToast.show(savedNotice)
                    } finally {
                        file.delete()
                    }
                }
            }
        }
    }

    LaunchedEffect(delivery.id, operation, refresh, busy) {
        if (busy) return@LaunchedEffect
        try {
            do {
                val current = service.documentStatus(delivery, operation)
                status = current
                if (current.active) delay(800)
            } while (current.active)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Logger.w("MaterialDocument", "Document status check failed: ${failure.javaClass.simpleName}")
            status = null
            issue = documentError((failure as? MuseNodeException)?.serverCode)
        }
    }

    val current = status
    val result = current?.result
    val title = if (operation == HandoffDocumentOperation.INDEX) R.string.handoff_document_index else R.string.handoff_document_compress
    val action = when (current?.stage) {
        HandoffDocumentStage.READY -> R.string.handoff_document_save
        HandoffDocumentStage.RUNNING, HandoffDocumentStage.CANCELLING -> R.string.handoff_document_cancel
        null -> R.string.material_handoff_check
        else -> R.string.handoff_document_start
    }
    val message = issue ?: when (current?.stage) {
        null -> R.string.material_handoff_working
        HandoffDocumentStage.RUNNING -> R.string.handoff_document_running
        HandoffDocumentStage.CANCELLING -> R.string.handoff_document_cancelling
        HandoffDocumentStage.CANCELLED -> R.string.handoff_document_cancelled
        HandoffDocumentStage.FAILED -> documentError(current.failureCode)
        HandoffDocumentStage.IDLE, HandoffDocumentStage.READY -> null
    }

    fun close() {
        if (!busy && prepared == null) onClose()
    }

    MuseDialog(
        title = stringResource(title),
        onDismissRequest = ::close,
        onDismiss = ::close,
        confirmText = stringResource(action),
        confirmEnabled = !busy && prepared == null && current?.stage != HandoffDocumentStage.CANCELLING,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text(delivery.title)
                Text(delivery.target.name.ifBlank { delivery.target.host })
                message?.let { Text(stringResource(it)) }
                if (result != null) Text("${result.name} · ${Formatter.formatShortFileSize(context, result.bytes.toLong())}")
            }
        },
        onConfirm = {
            when {
                result != null -> perform {
                    val suffix = result.name.substringAfterLast('.')
                    val file = File(context.cacheDir, "muse-document-${java.util.UUID.randomUUID()}.$suffix")
                    var opened = false
                    try {
                        service.downloadDocument(delivery, operation, result, file)
                        prepared = file.name
                        val outputName = delivery.title.substringBeforeLast('.') + "-" + result.name
                        opened = saver.launchSafely(outputName, context)
                    } finally {
                        if (!opened) {
                            prepared = null
                            file.delete()
                        }
                    }
                }
                current?.active == true -> perform { status = service.cancelDocument(delivery, operation) }
                current == null -> {
                    issue = null
                    refresh++
                }
                else -> perform { status = service.startDocument(delivery, operation) }
            }
        },
    )
}

private suspend fun writeDocument(context: Context, uri: Uri, file: File) = withContext(Dispatchers.IO) {
    val operation = currentCoroutineContext()
    val output = checkNotNull(context.contentResolver.openOutputStream(uri, "wt"))
    output.use { sink ->
        file.inputStream().use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                operation.ensureActive()
                val count = stream.read(buffer)
                if (count < 0) break
                sink.write(buffer, 0, count)
            }
        }
    }
}

private fun documentError(code: String?): Int = when (code) {
    "PAIRING_CHANGED" -> R.string.material_handoff_pairing_changed
    "DOC_BUSY" -> R.string.material_handoff_busy
    "NOT_FOUND", "DOC_UNSUPPORTED" -> R.string.material_handoff_unsupported
    "DOC_TOOL_MISSING" -> R.string.handoff_document_tool_missing
    "DOC_REFUSED", "HANDOFF_REFUSED" -> R.string.material_handoff_refused
    "DOC_INPUT_LIMIT", "DOC_OUTPUT_LIMIT" -> R.string.material_handoff_too_large
    "HANDOFF_CONFLICT", "DOC_SOURCE_CHANGED", "DOC_RESULT_CHANGED" -> R.string.material_handoff_conflict
    "DOC_NO_GAIN" -> R.string.handoff_document_no_gain
    else -> R.string.handoff_document_failed
}
