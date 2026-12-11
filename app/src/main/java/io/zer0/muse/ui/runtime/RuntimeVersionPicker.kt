package io.zer0.muse.ui.runtime

import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.surface.MuseDivider
import androidx.compose.ui.unit.dp
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.runtime.RuntimeVersion
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.state.MuseIndeterminateProgressBar
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RuntimeVersionPicker(
    versions: List<RuntimeVersion>,
    currentRevision: String?,
    loading: Boolean,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    onInstallRemote: (RuntimeVersion) -> Unit,
    onInstallLocal: (RuntimeVersion) -> Unit,
    onInstallCustom: (RuntimeVersion) -> Unit,
) {
    val context = LocalContext.current
    var selectedRevision by remember(versions, currentRevision) { mutableStateOf(versions.firstOrNull()?.revision) }
    val selectedVersion = versions.firstOrNull { it.revision == selectedRevision }
    val canDownload = !loading && selectedVersion != null && selectedVersion.revision != currentRevision

    MuseSelectionSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.runtime_version_picker_title),
        footerContent = {
            MuseCapsuleButton(
                text = stringResource(R.string.runtime_card_install),
                onClick = { if (canDownload) onInstallRemote(selectedVersion) },
                enabled = canDownload,
            )
        },
    ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                    versions.forEach { version ->
                        val revision = if (version.revision == currentRevision) {
                            "${version.revision} · ${stringResource(R.string.runtime_version_current)}"
                        } else {
                            version.revision
                        }
                        val size = stringResource(
                            R.string.runtime_version_download_size,
                            Formatter.formatFileSize(context, version.archive.sizeBytes),
                        )
                        MuseChoiceRow(
                            title = version.label.ifBlank { version.revision },
                            supportingText = "$revision · $size",
                            selected = selectedRevision == version.revision,
                            enabled = !loading,
                            modifier = Modifier.fillMaxWidth(),
                        ) { selectedRevision = version.revision }
                    }
                }
                if (loading) {
                    Text(stringResource(R.string.runtime_versions_loading), style = MaterialTheme.typography.bodyMedium)
                    MuseIndeterminateProgressBar()
                } else if (versions.isEmpty()) {
                    Text(
                        text = stringResource(R.string.runtime_version_list_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    MuseCapsuleButton(
                        text = stringResource(R.string.common_retry),
                        onClick = onRetry,
                        variant = IosCapsuleButtonVariant.Secondary,
                        fillWidth = false,
                    )
                } else {
                    MuseDivider(startIndent = 0.dp, modifier = Modifier.padding(vertical = MuseSpacing.xs))
                    // 次要安装方式放在正文 FlowRow，避免把多个按钮塞进弹窗底部导致与取消按钮重叠。
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.runtime_action_local_install),
                            onClick = { selectedVersion?.let(onInstallLocal) },
                            enabled = selectedVersion != null,
                            variant = IosCapsuleButtonVariant.Secondary,
                            size = MuseButtonSize.Compact,
                            fillWidth = false,
                        )
                        MuseCapsuleButton(
                            text = stringResource(R.string.runtime_action_custom_url),
                            onClick = { selectedVersion?.let(onInstallCustom) },
                            enabled = selectedVersion != null,
                            variant = IosCapsuleButtonVariant.Secondary,
                            size = MuseButtonSize.Compact,
                            fillWidth = false,
                        )
                    }
                }
            }
    }
}

@Composable
fun RuntimeCustomUrlDialog(version: RuntimeVersion, onDismiss: () -> Unit, onInstall: (url: String, sha256: String?) -> Unit) {
    var url by remember(version.revision) { mutableStateOf("") }
    var sha256 by remember(version.revision) { mutableStateOf("") }

    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.runtime_custom_url_title, version.revision),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                MuseTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(stringResource(R.string.runtime_custom_url_address)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseTextField(
                    value = sha256,
                    onValueChange = { sha256 = it },
                    label = { Text(stringResource(R.string.runtime_custom_url_sha256)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (sha256.isBlank()) {
                    Text(
                        text = stringResource(R.string.runtime_custom_url_unverified_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmText = stringResource(R.string.runtime_card_install),
        onConfirm = { onInstall(url.trim(), sha256.trim().takeIf(String::isNotEmpty)) },
        confirmEnabled = url.isNotBlank(),
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = onDismiss,
    )
}
