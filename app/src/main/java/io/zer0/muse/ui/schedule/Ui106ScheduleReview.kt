package io.zer0.muse.ui.schedule

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.data.schedule.AutomationConfig
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing

internal fun ui106ScheduleActionLabel(type: String): Int = when (type) {
    AutomationConfig.Action.CALL_TOOL -> R.string.schedule_action_type_call_tool
    AutomationConfig.Action.CREATE_QUICK_NOTE -> R.string.schedule_action_type_create_quick_note
    AutomationConfig.Action.NOTIFY -> R.string.schedule_action_type_notify
    else -> R.string.schedule_action_type_ai_prompt
}

internal fun schedulePermissionLabelRes(type: String): Int = when (type) {
    AutomationConfig.Action.CALL_TOOL -> R.string.audit08_schedule_permission_tool
    AutomationConfig.Action.CREATE_QUICK_NOTE -> R.string.audit08_schedule_permission_note
    AutomationConfig.Action.NOTIFY -> R.string.audit08_schedule_permission_notify
    else -> R.string.audit08_schedule_permission_model
}

@Composable
internal fun Ui106ScheduleReview(
    name: String,
    content: String,
    assistant: String,
    action: String,
    rule: String,
    upcomingRuns: List<Long>,
    copying: Boolean,
    modifier: Modifier = Modifier,
    completionNotice: Boolean? = null,
    deviceLabel: String = "",
    nextRunLabel: String? = null,
    permissionLabel: String = "",
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MuseShapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(MuseSpacing.lg), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
            Text(name.trim(), style = MaterialTheme.typography.titleLarge)
            Text(assistant, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(action, style = MaterialTheme.typography.bodyMedium)
            if (content.isNotBlank()) {
                Text(content.trim(), style = MaterialTheme.typography.bodyMedium)
            }
            if (deviceLabel.isNotBlank()) {
                Text(
                    stringResource(R.string.audit08_schedule_device, deviceLabel),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (permissionLabel.isNotBlank()) {
                Text(
                    stringResource(R.string.audit08_schedule_permission, permissionLabel),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    Ui106ScheduleSection(stringResource(R.string.ui106_schedule_rule))
    Text(rule, style = MaterialTheme.typography.bodyLarge)
    if (nextRunLabel != null) {
        Text(
            stringResource(R.string.schedule_next_run, nextRunLabel),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    if (action == stringResource(R.string.schedule_action_type_notify)) {
        Text(
            stringResource(R.string.audit08_schedule_reminder_no_model),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (completionNotice != null) {
        Text(
            stringResource(if (completionNotice) R.string.ui107_schedule_completion_notice else R.string.ui107_schedule_app_result),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    if (copying) {
        Text(
            stringResource(R.string.schedule_copy_paused),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (upcomingRuns.isNotEmpty()) {
        Ui106ScheduleSection(stringResource(R.string.schedule_upcoming_runs))
        upcomingRuns.forEach { Text(ui106ScheduleDateTime(it), style = MaterialTheme.typography.bodyMedium) }
    }
}
