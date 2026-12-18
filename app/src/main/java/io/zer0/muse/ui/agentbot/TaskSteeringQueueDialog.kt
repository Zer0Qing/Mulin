package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.PendingTaskInstruction
import io.zer0.muse.data.agentbot.TaskSteeringEvent
import io.zer0.muse.data.agentbot.TaskSteeringOutcome
import io.zer0.muse.data.agentbot.TaskSteeringOutcomeKey
import io.zer0.muse.data.agentbot.TaskSteeringOutcomeStore
import io.zer0.muse.data.agentbot.TaskSteeringTarget
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch

internal data class TaskSteeringSelection(
    val id: Long,
    val target: TaskSteeringTarget,
    val restoreGeneration: Long,
    val taskTitle: String,
)

internal sealed interface TaskSteeringQueueState {
    data object Loading : TaskSteeringQueueState
    data object Closed : TaskSteeringQueueState
    data object Unavailable : TaskSteeringQueueState
    data class Ready(val instructions: List<PendingTaskInstruction>) : TaskSteeringQueueState
}

@Composable
internal fun TaskSteeringQueueDialog(selection: TaskSteeringSelection, viewModel: AgentBotViewModel) = key(selection.id) {
    val queue = remember(selection) { viewModel.observePendingSteering(selection) }
    val state by queue.collectAsStateWithLifecycle(initialValue = TaskSteeringQueueState.Loading)
    val outcomes by TaskSteeringOutcomeStore.outcomes.collectAsStateWithLifecycle(
        initialValue = emptyMap<TaskSteeringOutcomeKey, TaskSteeringOutcome>(),
    )
    val outcome = outcomes[TaskSteeringOutcomeKey.from(selection.target, selection.restoreGeneration)]
    TaskSteeringQueueEditor(
        title = selection.taskTitle,
        state = state,
        outcome = outcome,
        onClose = viewModel::closeTaskSteeringQueue,
        onUpdate = { instruction, replacement -> viewModel.updatePendingSteering(selection, instruction, replacement) },
    )
}

