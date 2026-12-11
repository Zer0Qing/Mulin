package io.zer0.muse.ui.agentbot

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.RoutineTriggerSettings
import io.zer0.muse.data.agentbot.RoutineTriggerType
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseButtonSize

@StringRes
internal fun routineTriggerLabel(type: String): Int = when (type) {
    RoutineTriggerType.MANUAL -> R.string.agent_hub_trigger_manual
    RoutineTriggerType.CRON -> R.string.agent_hub_trigger_cron
    RoutineTriggerType.NOTIFICATION -> R.string.agent_hub_trigger_notification
    RoutineTriggerType.CHANNEL -> R.string.agent_hub_trigger_channel
    else -> R.string.routine_trigger_invalid
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoutineTriggerFields(value: RoutineTriggerSettings, onChange: (RoutineTriggerSettings) -> Unit, enabled: Boolean) {
    Text(stringResource(R.string.schedule_condition_title), style = MaterialTheme.typography.titleSmall)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
    ) {
        RoutineTriggerType.all.forEach { type ->
            val active = value.type == type
            MuseCapsuleButton(
                text = stringResource(routineTriggerLabel(type)),
                modifier = Modifier.semantics { selected = active },
                onClick = { if (!active) onChange(RoutineTriggerSettings(type, "")) },
                enabled = enabled,
                fillWidth = false,
                size = MuseButtonSize.Compact,
                variant = if (active) IosCapsuleButtonVariant.Primary else IosCapsuleButtonVariant.Secondary,
            )
        }
    }
    if (value.type == RoutineTriggerType.MANUAL) return
    val cron = value.type == RoutineTriggerType.CRON
    MuseTextField(
        value = value.expression,
        onValueChange = { onChange(value.copy(expression = it.take(RoutineTriggerSettings.MAX_EXPRESSION_LENGTH))) },
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
        label = { Text(stringResource(if (cron) R.string.routine_trigger_cron else R.string.routine_trigger_keywords)) },
        supportingText = {
            val hint = when {
                cron && value.expression.isNotBlank() && !value.isValid -> R.string.routine_trigger_invalid
                cron -> R.string.routine_trigger_cron_example
                else -> R.string.routine_trigger_keyword_hint
            }
            Text(stringResource(hint))
        },
        singleLine = true,
        isError = cron && value.expression.isNotBlank() && !value.isValid,
    )
}
