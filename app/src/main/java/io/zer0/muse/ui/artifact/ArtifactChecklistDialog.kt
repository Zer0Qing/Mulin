package io.zer0.muse.ui.artifact

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.artifact.ArtifactChecklist
import io.zer0.muse.data.artifact.ArtifactChecklistItem
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.artifact.ArtifactRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import java.util.Date
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun ReplyChecklistDraftDialog(
    initialItems: List<ArtifactChecklistItem>,
    onDismiss: () -> Unit,
    onSave: suspend (String, List<ArtifactChecklistItem>) -> Boolean,
) {
    val defaultName = stringResource(R.string.artifact_type_checklist)
    val scope = rememberCoroutineScope()
    var title by rememberSaveable { mutableStateOf(defaultName) }
    var editor by rememberSaveable { mutableStateOf(initialItems.joinToString("\n", transform = ArtifactChecklistItem::markdown)) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    val items = remember(editor) { ArtifactChecklist.editedItems(editor) }
    MuseDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = stringResource(R.string.artifact_checklist_save_reply),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text(
                    text = stringResource(R.string.artifact_checklist_save_location),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                MuseTextField(
                    value = title,
                    onValueChange = { title = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.common_name)) },
                    singleLine = true,
                    enabled = !saving,
                )
                MuseTextField(
                    value = editor,
                    onValueChange = { editor = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.artifact_checklist_items)) },
                    supportingText = { Text(stringResource(R.string.artifact_checklist_item_per_line)) },
                    minLines = 3,
                    maxLines = 8,
                    enabled = !saving,
                )
                ChecklistError(error)
            }
        },
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = !saving && title.isNotBlank() && items.isNotEmpty(),
        onConfirm = {
            if (!saving) {
                saving = true
                error = null
                scope.launch {
                    try {
                        resultOf { onSave(title.trim(), items) }.onSuccess { saved ->
                            if (!saved) error = R.string.artifact_checklist_source_changed
                        }.onError { _, cause ->
                            Logger.w("ArtifactChecklist", "Could not create checklist: " + cause?.javaClass?.simpleName)
                            error = R.string.artifact_checklist_save_error
                        }
                    } finally {
                        saving = false
                    }
                }
            }
        },
    )
}

