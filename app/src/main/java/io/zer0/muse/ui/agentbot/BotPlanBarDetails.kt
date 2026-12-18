package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.BotGoalControlCommand
import io.zer0.muse.data.agentbot.BotGoalControlState
import io.zer0.muse.data.agentbot.BotGoalPlanRun
import io.zer0.muse.data.agentbot.BotGoalStepProgress
import io.zer0.muse.data.agentbot.BotGoalStepState
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.tools.ToolDataPrivacy
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.taskcard.ProgressCardSummary
import io.zer0.muse.ui.taskcard.ProgressStepState
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun BotPlanBarHeaderAction(action: BotPlanBarAction, onOpen: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(horizontal = MusePaddings.screen), contentAlignment = Alignment.Center) {
        Row(
            modifier = Modifier
                .testTag("bot98_planbar_current_action")
                .clickable(role = Role.Button, onClickLabel = stringResource(R.string.bot98_planbar_open), onClick = onOpen)
                .heightIn(min = MuseIconSizes.touchTarget)
                .padding(horizontal = MuseSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = when {
                    action.completed -> stringResource(
                        R.string.bot_execution_step, stringResource(action.label), stringResource(R.string.common_done),
                    )
                    !action.stepTitle.isNullOrBlank() -> remember(action.stepTitle) {
                        ToolDataPrivacy.redactText(action.stepTitle).lineSequence().firstOrNull().orEmpty()
                    }
                    else -> stringResource(action.label)
                },
                modifier = Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(MuseIcons.chevronRight, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconSmall))
        }
    }
}

@Composable
internal fun BotPlanBarTask.titleLabel(): String = remember(title) {
    ToolDataPrivacy.redactText(title).trim()
}.ifBlank { stringResource(R.string.bot_live_panel_untitled) }

@Composable
internal fun BotPlanBarTask.statusLabel(): String {
    val control = (this as? BotPlanBarTask.Goal)?.run?.control
    return when {
        !active || status == BotTaskStatus.UNKNOWN || status == BotTaskStatus.CANCEL_REQUESTED -> agentStatusLabel(status)
        control == BotGoalControlState.PAUSED -> stringResource(R.string.bot_live_panel_paused)
        control == BotGoalControlState.PAUSE_REQUESTED -> stringResource(R.string.bot98_planbar_pause_requested)
        else -> agentStatusLabel(status)
    }
}

@Composable
internal fun BotPlanBarTask.stripHeading(): String {
    if (this !is BotPlanBarTask.Goal || !active || run.control == BotGoalControlState.PAUSED) return titleLabel()
    val step = run.steps.firstOrNull { it.state == BotGoalStepState.NEEDS_USER }
        ?: run.steps.firstOrNull { it.state == BotGoalStepState.RUNNING }
        ?: run.steps.firstOrNull { it.state == BotGoalStepState.REVIEWING || it.state == BotGoalStepState.REWORK }
    return step?.let { ToolDataPrivacy.redactText(it.title).trim().takeIf(String::isNotBlank) } ?: titleLabel()
}

@Composable
internal fun BotPlanBarTask.stripStatus(): String {
    val status = statusLabel()
    if (this !is BotPlanBarTask.Goal || run.steps.isEmpty()) return status
    val progress = stringResource(R.string.bot98_planbar_verified_count, run.progressSummary().completed, run.steps.size)
    return stringResource(R.string.bot98_planbar_status_count, status, progress)
}

internal fun BotGoalPlanRun.progressSummary(): ProgressCardSummary =
    ProgressCardSummary(
        states = steps.map { it.state.planBarStepState() },
        settled = BotTaskStatus.isTerminal(task.status),
        currentIndex = steps.indexOfFirst { it.state == BotGoalStepState.RUNNING },
    )

