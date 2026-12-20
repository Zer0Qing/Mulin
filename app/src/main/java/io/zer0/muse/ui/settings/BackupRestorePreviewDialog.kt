package io.zer0.muse.ui.settings

import android.net.Uri
import android.system.ErrnoException
import android.system.OsConstants
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.backup.AutoBackupRestorePreview
import io.zer0.muse.backup.BackupCategoryDifference
import io.zer0.muse.backup.BackupRestoreChoice
import io.zer0.muse.backup.SelectiveBackupCategory
import io.zer0.muse.backup.SelectiveRestore
import io.zer0.muse.backup.canApply
import io.zer0.muse.backup.BackupImportMode
import io.zer0.muse.backup.BackupPasswordRequired
import io.zer0.muse.backup.BackupService
import io.zer0.muse.backup.PortableBackupPreview
import io.zer0.muse.backup.PreparedBackupImport
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import java.text.DateFormat
import java.util.Date
import javax.crypto.BadPaddingException
import kotlinx.coroutines.launch
import io.zer0.muse.data.primaryLocale

@Composable
internal fun BackupRestorePreviewDialog(
    uri: Uri,
    backupService: BackupService,
    onDismiss: () -> Unit,
    onRestore: (PreparedBackupImport, BackupRestoreChoice) -> Unit,
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var password by remember(uri) { mutableStateOf("") }
    var prepared by remember(uri) { mutableStateOf<PreparedBackupImport?>(null) }
    var checking by remember(uri) { mutableStateOf(false) }
    var errorRes by remember(uri) { mutableStateOf<Int?>(null) }
    DisposableEffect(uri) { onDispose { prepared?.close() } }
    val ready = prepared
    if (ready != null) {
        PreparedRestoreDialog(ready, backupService, allowCopyMerge = true, onDismiss) { choice ->
            prepared = null
            onRestore(ready, choice)
        }
        return
    }
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.settings_backup_import),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                MuseTextField(
                    value = password,
                    onValueChange = { password = it; errorRes = null },
                    enabled = !checking,
                    label = { Text(stringResource(R.string.settings_backup_import_password_hint)) },
                    visualTransformation = PasswordVisualTransformation(),
                )
                if (checking) Text(stringResource(R.string.settings_backup_preview_reading))
                errorRes?.let {
                    Text(
                        stringResource(it),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmText = stringResource(R.string.settings_backup_preview_check),
        confirmEnabled = !checking,
        onConfirm = {
            val supplied = password.takeIf { it.isNotEmpty() }
            focus.clearFocus()
            checking = true
            errorRes = null
            scope.launch {
                try {
                    resultOf { backupService.prepareImport(context, uri, supplied) }
                        .onSuccess { prepared = it; password = "" }
                        .onError { _, error -> errorRes = previewError(error) }
                } finally {
                    checking = false
                }
            }
        },
    )
}

@Composable
internal fun CloudRestorePreviewDialog(
    target: io.zer0.muse.backup.CloudBackupConfig,
    fileName: String?,
    backupService: BackupService,
    onDismiss: () -> Unit,
    onRestore: (PreparedBackupImport, BackupRestoreChoice) -> Unit,
) {
    CloudBackupImportPreview(
        request = fileName,
        latest = fileName == null,
        backupService = backupService,
        prepare = { backupService.prepareCloudImport(fileName, target) },
        onDismiss = onDismiss,
        onRestore = onRestore,
    )
}

