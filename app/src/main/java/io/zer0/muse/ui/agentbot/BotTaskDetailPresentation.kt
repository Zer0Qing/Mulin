package io.zer0.muse.ui.agentbot

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.BOT_LIVE_TERMINAL_START
import io.zer0.muse.data.agentbot.StepExecutionStatus
import io.zer0.muse.tools.ToolDataPrivacy
import io.zer0.muse.tools.WorkspaceTool
import io.zer0.muse.ui.chat.ToolCallVisuals
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.taskcard.ProgressStateIcon
import io.zer0.muse.ui.taskcard.ProgressStepState
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun BotTaskDetailHeader(
    onDismiss: () -> Unit,
    @StringRes title: Int = R.string.mu316_detail_execution,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = stringResource(title),
            modifier = Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        MuseTactileButton(
            icon = MuseIcons.x,
            onClick = onDismiss,
            modifier = Modifier.testTag("bot_detail_close"),
            contentDescription = stringResource(R.string.common_close),
        )
    }
}

@Composable
internal fun BotTaskDetailStatus(status: String) {
    Text(
        text = status,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun BotTaskOriginalRequest(goal: String) {
    val request = remember(goal) { ToolDataPrivacy.redactText(goal).trim() }
    if (request.isEmpty()) return
    var expanded by rememberSaveable { mutableStateOf(false) }
    BotDetailDisclosure(
        label = stringResource(R.string.mu316_detail_original_request),
        expanded = expanded,
        onToggle = { expanded = !expanded },
        modifier = Modifier.testTag("bot_detail_original_request"),
    ) {
        if (!expanded) {
            Text(
                text = request,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    if (expanded) Text(request, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun BotDetailDisclosure(
    label: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    supporting: @Composable () -> Unit,
) {
    val disclosureState = stringResource(if (expanded) R.string.bot_details_expanded else R.string.bot_details_collapsed)
    Row(
        modifier = modifier.fillMaxWidth()
            .heightIn(min = MuseIconSizes.touchTarget)
            .clickable(role = Role.Button, onClick = onToggle)
            .semantics { stateDescription = disclosureState }
            .padding(vertical = MuseSpacing.xs),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            supporting()
        }
        Icon(
            imageVector = if (expanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
            contentDescription = null,
            modifier = Modifier.size(MuseIconSizes.iconSmall),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

internal fun groupedBotRecordedSteps(steps: List<AgentBotUiState.TaskStepUi>): List<List<AgentBotUiState.TaskStepUi>> {
    val groups = mutableListOf<MutableList<AgentBotUiState.TaskStepUi>>()
    for (step in steps.sortedBy { it.stepIndex }) {
        val group = groups.lastOrNull()
        val previous = group?.lastOrNull()
        if (group != null && previous != null && step.canGroupWith(previous)) {
            group.add(step)
        } else {
            groups.add(mutableListOf(step))
        }
    }
    return groups
}

private fun AgentBotUiState.TaskStepUi.canGroupWith(previous: AgentBotUiState.TaskStepUi): Boolean =
    isSettledStep && stepIndex == previous.stepIndex + 1 && status == previous.status &&
        assigneeBotId == previous.assigneeBotId &&
        toolName.isNotBlank() && toolName != "tool" && toolName == previous.toolName &&
        displayLabel == previous.displayLabel

private val AgentBotUiState.TaskStepUi.isSettledStep: Boolean
    get() = when (status) {
        StepExecutionStatus.SUCCEEDED, StepExecutionStatus.FAILED, StepExecutionStatus.SKIPPED,
        StepExecutionStatus.CANCELLED,
        -> true
        else -> false
    }

@Composable
internal fun BotPlanBarRecordedStepGroup(steps: List<AgentBotUiState.TaskStepUi>, running: Boolean) {
    val first = steps.firstOrNull() ?: return
    if (steps.size == 1) {
        BotPlanBarRecordedStep(first, running)
        return
    }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val state = recordedPlanBarStepState(first.status, running)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        BotDetailStepIcon(state)
        BotDetailDisclosure(
            label = stringResource(R.string.mu316_detail_step_count, botRecordedStepTitle(first), steps.size),
            expanded = expanded,
            onToggle = { expanded = !expanded },
            modifier = Modifier.weight(1f).testTag("bot_detail_step_group_${first.stepId}"),
        ) {
            BotLivePanelNote(stringResource(recordedStepStatusLabel(state)))
        }
    }
    if (expanded) {
        Column(Modifier.padding(start = MuseSpacing.lg)) {
            steps.forEach { step -> key(step.stepId) { BotPlanBarRecordedStep(step, running) } }
        }
    }
}

@Composable
private fun BotPlanBarRecordedStep(step: AgentBotUiState.TaskStepUi, running: Boolean) {
    val state = recordedPlanBarStepState(step.status, running)
    BotPlanBarStep(
        title = botRecordedStepTitle(step),
        state = state,
        status = stringResource(recordedStepStatusLabel(state)),
        detail = if (state == ProgressStepState.SKIPPED || state == ProgressStepState.FAILED) {
            remember(step.toolName, step.summary) {
                safeBotApprovalValue(ToolDataPrivacy.safeResultForPersistence(step.toolName, step.summary))
                    .trim().takeIf(String::isNotBlank)
            }
        } else null,
    )
}

@StringRes
private fun recordedStepStatusLabel(state: ProgressStepState): Int =
    if (state == ProgressStepState.DONE) R.string.ux91_botfront_returned else state.labelRes

@Composable
private fun botRecordedStepTitle(step: AgentBotUiState.TaskStepUi): String {
    val label = when (step.toolName) {
        "current_status" -> R.string.mu316_detail_check_status
        WorkspaceTool.NAME_MOUNTS -> R.string.mu316_detail_workspace_locations
        "web_search" -> R.string.mu316_detail_search_web
        "web", "web_fetch", "browser_navigate" -> R.string.ux91_botfront_web
        "read", WorkspaceTool.NAME_READ -> R.string.ux91_botfront_read
        "file_work" -> R.string.ux91_botfront_manage_files
        "download" -> R.string.bot_live_approval_kind_download
        BOT_LIVE_TERMINAL_START -> R.string.ux91_botfront_submit
        "", "tool" -> R.string.ux91_botfront_operation
        WorkspaceTool.NAME_WRITE, WorkspaceTool.NAME_EDIT, WorkspaceTool.NAME_DELETE, WorkspaceTool.NAME_MKDIR,
        WorkspaceTool.NAME_MOVE, WorkspaceTool.NAME_COPY, WorkspaceTool.NAME_LIST, WorkspaceTool.NAME_GREP,
        -> return agentApprovalToolLabel(step.toolName)
        "execute_python_script" -> R.string.ux91_botfront_command
        "delegate_agent" -> return remember(step.displayLabel) { safeBotApprovalValue(step.displayLabel).trim() }
            .ifBlank { stringResource(R.string.tool_label_delegate_agent) }
        else -> return safeBotApprovalValue(ToolCallVisuals.labelFor(step.toolName, LocalResources.current).replace('_', ' '))
    }
    return stringResource(label)
}

@Composable
internal fun BotPlanBarStep(
    title: String,
    state: ProgressStepState,
    status: String,
    detail: String?,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = MuseSpacing.xs),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        BotDetailStepIcon(state)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            BotLivePanelNote(status)
            detail?.let { BotLivePanelNote(it) }
        }
    }
}

@Composable
private fun BotDetailStepIcon(state: ProgressStepState) {
    val neutralIcon = when (state) {
        ProgressStepState.UNKNOWN -> MuseIcons.help
        ProgressStepState.NEEDS_REVIEW -> MuseIcons.info
        else -> return ProgressStateIcon(state)
    }
    Icon(
        imageVector = neutralIcon,
        contentDescription = null,
        modifier = Modifier.size(MuseIconSizes.iconSmall),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
