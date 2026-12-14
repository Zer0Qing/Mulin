package io.zer0.muse.ui.settings

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.backup.BackupExportEstimate
import io.zer0.muse.backup.BackupService
import io.zer0.muse.backup.SelectiveBackupCategory
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.edgeGlowIndication

internal class BackupExportRequest(val categories: Set<SelectiveBackupCategory>, val password: String)

@Composable
internal fun BackupExportScopeDialog(
    service: BackupService,
    includeSecrets: Boolean,
    localFile: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (BackupExportRequest) -> Unit,
) {
    val context = LocalContext.current
    var categories by remember { mutableStateOf(emptySet<SelectiveBackupCategory>()) }
    var password by remember { mutableStateOf("") }
    var review by remember { mutableStateOf(false) }
    var estimate by remember(categories) { mutableStateOf<BackupExportEstimate?>(null) }
    var failed by remember(categories) { mutableStateOf(false) }
    LaunchedEffect(categories) {
        resultOf { service.estimateBackup(categories) }
            .onSuccess { estimate = it }
            .onError { _, cause ->
                Logger.w("BackupScopeDialog", "Backup estimate failed: ${cause?.javaClass?.simpleName}")
                failed = true
            }
    }
    val actual = estimate
    val partial = categories.isNotEmpty()
    val dismiss = { if (review) review = false else onDismiss() }
    MuseDialog(
        onDismissRequest = dismiss,
        title = stringResource(if (review) R.string.ui107_backup_review_export else R.string.ui106_safety_backup_scope),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                if (review) {
                    if (partial) categories.forEach { Text(stringResource(it.titleRes())) }
                    else Text(stringResource(R.string.ui107_backup_complete))
                    if (localFile && includeSecrets) {
                        MuseTextField(
                            value = password,
                            onValueChange = { password = it },
                            label = { Text(stringResource(R.string.ui107_backup_password)) },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                        )
                    } else if (localFile) {
                        Text(stringResource(R.string.settings_backup_plaintext_export_message))
                    } else if (partial) {
                        Text(stringResource(R.string.ui107_backup_cloud_archive))
                    }
                } else {
                    MuseChoiceRow(
                        title = stringResource(R.string.ui107_backup_complete),
                        supportingText = stringResource(R.string.ui106_safety_portable_scope),
                        selected = !partial,
                        onClick = { categories = emptySet() },
                    )
                    if (!includeSecrets) {
                        SelectiveBackupCategory.entries.forEach { type ->
                            BackupCategoryRow(type, type in categories, stringResource(type.detailRes())) {
                                categories = if (type in categories) categories - type else categories + type
                            }
                        }
                    }
                }
                Column(
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    when {
                        actual != null -> {
                            Text(stringResource(R.string.ui107_backup_estimate, Formatter.formatFileSize(context, actual.bytes)))
                            if (partial) {
                                if (SelectiveBackupCategory.CHATS in categories) {
                                    Text(stringResource(R.string.settings_backup_summary_sessions, actual.sessions, actual.messages))
                                }
                                if (SelectiveBackupCategory.NOTES in categories) {
                                    Text(stringResource(R.string.ui107_backup_notes_count, actual.notes))
                                }
                                if (actual.sessions == 0 && actual.notes == 0 && actual.scopedEntries == 0) Text(stringResource(R.string.ui107_backup_empty_scope))
                            }
                        }
                        failed -> Text(stringResource(R.string.ui107_backup_estimate_failed))
                        else -> Text(stringResource(R.string.ui107_backup_measuring))
                    }
                }
            }
        },
        confirmText = stringResource(when {
            !review -> R.string.ui107_backup_review_export
            localFile -> R.string.settings_backup_export
            else -> R.string.cloud_backup_backup_now
        }),
        confirmEnabled = (!partial || actual?.let { it.sessions > 0 || it.notes > 0 || it.scopedEntries > 0 } == true) &&
            (!review || !localFile || !includeSecrets || password.length >= 8),
        onConfirm = {
            if (review) onConfirm(BackupExportRequest(categories, password))
            else review = true
        },
        dismissText = stringResource(if (review) R.string.ui106_safety_back_to_scope else R.string.common_cancel),
        onDismiss = dismiss,
    )
}

@Composable
internal fun BackupCategoryRow(type: SelectiveBackupCategory, checked: Boolean, detail: String, onClick: () -> Unit) {
    val shape = MuseShapes.small
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    val indication = edgeGlowIndication()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MusePaddings.touchTarget)
            .clip(shape)
            .background(if (checked) colors.surfaceContainer else Color.Transparent)
            .then(if (focused) Modifier.border(MuseBorderWidth.hairline, colors.onSurface, shape) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .toggleable(checked, interactionSource = null, indication = indication, role = Role.Checkbox) { onClick() }
            .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
            Text(stringResource(type.titleRes()), style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        MuseCheckbox(checked, onCheckedChange = null)
    }
}

internal fun SelectiveBackupCategory.titleRes(): Int = when (this) {
    SelectiveBackupCategory.CHATS -> R.string.ui107_backup_scoped_chats
    SelectiveBackupCategory.NOTES -> R.string.ui107_backup_note_text
    SelectiveBackupCategory.LIBRARIES -> R.string.ui107_backup_scoped_libraries
    SelectiveBackupCategory.ASSISTANTS -> R.string.ui107_backup_scoped_assistants
    SelectiveBackupCategory.MEMORY -> R.string.ui107_backup_scoped_memory
    SelectiveBackupCategory.PREFERENCES -> R.string.ui107_backup_scoped_preferences
}

internal fun SelectiveBackupCategory.detailRes(): Int = when (this) {
    SelectiveBackupCategory.CHATS -> R.string.ui107_backup_scoped_chat_detail
    SelectiveBackupCategory.NOTES -> R.string.ui107_backup_note_detail
    SelectiveBackupCategory.LIBRARIES -> R.string.ui107_backup_scoped_library_detail
    SelectiveBackupCategory.ASSISTANTS -> R.string.ui107_backup_scoped_assistant_detail
    SelectiveBackupCategory.MEMORY -> R.string.ui107_backup_scoped_memory_detail
    SelectiveBackupCategory.PREFERENCES -> R.string.ui107_backup_scoped_preferences_detail
}