@Composable
internal fun CloudBackupImportPreview(
    request: String?,
    latest: Boolean,
    backupService: BackupService,
    prepare: suspend () -> PreparedBackupImport,
    onDismiss: () -> Unit,
    onRestore: (PreparedBackupImport, BackupRestoreChoice) -> Unit,
) {
    var prepared by remember(request) { mutableStateOf<PreparedBackupImport?>(null) }
    var attempt by remember(request) { mutableStateOf(0) }
    var failed by remember(request) { mutableStateOf(false) }
    DisposableEffect(request) { onDispose { prepared?.close() } }
    LaunchedEffect(request, attempt) {
        resultOf { prepare() }
            .onSuccess { prepared = it }
            .onError { _, error ->
                Logger.w("BackupRestorePreview", "Cloud backup preview failed", error)
                failed = true
            }
    }
    val ready = prepared
    if (ready != null) {
        PreparedRestoreDialog(ready, backupService, allowCopyMerge = false, onDismiss) { choice ->
            prepared = null
            onRestore(ready, choice)
        }
        return
    }
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(if (latest) R.string.cloud_backup_restore_latest else R.string.cloud_backup_restore_this),
        content = {
            Text(
                stringResource(if (failed) R.string.cloud_backup_restore_failed_desc else R.string.settings_backup_preview_reading),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        },
        confirmText = stringResource(R.string.common_retry),
        confirmEnabled = failed,
        onConfirm = { failed = false; attempt++ },
    )
}

