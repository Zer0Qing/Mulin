package io.zer0.muse.quicktask

import android.Manifest
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.notification.ReminderNotificationAccess
import io.zer0.muse.tools.reminder.ReminderEntry
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.findActivity
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

@Composable
internal fun QuickTaskReceiptContent(
    receipt: QuickTaskReceipt,
    alarm: ReminderEntry?,
    reminderAccess: ReminderNotificationAccess,
    clock: Clock,
    busy: Boolean,
    onUpdate: (QuickTaskReceipt) -> Unit,
    onSaveList: suspend (List<String>, List<String>) -> Unit,
    onHandoff: (QuickTaskReceipt, Long, Long?) -> Unit,
    onOpenLocation: (String) -> Unit,
    onOpenReminderSettings: () -> Unit,
    onRemind: (QuickTaskReceipt, Long, Boolean) -> Unit,
    onCancelReminder: () -> Unit,
    onRetryReminder: (Long) -> Unit,
    onSaveRule: (Int?) -> Unit,
    onSaveTemplate: suspend (String, QuickTaskTemplateOptions) -> Unit,
    onShareResult: (String, String, String) -> Unit,
    onRemove: () -> Unit,
    onTryOwn: () -> Unit,
) {
    var showSource by rememberSaveable(receipt.id) { mutableStateOf(receipt.options.showSource) }
    var naming by rememberSaveable(receipt.id) { mutableStateOf(false) }
    var remove by rememberSaveable(receipt.id) { mutableStateOf(false) }
    var preview by remember(receipt.id, receipt.draft) { mutableStateOf(receipt.draft) }
    val confirmName = stringResource(receipt.action.titleResource)

    MuseSurface(shape = MuseShapes.extraLarge) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = confirmName,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Surface(
                    shape = MuseShapes.pill,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Text(
                        text = stringResource(statusResource(receipt.status)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xxs),
                    )
                }
            }
            if (receipt.sample) {
                Text(
                    text = stringResource(R.string.quick_task_sample_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                val lines = when (receipt.action) {
                    QuickTaskAction.CALENDAR -> listOf(
                        receipt.draft.title,
                        receipt.draft.whenText,
                        receipt.draft.endText,
                        receipt.draft.location,
                    )
                    QuickTaskAction.TODO, QuickTaskAction.CHECKLIST -> receipt.draft.items
                }
                lines.filter(String::isNotBlank).forEach { Text(it, style = MaterialTheme.typography.bodyLarge) }
                MuseCapsuleButton(
                    text = stringResource(R.string.quick_task_try_own_content),
                    onClick = onTryOwn,
                    enabled = !busy,
                )
                return@Column
            }
            when (receipt.action) {
                QuickTaskAction.CALENDAR -> CalendarReceipt(
                    receipt, alarm, reminderAccess, clock, busy, onUpdate, onHandoff, onOpenLocation, onOpenReminderSettings,
                    onRemind, onCancelReminder, onRetryReminder, onSaveRule,
                    onPreview = { preview = it },
                )
                QuickTaskAction.CHECKLIST, QuickTaskAction.TODO -> key(receipt.id) {
                    ChecklistReceipt(receipt, busy, onUpdate, onSaveList, onPreview = { preview = it })
                }
            }
        }
    }
    if (receipt.sample) return

    MuseSurface(shape = MuseShapes.extraLarge) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            val result = when (receipt.action) {
                QuickTaskAction.CALENDAR -> listOf(preview.title, preview.whenText, preview.endText, preview.location)
                    .filter(String::isNotBlank).joinToString("\n")
                QuickTaskAction.TODO, QuickTaskAction.CHECKLIST -> preview.items.mapIndexed { index, item ->
                    if (index in receipt.checkedItems) "[x] $item" else "[ ] $item"
                }.joinToString("\n")
            }
            val snippetNotice = stringResource(R.string.quick_task_share_excerpt)
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                TaskTextButton(
                    if (showSource) R.string.quick_task_hide_source else R.string.quick_task_view_source,
                ) { showSource = !showSource }
                TaskTextButton(R.string.quick_task_save_template, !busy) { naming = true }
                TaskTextButton(R.string.quick_task_share_result, !busy && result.isNotBlank()) {
                    onShareResult(confirmName, result, snippetNotice)
                }
                TaskTextButton(R.string.quick_task_remove_receipt, !busy) { remove = true }
            }
            if (showSource) {
                Text(
                    text = receipt.source,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (naming) {
        QuickTaskTemplateDialog(
            titleResource = R.string.quick_task_save_template,
            action = receipt.action,
            initialName = confirmName,
            initialOptions = receipt.options.copy(showSource = showSource),
            onDismiss = { naming = false },
            onSave = onSaveTemplate,
        )
    }
    if (remove) {
        MuseDialog(
            onDismissRequest = { remove = false },
            title = stringResource(R.string.quick_task_remove_receipt),
            content = { Text(stringResource(R.string.quick_task_remove_receipt_body)) },
            confirmText = stringResource(R.string.quick_task_remove),
            onConfirm = {
                onRemove()
                remove = false
            },
            destructive = true,
        )
    }
}

@Composable
private fun CalendarReceipt(
    receipt: QuickTaskReceipt,
    alarm: ReminderEntry?,
    reminderAccess: ReminderNotificationAccess,
    clock: Clock,
    busy: Boolean,
    onUpdate: (QuickTaskReceipt) -> Unit,
    onHandoff: (QuickTaskReceipt, Long, Long?) -> Unit,
    onOpenLocation: (String) -> Unit,
    onOpenReminderSettings: () -> Unit,
    onRemind: (QuickTaskReceipt, Long, Boolean) -> Unit,
    onCancelReminder: () -> Unit,
    onRetryReminder: (Long) -> Unit,
    onSaveRule: (Int?) -> Unit,
    onPreview: (QuickTaskDraft) -> Unit,
) {
    val context = LocalContext.current
    var title by rememberSaveable(receipt.id, receipt.draft.title) { mutableStateOf(receipt.draft.title) }
    var whenText by rememberSaveable(receipt.id, receipt.draft.whenText) { mutableStateOf(receipt.draft.whenText) }
    var endText by rememberSaveable(receipt.id, receipt.draft.endText) { mutableStateOf(receipt.draft.endText) }
    var location by rememberSaveable(receipt.id, receipt.draft.location) { mutableStateOf(receipt.draft.location) }
    var lead by rememberSaveable(receipt.id, receipt.reminderMinutes) { mutableIntStateOf(receipt.reminderMinutes) }
    var customize by rememberSaveable(receipt.id) { mutableStateOf(false) }
    var applyNext by rememberSaveable(receipt.id) { mutableStateOf(false) }
    val reminder = receipt.reminderState(alarm)
    val editable = receipt.status == QuickTaskStatus.REVIEW && reminder !is QuickTaskReminderState.Scheduled
    val draft = receipt.draft.copy(title = title, whenText = whenText, location = location, endText = endText)
    LaunchedEffect(draft) { onPreview(draft) }
    val begin = draft.start(clock)
    val end = draft.end(clock)
    val invalidStart = whenText.isNotBlank() && begin == null
    val endError = when {
        endText.isBlank() -> null
        end == null -> R.string.quick_task_calendar_date_format
        begin != null && end <= begin -> R.string.quick_task_calendar_end_after_start
        else -> null
    }
    val valid = title.isNotBlank() && begin != null && endError == null
    val current = receipt.copy(
        draft = draft,
        reminderMinutes = lead,
        savedRuleApplied = receipt.savedRuleApplied && lead == receipt.reminderMinutes,
    )

    MuseTextField(
        title,
        { title = it.take(160) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(stringResource(R.string.quick_task_event_name)) },
        readOnly = !editable,
        enabled = !busy,
    )
    MuseTextField(
        whenText, { whenText = it.take(32) }, modifier = Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(stringResource(R.string.quick_task_event_time)) },
        supportingText = if (invalidStart) ({ Text(stringResource(R.string.quick_task_calendar_date_format)) }) else null,
        isError = invalidStart, readOnly = !editable, enabled = !busy,
    )
    if (editable) {
        TaskTextButton(R.string.quick_task_pick_time, !busy) {
            val dialogContext = context.findActivity() ?: context
            val initial = begin?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), clock.zone) } ?: LocalDateTime.now(clock)
            DatePickerDialog(dialogContext, { _, year, month, day ->
                TimePickerDialog(dialogContext, { _, hour, minute ->
                    whenText = LocalDate.of(year, month + 1, day).atTime(hour, minute).format(displayDateTime)
                }, initial.hour, initial.minute, true).show()
            }, initial.year, initial.monthValue - 1, initial.dayOfMonth).show()
        }
    }
    MuseTextField(
        endText, { endText = it.take(32) }, modifier = Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(stringResource(R.string.quick_task_event_end)) },
        supportingText = endError?.let { message -> { Text(stringResource(message)) } },
        isError = endError != null, readOnly = !editable, enabled = !busy,
    )
    MuseTextField(
        location,
        { location = it.take(240) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(stringResource(R.string.quick_task_event_location)) },
        readOnly = !editable,
        enabled = !busy,
    )
    if (location.isNotBlank()) {
        TaskTextButton(R.string.quick_task_inbox_map, !busy) { onOpenLocation(location.trim()) }
    }
    if (receipt.status == QuickTaskStatus.HANDED_OFF || receipt.status == QuickTaskStatus.NEEDS_CHECK) {
        Text(stringResource(R.string.quick_task_calendar_check))
        TaskTextButton(R.string.quick_task_confirm_calendar, !busy) {
            onUpdate(receipt.copy(status = QuickTaskStatus.CALENDAR_CONFIRMED))
        }
        TaskTextButton(R.string.quick_task_restore_draft, !busy) {
            onUpdate(receipt.copy(status = QuickTaskStatus.REVIEW))
        }
    } else if (receipt.status == QuickTaskStatus.REVIEW) {
        MuseCapsuleButton(
            text = stringResource(R.string.quick_task_open_calendar),
            enabled = valid && !busy && !receipt.sample,
            onClick = { begin?.let { onHandoff(current, it, end) } },
        )
        TaskTextButton(R.string.quick_task_save_draft, !busy && editable && draft != receipt.draft) { onUpdate(current) }
    }
    io.zer0.muse.ui.common.surface.MuseDivider()
    val notificationsAllowed = reminderAccess == ReminderNotificationAccess.AVAILABLE
    if (!notificationsAllowed && reminder !is QuickTaskReminderState.Delivered) {
        val blockedMessage = if (reminderAccess == ReminderNotificationAccess.CHANNEL_BLOCKED) {
            R.string.quick_task_reminder_channel_off
        } else {
            R.string.quick_task_notifications_off
        }
        Text(stringResource(blockedMessage))
        TaskTextButton(R.string.quick_task_open_notification_settings, !busy, onOpenReminderSettings)
    }
    val showForm = when (reminder) {
        is QuickTaskReminderState.Scheduled -> {
            val date = LocalDateTime.ofInstant(Instant.ofEpochMilli(reminder.alarm.triggerAtMillis), clock.zone).format(displayDateTime)
            val label = if (reminder.alarm.scheduledExact) R.string.quick_task_reminder_set else R.string.quick_task_reminder_inexact
            Text(stringResource(label, date))
            false
        }
        is QuickTaskReminderState.Delivered -> {
            val date = LocalDateTime.ofInstant(Instant.ofEpochMilli(reminder.alarm.lastTriggerAtMillis), clock.zone).format(displayDateTime)
            Text(stringResource(R.string.quick_task_reminder_delivered, date))
            false
        }
        is QuickTaskReminderState.DeliveryFailed -> {
            Text(stringResource(R.string.quick_task_reminder_delivery_failed))
            TaskTextButton(R.string.quick_task_reminder_retry, !busy && notificationsAllowed) {
                onRetryReminder(reminder.alarm.triggerAtMillis)
            }
            false
        }
        QuickTaskReminderState.ScheduleFailed -> {
            Text(stringResource(R.string.quick_task_reminder_failed))
            true
        }
        QuickTaskReminderState.Review -> {
            Text(stringResource(R.string.quick_task_reminder_review))
            true
        }
        QuickTaskReminderState.Cancelled -> {
            Text(stringResource(R.string.quick_task_reminder_cancelled))
            true
        }
        QuickTaskReminderState.Unset -> true
    }
    when (reminder) {
        is QuickTaskReminderState.Scheduled, is QuickTaskReminderState.DeliveryFailed,
        QuickTaskReminderState.ScheduleFailed, QuickTaskReminderState.Review,
        ->
            TaskTextButton(R.string.quick_task_cancel_reminder, !busy, onCancelReminder)
        is QuickTaskReminderState.Delivered, QuickTaskReminderState.Cancelled, QuickTaskReminderState.Unset -> Unit
    }
    if (showForm) {
        if (receipt.savedRuleApplied && lead == receipt.reminderMinutes) {
            Text(stringResource(R.string.quick_task_applied_rule, reminderLabel(lead)))
        } else {
            Text(stringResource(R.string.quick_task_reminder_value, reminderLabel(lead)))
        }
        TaskTextButton(R.string.quick_task_edit_reminder, !busy) { customize = true }
        if (customize) {
            QuickTaskRuleDialog(
                initial = lead,
                onDismiss = { customize = false },
                onSave = { updated ->
                    lead = updated ?: QuickTaskDrafts.DEFAULT_LEAD
                    customize = false
                },
                allowClear = false,
            )
        }
        TaskCheckbox(R.string.quick_task_apply_next, applyNext, enabled = !busy, onChange = { applyNext = it })
        val at = begin?.minus(lead * 60_000L)
        val future = at != null && at > clock.millis()
        if (lead > 0 && at != null && !future) Text(stringResource(R.string.quick_task_reminder_past))
        if (lead > 0 && at != null) {
            val canRequestPermission = reminderAccess == ReminderNotificationAccess.APP_BLOCKED &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            val label = if (reminder == QuickTaskReminderState.ScheduleFailed) {
                R.string.quick_task_retry_reminder_schedule
            } else {
                R.string.quick_task_set_reminder
            }
            TaskTextButton(label, valid && future && !receipt.sample && !busy && (notificationsAllowed || canRequestPermission)) {
                onRemind(current, at, applyNext)
            }
        }
        if (applyNext) TaskTextButton(R.string.quick_task_save_rule, !busy && !receipt.sample) { onSaveRule(lead) }
    }
}

