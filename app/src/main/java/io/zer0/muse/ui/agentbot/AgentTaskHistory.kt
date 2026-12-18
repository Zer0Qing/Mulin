package io.zer0.muse.ui.agentbot

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.automation.core.AutomationExecutionState
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.BotGoalRelatedLink
import io.zer0.muse.data.agentbot.BotGoalRelatedSummary
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.ApprovalStatus
import io.zer0.muse.data.agentbot.DeviceOperation
import io.zer0.muse.data.agentbot.DeviceReceiptPhase
import io.zer0.muse.data.agentbot.TaskDeviceChoice
import io.zer0.muse.data.agentbot.TaskDeviceReceipt
import io.zer0.muse.data.agentbot.TaskHistoryEntry
import io.zer0.muse.data.agentbot.TaskHistoryEvent
import io.zer0.muse.data.agentbot.TaskHistorySource
import io.zer0.muse.data.agentbot.TaskHistoryStepStatus
import io.zer0.muse.data.agentbot.TaskOutputRequest
import io.zer0.muse.data.agentbot.TaskRunModelUsage
import io.zer0.muse.data.agentbot.TaskRunStatus
import io.zer0.muse.tools.ToolDataPrivacy
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.formatToolDuration
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun AgentTaskOutputs(
    references: List<String>,
    output: TaskOutputRequest?,
    onOpenOutput: (String) -> Unit,
) {
    if (references.isEmpty()) return

    CardGroup(title = { Text(stringResource(R.string.agent_history_outputs)) }) {
        for (target in references) {
            val request = output?.takeIf { it.reference == target }
            navigationItem(
                key = target,
                title = taskOutputName(target),
                subtitle = if (request?.loading == true) stringResource(R.string.agent_history_output_opening) else null,
                enabled = request?.loading != true,
                onClick = { onOpenOutput(target) },
            )
        }
    }
    if (output?.loading == false && output.reference in references) {
        Text(
            stringResource(R.string.agent_history_output_unavailable),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

/** 离开一阵后回来先看的三组：等用户、卡住待核对、已交付。 */
internal enum class TaskAttentionGroup {
    WAITING_USER,
    STUCK,
    DELIVERED,
    RUNNING,
}

internal fun taskAttentionGroup(status: String): TaskAttentionGroup = when (status) {
    BotTaskStatus.NEEDS_USER, BotTaskStatus.WAITING_APPROVAL -> TaskAttentionGroup.WAITING_USER
    BotTaskStatus.WAITING_RESOURCE, BotTaskStatus.UNKNOWN, BotTaskStatus.PARTIAL,
    BotTaskStatus.CANCEL_REQUESTED,
    -> TaskAttentionGroup.STUCK
    BotTaskStatus.SUCCEEDED, BotTaskStatus.FAILED, BotTaskStatus.CANCELLED -> TaskAttentionGroup.DELIVERED
    else -> TaskAttentionGroup.RUNNING
}

@Composable
internal fun AgentTaskHistory(
    details: AgentBotUiState.TaskDetails,
    related: BotGoalRelatedSummary? = null,
    onOpenRelated: ((BotGoalRelatedLink) -> Unit)? = null,
    onUnlinkRelated: ((BotGoalRelatedLink) -> Unit)? = null,
) {
    TaskAttentionHeader(details)
    GoalRelatedSummary(related, onOpenRelated, onUnlinkRelated)
    if (details.history.isEmpty()) return

    var query by remember(details.taskId) { mutableStateOf("") }
    var visibleCount by remember(details.taskId) { mutableIntStateOf(HISTORY_PAGE_SIZE) }
    val context = LocalContext.current
    val rows = details.history.asReversed().map { entry ->
        val time = DateUtils.formatDateTime(context, entry.at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME)
        TaskHistoryLine(historyTitle(entry.event), historyDetails(entry.event), time)
    }
    val term = query.trim()
    val matches = if (term.isEmpty()) {
        rows
    } else {
        rows.filter { row ->
            row.title.contains(term, ignoreCase = true) || row.details.any { it.contains(term, ignoreCase = true) } ||
                row.time.contains(term, ignoreCase = true)
        }
    }
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        if (rows.size > 1) {
            MuseTextField(
                value = query,
                onValueChange = {
                    query = it
                    visibleCount = HISTORY_PAGE_SIZE
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.agent_history_search)) },
                singleLine = true,
            )
        }
        if (matches.isEmpty()) {
            Text(stringResource(R.string.agent_history_no_matches), style = MaterialTheme.typography.bodySmall)
        }
        for (row in matches.take(visibleCount)) {
            Column {
                Text(row.title, style = MaterialTheme.typography.bodyMedium)
                Text(row.time, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                for (detail in row.details) {
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (matches.size > visibleCount) {
            MuseTextAction(text = stringResource(R.string.agent_history_show_earlier), onClick = { visibleCount += HISTORY_PAGE_SIZE })
        }
    }
}

private data class TaskHistoryLine(val title: String, val details: List<String>, val time: String)

/** 与该目标相关的来源、参与人、状态、下一步和原链接（只读聚合，不移动原文或附件）。 */
@Composable
private fun GoalRelatedSummary(
    related: BotGoalRelatedSummary?,
    onOpenRelated: ((BotGoalRelatedLink) -> Unit)?,
    onUnlinkRelated: ((BotGoalRelatedLink) -> Unit)?,
) {
    if (related == null) return
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
        Text(stringResource(R.string.audit03_goal_related_title), style = MaterialTheme.typography.titleSmall)
        if (related.participants.isNotEmpty()) {
            Text(
                stringResource(R.string.audit03_goal_related_participants, related.participants.joinToString("、")),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Text(
            stringResource(R.string.audit03_goal_related_status, agentStatusLabel(related.status)),
            style = MaterialTheme.typography.bodySmall,
        )
        related.nextStep?.let { step ->
            Text(stringResource(R.string.audit03_goal_related_next, step), style = MaterialTheme.typography.bodySmall)
        }
        related.links.forEach { link ->
            val label = stringResource(
                when (link.label) {
                    "plan" -> R.string.audit03_goal_link_plan
                    "confirm" -> R.string.audit03_goal_link_confirm
                    "handoff" -> R.string.audit03_goal_link_handoff
                    "linked" -> R.string.audit03_goal_link_linked
                    else -> R.string.audit03_goal_link_other
                },
            )
            if (link.readable && onOpenRelated != null) {
                MuseTextAction(
                    text = stringResource(R.string.audit03_goal_related_link, label, link.sessionId, link.messageId),
                    onClick = { onOpenRelated(link) },
                )
            } else {
                Text(
                    if (link.readable) {
                        stringResource(R.string.audit03_goal_related_link, label, link.sessionId, link.messageId)
                    } else {
                        stringResource(R.string.audit03_goal_related_link_unreadable, label)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (link.userLinked && onUnlinkRelated != null) {
                MuseTextAction(
                    text = stringResource(R.string.audit03_goal_related_unlink),
                    onClick = { onUnlinkRelated(link) },
                )
            }
        }
    }
}

/** 任务详情来自已保存快照时，标明分组与最后更新时间，不冒充实时运行。 */
internal fun taskHistoryLastUpdatedAt(history: List<TaskHistoryEntry>): Long =
    history.maxOfOrNull { it.at }?.takeIf { it > 0L } ?: 0L

@Composable
private fun TaskAttentionHeader(details: AgentBotUiState.TaskDetails) {
    val group = taskAttentionGroup(details.status)
    val updatedAt = taskHistoryLastUpdatedAt(details.history)
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
        Text(
            text = stringResource(
                when (group) {
                    TaskAttentionGroup.WAITING_USER -> R.string.audit03_group_waiting_user
                    TaskAttentionGroup.STUCK -> R.string.audit03_group_stuck
                    TaskAttentionGroup.DELIVERED -> R.string.audit03_group_delivered
                    TaskAttentionGroup.RUNNING -> R.string.audit03_group_running
                },
            ),
            style = MaterialTheme.typography.labelLarge,
        )
        if (updatedAt > 0L) {
            Text(
                text = stringResource(
                    R.string.audit03_history_last_updated,
                    DateUtils.formatDateTime(context, updatedAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME),
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun historyTitle(event: TaskHistoryEvent): String = when (event) {
    TaskHistoryEvent.Planned -> stringResource(R.string.agent_history_planned)
    TaskHistoryEvent.InstructionsUpdated -> stringResource(R.string.agent_history_instructions_updated)
    TaskHistoryEvent.InstructionSubmissionRecorded -> stringResource(R.string.agent_history_instruction_submission_recorded)
    TaskHistoryEvent.InstructionsReceived -> stringResource(R.string.agent_history_instructions_received)
    is TaskHistoryEvent.RunStarted -> stringResource(R.string.agent_history_run_started, event.attempt)
    is TaskHistoryEvent.RunFinished -> stringResource(R.string.agent_history_run_finished, event.attempt, runStatus(event.status))
    is TaskHistoryEvent.Approval -> stringResource(approvalStatus(event.status))
    is TaskHistoryEvent.Step -> stringResource(R.string.agent_history_step, event.attempt, event.stepNumber)
    is TaskHistoryEvent.Review -> stringResource(R.string.agent_history_review, agentStatusLabel(event.status))
    is TaskHistoryEvent.Device -> {
        val kind = when (event.receipt.kind) {
            DeviceOperation.SHELL -> "Shell"
            DeviceOperation.NODE -> "Node.js"
            DeviceOperation.PYTHON -> "Python"
            DeviceOperation.FILE -> stringResource(R.string.hana_location_file)
            DeviceOperation.TERMINAL -> stringResource(R.string.hana_location_terminal)
        }
        stringResource(R.string.hana_location_attempt, kind, event.attempt)
    }
}

@Composable
private fun historyDetails(event: TaskHistoryEvent): List<String> = buildList {
    when (event) {
        is TaskHistoryEvent.Device -> addAll(deviceDetails(event.receipt))
        is TaskHistoryEvent.Approval -> {
            add(stringResource(sourceLabel(event.source)))
            event.selectedDevice?.let { add(stringResource(R.string.hana_location_selected_for_task, receiptDeviceName(it))) }
        }
        is TaskHistoryEvent.Step -> {
            add(stringResource(sourceLabel(event.source)))
            add(stringResource(stepStatus(event.status)))
            event.durationMs?.let { add(stringResource(R.string.task_card_step_duration, formatToolDuration(it))) }
        }
        is TaskHistoryEvent.RunStarted -> event.usage?.let { addAll(usageDetails(it)) }
        is TaskHistoryEvent.RunFinished -> {
            event.durationMs?.let { add(stringResource(R.string.task_card_step_duration, formatToolDuration(it))) }
            addAll(usageDetails(event.usage))
        }
        TaskHistoryEvent.Planned, TaskHistoryEvent.InstructionsUpdated,
        TaskHistoryEvent.InstructionSubmissionRecorded, TaskHistoryEvent.InstructionsReceived, is TaskHistoryEvent.Review,
        -> Unit
    }
}

@Composable
internal fun approvalDeviceLabel(choice: TaskDeviceChoice): String =
    if (choice.key == "auto") "" else receiptDeviceName(choice)

@Composable
internal fun receiptDeviceName(choice: TaskDeviceChoice): String = when (choice.key) {
    "local" -> stringResource(R.string.hana_location_this_phone)
    "auto" -> stringResource(R.string.hana_location_auto)
    else -> choice.name.ifBlank { stringResource(R.string.hana_location_unknown_computer) }
}

@Composable
private fun deviceDetails(receipt: TaskDeviceReceipt): List<String> = buildList {
    add(stringResource(R.string.hana_location_selected_for_task, receiptDeviceName(receipt.selected)))
    val actual = receipt.actual
    if (actual != null) add(stringResource(R.string.hana_location_actual, receiptDeviceName(actual)))
    val status = when (receipt.phase) {
        DeviceReceiptPhase.PREPARED, DeviceReceiptPhase.SUBMITTING -> R.string.hana_location_unconfirmed
        DeviceReceiptPhase.OBSERVED -> R.string.hana_location_started
        DeviceReceiptPhase.ENDED -> if (receipt.kind == DeviceOperation.FILE) {
            R.string.hana_location_saved
        } else {
            R.string.hana_location_ended
        }
        DeviceReceiptPhase.BLOCKED -> R.string.hana_location_blocked
        DeviceReceiptPhase.INTERRUPTED -> R.string.hana_location_unconfirmed
    }
    val blocked = io.zer0.muse.computenode.ExecutionReadiness.entries.firstOrNull { it.name == receipt.readiness }
    if (receipt.phase == DeviceReceiptPhase.BLOCKED && blocked != null) {
        add(stringResource(R.string.hana_location_option_status, stringResource(status), readinessLabel(blocked)))
    } else if (receipt.phase == DeviceReceiptPhase.INTERRUPTED && actual != null) {
        add(stringResource(R.string.hana_location_interrupted))
    } else {
        add(stringResource(status))
    }
}

@Composable
private fun usageDetails(usage: TaskRunModelUsage): List<String> = buildList {
    if (usage.reportedResponses > 0) {
        add(stringResource(R.string.agent_history_usage, usage.inputTokens, usage.outputTokens))
    }
    if (usage.responses > usage.reportedResponses) {
        add(stringResource(R.string.agent_history_usage_coverage, usage.reportedResponses, usage.responses))
    }
}

@Composable
private fun runStatus(status: String): String = when (status) {
    TaskRunStatus.COMPLETED -> stringResource(R.string.agent_history_run_execution_ended)
    TaskRunStatus.WAITING_APPROVAL -> stringResource(R.string.agent_bot_status_waiting_approval)
    TaskRunStatus.WAITING_USER -> stringResource(R.string.agent_bot_status_needs_user)
    TaskRunStatus.WAITING_RESOURCE -> stringResource(R.string.agent_bot_status_waiting_resource)
    TaskRunStatus.CANCELLED -> stringResource(R.string.agent_bot_status_cancelled)
    TaskRunStatus.TIMED_OUT -> stringResource(R.string.agent_bot_status_timed_out)
    TaskRunStatus.FAILED -> stringResource(R.string.agent_bot_status_failed)
    else -> stringResource(R.string.agent_bot_status_unknown)
}

private fun approvalStatus(status: String): Int = when (status) {
    ApprovalStatus.PENDING -> R.string.agent_history_approval_requested
    ApprovalStatus.APPROVED -> R.string.agent_history_approved
    ApprovalStatus.DENIED -> R.string.agent_history_denied
    ApprovalStatus.EXPIRED -> R.string.agent_history_approval_expired
    ApprovalStatus.INVALIDATED -> R.string.agent_history_approval_invalidated
    ApprovalStatus.CANCELLED -> R.string.agent_history_approval_cancelled
    else -> R.string.agent_bot_status_unknown
}

private fun stepStatus(status: TaskHistoryStepStatus): Int = when (status) {
    TaskHistoryStepStatus.RUNNING -> AutomationExecutionState.RUNNING.label
    TaskHistoryStepStatus.WAITING_APPROVAL -> R.string.agent_bot_status_waiting_approval
    TaskHistoryStepStatus.SUCCEEDED -> AutomationExecutionState.COMPLETED.label
    TaskHistoryStepStatus.FAILED -> AutomationExecutionState.FAILED.label
    TaskHistoryStepStatus.CANCELLED -> AutomationExecutionState.CANCELLED.label
    TaskHistoryStepStatus.SKIPPED -> AutomationExecutionState.SKIPPED.label
    TaskHistoryStepStatus.UNCONFIRMED -> AutomationExecutionState.RESULT_UNKNOWN.label
}

private fun sourceLabel(source: TaskHistorySource): Int = when (source) {
    TaskHistorySource.WORKSPACE -> R.string.agent_history_source_workspace
    TaskHistorySource.KNOWLEDGE -> R.string.agent_history_source_knowledge
    TaskHistorySource.MEMORY -> R.string.agent_history_source_memory
    TaskHistorySource.NETWORK -> R.string.agent_history_source_web
    TaskHistorySource.PHONE -> R.string.agent_history_source_phone
    TaskHistorySource.MCP -> R.string.agent_history_source_mcp
    TaskHistorySource.OTHER -> R.string.agent_history_source_tool
}

internal fun taskOutputName(reference: String): String =
    ToolDataPrivacy.redactText(reference.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\')).take(160)

private const val HISTORY_PAGE_SIZE = 20
