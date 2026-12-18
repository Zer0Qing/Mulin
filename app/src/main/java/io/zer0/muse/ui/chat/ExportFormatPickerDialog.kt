package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.data.export.ExportFormat
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MusePropertyOptions
import io.zer0.muse.ui.theme.MuseSpacing

/**
 * 导出前允许用户覆盖分享偏好。
 *
 * 设计要点:
 *  - 分段选择器([MuseCapsuleTab])做格式切换
 *  - 选中后点击底部"导出"按钮触发回调 [onFormatSelected]
 *  - 每种格式下方显示简短说明,帮助用户理解差异
 *
 * 用法:
 * ```
 * if (showDialog) {
 *     ExportFormatPickerDialog(
 *         sessionTitle = title,
 *         onDismiss = { showDialog = false },
 *         onFormatSelected = { format ->
 *             showDialog = false
 *             // 调用对应导出方法
 *         },
 *     )
 * }
 * ```
 *
 * @param onDismiss 关闭对话框回调(取消 / 外部点击)
 * @param onFormatSelected 用户确认导出格式后的回调
 */
@Composable
fun ExportFormatPickerDialog(
    sessionTitle: String,
    onDismiss: () -> Unit,
    preferred: ExportFormat = ExportFormat.MARKDOWN,
    onFormatSelected: (ExportFormat) -> Unit,
) {
    val formats = listOf(ExportFormat.MARKDOWN, ExportFormat.HTML, ExportFormat.PDF, ExportFormat.PLAIN_TEXT)
    val labels = listOf("Markdown", "HTML", "PDF", stringResource(R.string.settings_security_format_plain_text))
    var selectedIndex by rememberSaveable { mutableStateOf(formats.indexOf(preferred)) }

    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.chat_share_whole_conversation),
        content = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = MuseSpacing.sm),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            ) {
                Text(
                    text = stringResource(R.string.chat_share_conversation_scope, sessionTitle),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth(),
                )
                // 分段选择器
                MusePropertyOptions(
                    title = stringResource(R.string.chat_share_whole_conversation),
                    options = labels,
                    selectedIndex = selectedIndex,
                    onSelect = { selectedIndex = it },
                )
                // 当前格式的简短说明
                Text(
                    text = formatDescription(formats[selectedIndex]),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmText = stringResource(R.string.chat_export_format_confirm),
        onConfirm = {
            onFormatSelected(formats[selectedIndex])
        },
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = onDismiss,
    )
}

/** 返回各导出格式的简短中文说明。 */
@Composable
private fun formatDescription(format: ExportFormat): String = when (format) {
    ExportFormat.MARKDOWN -> stringResource(R.string.chat_export_format_markdown)
    ExportFormat.HTML -> stringResource(R.string.chat_export_format_html)
    ExportFormat.PDF -> stringResource(R.string.chat_export_format_pdf)
    ExportFormat.PLAIN_TEXT -> stringResource(R.string.files_plain_description)
}

internal fun preferredShareFormat(value: String): ExportFormat = when (value) {
    "html" -> ExportFormat.HTML
    "plain_text" -> ExportFormat.PLAIN_TEXT
    else -> ExportFormat.MARKDOWN
}
