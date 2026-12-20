package io.zer0.muse.ui.chat

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.schedule.PendingMessage
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Calendar
import io.zer0.muse.data.primaryLocale

internal data class ScheduledComposerDraft(val sessionId: String, val recipient: String, val text: String)

@Composable
internal fun ScheduledMessageEditorDialog(
    text: String,
    scheduleEnabled: Boolean,
    saving: Boolean,
    onDismiss: () -> Unit,
    onSchedule: (Long) -> Unit,
    initialTime: Long? = null,
) {
    val context = LocalContext.current
    var time by remember(text, initialTime) {
        mutableLongStateOf(
            initialTime ?: Calendar.getInstance().apply {
                add(Calendar.HOUR_OF_DAY, 1)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis,
        )
    }
    var timePassed by remember(text, initialTime) { mutableStateOf(time <= System.currentTimeMillis()) }
    var pickingTime by remember { mutableStateOf(false) }
    MuseDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = stringResource(
            if (initialTime == null) R.string.chat_schedule_message_action else R.string.chat_schedule_message_reschedule,
        ),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text(text, maxLines = 4, overflow = TextOverflow.Ellipsis)
                MuseCapsuleButton(
                    text = formatScheduledDate(context, time),
                    enabled = !saving,
                    onClick = { pickingTime = true },
                    variant = IosCapsuleButtonVariant.Secondary,
                    size = MuseButtonSize.Compact,
                    leadingIcon = MuseIcons.clock,
                    fillWidth = false,
                )
                Text(
                    text = stringResource(R.string.chat_schedule_message_summary),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (!scheduleEnabled) {
                    Text(stringResource(R.string.chat_schedule_message_paused), style = MaterialTheme.typography.bodySmall)
                }
                if (timePassed) {
                    Text(stringResource(R.string.chat_schedule_message_future), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmText = stringResource(R.string.chat_schedule_message_confirm),
        confirmEnabled = !saving && !timePassed,
        onConfirm = {
            if (time <= System.currentTimeMillis()) timePassed = true else onSchedule(time)
        },
    )
    if (pickingTime) {
        ScheduledMessageTimePicker(
            time = time,
            onDismiss = { pickingTime = false },
            onPick = { selected ->
                time = selected
                timePassed = selected <= System.currentTimeMillis()
            },
        )
    }
}

@Composable
internal fun ScheduledMessageBanner(
    pendingMessages: List<PendingMessage>,
    scheduleEnabled: Boolean,
    onCancel: (PendingMessage) -> Unit,
    onReschedule: suspend (PendingMessage, Long) -> Boolean,
    modifier: Modifier = Modifier,
) {
    if (pendingMessages.isEmpty()) return
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val scope = rememberCoroutineScope()
    val title = stringResource(R.string.chat_scheduled_message_title)
    val paused = stringResource(R.string.chat_schedule_message_paused)
    val locale = LocalConfiguration.current.primaryLocale()
    val count = remember(locale, pendingMessages.size) { NumberFormat.getIntegerInstance(locale).format(pendingMessages.size) }
    var open by remember { mutableStateOf(false) }
    var cancelId by remember { mutableStateOf<String?>(null) }
    var rescheduleId by remember { mutableStateOf<String?>(null) }
    var savingTime by remember { mutableStateOf(false) }
    MuseSurface(
        onClick = { open = true },
        shape = MuseShapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = MuseIcons.clock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(MuseIconSizes.iconSmall),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "$title · $count",
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!scheduleEnabled) {
                    Text(
                        text = paused,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Icon(
                imageVector = MuseIcons.chevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconSmall),
            )
        }
    }
    if (open) {
        MuseBottomSheet(
            onDismissRequest = {
                open = false
                cancelId = null
                rescheduleId = null
            },
            headerContent = { Text(title, style = MaterialTheme.typography.titleLarge) },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                pendingMessages.forEach { pending ->
                    key(pending.id) {
                        MuseSurface(
                            shape = MuseShapes.large,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(MuseSpacing.md),
                                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                            ) {
                                Text(
                                    text = formatScheduledDate(context, pending.sendAtMillis),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Text(pending.content, maxLines = 4, overflow = TextOverflow.Ellipsis)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                                    MuseTextAction(
                                        text = stringResource(R.string.chat_schedule_message_reschedule),
                                        onClick = { rescheduleId = pending.id },
                                    )
                                    MuseTextAction(
                                        text = stringResource(R.string.common_copy),
                                        onClick = { scope.launch { copyChatText(context, pending.content) } },
                                    )
                                    MuseTextAction(
                                        text = stringResource(R.string.schedule_msg_cancel),
                                        onClick = { cancelId = pending.id },
                                        destructive = true,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    val pending = pendingMessages.firstOrNull { it.id == cancelId }
    if (open && pending != null) {
        MuseDialog(
            title = stringResource(R.string.chat_schedule_message_cancel_title),
            content = { Text(pending.content, maxLines = 4, overflow = TextOverflow.Ellipsis) },
            confirmText = stringResource(R.string.schedule_msg_cancel),
            onDismissRequest = { cancelId = null },
            onConfirm = {
                cancelId = null
                onCancel(pending)
            },
            destructive = true,
        )
    }
    val editing = pendingMessages.firstOrNull { it.id == rescheduleId }
    if (open && editing != null) {
        key(editing.id) {
            ScheduledMessageEditorDialog(
                text = editing.content,
                scheduleEnabled = scheduleEnabled,
                saving = savingTime,
                onDismiss = { rescheduleId = null },
                initialTime = editing.sendAtMillis,
                onSchedule = { time ->
                    if (!savingTime) {
                        savingTime = true
                        scope.launch {
                            try {
                                when (
                                    resultOf { onReschedule(editing, time) }
                                        .onError { _, cause -> Logger.w("ScheduledMessage", "Cannot reschedule message", cause) }
                                        .getOrNull()
                                ) {
                                    true -> rescheduleId = null
                                    false -> {
                                        rescheduleId = null
                                        MuseToast.show(localizedResources.getString(R.string.chat_schedule_message_already_handled))
                                    }
                                    null -> MuseToast.show(localizedResources.getString(R.string.chat_schedule_message_save_failed))
                                }
                            } finally {
                                savingTime = false
                            }
                        }
                    }
                },
            )
        }
    }
}

private fun formatScheduledDate(context: Context, time: Long): String = DateUtils.formatDateTime(
    context,
    time,
    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME,
)

@Composable
private fun ScheduledMessageTimePicker(time: Long, onDismiss: () -> Unit, onPick: (Long) -> Unit) {
    val context = LocalContext.current
    val dismiss by rememberUpdatedState(onDismiss)
    val pick by rememberUpdatedState(onPick)
    DisposableEffect(context, time) {
        val now = System.currentTimeMillis()
        val initial = Calendar.getInstance().apply { timeInMillis = maxOf(now, time) }
        var timeDialog: TimePickerDialog? = null
        val dateDialog = DatePickerDialog(
            context,
            { _, year, month, day ->
                timeDialog = TimePickerDialog(
                    context,
                    { _, hour, minute ->
                        val selected = Calendar.getInstance().apply {
                            clear()
                            set(year, month, day, hour, minute)
                        }
                        pick(selected.timeInMillis)
                    },
                    initial.get(Calendar.HOUR_OF_DAY),
                    initial.get(Calendar.MINUTE),
                    DateFormat.is24HourFormat(context),
                ).apply {
                    setOnDismissListener { dismiss() }
                    show()
                }
            },
            initial.get(Calendar.YEAR),
            initial.get(Calendar.MONTH),
            initial.get(Calendar.DAY_OF_MONTH),
        ).apply {
            datePicker.minDate = now
            setOnDismissListener { if (timeDialog == null) dismiss() }
            show()
        }
        onDispose {
            dateDialog.setOnDismissListener(null)
            dateDialog.dismiss()
            timeDialog?.setOnDismissListener(null)
            timeDialog?.dismiss()
        }
    }
}