@Composable
internal fun ArtifactChecklistDialog(
    artifact: ArtifactEntity,
    onDismiss: () -> Unit,
    onCopy: (String) -> Unit,
    onOpenSource: (() -> Unit)?,
    onUseDraft: (suspend (String) -> Boolean)?,
    @StringRes useDraftLabel: Int,
    repository: ArtifactRepository = koinInject(),
) {
    val scope = rememberCoroutineScope()
    val flow = remember(repository, artifact.id) { repository.observeById(artifact.id) }
    val latestArtifact by flow.collectAsStateWithLifecycle(initialValue = artifact)
    val current = latestArtifact
    val checklist = remember(current?.content) { current?.content?.let { ArtifactChecklist.decode(it) } }
    if (current == null || checklist == null) {
        MuseDialog(
            onDismissRequest = onDismiss,
            title = artifact.title,
            content = { Text(stringResource(R.string.artifact_checklist_unavailable)) },
            dismissText = stringResource(R.string.common_close),
        )
        return
    }

    var historicalIndex by remember(artifact.id) { mutableStateOf<Int?>(null) }
    var editingBase by remember(artifact.id) { mutableStateOf<ArtifactEntity?>(null) }
    var editor by remember(artifact.id) { mutableStateOf("") }
    var showChanges by remember(artifact.id) { mutableStateOf(false) }
    var saving by remember(artifact.id) { mutableStateOf(false) }
    var error by remember(artifact.id) { mutableStateOf<Int?>(null) }
    val openSource by rememberUpdatedState(onOpenSource)
    val useDraft by rememberUpdatedState(onUseDraft)
    var checkingSource by remember { mutableStateOf(false) }
    var sourceUnavailable by remember { mutableStateOf(false) }
    var usingDraft by remember { mutableStateOf(false) }
    var draftInsertFailed by remember { mutableStateOf(false) }
    val busy = saving || checkingSource || usingDraft
    val lastIndex = checklist.versions.lastIndex
    val index = historicalIndex?.coerceIn(0, lastIndex) ?: lastIndex
    val version = checklist.versions[index]
    val base = editingBase

    fun saveVersion(expected: ArtifactEntity, items: List<ArtifactChecklistItem>) {
        if (saving || items.isEmpty()) return
        saving = true
        error = null
        scope.launch {
            try {
                resultOf { repository.saveChecklistVersion(expected, items) }.onSuccess { saved ->
                    if (saved) {
                        editingBase = null
                    } else {
                        error = R.string.artifact_checklist_conflict
                    }
                }.onError { _, cause ->
                    Logger.w("ArtifactChecklist", "Could not save checklist: " + cause?.javaClass?.simpleName)
                    error = R.string.artifact_checklist_save_error
                }
            } finally {
                saving = false
            }
        }
    }

    if (base != null) {
        val items = remember(editor) { ArtifactChecklist.editedItems(editor) }
        val conflict = current.content != base.content || error == R.string.artifact_checklist_conflict
        MuseDialog(
            onDismissRequest = {
                if (!saving) {
                    editingBase = null
                    error = null
                }
            },
            title = stringResource(R.string.artifact_checklist_edit),
            content = {
                MuseTextField(
                    value = editor,
                    onValueChange = { editor = it },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !saving,
                    label = { Text(stringResource(R.string.artifact_checklist_items)) },
                    supportingText = { Text(stringResource(R.string.artifact_checklist_item_per_line)) },
                    minLines = 3,
                    maxLines = 12,
                )
                ChecklistError(if (conflict) R.string.artifact_checklist_conflict else error)
                if (conflict && editor.isNotBlank()) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.artifact_checklist_copy_edit),
                        onClick = { onCopy(editor) },
                        variant = IosCapsuleButtonVariant.Text,
                    )
                }
            },
            dismissText = stringResource(if (conflict) R.string.artifact_checklist_view_latest else R.string.common_cancel),
            confirmText = stringResource(R.string.artifact_checklist_save_version),
            confirmEnabled = !saving && !conflict && items.isNotEmpty(),
            onConfirm = { saveVersion(base, items) },
        )
        return
    }

    MuseDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = current.title,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text(
                    text = stringResource(
                        R.string.artifact_checklist_version,
                        index + 1,
                        MuseDateFormats.dateTimeShort().format(Date(version.savedAt)),
                    ),
                    style = MaterialTheme.typography.labelMedium,
                )
                Text(
                    text = stringResource(
                        R.string.artifact_checklist_progress,
                        version.items.count { it.checked },
                        version.items.size,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                for ((itemIndex, item) in version.items.withIndex()) {
                    val canToggle = index == lastIndex && !busy
                    Row(
                        modifier = Modifier.fillMaxWidth().toggleable(
                            value = item.checked,
                            enabled = canToggle,
                            role = Role.Checkbox,
                            onValueChange = { checked ->
                                val items = version.items.toMutableList()
                                items[itemIndex] = item.copy(checked = checked)
                                saveVersion(current, items)
                            },
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(MuseIconSizes.touchTarget), contentAlignment = Alignment.Center) {
                            MuseCheckbox(checked = item.checked, onCheckedChange = null, enabled = canToggle)
                        }
                        Text(item.text, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (lastIndex > 0) {
                    Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                        if (index > 0) {
                            MuseCapsuleButton(
                                text = stringResource(R.string.artifact_checklist_previous),
                                onClick = {
                                    historicalIndex = index - 1
                                    showChanges = false
                                },
                                variant = IosCapsuleButtonVariant.Text,
                                fillWidth = false,
                            )
                        }
                        if (index < lastIndex) {
                            MuseCapsuleButton(
                                text = stringResource(R.string.artifact_checklist_next),
                                onClick = {
                                    historicalIndex = (index + 1).takeIf { it < lastIndex }
                                    showChanges = false
                                },
                                variant = IosCapsuleButtonVariant.Text,
                                fillWidth = false,
                            )
                        }
                    }
                }
                if (index > 0) {
                    MuseCapsuleButton(
                        text = stringResource(
                            if (showChanges) R.string.artifact_checklist_hide_changes else R.string.artifact_checklist_compare,
                        ),
                        onClick = { showChanges = !showChanges },
                        variant = IosCapsuleButtonVariant.Text,
                    )
                    if (showChanges) {
                        val changes = version.changesFrom(checklist.versions[index - 1])
                        ChecklistChangeSection(R.string.artifact_checklist_added, changes.added)
                        ChecklistChangeSection(R.string.artifact_checklist_removed, changes.removed)
                        ChecklistChangeSection(R.string.artifact_checklist_completed, changes.completed)
                        ChecklistChangeSection(R.string.artifact_checklist_reopened, changes.reopened)
                        if (!changes.hasItemChanges) Text(stringResource(R.string.artifact_checklist_no_item_changes))
                    }
                }
                ChecklistError(error)
                MuseCapsuleButton(
                    text = stringResource(R.string.common_copy),
                    onClick = { onCopy(version.markdown()) },
                    variant = IosCapsuleButtonVariant.Text,
                )
                if (onOpenSource != null) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.artifact_checklist_source),
                        enabled = !busy,
                        onClick = {
                            if (!checkingSource) {
                                checkingSource = true
                                scope.launch {
                                    try {
                                        resultOf { repository.hasLiveSource(artifact.sessionId, artifact.messageId) }
                                            .onSuccess { available ->
                                                sourceUnavailable = !available
                                                if (available) openSource?.invoke()
                                            }.onError { _, cause ->
                                                Logger.w("ArtifactChecklist", "Could not check source: " + cause?.javaClass?.simpleName)
                                                sourceUnavailable = true
                                            }
                                    } finally {
                                        checkingSource = false
                                    }
                                }
                            }
                        },
                        variant = IosCapsuleButtonVariant.Text,
                    )
                    if (sourceUnavailable) ChecklistError(R.string.artifact_checklist_source_unavailable)
                }
                if (onUseDraft != null) {
                    MuseCapsuleButton(
                        text = stringResource(useDraftLabel),
                        enabled = !busy,
                        loading = usingDraft,
                        onClick = {
                            if (!usingDraft) {
                                usingDraft = true
                                draftInsertFailed = false
                                val draft = version.markdown()
                                scope.launch {
                                    try {
                                        resultOf { useDraft?.invoke(draft) == true }.onSuccess { inserted ->
                                            if (inserted) onDismiss() else draftInsertFailed = true
                                        }.onError { _, cause ->
                                            Logger.w("ArtifactChecklist", "Could not insert checklist draft", cause)
                                            draftInsertFailed = true
                                        }
                                    } finally {
                                        usingDraft = false
                                    }
                                }
                            }
                        },
                        variant = IosCapsuleButtonVariant.Text,
                    )
                    if (draftInsertFailed) ChecklistError(R.string.artifact_checklist_draft_failed)
                }
            }
        },
        dismissText = stringResource(R.string.common_close).takeUnless { busy },
        confirmText = stringResource(R.string.artifact_checklist_edit),
        confirmEnabled = index == lastIndex && !busy,
        onConfirm = {
            editor = version.markdown()
            editingBase = current
            error = null
        },
    )
}

@Composable
private fun ChecklistChangeSection(label: Int, items: List<ArtifactChecklistItem>) {
    if (items.isEmpty()) return
    Text(stringResource(label), style = MaterialTheme.typography.labelMedium)
    Text(items.joinToString("\n", transform = ArtifactChecklistItem::text))
}

@Composable
private fun ChecklistError(message: Int?) {
    if (message != null) {
        Text(
            text = stringResource(message),
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}
