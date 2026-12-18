package io.zer0.muse.ui.schedule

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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.schedule.ScheduleRunSource
import io.zer0.muse.data.schedule.ScheduleRunStage
import io.zer0.muse.schedule.Ui107ScheduleRequest
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.semiLarge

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
    val reminderExample = stringResource(R.string.audit08_schedule_reminder_example)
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
                Text(
                    stringResource(R.string.audit08_schedule_intent_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val colors = MaterialTheme.colorScheme
                MuseSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MuseShapes.semiLarge,
                    color = colors.surfaceContainerLow,
                    border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        MuseListItem(
                            headlineContent = {
                                Text(
                                    stringResource(R.string.audit08_schedule_use_reminder_example),
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 2,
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
                            onClick = {
                                onTextChange(reminderExample)
                                showError = false
                            },
                        )
                        MuseDivider(startIndent = MuseSpacing.md)
                        MuseListItem(
                            headlineContent = {
                                Text(
                                    stringResource(R.string.ui107_schedule_use_daily_example),
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 2,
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
                            onClick = {
                                onTextChange(example)
                                showError = false
                            },
                        )
                        MuseDivider(startIndent = MuseSpacing.md)
                        MuseListItem(
                            headlineContent = {
                                Text(
                                    stringResource(R.string.ui107_schedule_use_weekly_example),
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 2,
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
                            onClick = {
                                onTextChange(weeklyExample)
                                showError = false
                            },
                        )
                    }
                }
                MuseCapsuleButton(
                    text = stringResource(R.string.ui107_schedule_manual_entry),
                    onClick = onManual,
                    variant = IosCapsuleButtonVariant.Secondary,
                    size = MuseButtonSize.Medium,
                    labelMaxLines = 2,
                    modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
                )
            }
        },
    )
}

@Composable
internal fun Ui107CompletionNoticeToggle(checked: Boolean, onChange: (Boolean) -> Unit) {
    val label = stringResource(R.string.ui107_schedule_completion_notice)
    val colors = MaterialTheme.colorScheme
    MuseSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.semiLarge,
        color = colors.surfaceContainerLow,
        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MuseIconSizes.touchTarget)
                .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
                .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            MuseSwitch(
                checked = checked,
                onCheckedChange = null,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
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
