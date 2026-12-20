package io.zer0.muse.ui.agentbot

import android.os.SystemClock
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.AgentReplyFailure
import io.zer0.muse.data.agentbot.AgentStreamCoordinator
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.ForegroundToolReceipt
import io.zer0.muse.data.agentbot.StepExecutionStatus
import io.zer0.muse.tools.TerminalExecTool
import io.zer0.muse.tools.ToolDataPrivacy
import io.zer0.muse.tools.WorkspaceDocumentTool
import io.zer0.muse.tools.WorkspaceTool
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import kotlinx.coroutines.delay

internal data class BotExecutionStep(
    val name: String,
    val status: String,
    val callId: String = "",
    val startedAtElapsedMs: Long? = null,
    val endedAtElapsedMs: Long? = null,
    val publicTarget: String? = null,
) {
    val durationMs: Long?
        get() = startedAtElapsedMs?.let { start -> endedAtElapsedMs?.minus(start)?.takeIf { it >= 0 } }
}

internal data class BotForegroundPresentation(
    val steps: List<BotExecutionStep> = emptyList(),
    val stopped: Boolean = false,
    val outcomeUnverified: Boolean = false,
    val replyFailure: AgentReplyFailure? = null,
    val startedAtElapsedMs: Long? = null,
    val endedAtElapsedMs: Long? = null,
) {
    val needsVerification: Boolean
        get() = steps.any { it.status == BotTaskStatus.UNKNOWN } || (stopped && steps.isNotEmpty())

    val failedSteps: Int get() = steps.count { it.status == StepExecutionStatus.FAILED }
    val unknownSteps: Int get() = steps.count { it.status == BotTaskStatus.UNKNOWN }
    val runningStep: BotExecutionStep? get() = steps.lastOrNull { it.status == StepExecutionStatus.RUNNING }

    fun withStep(event: AgentStreamCoordinator.ForegroundToolStep): BotForegroundPresentation {
        val index = steps.indexOfFirst { it.callId == event.callId }
        val previous = steps.getOrNull(index)
        if (endedAtElapsedMs != null || previous != null && previous.status != StepExecutionStatus.RUNNING) return this
        val step = BotExecutionStep(
            name = safeBotToolName(event.toolName),
            status = event.status,
            callId = event.callId,
            startedAtElapsedMs = previous?.startedAtElapsedMs ?: event.startedAtElapsedMs,
            endedAtElapsedMs = event.endedAtElapsedMs,
            publicTarget = previous?.publicTarget ?: event.publicTarget,
        )
        if (index < 0) return copy(steps = steps + step)
        return copy(steps = steps.toMutableList().apply { set(index, step) })
    }

    fun withStep(name: String, status: String): BotForegroundPresentation {
        if (endedAtElapsedMs != null) return this
        val safeName = safeBotToolName(name)
        val index = if (status == StepExecutionStatus.RUNNING) {
            -1
        } else {
            steps.indexOfFirst {
                it.callId.isEmpty() && it.name == safeName && it.status == StepExecutionStatus.RUNNING
            }
        }
        val step = BotExecutionStep(safeName, status)
        if (index < 0) return copy(steps = steps + step)
        return copy(steps = steps.toMutableList().apply { set(index, step) })
    }

    fun finish(atElapsedMs: Long? = null): BotForegroundPresentation {
        if (endedAtElapsedMs != null) return this
        return copy(
            steps = steps.map { step ->
                if (step.status == StepExecutionStatus.RUNNING) {
                    step.copy(status = BotTaskStatus.UNKNOWN, endedAtElapsedMs = atElapsedMs)
                } else {
                    step
                }
            },
            endedAtElapsedMs = atElapsedMs,
        )
    }

    fun withInterruptedStep(): BotForegroundPresentation = finish()
}

private fun safeBotToolName(name: String): String = ToolDataPrivacy.redactText(name).take(100)

internal fun AgentBotUiState.TaskRow.botExecutionSteps(): List<BotExecutionStep> =
    steps.map { BotExecutionStep(safeBotToolName(it.toolName), it.status) }

internal fun AgentBotUiState.TaskRow.needsConversationAction(): Boolean =
    needsUser != null || retryTaskId != null || status in setOf(BotTaskStatus.FAILED, BotTaskStatus.PARTIAL, BotTaskStatus.CANCELLED)

internal fun io.zer0.muse.data.agentbot.AgentBotProjection.collapsedResults(
    botId: String,
    originSessionId: String,
    displayedTaskIds: Set<String>,
): List<AgentBotUiState.TaskRow> {
    if (assistantId != botId || sessionId != originSessionId || originSessionId.isBlank()) return emptyList()
    return taskRows.filter { row ->
        BotTaskStatus.isTerminal(row.status) && row.requestMessageId.isNotBlank() &&
            row.taskId !in hiddenConversationTaskIds && row.taskId !in displayedTaskIds
    }
}

