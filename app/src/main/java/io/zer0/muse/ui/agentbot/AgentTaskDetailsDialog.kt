package io.zer0.muse.ui.agentbot

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.TASK_DECISION_MAX_CHARS
import io.zer0.muse.data.agentbot.TaskDecisionStatus
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.markdown.MarkdownText
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import org.koin.core.context.GlobalContext

@Composable
internal fun AgentTaskDetailsDialog(details: AgentBotUiState.TaskDetails, viewModel: AgentBotViewModel) {
    val submission by viewModel.taskDecisionStatus.collectAsStateWithLifecycle()
    val output by viewModel.taskOutputRequest.collectAsStateWithLifecycle()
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
    MuseDialog(
        onDismissRequest = close,
        title = stringResource(R.string.agent_screen_task_details),
        content = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                Text(details.goal, style = MaterialTheme.typography.bodyMedium)
                Text(agentStatusLabel(details.status), style = MaterialTheme.typography.labelMedium)
                if (workflowId.isNotBlank()) {
                    WorkflowCheckpointSection(checkpoint, onReview = { selectedPause = it })
                } else if (needsDecision || decisionDraft.isNotBlank()) {
                    TaskDecisionEditor(decisionDraft, { decisionDraft = it }, tooLong, readOnly = submitting || !needsDecision)
                }
                TaskDecisionFeedback(submission)
                TaskReviewSections(details)
                AgentTaskHistory(details, output, viewModel::openTaskOutput)
            }
        },
        confirmText = stringResource(when {
            submitting -> R.string.agent_task_decision_submitting
            workflowId.isNotBlank() -> R.string.workflow_recovery_continue
            needsDecision && decisionDraft.isNotBlank() -> R.string.agent_task_decision_continue
            needsDecision -> R.string.agent_bot_continue
            else -> R.string.common_close
        }),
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
        } else null,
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
private fun WorkflowCheckpointSection(
    checkpoint: DeviceWorkflowCheckpointState?,
    onReview: (DeviceWorkflowPause) -> Unit,
) {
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
private fun TaskReviewSections(details: AgentBotUiState.TaskDetails) {
    TaskDetailList(R.string.agent_screen_acceptance, listOf(details.acceptanceCriteria).filter(String::isNotBlank))
    if (details.summary.isNotBlank()) {
        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
            Text(stringResource(R.string.agent_screen_review_summary), style = MaterialTheme.typography.titleSmall)
            MarkdownText(text = details.summary, style = MaterialTheme.typography.bodySmall)
        }
    }
    TaskDetailList(R.string.agent_screen_unverified, details.findings)
    TaskDetailList(R.string.agent_screen_side_effects, details.sideEffects)
    TaskDetailList(R.string.agent_task_candidate_files, details.candidateRefs)
}

@Composable
private fun TaskDetailList(@StringRes title: Int, entries: List<String>) {
    if (entries.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
        entries.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}
