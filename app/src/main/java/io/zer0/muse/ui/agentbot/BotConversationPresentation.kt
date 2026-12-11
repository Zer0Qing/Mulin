package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.StepExecutionStatus
import io.zer0.muse.tools.ToolDataPrivacy
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings

internal data class BotExecutionStep(val name: String, val status: String)

internal data class BotForegroundPresentation(
    val steps: List<BotExecutionStep> = emptyList(),
    val stopped: Boolean = false,
) {
    val needsVerification: Boolean
        get() = steps.any { it.status == BotTaskStatus.UNKNOWN } || (stopped && steps.isNotEmpty())

    fun withStep(name: String, status: String): BotForegroundPresentation {
        val step = BotExecutionStep(safeBotToolName(name), status)
        val preceding = if (status == StepExecutionStatus.RUNNING) steps else steps.dropLast(1)
        return copy(steps = preceding + step)
    }

    fun withInterruptedStep(): BotForegroundPresentation {
        val last = steps.lastOrNull() ?: return this
        if (last.status != StepExecutionStatus.RUNNING) return this
        return copy(steps = steps.dropLast(1) + last.copy(status = BotTaskStatus.UNKNOWN))
    }
}

private fun safeBotToolName(name: String): String =
    ToolDataPrivacy.redactText(name).take(100)

internal fun AgentBotUiState.TaskRow.botExecutionSteps(): List<BotExecutionStep> =
    steps.map { BotExecutionStep(safeBotToolName(it.toolName), it.status) }

internal fun AgentBotUiState.TaskRow.needsConversationAction(): Boolean =
    needsUser != null || retryTaskId != null || status in setOf(BotTaskStatus.FAILED, BotTaskStatus.PARTIAL, BotTaskStatus.CANCELLED)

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
                    val status = when (step.status) {
                        StepExecutionStatus.RUNNING -> R.string.agent_bot_status_running
                        StepExecutionStatus.SUCCEEDED -> R.string.common_done
                        StepExecutionStatus.FAILED -> R.string.agent_bot_status_failed
                        StepExecutionStatus.CANCELLED -> R.string.agent_bot_status_cancelled
                        StepExecutionStatus.SKIPPED -> R.string.quick_task_team_skipped
                        else -> R.string.agent_bot_status_unknown
                    }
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
internal fun BotConversationTaskAction(
    row: AgentBotUiState.TaskRow,
    onOpen: (String) -> Unit,
    onContinue: (String) -> Unit,
    onRetry: (String) -> Unit,
    onCancel: (String) -> Unit,
    showVerifiedOutputs: Boolean = true,
) {
    if (row.needsConversationAction()) {
        AgentBotTaskRow(
            row = row,
            status = agentStatusLabel(row.status),
            note = row.needsUser?.let { agentPromptLabel(it) }.orEmpty(),
            onOpen = onOpen,
            onCancel = onCancel,
            onContinue = onContinue,
            onRetry = onRetry,
        )
    }
    if (showVerifiedOutputs) row.verifiedOutputs.forEach { output ->
        BotVerifiedOutputAction(row, output, onOpen)
    }
}

internal fun AgentBotUiState.TaskRow.verifiedOutputKey(output: AgentBotUiState.VerifiedOutput): String =
    "$taskId:$revision:${output.id}"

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
