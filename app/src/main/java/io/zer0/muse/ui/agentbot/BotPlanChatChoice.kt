package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.BotGoalControlCommand
import io.zer0.muse.data.agentbot.BotGoalPlan
import io.zer0.muse.data.agentbot.BotLiveCommandKind
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.tools.ToolDataPrivacy
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun BotPlanChatChoice(
    request: BotPlanChatRequest,
    rows: List<BotLiveRow>,
    plans: List<BotPlanBarTask>,
    drafts: List<BotGoalPlan>,
    liveEnabled: Boolean,
    onDismiss: () -> Unit,
    onOpenRow: (BotLiveRow) -> Unit,
    onOpenPlan: (BotPlanBarTask) -> Unit,
    onOpenDraft: (BotGoalPlan) -> Unit,
    taskPlans: List<Ui106BotPlanItem> = emptyList(),
    onOpenTaskPlan: (Ui106BotPlanItem) -> Unit = {},
) {
    val command = request.command
    val native = rows.filter { row ->
        when (command) {
            BotPlanChatCommand.VIEW -> true
            BotPlanChatCommand.STOP -> row.acceptsInterjection()
            BotPlanChatCommand.PAUSE -> row.primaryControl(liveEnabled) == BotLiveCommandKind.PAUSE
            BotPlanChatCommand.START -> row.primaryControl(liveEnabled) == BotLiveCommandKind.RESUME
            BotPlanChatCommand.SHOW, BotPlanChatCommand.HIDE -> false
        }
    }.sortedByDescending { it.task.taskId == request.selection || it.task.requestMessageId == request.quotedMessageId }
    val recorded = plans.filter { task ->
        val controls = (task as? BotPlanBarTask.Goal)?.run?.availablePlanBarControls().orEmpty()
        when (command) {
            BotPlanChatCommand.VIEW -> true
            BotPlanChatCommand.STOP -> BotGoalControlCommand.STOP in controls ||
                task is BotPlanBarTask.Recorded && AgentBotUiState.TaskAction.CANCEL in task.row.actions &&
                task.status != BotTaskStatus.CANCEL_REQUESTED && task.row.actionFeedback?.pending != true
            BotPlanChatCommand.PAUSE -> BotGoalControlCommand.PAUSE in controls
            BotPlanChatCommand.START -> BotGoalControlCommand.RESUME in controls
            BotPlanChatCommand.SHOW, BotPlanChatCommand.HIDE -> false
        }
    }.sortedByDescending { task ->
        val anchor = when (task) {
            is BotPlanBarTask.Goal -> task.run.task.requestMessageId
            is BotPlanBarTask.Recorded -> task.row.requestMessageId
        }
        task.target.taskId == request.selection || (request.quotedMessageId != null && anchor == request.quotedMessageId)
    }
    val eligibleDrafts = drafts.takeIf { command == BotPlanChatCommand.START || command == BotPlanChatCommand.VIEW }
        .orEmpty().sortedByDescending { it.sourceMessageId == request.quotedMessageId }
    val checklists = taskPlans.takeIf { command == BotPlanChatCommand.VIEW }.orEmpty()
    MuseBottomSheet(onDismissRequest = onDismiss, scrollContent = false, returnToBottom = true) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
            item {
                BotLivePanelHeading(stringResource(R.string.mu316_planctl_choose))
            }
            if (native.isEmpty() && recorded.isEmpty() && eligibleDrafts.isEmpty() && checklists.isEmpty()) {
                item { BotLiveWorkNote(R.string.mu316_planctl_unavailable) }
            }
            items(checklists, key = { it.key }) { plan ->
                BotLiveTaskChoiceRow(plan.title, null) { onOpenTaskPlan(plan) }
            }
            items(native, key = { "native:" + it.task.taskId }) { row ->
                BotLiveTaskChoiceRow(row.title(), stringResource(row.statusLabel(liveEnabled))) { onOpenRow(row) }
            }
            items(recorded, key = { "recorded:" + it.target.taskId }) { task ->
                BotLiveTaskChoiceRow(task.titleLabel(), task.statusLabel()) { onOpenPlan(task) }
            }
            items(eligibleDrafts, key = { "draft:" + it.id }) { draft ->
                BotLiveTaskChoiceRow(ToolDataPrivacy.redactText(draft.title), null) { onOpenDraft(draft) }
            }
        }
    }
}

@Composable
internal fun BotLiveTaskChoiceRow(title: String, status: String?, onOpen: () -> Unit) {
    MuseListItem(
        onClick = onOpen,
        headlineContent = { Text(title, style = MaterialTheme.typography.titleSmall) },
        supportingContent = status?.let { label ->
            { Text(label, style = MaterialTheme.typography.bodySmall) }
        },
        trailingContent = { ChevronRight() },
    )
}
