package io.zer0.muse.ui.quicknotes

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.quicknote.QuickNoteDao
import io.zer0.muse.data.quicknote.QuickNoteEntity
import io.zer0.muse.data.quicknote.Ui107NoteTaskSource
import io.zer0.muse.data.schedule.ScheduledTaskDao
import io.zer0.muse.data.schedule.ScheduledTaskEntity
import io.zer0.muse.data.schedule.ScheduledTaskExecutionDao
import io.zer0.muse.data.schedule.explicitScheduledAssistantId
import io.zer0.muse.schedule.Ui107ScheduleCreation
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseSelectionGroup
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.navigation.LocalUi107Navigation
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun Ui107QuickNoteActions(
    note: QuickNoteEntity,
    viewModel: QuickNotesViewModel,
    tags: List<String>,
    onOpenTask: ((String) -> Unit)?,
) {
    var tagTarget by remember(note.id) { mutableStateOf<QuickNoteEntity?>(null) }
    var taskTarget by remember(note.id) { mutableStateOf<QuickNoteEntity?>(null) }
    val canCreateTask = onOpenTask != null && Ui107NoteTaskSource.isShareable(note)
    CardGroup {
        navigationItem(
            key = "edit_tags",
            title = stringResource(R.string.ui107_notes_edit_tags),
            icon = MuseIcons.edit,
            onClick = { tagTarget = note },
        )
        if (canCreateTask) {
            navigationItem(
                key = "create_task",
                title = stringResource(R.string.ui107_notes_create_task),
                icon = MuseIcons.clock,
                onClick = { taskTarget = note },
            )
        }
    }
    if (onOpenTask != null) {
        Ui107QuickNoteTaskLinks(note, onOpenTask)
    }
    tagTarget?.let { target ->
        Ui107NoteTagsDialog(
            original = target,
            known = tags,
            onDismiss = { tagTarget = null },
            onSave = { selected, complete ->
                viewModel.edit(target, target.title, target.content, selected, target.contentType, complete)
            },
        )
    }
    taskTarget?.let { target ->
        Ui107NoteTaskDialog(target) { taskTarget = null }
    }
}

@Composable
private fun Ui107QuickNoteTaskLinks(note: QuickNoteEntity, open: (String) -> Unit) {
    val dao: ScheduledTaskDao = koinInject()
    val taskFlow = remember(dao, note.id, note.createdAt) {
        dao.observeAll().map { tasks ->
            tasks.filter { task ->
                if (task.actionType != Ui107NoteTaskSource.ACTION_TYPE) return@filter false
                val reference = Ui107NoteTaskSource.decode(task.actionConfigJson) ?: return@filter false
                reference.noteId == note.id && reference.createdAt == note.createdAt
            }.sortedByDescending { it.createdAt }
        }
    }
    val tasks by taskFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val assistants: AssistantRepository = koinInject()
    val available by assistants.observeAll.collectAsStateWithLifecycle(initialValue = emptyList())
    val openExecution = LocalUi107Navigation.current?.openScheduledTask
    if (tasks.isEmpty()) return
    CardGroup {
        tasks.forEach { task ->
            val assistant = available.firstOrNull { explicitScheduledAssistantId(it.id) == task.assistantId }
            navigationItem(
                key = "task_${task.id}",
                title = stringResource(R.string.ui107_notes_open_task),
                subtitle = listOfNotNull(assistant?.name, formatReminderAt(task.createdAt)).joinToString(" · "), // essential: 关联助手与创建时间
                icon = MuseIcons.clock,
                onClick = { open(task.id) },
            )
            if (openExecution != null) {
                content(key = "receipt_${task.id}", hasLeading = true) {
                    Ui107NoteTaskReceipt(task.id, openExecution)
                }
            }
        }
    }
}