internal fun LazyListScope.botPlanBarTaskRows(tasks: List<BotPlanBarTask>, onOpen: (BotPlanBarTask) -> Unit) {
    items(tasks, key = { "planbar:${it.target.taskId}" }) { task ->
        MuseListItem(
            onClick = { onOpen(task) },
            modifier = Modifier.testTag("bot_live_panel_task_${task.target.taskId}"),
            minHeight = MuseIconSizes.touchTarget,
            headlineContent = { Text(task.titleLabel()) },
            supportingContent = { Text(task.stripStatus()) },
        )
    }
}

@Composable
internal fun BotPlanBarInline(
    run: BotGoalPlanRun?,
    recorded: AgentBotUiState.TaskRow?,
    onOpenDetails: () -> Unit,
    onViewPlan: (() -> Unit)?,
    onSwitchTask: (() -> Unit)?,
    onCollapse: (() -> Unit)? = null,
) {
    val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val maximumHeight = MuseIconSizes.touchTarget * (if (keyboardVisible) 2 else 4)
    val operations = remember(recorded?.steps) { groupedBotRecordedSteps(recorded?.steps.orEmpty()) }
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = maximumHeight)
            .padding(horizontal = MuseSpacing.md)
            .testTag("bot98_planbar_inline"),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                if (onViewPlan != null) {
                    BotLivePanelAction(
                        R.string.bot98_planbar_view_plan, onViewPlan,
                        Modifier.weight(1f).testTag("bot98_planbar_view_plan"),
                    )
                }
                BotLivePanelAction(
                    R.string.bot98_planbar_open, onOpenDetails,
                    Modifier.weight(1f).testTag("bot98_planbar_open_detail"),
                )
            }
        }
        if (onCollapse != null) {
            item {
                BotLivePanelAction(
                    R.string.mu316_detail_collapse_plan, onCollapse,
                    Modifier.testTag("bot_detail_collapse_plan"),
                )
            }
        }
        if (run != null) {
            items(run.steps, key = { it.index }) { BotPlanBarGoalStep(it, inlinePreview = true) }
        } else {
            items(operations, key = { it.first().stepId }) { group ->
                BotPlanBarRecordedStepGroup(group, running = recorded?.status == BotTaskStatus.RUNNING)
            }
        }
        if (onSwitchTask != null) {
            item { BotLivePanelAction(R.string.bot_live_panel_tasks, onSwitchTask) }
        }
    }
}