@Composable
internal fun PreparedRestoreDialog(
    prepared: PreparedBackupImport,
    backupService: BackupService,
    allowCopyMerge: Boolean,
    onDismiss: () -> Unit,
    onRestore: (BackupRestoreChoice) -> Unit,
) {
    val preview = prepared.preview
    val context = LocalContext.current
    var mode by remember(prepared) { mutableStateOf(BackupImportMode.OVERWRITE.takeIf { preview.isLegacy }) }
    var selected by remember(prepared) { mutableStateOf(emptySet<SelectiveBackupCategory>()) }
    var keepBoth by remember(prepared) { mutableStateOf(false) }
    var useBackup by remember(prepared) { mutableStateOf(false) }
    var review by remember(prepared) { mutableStateOf<BackupRestoreChoice?>(null) }
    var differences by remember(prepared) { mutableStateOf<Map<SelectiveBackupCategory, BackupCategoryDifference>?>(null) }
    var failed by remember(prepared) { mutableStateOf(false) }
    LaunchedEffect(prepared) {
        if (!preview.isLegacy) {
            resultOf { backupService.inspectSelectiveRestore(prepared) }
                .onSuccess { differences = it }
                .onError { _, error ->
                    Logger.w("BackupRestorePreview", "Could not compute scoped backup differences: ${error?.javaClass?.simpleName}")
                    failed = true
                }
        }
    }
    val verdict = review
    val chosenMode = mode
    val selectedDifferences = differences.orEmpty().filterKeys { it in selected }
    val canCopy = selectedDifferences.values.any { it.copyable > 0 }
    val canReplace = selectedDifferences.values.any { it.replaceable > 0 }
    val confirmEnabled = chosenMode != null ||
        selectedDifferences.values.any { it.canApply(keepBoth, useBackup) }
    val close = { if (review != null) review = null else onDismiss() }
    MuseDialog(
        onDismissRequest = close,
        title = stringResource(if (verdict != null) R.string.ui106_safety_review_restore else R.string.ui106_safety_restore_scope),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                preview.archiveBytes?.let {
                    Text(stringResource(R.string.ui107_backup_archive_size, android.text.format.Formatter.formatFileSize(context, it)))
                }
                if (verdict == null) {
                    BackupPreviewContents(preview)
                    when {
                        preview.settingsOnly -> Text(stringResource(R.string.settings_backup_restore_settings_notice))
                        preview.isLegacy -> Text(stringResource(R.string.settings_backup_preview_legacy))
                    }
                    if (!preview.selectiveOnly && !preview.isLegacy) {
                        Column(
                            Modifier.selectableGroup(),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        ) {
                            BackupModeChoice(R.string.settings_backup_import_mode_overwrite, mode == BackupImportMode.OVERWRITE) {
                                mode = BackupImportMode.OVERWRITE
                                selected = emptySet()
                            }
                            if (allowCopyMerge) {
                                BackupModeChoice(R.string.settings_backup_import_mode_merge, mode == BackupImportMode.MERGE) {
                                    mode = BackupImportMode.MERGE
                                    selected = emptySet()
                                }
                            }
                        }
                    }
                    if (!preview.isLegacy) {
                        if (failed) Text(stringResource(R.string.ui107_backup_diff_failed))
                        else if (differences == null) Text(stringResource(R.string.settings_backup_preview_reading))
                        else if (differences.orEmpty().isEmpty()) Text(stringResource(R.string.ui107_backup_empty_scope))
                        differences.orEmpty().forEach { (type, difference) ->
                            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
                                BackupCategoryRow(type, type in selected, stringResource(type.detailRes())) {
                                    mode = null
                                    selected = when {
                                        type in selected -> selected - type
                                        type.standalone || selected.any { it.standalone } -> setOf(type)
                                        else -> selected + type
                                    }
                                    keepBoth = false
                                    useBackup = false
                                }
                                Column(
                                    modifier = Modifier.padding(horizontal = MuseSpacing.md),
                                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
                                ) {
                                    BackupDifferenceText(type, difference, type in selected && keepBoth, type in selected && useBackup)
                                }
                            }
                        }
                        if (selectedDifferences.isNotEmpty()) {
                            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                                BackupModeChoice(R.string.ui107_backup_keep_local, !keepBoth && !useBackup) {
                                    keepBoth = false
                                    useBackup = false
                                }
                                if (canCopy) BackupModeChoice(R.string.ui107_backup_keep_both, keepBoth) {
                                    keepBoth = true
                                    useBackup = false
                                }
                                if (canReplace) BackupModeChoice(R.string.ui107_backup_use_backup_version, useBackup) {
                                    keepBoth = false
                                    useBackup = true
                                }
                            }
                        }
                    }
                } else if (verdict.selective != null) {
                    verdict.selective.categories.forEach { (type, difference) ->
                        Text(stringResource(type.titleRes()), style = MaterialTheme.typography.titleSmall)
                        BackupDifferenceText(type, difference, verdict.selective.keepBoth, verdict.selective.useBackup)
                    }
                    Text(stringResource(when {
                        verdict.selective.useBackup -> R.string.ui107_backup_replace_notice
                        verdict.selective.keepBoth -> R.string.ui107_backup_copy_conflicts
                        else -> R.string.ui107_backup_keep_conflicts
                    }))
                } else {
                    BackupPreviewContents(preview)
                    when {
                        preview.settingsOnly -> Text(stringResource(R.string.settings_backup_restore_settings_notice))
                        verdict.mode == BackupImportMode.MERGE -> Text(stringResource(R.string.settings_backup_merge_confirm))
                        else -> BackupOverwriteNotice(preview)
                    }
                }
            }
        },
        confirmText = stringResource(when {
            verdict == null -> R.string.ui106_safety_review_restore
            verdict.selective != null -> R.string.ui107_backup_restore_selected
            preview.settingsOnly -> R.string.settings_backup_restore_settings_action
            verdict.mode == BackupImportMode.MERGE -> R.string.settings_backup_merge_confirm_action
            else -> R.string.settings_backup_overwrite_confirm_action
        }),
        confirmEnabled = verdict != null || confirmEnabled,
        destructive = verdict?.selective?.useBackup == true || verdict?.mode == BackupImportMode.OVERWRITE && !preview.settingsOnly,
        onConfirm = {
            if (verdict != null) onRestore(verdict)
            else review = if (chosenMode != null) BackupRestoreChoice(chosenMode)
            else BackupRestoreChoice(BackupImportMode.MERGE, SelectiveRestore(selectedDifferences, keepBoth, useBackup))
        },
        dismissText = stringResource(if (verdict != null) R.string.ui106_safety_back_to_scope else R.string.common_cancel),
        onDismiss = close,
    )
}