@Composable
private fun ChecklistReceipt(
    receipt: QuickTaskReceipt,
    busy: Boolean,
    onUpdate: (QuickTaskReceipt) -> Unit,
    onSaveList: suspend (List<String>, List<String>) -> Unit,
    onPreview: (QuickTaskDraft) -> Unit,
) {
    val reviewing = receipt.status == QuickTaskStatus.REVIEW
    var editing by rememberSaveable(receipt.id) { mutableStateOf(false) }
    if (!reviewing) {
        receipt.draft.items.forEachIndexed { index, item ->
            val checked = index in receipt.checkedItems
            Row(
                modifier = Modifier.fillMaxWidth().toggleable(checked, enabled = !busy, role = Role.Checkbox) { next ->
                    val completed = if (next) receipt.checkedItems + index else receipt.checkedItems - index
                    onUpdate(receipt.copy(checkedItems = completed))
                },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                MuseCheckbox(checked, onCheckedChange = null, enabled = !busy)
                Text(item)
            }
        }
        TaskTextButton(R.string.quick_task_edit_list, !busy) { editing = true }
    }
    if (reviewing || editing) {
        val scope = rememberCoroutineScope()
        val originalItems = rememberSaveable(receipt.id) { ArrayList(receipt.draft.items) }
        var text by rememberSaveable(receipt.id) {
            mutableStateOf(QuickTaskDrafts.editableItems(receipt).joinToString("\n"))
        }
        var saving by remember { mutableStateOf(false) }
        var failed by rememberSaveable(receipt.id) { mutableStateOf(false) }
        val items = remember(text) {
            text.lineSequence().map(String::trim).filter(String::isNotEmpty)
                .toList()
        }
        var tooLong by rememberSaveable(receipt.id) { mutableStateOf(false) }
        val valid = !tooLong && QuickTaskDrafts.validEditedItems(items)
        val canSave = !saving && !busy && valid && (reviewing || items != originalItems)
        val save = {
            if (canSave && !saving) {
                saving = true
                failed = false
                scope.launch {
                    try {
                        resultOf { onSaveList(originalItems, items) }.onSuccess { editing = false }.onError { _, error ->
                            Logger.w("QuickTask", "Could not save list items", error)
                            failed = true
                        }
                    } finally {
                        saving = false
                    }
                }
            }
        }
        val fields: @Composable () -> Unit = {
            MuseTextField(
                text,
                onValueChange = { candidate ->
                    tooLong = candidate.length > QuickTaskDrafts.SOURCE_LIMIT
                    if (!tooLong) text = candidate
                    failed = false
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = !saving && !busy,
                label = { Text(stringResource(R.string.quick_task_items)) },
                minLines = 3,
                maxLines = 8,
            )
            if (!valid && (tooLong || items.isNotEmpty())) {
                Text(
                    stringResource(R.string.files_checklist_limits, QuickTaskDrafts.MAX_ITEMS, QuickTaskDrafts.ITEM_LIMIT),
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (failed) {
                Text(stringResource(R.string.quick_task_operation_failed), color = MaterialTheme.colorScheme.error)
            }
        }
        if (reviewing) {
            LaunchedEffect(items, valid) { onPreview(receipt.draft.copy(items = if (valid) items else emptyList())) }
            fields()
            MuseCapsuleButton(stringResource(R.string.quick_task_save_list), onClick = save, enabled = canSave)
        } else {
            MuseDialog(
                onDismissRequest = { if (!saving) editing = false },
                title = stringResource(R.string.quick_task_edit_list),
                content = fields,
                confirmText = stringResource(R.string.quick_task_save_list),
                confirmEnabled = canSave,
                onConfirm = save,
            )
        }
    }
}

@Composable
private fun TaskCheckbox(label: Int, value: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().toggleable(value, enabled = enabled, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        MuseCheckbox(value, onCheckedChange = null, enabled = enabled)
        Text(stringResource(label))
    }
}

@Composable
internal fun QuickTaskRuleDialog(initial: Int, onDismiss: () -> Unit, onSave: (Int?) -> Unit, allowClear: Boolean = true) {
    var selected by rememberSaveable(initial) { mutableIntStateOf(initial) }
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.quick_task_edit_reminder),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                QuickTaskDrafts.reminderOptions.forEach { minutes ->
                    MuseCapsuleButton(
                        reminderLabel(minutes),
                        onClick = { selected = minutes },
                        variant = if (selected == minutes) IosCapsuleButtonVariant.Primary else IosCapsuleButtonVariant.Secondary,
                    )
                }
                if (allowClear) TaskTextButton(R.string.quick_task_remove_rule) { onSave(null) }
            }
        },
        confirmText = stringResource(R.string.quick_task_save),
        onConfirm = { onSave(selected) },
    )
}

@Composable
internal fun reminderLabel(minutes: Int): String = when {
    minutes == 0 -> stringResource(R.string.quick_task_no_reminder)
    minutes == 1_440 -> stringResource(R.string.quick_task_day_before)
    else -> stringResource(R.string.quick_task_minutes_before, minutes)
}

@Composable
private fun statusResource(status: QuickTaskStatus): Int = when (status) {
    QuickTaskStatus.REVIEW -> R.string.quick_task_pending_review
    QuickTaskStatus.HANDED_OFF, QuickTaskStatus.NEEDS_CHECK -> R.string.quick_task_needs_check
    QuickTaskStatus.SAVED -> R.string.quick_task_saved
    QuickTaskStatus.CALENDAR_CONFIRMED -> R.string.quick_task_calendar_confirmed
}

private val displayDateTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
