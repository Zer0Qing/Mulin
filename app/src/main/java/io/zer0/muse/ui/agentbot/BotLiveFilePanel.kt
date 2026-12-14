package io.zer0.muse.ui.agentbot

import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotLiveDeliveryFailure
import io.zer0.muse.data.agentbot.BotLiveDeliveryPreview
import io.zer0.muse.data.agentbot.BotLiveDeliveryReceipt
import io.zer0.muse.data.agentbot.BotLiveDeliveryResult
import io.zer0.muse.data.agentbot.BotLiveFeatures
import io.zer0.muse.data.agentbot.BotLiveFiles
import io.zer0.muse.data.agentbot.BotLiveFilesFinding
import io.zer0.muse.data.agentbot.BotLiveFilesPickedReport
import io.zer0.muse.data.agentbot.BotLiveFilesScope
import io.zer0.muse.data.agentbot.allowsFileReview
import io.zer0.muse.data.agentbot.allowsNativeFiles
import io.zer0.muse.data.agentbot.fileFence
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private data class BotLiveFileDraft(val uri: Uri, val input: BotLiveFilesPickedReport, val selectedAt: Long)

@Composable
internal fun BotLiveFilePanel(row: BotLiveRow) {
    if (row.state.binding.runId.isBlank() || row.state.revoked) return
    key(row.state.fileFence()) {
        BotLiveFileContent(row)
    }
}

