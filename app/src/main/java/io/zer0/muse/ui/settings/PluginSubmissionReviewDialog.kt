package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.plugin.market.PluginCatalogRepository
import io.zer0.muse.data.plugin.market.PluginSubmissionReceipt
import io.zer0.muse.data.plugin.market.PluginSubmissionReceipts
import io.zer0.muse.data.plugin.market.PluginSubmissionState
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch

@Composable
internal fun PluginSubmissionReviewDialog(
    receipts: PluginSubmissionReceipts,
    catalog: PluginCatalogRepository,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    var records by remember { mutableStateOf<List<PluginSubmissionReceipt>?>(null) }
    var selected by remember { mutableStateOf<PluginSubmissionReceipt?>(null) }
    var url by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(receipts) {
        resultOf { receipts.list() }
            .onSuccess { records = it }
            .onError { _, cause ->
                Logger.w("PluginSubmission", "读取投稿回执失败", cause)
                failed = true
            }
    }
    val current = selected
    MuseDialog(
        onDismissRequest = onClose,
        title = stringResource(R.string.plugin_market_submission_status),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                if (current == null) {
                    if (records?.isEmpty() == true) Text(stringResource(R.string.plugin_submission_receipt_empty))
                    records.orEmpty().forEach { record ->
                        MuseCapsuleButton(
                            text = "${record.name} ${record.version}",
                            variant = IosCapsuleButtonVariant.Text,
                            onClick = { selected = record; url = record.issueUrl.orEmpty(); failed = false },
                        )
                    }
                } else {
                    Text("${current.name} ${current.version}", style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(current.state.label()))
                    MuseTextField(
                        value = url,
                        onValueChange = { url = it.take(250); failed = false },
                        label = { Text(stringResource(R.string.plugin_submission_receipt_link)) },
                        singleLine = true,
                    )
                    current.issueUrl?.let { checked ->
                        MuseCapsuleButton(
                            text = stringResource(R.string.plugin_submission_receipt_open),
                            variant = IosCapsuleButtonVariant.Text,
                            onClick = {
                                runCatching { uriHandler.openUri(checked) }.onFailure {
                                    Logger.w("PluginSubmission", "打开投稿链接失败", it)
                                    failed = true
                                }
                            },
                        )
                    }
                }
                if (failed) Text(stringResource(R.string.plugin_submission_receipt_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmText = stringResource(if (busy) R.string.plugin_submission_receipt_checking else R.string.plugin_submission_receipt_refresh),
        confirmEnabled = current != null && !busy && PluginSubmissionReceipts.issueNumber(url) != null,
        onConfirm = current?.let { record ->
            {
                if (!busy) {
                    busy = true
                    failed = false
                    scope.launch {
                        try {
                            resultOf { receipts.verify(record, url, catalog.loadCache().signedCatalog) }
                                .onSuccess { updated ->
                                    selected = updated
                                    records = records.orEmpty().map { if (it.packageSha256 == record.packageSha256) updated else it }
                                }
                                .onError { _, cause ->
                                    Logger.w("PluginSubmission", "核实投稿状态失败", cause)
                                    failed = true
                                }
                        } finally {
                            busy = false
                        }
                    }
                }
            }
        },
        dismissText = stringResource(if (current == null) R.string.common_cancel else R.string.plugin_submission_receipt_back),
        onDismiss = {
            if (!busy) {
                if (current == null) onClose() else {
                    selected = null
                    failed = false
                }
            }
        },
    )
}

private fun PluginSubmissionState.label(): Int = when (this) {
    PluginSubmissionState.DRAFT_READY -> R.string.plugin_submission_state_draft
    PluginSubmissionState.SENT -> R.string.plugin_submission_receipt_sent
    PluginSubmissionState.ACCEPTED -> R.string.plugin_submission_receipt_accepted
    PluginSubmissionState.PUBLISHED -> R.string.plugin_submission_receipt_published
    PluginSubmissionState.REJECTED -> R.string.plugin_submission_receipt_rejected
    PluginSubmissionState.CHANGES_REQUESTED -> R.string.plugin_submission_receipt_changes
    PluginSubmissionState.WITHDRAWN -> R.string.plugin_submission_receipt_withdrawn
    PluginSubmissionState.CLOSED -> R.string.plugin_submission_receipt_closed
}