@Composable
private fun BackupDifferenceText(
    type: SelectiveBackupCategory,
    difference: BackupCategoryDifference,
    keepBoth: Boolean,
    useBackup: Boolean,
) {
    val copies = if (keepBoth) difference.copyable else 0
    val replacements = if (useBackup) difference.replaceable else 0
    Text(
        stringResource(
            R.string.ui107_backup_scoped_difference,
            difference.incoming, difference.additions + copies, replacements, difference.conflicts - copies - replacements,
        ),
        style = MaterialTheme.typography.bodySmall,
    )
    if (type == SelectiveBackupCategory.CHATS) {
        val messages = difference.messages + if (keepBoth) difference.copyMessages else 0
        Text(stringResource(R.string.ui107_backup_messages_added, messages), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun BackupOverwriteNotice(preview: PortableBackupPreview) {
    Text(
        stringResource(R.string.settings_backup_overwrite_confirm),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
    )
    if (preview.hasSettings) {
        Text(
            stringResource(R.string.settings_backup_mcp_restore_notice),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun BackupPreviewContents(preview: PortableBackupPreview) {
    val counts = preview.counts
    preview.exportedAt?.takeIf { it > 0 }?.let { BackupPreviewDate(it) }
    if (preview.selectiveOnly) {
        if (counts.sessions > 0) {
            Text(stringResource(R.string.settings_backup_summary_sessions, counts.sessions, counts.messages))
        }
        if (counts.quickNotes > 0) Text(stringResource(R.string.ui107_backup_notes_count, counts.quickNotes))
    } else if (!preview.settingsOnly) {
        Text(
            stringResource(R.string.settings_backup_summary_sessions, counts.sessions, counts.messages),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            stringResource(
                R.string.settings_backup_summary_assets,
                counts.assistants,
                counts.knowledgeDocs,
                counts.scheduledTasks,
                counts.quickNotes,
                counts.groupChats,
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    if (preview.hasSettings) {
        Text(stringResource(R.string.settings_backup_preview_has_settings))
    }
    if (counts.quickTaskReceipts > 0 || counts.quickTaskTemplates > 0) {
        Text(stringResource(R.string.quick_task_backup_counts, counts.quickTaskReceipts, counts.quickTaskTemplates))
        Text(stringResource(R.string.quick_task_backup_reminders_review), style = MaterialTheme.typography.bodySmall)
    }
    if (counts.quickTaskMaterials > 0) {
        Text(stringResource(R.string.quick_task_inbox_backup_count, counts.quickTaskMaterials))
    }
    if (!preview.isLegacy) {
        Text(
            stringResource(R.string.settings_backup_preview_declared),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun AutoBackupPreviewContents(preview: AutoBackupRestorePreview, exportedAt: Long) {
    BackupPreviewDate(exportedAt)
    Text(stringResource(R.string.settings_backup_preview_snapshot_chats))
    if (preview.includesSummaries) Text(stringResource(R.string.settings_backup_preview_snapshot_summaries))
    if (preview.includesFacts) Text(stringResource(R.string.settings_backup_preview_snapshot_facts))
    if (preview.includesSettings) Text(stringResource(R.string.settings_backup_preview_has_settings))
    Text(stringResource(R.string.settings_backup_restore_auto_confirm))
}

@Composable
private fun BackupPreviewDate(time: Long) {
    val locale = LocalConfiguration.current.primaryLocale()
    val formatted = remember(time, locale) {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(time))
    }
    Text(stringResource(R.string.settings_backup_preview_date, formatted))
}

@Composable
private fun BackupModeChoice(@StringRes label: Int, selected: Boolean, onSelect: () -> Unit) {
    MuseChoiceRow(
        title = stringResource(label),
        selected = selected,
        onClick = onSelect,
        modifier = Modifier.fillMaxWidth(),
    )
}

@StringRes
private fun previewError(error: Throwable?): Int {
    val causes = generateSequence(error) { cause -> cause.cause?.takeUnless { it === cause } }.toList()
    return when {
        causes.any { it is BackupPasswordRequired || it is BadPaddingException } ->
            R.string.settings_backup_preview_password_error
        causes.any { it is ErrnoException && it.errno == OsConstants.ENOSPC } ->
            R.string.backup_import_error_space
        else -> R.string.backup_import_error_unreadable
    }
}
