package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotGoalPlanRun
import io.zer0.muse.tools.ToolDataPrivacy
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun TaskDetailGoal(goal: String) {
    val request = remember(goal) { ToolDataPrivacy.redactText(goal).trim() }
    if (request.isEmpty()) return

    var expanded by rememberSaveable(request) { mutableStateOf(false) }
    var overflows by remember(request) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
        SelectionContainer {
            Text(
                text = request,
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                maxLines = if (expanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!expanded) overflows = it.hasVisualOverflow },
            )
        }
        if (expanded || overflows) {
            val state = stringResource(if (expanded) R.string.bot_details_expanded else R.string.bot_details_collapsed)
            MuseCapsuleButton(
                text = stringResource(if (expanded) R.string.common_collapse else R.string.common_expand),
                onClick = { expanded = !expanded },
                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget).semantics { stateDescription = state },
                variant = IosCapsuleButtonVariant.Text,
                size = MuseButtonSize.Compact,
                fillWidth = false,
                labelMaxLines = Int.MAX_VALUE,
            )
        }
    }
}

@Composable
internal fun TaskDetailStatus(status: String) {
    Text(
        text = status,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.titleSmall,
    )
}

@Composable
internal fun BotTaskPlanStepsDialog(run: BotGoalPlanRun, onDismiss: () -> Unit) {
    val title = remember(run.plan.title) { ToolDataPrivacy.redactText(run.plan.title).trim() }
    MuseDialog(
        onDismissRequest = onDismiss,
        title = title.ifBlank { stringResource(R.string.mu317_newplan_view) },
        dismissText = stringResource(R.string.common_close),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                BotPlanBarGoalSteps(run)
            }
        },
    )
}