@Composable
private fun BotLiveFileContent(row: BotLiveRow) {
    val fence = row.state.fileFence()
    val flags by BotLiveFeatures.observe(fence.binding.botId).collectAsState()
    val activities by BotLiveFiles.activities.collectAsState()
    val activity = activities[fence.binding.taskId]?.takeIf {
        it.fence == fence || (it.fence.binding == fence.binding && it.failure != null)
    }
    val scope = rememberCoroutineScope()
    var records by remember { mutableStateOf(emptyList<BotLiveDeliveryReceipt>()) }
    var hasMore by remember { mutableStateOf(false) }
    var recordLimit by remember { mutableStateOf(RESULTS_PER_PAGE) }
    var findings by remember { mutableStateOf(emptyList<BotLiveFilesFinding>()) }
    var expectation by remember { mutableStateOf<BotLiveFilesScope?>(null) }
    var draft by remember { mutableStateOf<BotLiveFileDraft?>(null) }
    var failure by remember { mutableStateOf<BotLiveDeliveryFailure?>(null) }
    var preview by remember { mutableStateOf<BotLiveDeliveryPreview?>(null) }
    var previewOffset by remember { mutableStateOf(0) }
    var sourceIds by remember { mutableStateOf(emptyList<String>()) }
    var compare by remember { mutableStateOf(emptyList<String>()) }
    var research by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var operation by remember { mutableStateOf<Job?>(null) }
    var refresh by remember { mutableStateOf(0) }
    val canImport = row.state.allowsNativeFiles() && flags.enabled
    val canReview = row.state.allowsFileReview() && flags.enabled
    val canReadResearch = canReview && flags.web && findings.isNotEmpty()
    val status = failure ?: activity?.failure
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                preview = null
                research = false
                compare = emptyList()
            }
            if (event == Lifecycle.Event.ON_START) refresh++
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(refresh, activity, canImport, canReview, flags.web, recordLimit) {
        val history = BotLiveFiles.list(fence, recordLimit)
        records = history.receipts
        hasMore = history.hasMore
        expectation = if (canImport) BotLiveFiles.expectedScope(fence) else null
        findings = if (canReview && flags.web) BotLiveFiles.findings(fence) else emptyList()
    }
    LaunchedEffect(canImport, canReview) {
        if (!canImport) draft = null
        if (!canReview) {
            compare = emptyList()
            research = false
            operation?.cancel()
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && canImport) {
            val selectedAt = SystemClock.elapsedRealtime()
            scope.launch {
                val input = BotLiveFiles.describePick(uri)
                if (input == null) {
                    failure = BotLiveDeliveryFailure.SOURCE_REJECTED
                } else {
                    draft = BotLiveFileDraft(uri, input, selectedAt)
                }
            }
        }
    }

    fun work(block: suspend () -> BotLiveDeliveryResult<BotLiveDeliveryReceipt>) {
        if (operation?.isActive == true) return
        busy = true
        failure = null
        operation = scope.launch {
            try {
                when (val result = block()) {
                    is BotLiveDeliveryResult.Available -> {
                        when (val opened = BotLiveFiles.open(fence, result.value.deliveryId)) {
                            is BotLiveDeliveryResult.Available -> {
                                previewOffset = 0
                                sourceIds = emptyList()
                                preview = opened.value
                            }
                            is BotLiveDeliveryResult.Rejected -> failure = opened.reason
                        }
                    }
                    is BotLiveDeliveryResult.Rejected -> failure = result.reason
                }
            } finally {
                busy = false
                refresh++
            }
        }
    }

    fun open(id: String, offset: Int = 0, sources: List<String> = emptyList()) {
        scope.launch {
            when (val result = BotLiveFiles.open(fence, id, offset)) {
                is BotLiveDeliveryResult.Available -> {
                    failure = null
                    previewOffset = offset
                    sourceIds = sources
                    preview = result.value
                }
                is BotLiveDeliveryResult.Rejected -> {
                    preview = null
                    failure = result.reason
                }
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        Text(stringResource(R.string.bot_live_file_title), style = MaterialTheme.typography.titleSmall)
        if (busy || activity?.busy == true) {
            Text(
                stringResource(R.string.bot_live_file_working),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium,
            )
            BotLiveFileButton(R.string.bot_live_file_stop) {
                failure = BotLiveDeliveryFailure.INTERRUPTED
                operation?.cancel()
                BotLiveFiles.stopDownload(fence)
            }
        } else if (status != null) {
            Text(
                stringResource(status.message()),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (canImport) {
            val currentScope = expectation
            if (currentScope?.requiresNewRange == true) {
                Text(stringResource(R.string.bot_live_file_range_needed), style = MaterialTheme.typography.bodyMedium)
            }
            BotLiveFileButton(
                R.string.bot_live_file_pick,
                enabled = !busy && activity?.busy != true &&
                    currentScope != null && !currentScope.requiresNewRange,
            ) {
                failure = null
                try {
                    picker.launch(arrayOf("text/*", "application/csv", "application/vnd.ms-excel", "application/octet-stream"))
                } catch (_: android.content.ActivityNotFoundException) {
                    Logger.w("BotLiveFiles", "No system document picker is available")
                    failure = BotLiveDeliveryFailure.SOURCE_UNAVAILABLE
                }
            }
        }
        if (canReadResearch) BotLiveFileButton(R.string.bot_live_file_filter, enabled = !busy) { research = true }

        BotLiveFileResults(records, canReview && !busy, onOpen = { open(it) }) { compare = it }
        if (hasMore) BotLiveFileButton(R.string.bot_live_file_more_results) { recordLimit += RESULTS_PER_PAGE }
    }

    val selected = draft
    val expected = expectation
    if (selected != null && expected != null && canImport) {
        BotLiveFileImportDialog(selected.input, expected, onDismiss = { draft = null }) { format, sales ->
            draft = null
            if (SystemClock.elapsedRealtime() - selected.selectedAt >= SELECTION_TTL_MS) {
                failure = BotLiveDeliveryFailure.STALE_AUTHORIZATION
            } else {
                work { BotLiveFiles.importReport(fence, selected.uri, format, sales) }
            }
        }
    }

    if (compare.size == 2 && canReview) {
        val sources = compare.mapNotNull { id -> records.firstOrNull { it.deliveryId == id } }
        if (sources.size == 2) {
            MuseDialog(
                title = stringResource(R.string.bot_live_file_compare),
                onDismissRequest = { compare = emptyList() },
                confirmText = stringResource(R.string.bot_live_file_compare),
                onConfirm = {
                    val (left, right) = compare
                    compare = emptyList()
                    work { BotLiveFiles.compare(fence, left, right) }
                },
                content = { BotLiveFileCompareSources(sources) },
            )
        }
    }

    if (research && canReadResearch) {
        BotLiveFileFindingsDialog(findings, onDismiss = { research = false }) { keyword, chosen ->
            research = false
            work { BotLiveFiles.saveFindings(fence, keyword, chosen) }
        }
    }

    preview?.let { shown ->
        BotLiveFilePreviewDialog(
            shown,
            previewOffset,
            sourceIds,
            onDismiss = { preview = null },
            onPage = { open(shown.receipt.deliveryId, it, sourceIds) },
            onOpenSource = { id, sources -> open(id, sources = sources) },
        )
    }
}

@Composable
internal fun BotLiveFileButton(label: Int, enabled: Boolean = true, onClick: () -> Unit) {
    MuseCapsuleButton(
        text = stringResource(label),
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
        enabled = enabled,
        variant = IosCapsuleButtonVariant.Secondary,
        labelMaxLines = 3,
    )
}

private fun BotLiveDeliveryFailure.message(): Int = when (this) {
    BotLiveDeliveryFailure.SCOPE_MISMATCH, BotLiveDeliveryFailure.UNVERIFIED_SCOPE -> R.string.bot_live_file_scope_mismatch
    BotLiveDeliveryFailure.INVALID_FORMAT, BotLiveDeliveryFailure.EMPTY_FILE -> R.string.bot_live_file_invalid_format
    BotLiveDeliveryFailure.AUTHENTICATION_REQUIRED -> R.string.bot_live_file_manual
    BotLiveDeliveryFailure.DISK_FULL, BotLiveDeliveryFailure.STORAGE_ERROR -> R.string.bot_live_file_storage
    BotLiveDeliveryFailure.TOO_LARGE -> R.string.bot_live_file_too_large
    BotLiveDeliveryFailure.STALE_AUTHORIZATION -> R.string.bot_live_file_stale
    BotLiveDeliveryFailure.INTERRUPTED, BotLiveDeliveryFailure.TIMED_OUT -> R.string.bot_live_file_interrupted
    BotLiveDeliveryFailure.INCOMPARABLE -> R.string.bot_live_file_incomparable
    BotLiveDeliveryFailure.MISSING_FILE, BotLiveDeliveryFailure.INTEGRITY_MISMATCH -> R.string.bot_live_file_unavailable
    BotLiveDeliveryFailure.SOURCE_REJECTED, BotLiveDeliveryFailure.SOURCE_UNAVAILABLE -> R.string.bot_live_file_manual
    BotLiveDeliveryFailure.INVALID_ACTION, BotLiveDeliveryFailure.BUSY, BotLiveDeliveryFailure.CONFLICT ->
        R.string.bot_live_file_stale
}

private const val SELECTION_TTL_MS = 120_000L
private const val RESULTS_PER_PAGE = 12