internal fun AgentBotUiState.TaskRow.needsResultLink(showVerifiedOutputs: Boolean): Boolean =
    BotTaskStatus.isTerminal(status) && !needsConversationAction() && (!showVerifiedOutputs || !hasVerifiedOutputs)

internal fun AgentBotUiState.PublishedMessage.hasBotConversationContent(): Boolean =
    role == AgentBotUiState.Role.USER || imageUrls.isNotEmpty() || imageBase64List.isNotEmpty() ||
        citationUrls.isNotEmpty() || io.zer0.muse.transformer.InternalMarkupSanitizer.displayContent(text).isNotBlank()

@Composable
internal fun BotExecutionDetails(steps: List<BotExecutionStep>) {
    if (steps.isEmpty()) return
    var expanded by rememberSaveable { mutableStateOf(false) }
    val state = stringResource(if (expanded) R.string.bot_details_expanded else R.string.bot_details_collapsed)
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button) { expanded = !expanded }
                .semantics { stateDescription = state }
                .padding(vertical = MusePaddings.contentGap),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        ) {
            Icon(
                imageVector = if (expanded) MuseIcons.chevronDown else MuseIcons.chevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconTiny),
            )
            Text(
                text = stringResource(R.string.bot_execution_details),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (expanded) {
            Column(
                modifier = Modifier.padding(start = MusePaddings.contentGap),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                steps.forEach { step ->
                    val status = botStepStatusLabel(step.status)
                    Text(
                        text = stringResource(R.string.bot_execution_step, step.name, stringResource(status)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
internal fun BotForegroundStepLabel(step: BotExecutionStep): String {
    val action = stringResource(
        when (step.name) {
            WorkspaceTool.NAME_READ, "read_file" -> R.string.ux91_botfront_read
            WorkspaceTool.NAME_WRITE, WorkspaceTool.NAME_EDIT, WorkspaceDocumentTool.NAME, "write_file" -> R.string.ux91_botfront_write
            WorkspaceTool.NAME_LIST, WorkspaceTool.NAME_GREP -> R.string.ux91_botfront_find_files
            WorkspaceTool.NAME_MOVE, WorkspaceTool.NAME_COPY, WorkspaceTool.NAME_MKDIR, WorkspaceTool.NAME_DELETE ->
                R.string.ux91_botfront_manage_files
            TerminalExecTool.NAME -> R.string.ux91_botfront_command
            "terminal_job_start" -> R.string.ux91_botfront_submit
            "calculator" -> R.string.ux91_botfront_calculate
            "web_search", "web_fetch", "browser_navigate" -> R.string.ux91_botfront_web
            AgentStreamCoordinator.TOOL_STEER_MISSION -> R.string.ux91_botfront_update_task
            else -> R.string.ux91_botfront_operation
        },
    )
    val target = step.publicTarget
    return if (target == null) action else stringResource(R.string.ux91_botfront_action_target, action, target)
}

@Composable
internal fun BotForegroundExecutionDetails(turn: BotForegroundPresentation, awaitingApproval: Boolean) {
    if (turn.steps.isEmpty()) return
    var expanded by rememberSaveable { mutableStateOf(false) }
    var nowElapsedMs by remember(turn.startedAtElapsedMs) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(turn.startedAtElapsedMs, turn.endedAtElapsedMs) {
        if (turn.startedAtElapsedMs == null || turn.endedAtElapsedMs != null) return@LaunchedEffect
        while (true) {
            nowElapsedMs = SystemClock.elapsedRealtime()
            delay(1_000L)
        }
    }

    val running = turn.runningStep
    val heading = when {
        awaitingApproval -> stringResource(R.string.ux91_botfront_approval_waiting)
        turn.unknownSteps > 0 -> stringResource(R.string.ux91_botfront_needs_review)
        turn.failedSteps > 0 -> stringResource(R.string.ux91_botfront_operations_failed)
        running != null -> stringResource(
            R.string.bot_execution_step,
            BotForegroundStepLabel(running),
            stringResource(R.string.agent_bot_status_running),
        )
        else -> stringResource(R.string.ux91_botfront_operations)
    }
    val elapsedMs = turn.startedAtElapsedMs?.let { start ->
        ((turn.endedAtElapsedMs ?: nowElapsedMs) - start).takeIf { it >= 0 }
    }
    val summary = listOfNotNull(
        stringResource(R.string.ux91_botfront_step_count, turn.steps.size),
        turn.failedSteps.takeIf { it > 0 }?.let { stringResource(R.string.ux91_botfront_failed_count, it) },
        turn.unknownSteps.takeIf { it > 0 }?.let { stringResource(R.string.ux91_botfront_unknown_count, it) },
        elapsedMs?.let { stringResource(R.string.ux91_botfront_elapsed, botElapsedLabel(it)) },
    ).joinToString(" · ")
    val disclosureState = stringResource(if (expanded) R.string.bot_details_expanded else R.string.bot_details_collapsed)
    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MuseIconSizes.touchTarget)
                .clickable(role = Role.Button) { expanded = !expanded }
                .semantics { stateDescription = disclosureState }
                .padding(vertical = MusePaddings.tightGap),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        ) {
            Icon(
                imageVector = if (expanded) MuseIcons.chevronDown else MuseIcons.chevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconTiny),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = heading,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = summary,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (expanded) {
            Column(
                modifier = Modifier.padding(start = MusePaddings.contentGap),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                turn.steps.forEach { step ->
                    val status = when (step.status) {
                        ForegroundToolReceipt.RETURNED -> R.string.ux91_botfront_returned
                        ForegroundToolReceipt.SUBMITTED -> R.string.ux91_botfront_submitted
                        else -> botStepStatusLabel(step.status)
                    }
                    val detail = listOfNotNull(
                        BotForegroundStepLabel(step),
                        stringResource(status),
                        step.durationMs?.let { botElapsedLabel(it) },
                    ).joinToString(" · ")
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun botElapsedLabel(durationMs: Long): String = when {
    durationMs < 1_000L -> stringResource(R.string.chat_reasoning_under_second)
    durationMs < 60_000L -> stringResource(R.string.ux91_botfront_seconds, durationMs / 1_000L)
    else -> stringResource(R.string.ux91_botfront_minutes_seconds, durationMs / 60_000L, durationMs / 1_000L % 60L)
}

@StringRes
private fun botStepStatusLabel(status: String): Int = when (status) {
    StepExecutionStatus.RUNNING -> R.string.agent_bot_status_running
    StepExecutionStatus.SUCCEEDED -> R.string.common_done
    StepExecutionStatus.FAILED -> R.string.agent_bot_status_failed
    StepExecutionStatus.CANCELLED -> R.string.agent_bot_status_cancelled
    StepExecutionStatus.SKIPPED -> R.string.quick_task_team_skipped
    else -> R.string.agent_bot_status_unknown
}

@Composable
internal fun BotConversationStatus(
    text: String,
    actionLabel: String? = null,
    onAction: () -> Unit = {},
    showWorkingGlyph: Boolean = false,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        if (showWorkingGlyph) {
            io.zer0.muse.ui.common.animation.MuseInkGlyph(
                modifier = Modifier.size(io.zer0.muse.ui.common.animation.MuseThinkingGlyphSize),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = when {
                actionLabel != null -> 2
                else -> Int.MAX_VALUE
            },
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (actionLabel != null) MuseTextAction(text = actionLabel, onClick = onAction)
    }
}

@Composable
internal fun AgentReplyFailureStatus(failure: AgentReplyFailure, canRetry: Boolean, onRetry: () -> Unit) {
    BotConversationStatus(
        text = stringResource(
            when (failure) {
                AgentReplyFailure.MISSING -> R.string.agent_reply_missing
                AgentReplyFailure.INCOMPLETE -> R.string.agent_reply_incomplete
                AgentReplyFailure.RATE_LIMITED -> R.string.err_chat_rate_limited
                AgentReplyFailure.BLOCKED -> R.string.agent_reply_blocked
            },
        ),
        actionLabel = if (failure.canRetry && canRetry) stringResource(R.string.agent_reply_retry) else null,
        onAction = onRetry,
    )
}

@Composable
internal fun BotConversationTaskAction(
    row: AgentBotUiState.TaskRow,
    onOpen: (String) -> Unit,
    onContinue: (String) -> Unit,
    onRetry: (String) -> Unit,
    showVerifiedOutputs: Boolean = true,
    onDismissCard: ((String) -> Unit)? = null,
) {
    if (row.needsConversationAction()) {
        AgentBotTaskRow(
            row = row,
            status = agentStatusLabel(row.status),
            note = row.needsUser?.let { agentPromptLabel(it) }.orEmpty(),
            onOpen = onOpen,
            onCancel = null,
            onContinue = onContinue,
            onRetry = onRetry,
            onDismissCard = onDismissCard,
        )
    }
    if (row.needsResultLink(showVerifiedOutputs)) BotOriginResultLink(row.taskId, onOpen)
    if (showVerifiedOutputs) {
        row.verifiedOutputs.forEach { output ->
            BotVerifiedOutputAction(row, output, onOpen)
        }
    }
}

@Composable
internal fun BotOriginResultLink(taskId: String, onOpen: (String) -> Unit) {
    MuseTextAction(
        text = stringResource(R.string.agent_screen_open_task),
        onClick = { onOpen(taskId) },
    )
}

internal fun AgentBotUiState.TaskRow.verifiedOutputKey(output: AgentBotUiState.VerifiedOutput): String = "$taskId:$revision:${output.id}"

@Composable
internal fun BotVerifiedOutputAction(
    row: AgentBotUiState.TaskRow,
    output: AgentBotUiState.VerifiedOutput,
    onOpen: (String) -> Unit,
    animateFromWorking: Boolean = false,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        BotDeliveredFileIcon(animateFromWorking = animateFromWorking)
        MuseTextAction(
            text = output.name,
            onClick = { onOpen(row.taskId) },
        )
    }
}