@Composable
internal fun BotPlanBarTaskDetail(
    task: BotPlanBarTask,
    onDismiss: () -> Unit,
    onShowList: (() -> Unit)?,
    onOpenTask: (String) -> Unit,
    onStopRecorded: (AgentBotUiState.TaskRow) -> Unit,
    onGoalControl: (BotGoalPlanRun, BotGoalControlCommand) -> Unit,
    onViewPlan: (() -> Unit)?,
    onHidePlan: (() -> Unit)? = null,
) {
    val run = (task as? BotPlanBarTask.Goal)?.run
    val recorded = (task as? BotPlanBarTask.Recorded)?.row
    var stopRequestedFor by remember { mutableStateOf<BotPlanBarTarget?>(null) }
    val controls = run?.availablePlanBarControls().orEmpty()
    val canStop = BotGoalControlCommand.STOP in controls ||
        (recorded != null && AgentBotUiState.TaskAction.CANCEL in recorded.actions &&
            recorded.status != BotTaskStatus.CANCEL_REQUESTED && recorded.actionFeedback?.pending != true)
    MuseBottomSheet(onDismissRequest = onDismiss, returnToBottom = true) {
        Column(
            modifier = Modifier.fillMaxWidth().testTag("bot98_planbar_detail"),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            BotTaskDetailHeader(onDismiss)
            BotTaskDetailStatus(task.stripStatus())
            BotTaskOriginalRequest(run?.task?.goal ?: task.title)
            BotLivePanelAction(R.string.agent_screen_open_task, { onOpenTask(task.target.taskId) })
            if (onViewPlan != null) BotLivePanelAction(R.string.bot98_planbar_view_plan, onViewPlan)
            if (onShowList != null) BotLivePanelAction(R.string.bot_live_panel_tasks, onShowList)
            if (onHidePlan != null) BotLivePanelAction(R.string.mu317_oldfix_dismiss_task_card, onHidePlan)
            if (BotGoalControlCommand.PAUSE in controls && run != null) {
                BotLivePanelAction(
                    R.string.bot98_planbar_pause,
                    { onGoalControl(run, BotGoalControlCommand.PAUSE) },
                    Modifier.testTag("bot98_planbar_pause"),
                )
            }
            if (BotGoalControlCommand.RESUME in controls && run != null) {
                BotLivePanelAction(
                    R.string.bot98_planbar_resume,
                    { onGoalControl(run, BotGoalControlCommand.RESUME) },
                    Modifier.testTag("bot98_planbar_resume"),
                )
            }
            if (canStop) {
                BotLivePanelAction(
                    R.string.bot98_planbar_stop,
                    { stopRequestedFor = task.target },
                    Modifier.testTag("bot98_planbar_stop"),
                    destructive = true,
                )
            }
            if (run != null) BotPlanBarGoalSteps(run)
            if (recorded != null) BotPlanBarRecordedSteps(recorded)
        }
    }
    val stopTarget = stopRequestedFor ?: return
    val mayConfirm = stopTarget == task.target && canStop
    MuseDialog(
        onDismissRequest = { stopRequestedFor = null },
        title = stringResource(R.string.bot98_planbar_stop_question),
        content = {
            BotLivePanelNote(
                stringResource(if (mayConfirm) R.string.bot98_planbar_stop_note else R.string.bot_live_panel_changed),
            )
        },
        confirmText = stringResource(R.string.bot98_planbar_stop),
        confirmEnabled = mayConfirm,
        confirmModifier = Modifier.testTag("bot98_planbar_confirm_stop"),
        onConfirm = {
            stopRequestedFor = null
            if (mayConfirm) {
                if (run != null) onGoalControl(run, BotGoalControlCommand.STOP)
                else if (recorded != null) onStopRecorded(recorded)
            }
        },
        destructive = true,
    )
}

internal fun LazyListScope.ui106BotPlanGoalRows(run: BotGoalPlanRun) {
    items(run.steps, key = { it.index }) { BotPlanBarGoalStep(it, inlinePreview = true) }
}

@Composable
internal fun BotPlanBarGoalSteps(run: BotGoalPlanRun) {
    run.steps.forEach { BotPlanBarGoalStep(it) }
}

@Composable
private fun BotPlanBarGoalStep(step: BotGoalStepProgress, inlinePreview: Boolean = false) {
    val state = step.state.planBarStepState()
    val title = remember(step.title) { ToolDataPrivacy.redactText(step.title) }
    val status = stringResource(goalStepLabel(step, state))
    val detail = remember(step.detail) { step.detail?.let(::safeBotApprovalValue)?.trim() }?.takeIf(String::isNotBlank)
    val modifier = Modifier.testTag("bot98_planbar_step_${step.index}")
    if (inlinePreview) {
        Ui106BotPlanStep(title, state, status, detail, modifier)
    } else {
        BotPlanBarStep(title, state, status, detail, modifier)
    }
}

private fun goalStepLabel(step: BotGoalStepProgress, state: ProgressStepState): Int = when (step.state) {
    BotGoalStepState.REVIEWING -> R.string.bot98_planbar_reviewing
    BotGoalStepState.REWORK -> R.string.bot98_planbar_rework
    BotGoalStepState.VERIFIED -> R.string.bot98_planbar_verified
    BotGoalStepState.NEEDS_USER -> R.string.bot98_planbar_needs_user
    else -> state.labelRes
}

@Composable
internal fun BotPlanBarRecordedSteps(row: AgentBotUiState.TaskRow) {
    val groups = remember(row.steps) { groupedBotRecordedSteps(row.steps) }
    groups.forEach { group ->
        key(group.first().stepId) {
            BotPlanBarRecordedStepGroup(group, running = row.status == BotTaskStatus.RUNNING)
        }
    }
}
