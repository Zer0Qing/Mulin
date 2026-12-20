package io.zer0.muse.ui.agentbot

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.automation.tools.DeviceWorkflowCheckpointState
import io.zer0.muse.automation.tools.DeviceWorkflowPause
import io.zer0.muse.automation.tools.DeviceWorkflowRecovery
import io.zer0.muse.automation.ui.WorkflowResolutionDialog
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.BotGoalPlanRun
import io.zer0.muse.data.agentbot.BotGoalRelatedLink
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.TASK_DECISION_MAX_CHARS
import io.zer0.muse.data.agentbot.TaskDecisionStatus
import io.zer0.muse.data.agentbot.TaskHistoryEvent
import io.zer0.muse.data.agentbot.TaskRunStatus
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.markdown.MarkdownText
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext

internal val LocalOpenTaskSource = androidx.compose.runtime.staticCompositionLocalOf<((String, String?) -> Unit)?> { null }

@Composable
internal fun AgentTaskDetailsDialog(
    details: AgentBotUiState.TaskDetails,
    viewModel: AgentBotViewModel,
    onHidePlan: (() -> Unit)? = null,
    onResultDraftReady: () -> Unit = {},
    goalPlan: BotGoalPlanRun? = null,
) {
    val submission by viewModel.taskDecisionStatus.collectAsStateWithLifecycle()
    val output by viewModel.taskOutputRequest.collectAsStateWithLifecycle()
    val openSource = LocalOpenTaskSource.current
    val dialogScope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val submitting = submission == TaskDecisionStatus.SUBMITTING
    val needsDecision = details.status == BotTaskStatus.NEEDS_USER
    val workflowId = details.deviceWorkflowId.takeIf { needsDecision }.orEmpty()
    val recovery = remember(workflowId) {
        workflowId.takeIf(String::isNotBlank)?.let { GlobalContext.getOrNull()?.getOrNull<DeviceWorkflowRecovery>() }
    }
    val checkpoint = key(recovery, workflowId) {
        if (recovery == null) {
            DeviceWorkflowCheckpointState.Unavailable
        } else {
            val states = remember(recovery, workflowId) { recovery.observeCheckpoint(workflowId) }
            states.collectAsStateWithLifecycle(initialValue = null).value
        }
    }
    var selectedPause by remember(workflowId) { mutableStateOf<DeviceWorkflowPause?>(null) }
    var decisionDraft by rememberSaveable(details.originSessionId, details.taskId) { mutableStateOf("") }
    val tooLong = needsDecision && workflowId.isBlank() && decisionDraft.trim().length > TASK_DECISION_MAX_CHARS
    val close = { if (!submitting) viewModel.closeTaskDetails() }
    var viewingPlan by rememberSaveable(details.originSessionId, details.taskId, details.taskRevision, goalPlan?.runId) {
        mutableStateOf(false)
    }
    if (viewingPlan && goalPlan != null) {
        BotTaskPlanStepsDialog(goalPlan) { viewingPlan = false }
        return
    }

    MuseDialog(
        onDismissRequest = close,
        title = stringResource(R.string.agent_screen_task_details),
        content = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                key(details.originSessionId, details.taskId) {
                    TaskDetailGoal(details.goal)
                }
                TaskReviewOverview(details)
                if (workflowId.isNotBlank()) {
                    WorkflowCheckpointSection(checkpoint, onReview = { selectedPause = it })
                } else if (needsDecision || decisionDraft.isNotBlank()) {
                    TaskDecisionEditor(decisionDraft, { decisionDraft = it }, tooLong, readOnly = submitting || !needsDecision)
                }
                TaskDecisionFeedback(submission)
                TaskDetailPrimaryActions(
                    details = details,
                    enabled = !submitting,
                    onContinueResult = { viewModel.continueFromTaskResult(details, onResultDraftReady) },
                    onOpenPlan = goalPlan?.let { { viewingPlan = true } },
                )
                AgentTaskOutputs(details.outputRefs, output, viewModel::openTaskOutput)
                key(details.originSessionId, details.taskId) {
                    AgentTaskExecutionRecord(
                        details,
                        viewModel,
                        goalPlan,
                        onOpenRelated = { link ->
                            dialogScope.launch {
                                if (viewModel.verifyGoalRelatedLink(link)) {
                                    openSource?.invoke(link.sessionId, link.messageId)
                                } else {
                                    io.zer0.muse.ui.common.feedback.MuseToast.show(
                                        context.getString(R.string.audit03_goal_related_open_failed),
                                    )
                                }
                            }
                        },
                        onUnlinkRelated = { link -> viewModel.unlinkGoalRelatedLink(details.taskId, link) },
                    )
                }
                if (onHidePlan != null) {
                    MuseTextAction(
                        text = stringResource(R.string.mu317_oldfix_dismiss_task_card),
                        onClick = onHidePlan,
                        enabled = !submitting,
                    )
                }
            }
        },
        confirmText = stringResource(taskDetailConfirmLabel(submitting, workflowId, needsDecision, decisionDraft)),
        confirmEnabled = !submitting && !tooLong &&
            (workflowId.isBlank() || checkpoint == DeviceWorkflowCheckpointState.Ready),
        onConfirm = {
            if (needsDecision) {
                viewModel.resolveNeedsDecision(details.taskId, decisionDraft, details.decisionRunId, details.taskRevision)
            } else {
                close()
            }
        },
        dismissText = stringResource(R.string.common_close).takeIf { needsDecision && !submitting },
    )
    val activePause = (checkpoint as? DeviceWorkflowCheckpointState.Pending)?.pause
    val pause = selectedPause
    if (pause != null && recovery != null && pause.checkpointId == activePause?.checkpointId) {
        WorkflowResolutionDialog(pause, recovery, inTaskDetails = true, onClose = { selectedPause = null })
    }
}