@Composable
private fun Ui107NoteTaskReceipt(taskId: String, open: (String, String?) -> Unit) {
    val executions: ScheduledTaskExecutionDao = koinInject()
    val flow = remember(executions, taskId) { executions.observeByTaskId(taskId, limit = 1) }
    val receipt by flow.collectAsStateWithLifecycle(initialValue = emptyList())
    receipt.firstOrNull()?.let { latest ->
        io.zer0.muse.ui.common.surface.MuseListItem(
            headlineContent = {
                Text(
                    stringResource(R.string.ui107_notes_open_receipt),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            supportingContent = { // essential: 最近执行时间
                Text(
                    formatReminderAt(latest.executedAt),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailingContent = {
                Icon(
                    MuseIcons.chevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                )
            },
            onClick = { open(taskId, latest.id) },
        )
    }
}

@Composable
private fun Ui107NoteTagsDialog(
    original: QuickNoteEntity,
    known: List<String>,
    onDismiss: () -> Unit,
    onSave: (List<String>, (Boolean) -> Unit) -> Unit,
) {
    var selected by remember { mutableStateOf(original.tags) }
    var tag by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    val options = (selected + original.tags + known).distinctBy { it.lowercase() }.sortedBy { it.lowercase() }
    val newTag = tag.trim().trimStart('#').trim()
    val canAdd = newTag.isNotEmpty() && newTag.none { it == ',' || it == '\r' || it == '\n' } &&
        selected.none { it.equals(newTag, ignoreCase = true) }
    MuseDialog(
        title = stringResource(R.string.ui107_notes_edit_tags),
        onDismissRequest = { if (!saving) onDismiss() },
        onDismiss = { if (!saving) onDismiss() },
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = !saving && (selected != original.tags || canAdd),
        onConfirm = {
            if (!saving) {
                saving = true
                onSave(if (canAdd) selected + newTag else selected) { success ->
                    saving = false
                    if (success) onDismiss()
                }
            }
        },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                MuseTextField(
                    value = tag,
                    onValueChange = { tag = it },
                    label = { Text(stringResource(R.string.ui107_notes_new_tag)) },
                    singleLine = true,
                    enabled = !saving,
                    modifier = Modifier.fillMaxWidth(),
                )
                options.forEach { option ->
                    val checked = selected.any { it.equals(option, ignoreCase = true) }
                    Ui107NoteOption(option, checked, !saving) {
                        selected = if (it) selected + option else selected.filterNot { label -> label.equals(option, true) }
                    }
                }
            }
        },
    )
}

@Composable
private fun Ui107NoteTaskDialog(note: QuickNoteEntity, onDismiss: () -> Unit) {
    val notes: QuickNoteDao = koinInject()
    val schedules: ScheduledTaskDao = koinInject()
    val assistants: AssistantRepository = koinInject()
    val available by assistants.observeAll.collectAsStateWithLifecycle(initialValue = emptyList())
    var assistantId by remember { mutableStateOf<String?>(null) }
    val pending = remember(note.content, note.contentType) { Ui107NoteTaskSource.checklist(note.content, note.contentType) }
    var selected by remember { mutableStateOf(pending.filterNot { it.checked }.map { it.line }.toSet()) }
    var submitting by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val generation = remember { ProcessWriteGate.generation }
    val recipient = available.firstOrNull { it.enabled && it.id == assistantId }
    MuseDialog(
        title = stringResource(R.string.ui107_notes_create_task),
        onDismissRequest = { if (!submitting) onDismiss() },
        confirmText = stringResource(R.string.ui107_notes_confirm_task),
        confirmEnabled = !submitting && recipient != null && (pending.isEmpty() || selected.isNotEmpty()),
        onConfirm = confirm@{
            val target = recipient ?: return@confirm
            if (submitting) return@confirm
            submitting = true
            failed = false
            scope.launch {
                val result = resultOf {
                    val source = Ui107NoteTaskSource.reference(note, selected, target.createdAt) ?: return@resultOf false
                    val config = Ui107NoteTaskSource.encode(source)
                    val now = System.currentTimeMillis()
                    val task = ScheduledTaskEntity(
                        id = Ui107NoteTaskSource.taskId(config, target.id),
                        name = context.getString(R.string.ui107_notes_task_name),
                        assistantId = explicitScheduledAssistantId(target.id),
                        interval = "once",
                        nextRunAt = now,
                        createdAt = now,
                        updatedAt = now,
                        actionType = Ui107NoteTaskSource.ACTION_TYPE,
                        actionConfigJson = config,
                        maxRetries = 0,
                    )
                    if (assistants.getById(target.id)?.takeIf { it.enabled }?.createdAt != target.createdAt ||
                        Ui107NoteTaskSource.resolve(config, notes) == null ||
                        ProcessWriteGate.restoring || ProcessWriteGate.generation != generation
                    ) {
                        return@resultOf false
                    }
                    Ui107ScheduleCreation.save(schedules, task) ||
                        schedules.getById(task.id)?.let {
                            it.actionType == task.actionType && it.actionConfigJson == config &&
                                it.assistantId == task.assistantId
                        } == true
                }.onError { _, error ->
                    Logger.w("QuickNoteTask", "Could not queue the selected note", error)
                }
                submitting = false
                if (result.getOrNull() == true) {
                    MuseToast.show(context.getString(R.string.ui107_notes_task_created))
                    onDismiss()
                } else {
                    failed = true
                }
            }
        },
        content = {
            val colors = MaterialTheme.colorScheme
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text(stringResource(R.string.ui107_notes_pick_assistant), style = MaterialTheme.typography.titleSmall)
                val enabled = available.filter { it.enabled }
                if (enabled.isEmpty()) {
                    Text(
                        stringResource(R.string.ui107_notes_no_assistant),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                } else {
                    MuseSelectionGroup {
                        enabled.forEach { assistant ->
                            MuseChoiceRow(
                                title = assistant.name,
                                selected = assistantId == assistant.id,
                                enabled = !submitting,
                                onClick = { assistantId = assistant.id },
                            )
                        }
                    }
                }
                Text(stringResource(R.string.ui107_notes_task_content), style = MaterialTheme.typography.titleSmall)
                MuseSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MuseShapes.medium,
                    color = colors.surfaceContainerLow,
                    border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        if (note.title.isNotBlank()) {
                            Text(
                                note.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (pending.isEmpty() && note.content.isNotBlank()) {
                            Text(
                                note.content,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        pending.forEach { item ->
                            Ui107NoteOption(item.label, item.line in selected, !submitting) {
                                selected = if (it) selected + item.line else selected - item.line
                            }
                        }
                    }
                }
                Text(
                    stringResource(R.string.ui107_notes_task_consent),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                if (failed) {
                    Text(
                        stringResource(R.string.ui107_notes_task_failed),
                        color = colors.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
    )
}

@Composable
private fun Ui107NoteOption(label: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MuseIconSizes.touchTarget)
            .clip(MuseShapes.medium)
            .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = change)
            .padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        MuseCheckbox(checked, onCheckedChange = null, enabled = enabled)
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
    }
}
