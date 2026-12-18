package io.zer0.muse.ui.settings

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import io.zer0.muse.R
import io.zer0.muse.diagnostic.DiagnosticExporter
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.largeCard
import kotlinx.coroutines.launch

internal enum class DiagnosticShareFormat(
    @param:StringRes val title: Int,
    @param:StringRes val contents: Int,
    @param:StringRes val redaction: Int,
    @param:StringRes val confirm: Int,
) {
    JSON(
        R.string.ux89_diagnostic_json_title,
        R.string.ux89_diagnostic_json_contents,
        R.string.ux89_diagnostic_json_redaction,
        R.string.settings_diagnostics_export_file,
    ),
    ZIP(
        R.string.ux89_diagnostic_zip_title,
        R.string.ux89_diagnostic_zip_contents,
        R.string.ux89_diagnostic_zip_redaction,
        R.string.ux89_diagnostic_share_zip,
    ),
}

internal class DiagnosticSharePreview89 {
    class Report(val payload: String, val copy: (String) -> Boolean)

    class Request(
        val format: DiagnosticShareFormat,
        val body: (@Composable () -> Unit)?,
        val share: suspend () -> Unit,
        val report: Report? = null,
    )

    var pending by mutableStateOf<Request?>(null)
        private set

    var sharingFormat by mutableStateOf<DiagnosticShareFormat?>(null)
        private set

    val isSharing: Boolean get() = sharingFormat != null

    fun open(format: DiagnosticShareFormat, share: suspend () -> Unit) = open(format, null, share)

    fun open(format: DiagnosticShareFormat, body: (@Composable () -> Unit)?, share: suspend () -> Unit) {
        if (isSharing || pending != null) return
        pending = Request(format, body, share)
    }

    fun openReport(payload: String, copy: (String) -> Boolean, share: suspend (String) -> Unit) {
        if (isSharing || pending != null) return
        pending = Request(DiagnosticShareFormat.JSON, null, { share(payload) }, Report(payload, copy))
    }

    suspend fun openZip(context: Context) {
        if (isSharing || pending != null) return
        val entries = DiagnosticExporter.captureEntries(context)
        open(
            DiagnosticShareFormat.ZIP,
            body = {
                entries.forEach { (name, text) ->
                    Text(name, style = MaterialTheme.typography.titleSmall)
                    Text(text, style = MaterialTheme.typography.bodySmall)
                }
            },
        ) { DiagnosticExporter.share(context, entries) }
    }

    fun cancel(request: Request) {
        if (pending === request) pending = null
    }

    fun copyReport(request: Request): Boolean {
        if (pending !== request) return false
        val report = request.report ?: return false
        if (!report.copy(report.payload)) return false
        cancel(request)
        return true
    }

    suspend fun confirm(request: Request) {
        if (pending !== request) return
        sharingFormat = request.format
        pending = null
        try {
            request.share()
        } finally {
            sharingFormat = null
        }
    }
}

@Composable
internal fun DiagnosticSharePreviewDialog(preview: DiagnosticSharePreview89) {
    // 导出协程跟随页面作用域，预览关闭后仍可完成明确确认的分享。
    val scope = rememberCoroutineScope()
    val request = preview.pending ?: return
    val confirm: () -> Unit = { scope.launch { preview.confirm(request) } }
    val cancel: () -> Unit = { preview.cancel(request) }
    val report = request.report
    if (report != null) {
        key(request) {
            var copyFailed by remember { mutableStateOf(false) }
            DiagnosticReportSheet(
                payload = report.payload,
                onCancel = cancel,
                onCopy = { copyFailed = !preview.copyReport(request) },
                onShare = confirm,
                copyFailed = copyFailed,
            )
        }
        return
    }
    val format = request.format
    MuseDialog(
        title = stringResource(format.title),
        onDismissRequest = cancel,
        confirmText = stringResource(format.confirm),
        onConfirm = confirm,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                DiagnosticShareScope(format)
                request.body?.invoke()
            }
        },
    )
}

@Composable
private fun DiagnosticShareScope(format: DiagnosticShareFormat) {
    Text(stringResource(format.contents), style = MaterialTheme.typography.bodyMedium)
    Text(
        stringResource(format.redaction),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun DiagnosticReportSheet(
    payload: String,
    onCancel: () -> Unit,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    copyFailed: Boolean,
) {
    val title = stringResource(R.string.settings_diagnostics27_report)
    MuseBottomSheet(
        onDismissRequest = onCancel,
        paneTitle = title,
        headerContent = {
            Text(
                text = title,
                modifier = Modifier.fillMaxWidth().semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
            )
        },
        footerContent = {
            if (copyFailed) {
                Text(
                    text = stringResource(R.string.chat_copy_failed),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            DiagnosticReportButtons(onCancel, onCopy, onShare)
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
            DiagnosticShareScope(DiagnosticShareFormat.JSON)
            Text(
                text = payload,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainer, MuseShapes.largeCard)
                    .padding(MusePaddings.cardInner),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DiagnosticReportButtons(onCancel: () -> Unit, onCopy: () -> Unit, onShare: () -> Unit) {
    MuseCapsuleButton(
        text = stringResource(R.string.settings_diagnostics_export_file),
        onClick = onShare,
        variant = IosCapsuleButtonVariant.Text,
        labelMaxLines = Int.MAX_VALUE,
    )
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        maxItemsInEachRow = if (LocalDensity.current.fontScale > 1.3f) 1 else 2,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
    ) {
        MuseCapsuleButton(
            text = stringResource(R.string.common_cancel),
            onClick = onCancel,
            modifier = Modifier.weight(1f),
            variant = IosCapsuleButtonVariant.Secondary,
            labelMaxLines = Int.MAX_VALUE,
        )
        MuseCapsuleButton(
            text = stringResource(R.string.common_copy),
            onClick = onCopy,
            modifier = Modifier.weight(1f),
            labelMaxLines = Int.MAX_VALUE,
        )
    }
}