@StringRes
private fun taskDetailConfirmLabel(submitting: Boolean, workflowId: String, needsDecision: Boolean, decisionDraft: String): Int =
    when {
        submitting -> R.string.agent_task_decision_submitting
        workflowId.isNotBlank() -> R.string.workflow_recovery_continue
        needsDecision && decisionDraft.isNotBlank() -> R.string.agent_task_decision_continue
        needsDecision -> R.string.agent_bot_continue
        else -> R.string.common_close
    }

@Composable
private fun TaskDetailPrimaryActions(
    details: AgentBotUiState.TaskDetails,
    enabled: Boolean,
    onContinueResult: () -> Unit,
    onOpenPlan: (() -> Unit)?,
) {
    if (details.status == BotTaskStatus.SUCCEEDED && details.summary.isNotBlank()) {
        Ui106BotDeskRow(
            title = stringResource(R.string.ui107_bot_result_continue),
            enabled = enabled,
            onClick = onContinueResult,
        )
    }
    if (onOpenPlan != null) {
        Ui106BotDeskRow(
            title = stringResource(R.string.bot98_planbar_view_plan),
            modifier = Modifier.testTag("agent_task_view_plan"),
            enabled = enabled,
            onClick = onOpenPlan,
        )
    }
}

@Composable
private fun TaskDecisionEditor(value: String, onChange: (String) -> Unit, tooLong: Boolean, readOnly: Boolean) {
    MuseTextField(
        value,
        onChange,
        modifier = Modifier.fillMaxWidth(),
        readOnly = readOnly,
        label = { Text(stringResource(R.string.agent_task_decision_action)) },
        placeholder = { Text(stringResource(R.string.agent_task_decision_input_hint)) },
        supportingText = if (tooLong) {
            { Text(stringResource(R.string.agent_task_decision_limit, TASK_DECISION_MAX_CHARS)) }
        } else {
            null
        },
        isError = tooLong,
        maxLines = 4,
    )
}

@Composable
private fun TaskDecisionFeedback(status: TaskDecisionStatus) {
    val error = when (status) {
        TaskDecisionStatus.CHANGED -> R.string.agent_task_decision_changed
        TaskDecisionStatus.FAILED -> R.string.agent_task_decision_failed
        TaskDecisionStatus.IDLE, TaskDecisionStatus.SUBMITTING -> return
    }
    Text(
        stringResource(error),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
    )
}

@Composable
private fun WorkflowCheckpointSection(checkpoint: DeviceWorkflowCheckpointState?, onReview: (DeviceWorkflowPause) -> Unit) {
    when (checkpoint) {
        is DeviceWorkflowCheckpointState.Pending -> MuseTextAction(
            text = stringResource(R.string.workflow_recovery_review_step),
            onClick = { onReview(checkpoint.pause) },
        )
        DeviceWorkflowCheckpointState.Ready -> Text(stringResource(R.string.workflow_recovery_task_ready))
        DeviceWorkflowCheckpointState.Unavailable -> Text(stringResource(R.string.workflow_recovery_task_unavailable))
        DeviceWorkflowCheckpointState.Busy, null -> Text(stringResource(R.string.workflow_recovery_task_checking))
    }
}

@Composable
private fun TaskReviewOverview(details: AgentBotUiState.TaskDetails) {
    val latestRunEvent = remember(details.history) {
        details.history.lastOrNull {
            it.event is TaskHistoryEvent.RunStarted || it.event is TaskHistoryEvent.RunFinished
        }?.event
    }
    val timedOut = (details.status == BotTaskStatus.UNKNOWN || details.status == BotTaskStatus.FAILED) &&
        (latestRunEvent as? TaskHistoryEvent.RunFinished)?.status == TaskRunStatus.TIMED_OUT

    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        TaskDetailStatus(agentStatusLabel(details.status))
        if (timedOut) {
            BotLivePanelNote(stringResource(R.string.agent_bot_status_timed_out))
        }
        if (details.summary.isNotBlank()) {
            SelectionContainer {
                MarkdownText(text = details.summary, style = MaterialTheme.typography.bodyMedium)
            }
        }
        TaskDetailList(
            R.string.agent_screen_unverified,
            details.findings.distinct().filter { it.isNotBlank() && it.trim() != details.summary.trim() },
        )
    }
}

@Composable
private fun AgentTaskExecutionRecord(
    details: AgentBotUiState.TaskDetails,
    viewModel: AgentBotViewModel,
    goalPlan: BotGoalPlanRun? = null,
    onOpenRelated: ((BotGoalRelatedLink) -> Unit)? = null,
    onUnlinkRelated: ((BotGoalRelatedLink) -> Unit)? = null,
) {
    Ui106BotDeskDisclosure(title = stringResource(R.string.agent_history_title), animateExpansion = true) {
        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
            TaskDetailList(R.string.agent_screen_acceptance, listOf(details.acceptanceCriteria).filter(String::isNotBlank))
            TaskDetailList(R.string.agent_screen_side_effects, details.sideEffects)
            TaskDetailList(R.string.agent_task_candidate_files, details.candidateRefs)
            TaskDetailList(R.string.ui107_bot_observations, details.verifiedChecks)
            AgentTeamReceipts(details, viewModel::openTeamMemberRetryDetails)
            AgentTaskHistory(details, goalPlan?.related, onOpenRelated, onUnlinkRelated)
        }
    }
}

@Composable
private fun TaskDetailList(@StringRes title: Int, entries: List<String>) {
    if (entries.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
                entries.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
}
