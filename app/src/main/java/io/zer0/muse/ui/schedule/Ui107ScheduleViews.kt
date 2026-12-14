package io.zer0.muse.ui.schedule

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.data.schedule.ScheduleRunSource
import io.zer0.muse.data.schedule.ScheduleRunStage
import io.zer0.muse.schedule.Ui107ScheduleRequest
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun Ui107ScheduleRequestDialog(
    text: String,
    onTextChange: (String) -> Unit,
    onParse: () -> Boolean,
    onManual: () -> Unit,
    onDismiss: () -> Unit,
) {
    var showError by rememberSaveable { mutableStateOf(false) }
    val example = stringResource(R.string.ui107_schedule_request_example)
    val weeklyExample = stringResource(R.string.ui107_schedule_weekly_example)
    MuseDialog(
        title = stringResource(R.string.schedule_new_task),
        onDismissRequest = onDismiss,
        onDismiss = onDismiss,
        dismissText = stringResource(R.string.common_cancel),
        confirmText = stringResource(R.string.ui107_schedule_parse_and_edit),
        confirmEnabled = text.isNotBlank() && text.length <= Ui107ScheduleRequest.MAX_LENGTH,
        onConfirm = { showError = !onParse() },
        content = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                MuseTextField(
                    value = text,
                    onValueChange = {
                        onTextChange(it)
                        showError = false
                    },
                    label = { Text(stringResource(R.string.ui107_schedule_request_label)) },
                    placeholder = { Text(example) },
                    modifier = Modifier.fillMaxWidth(),
                    isError = showError || text.length > Ui107ScheduleRequest.MAX_LENGTH,
                    minLines = 3,
                    maxLines = 6,
                )
                if (showError || text.length > Ui107ScheduleRequest.MAX_LENGTH) {
                    Text(
                        stringResource(
                            if (showError) R.string.ui107_schedule_request_error else R.string.ui107_schedule_request_length,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                MuseCapsuleButton(
                    text = stringResource(R.string.ui107_schedule_use_daily_example),
                    onClick = {
                        onTextChange(example)
                        showError = false
                    },
                    variant = IosCapsuleButtonVariant.Text,
                    labelMaxLines = Int.MAX_VALUE,
                )
                MuseCapsuleButton(
                    text = stringResource(R.string.ui107_schedule_use_weekly_example),
                    onClick = {
                        onTextChange(weeklyExample)
                        showError = false
                    },
                    variant = IosCapsuleButtonVariant.Text,
                    labelMaxLines = Int.MAX_VALUE,
                )
                MuseCapsuleButton(
                    text = stringResource(R.string.ui107_schedule_manual_entry),
                    onClick = onManual,
                    variant = IosCapsuleButtonVariant.Secondary,
                )
            }
        },
    )
}

@Composable
internal fun Ui107CompletionNoticeToggle(checked: Boolean, onChange: (Boolean) -> Unit) {
    val label = stringResource(R.string.ui107_schedule_completion_notice)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        MuseSwitch(checked = checked, onCheckedChange = onChange, contentDescription = label)
    }
}

internal fun scheduleRunSourceLabel(source: ScheduleRunSource?): Int = when (source) {
    ScheduleRunSource.AUTOMATIC -> R.string.ui107_schedule_source_automatic
    ScheduleRunSource.AUTOMATIC_RETRY -> R.string.ui107_schedule_source_auto_retry
    ScheduleRunSource.CHAIN -> R.string.ui107_schedule_source_chain
    ScheduleRunSource.MANUAL -> R.string.ui107_schedule_source_manual
    ScheduleRunSource.RETRY -> R.string.ui107_schedule_source_retry
    null -> R.string.ui107_schedule_source_unknown
}

internal fun scheduleRunStageLabel(stage: ScheduleRunStage): Int = when (stage) {
    ScheduleRunStage.RULE -> R.string.ui107_schedule_stage_rule
    ScheduleRunStage.CONDITION -> R.string.ui107_schedule_stage_condition
    ScheduleRunStage.SOURCE -> R.string.ui107_schedule_stage_source
    ScheduleRunStage.MODEL -> R.string.ui107_schedule_stage_model
    ScheduleRunStage.TOOL -> R.string.ui107_schedule_stage_tool
    ScheduleRunStage.ACTION -> R.string.ui107_schedule_stage_action
    ScheduleRunStage.SAVE -> R.string.ui107_schedule_stage_save
}