@Composable
internal fun TaskSteeringQueueEditor(
    title: String,
    state: TaskSteeringQueueState,
    onClose: () -> Unit,
    onUpdate: suspend (PendingTaskInstruction, String?) -> Boolean,
    outcome: TaskSteeringOutcome? = null,
) {
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<PendingTaskInstruction?>(null) }
    var draft by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    fun clearEditor() {
        editing = null
        draft = ""
        failed = false
    }

    fun update(instruction: PendingTaskInstruction, replacement: String?) {
        if (saving) return
        saving = true
        failed = false
        scope.launch {
            try {
                if (onUpdate(instruction, replacement)) clearEditor() else failed = true
            } finally {
                saving = false
            }
        }
    }

    val selected = editing
    val pending = (state as? TaskSteeringQueueState.Ready)?.instructions.orEmpty()
    val editable = selected != null && selected in pending
    val dismiss = {
        if (!saving) {
            if (selected == null) onClose() else clearEditor()
        }
    }
    MuseDialog(
        title = stringResource(R.string.agent_task_steering_queue_title),
        onDismissRequest = dismiss,
        dismissText = when {
            saving -> null
            selected == null -> stringResource(R.string.common_close)
            else -> stringResource(R.string.action_back)
        },
        onDismiss = dismiss,
        confirmText = stringResource(R.string.common_save),
        onConfirm = selected?.takeIf { editable }?.let { instruction -> { update(instruction, draft) } },
        confirmEnabled = !saving && editable && draft.isNotBlank() && draft.trim() != selected?.text,
        content = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                if (title.isNotBlank()) {
                    Text(
                        stringResource(R.string.agent_task_steering_target_title, title),
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
                if (selected == null) {
                    when (state) {
                        TaskSteeringQueueState.Loading -> Text(stringResource(R.string.agent_task_steering_queue_loading))
                        TaskSteeringQueueState.Closed -> {
                            val received = outcome.receivedCount()
                            val notExecuted = outcome.notExecutedGroups()
                            if (received > 0) {
                                Text(
                                    stringResource(R.string.agent_task_steering_stage_received, received),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Text(
                                    stringResource(R.string.agent_task_steering_received_note),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (notExecuted.isNotEmpty()) {
                                NotExecutedSummary(notExecuted)
                            } else if (received == 0) {
                                Text(stringResource(R.string.agent_task_steering_closed_explicit))
                            }
                        }
                        TaskSteeringQueueState.Unavailable -> Text(stringResource(R.string.agent_task_steering_queue_unavailable))
                        is TaskSteeringQueueState.Ready -> if (pending.isEmpty()) {
                            val received = outcome.receivedCount()
                            val notExecuted = outcome.notExecutedGroups()
                            if (received == 0 && notExecuted.isEmpty()) {
                                Text(stringResource(R.string.agent_task_steering_queue_empty))
                            } else {
                                if (received > 0) {
                                    Text(
                                        stringResource(R.string.agent_task_steering_stage_received, received),
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                    Text(
                                        stringResource(R.string.agent_task_steering_received_note),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (notExecuted.isNotEmpty()) NotExecutedSummary(notExecuted)
                            }
                        } else {
                            Text(
                                stringResource(R.string.agent_task_steering_queue_lifetime),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TaskSteeringStatusLine(pendingCount = pending.size, outcome = outcome)
                            pending.forEach { instruction ->
                                key(instruction.id) {
                                    Text(instruction.text, style = MaterialTheme.typography.bodyMedium)
                                    Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                                        MuseTextAction(
                                            text = stringResource(R.string.agent_task_steering_edit),
                                            enabled = !saving,
                                            onClick = {
                                                editing = instruction
                                                draft = instruction.text
                                                failed = false
                                            },
                                        )
                                        MuseTextAction(
                                            text = stringResource(R.string.agent_task_steering_retract),
                                            enabled = !saving,
                                            onClick = { update(instruction, null) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    MuseTextField(
                        value = draft,
                        onValueChange = {
                            draft = it
                            failed = false
                        },
                        modifier = Modifier.fillMaxWidth(),
                        readOnly = !editable || saving,
                        maxLines = 6,
                        label = { Text(stringResource(R.string.agent_task_steering_edit)) },
                    )
                }
                val warning = when {
                    selected != null && state == TaskSteeringQueueState.Unavailable -> R.string.agent_task_steering_queue_unavailable
                    selected != null && state == TaskSteeringQueueState.Loading -> R.string.agent_task_steering_queue_loading
                    selected != null && !editable -> R.string.agent_task_steering_edit_stale
                    failed -> R.string.agent_task_steering_update_failed
                    else -> null
                }
                if (warning != null) {
                    Text(
                        stringResource(warning),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
    )
}

private fun TaskSteeringOutcome?.receivedCount(): Int =
    this?.events.orEmpty().filterIsInstance<TaskSteeringEvent.Received>().sumOf { it.count }

private fun TaskSteeringOutcome?.notExecutedGroups(): List<TaskSteeringEvent.NotExecuted> =
    this?.events.orEmpty().filterIsInstance<TaskSteeringEvent.NotExecuted>()

@Composable
private fun NotExecutedSummary(groups: List<TaskSteeringEvent.NotExecuted>) {
    val total = groups.sumOf { it.texts.size }
    Text(
        stringResource(R.string.agent_task_steering_stage_not_executed, total),
        style = MaterialTheme.typography.labelLarge,
    )
    Text(
        stringResource(R.string.agent_task_steering_not_executed_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    groups.forEach { group ->
        Text(
            stringResource(group.reason.labelResource()),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
        )
        group.texts.forEach { text ->
            MuseTextField(
                value = text,
                onValueChange = {},
                modifier = Modifier.fillMaxWidth(),
                readOnly = true,
                maxLines = 4,
            )
        }
    }
}
