package io.zer0.muse.ui.agentbot

import androidx.lifecycle.repeatOnLifecycle
import android.text.format.DateUtils
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.platform.testTag
import io.zer0.muse.ui.theme.MuseSpacing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotPrompt
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.AgentStreamCoordinator
import io.zer0.muse.data.agentbot.AgentWatcherEngine
import io.zer0.muse.data.agentbot.BotCardStatus
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.LiveMissionProgressBus
import io.zer0.muse.data.agentbot.ReconnectActionKind
import io.zer0.muse.data.agentbot.ReconnectCardPayload
import io.zer0.muse.data.agentbot.ReconnectTarget
import io.zer0.muse.data.agentbot.acceptsTaskSteering
import io.zer0.muse.tools.ToolDataPrivacy
import io.zer0.muse.tools.WorkspaceTool
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.semiLarge
import io.zer0.muse.ui.theme.statusColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 1. 流内动态任务进度卡（Live Mission Card）。
 *
 * 展示任务目标、状态胶囊、可展开的真实执行步骤时间线、排队中的活体插话徽章，
 * 以及直接内联的「插话调整 / 看电脑实况 / 存为惯例 / 继续 / 重试 / 取消」操作。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AgentLiveMissionCard(
    row: AgentBotUiState.TaskRow,
    onOpenDetails: (String) -> Unit,
    onSteer: suspend (AgentBotUiState.TaskRow, String) -> Boolean,
    onOpenSteeringQueue: (AgentBotUiState.TaskRow) -> Unit,
    onSaveAsRoutine: (String) -> Unit,
    onContinue: (String) -> Unit,
    onRetry: (String) -> Unit,
    onCancel: (String) -> Unit,
    activeVirtualDisplay: LiveMissionProgressBus.ActiveVirtualDisplay? = null,
    onOpenVirtualDisplay: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    onVoiceSteer: ((String) -> Unit)? = null,
    showExecutionDetails: Boolean = true,
) {
    val isActive = row.status in BotTaskStatus.NON_TERMINAL
    val canSteer = acceptsTaskSteering(row.status)
    val isSucceeded = row.status == BotTaskStatus.SUCCEEDED
    var steeringOpen by rememberSaveable(row.taskId, row.revision) { mutableStateOf(false) }
    var steerDraft by rememberSaveable(row.taskId, row.revision) { mutableStateOf("") }
    var sendingSteer by remember(row.taskId, row.revision) { mutableStateOf(false) }
    var steeringFailed by remember(row.taskId, row.revision) { mutableStateOf(false) }
    var steeringSubmitted by remember(row.taskId, row.revision) { mutableStateOf(false) }
    val steerScope = rememberCoroutineScope()
    var confirmingAction by remember(row.taskId, row.status, row.revision, row.retryTaskId) {
        mutableStateOf<AgentBotUiState.TaskAction?>(null)
    }

    val badgeColor = when (row.status) {
        BotTaskStatus.SUCCEEDED -> MaterialTheme.statusColors.success
        BotTaskStatus.FAILED, BotTaskStatus.CANCELLED -> MaterialTheme.statusColors.error
        BotTaskStatus.WAITING_APPROVAL, BotTaskStatus.NEEDS_USER, BotTaskStatus.UNKNOWN ->
            MaterialTheme.statusColors.warning
        else -> MaterialTheme.colorScheme.primary
    }

    Surface(
        shape = MuseShapes.semiLarge,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = MuseElevation.card,
        border = BorderStroke(
            width = MuseBorderWidth.hairline,
            color = if (isActive) {
                badgeColor.copy(alpha = MuseAlpha.disabled)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = MuseAlpha.subtleBorder)
            },
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            AgentLiveMissionHeader(
                row = row,
                badgeColor = badgeColor,
                onOpenDetails = onOpenDetails,
            )
            TaskStopStatusLine(status = row.status)
            val taskDisplay = activeVirtualDisplay?.takeIf { it.taskId == row.taskId }
            if (taskDisplay != null && onOpenVirtualDisplay != null) {
                AgentLiveMissionDisplay(taskDisplay, onOpenVirtualDisplay, showExecutionDetails)
            }
            if (showExecutionDetails) BotExecutionDetails(row.botExecutionSteps())
            AgentLiveMissionSteering(
                visible = steeringOpen && canSteer,
                draft = steerDraft,
                enabled = !sendingSteer,
                onDraftChange = {
                    steerDraft = it
                    steeringFailed = false
                    steeringSubmitted = false
                },
                onOpenVoice = onVoiceSteer?.let { open -> { open(row.taskId) } },
                submitLabel = taskSteerSubmitLabel(row.status),
                onSubmit = { content ->
                    if (!sendingSteer) {
                        sendingSteer = true
                        steerScope.launch {
                            try {
                                if (onSteer(row, content)) {
                                    steerDraft = ""
                                    steeringOpen = false
                                    steeringFailed = false
                                    steeringSubmitted = true
                                } else {
                                    steeringFailed = true
                                }
                            } finally {
                                sendingSteer = false
                            }
                        }
                    }
                },
            )
            if (steeringOpen && steeringFailed) {
                Text(
                    text = stringResource(R.string.agent_task_steering_submit_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            if (steeringSubmitted && canSteer) {
                Text(
                    stringResource(R.string.agent_task_steering_submitted),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            if (row.savedAsRoutine) {
                Text(
                    text = stringResource(R.string.agent_hub_mission_saved_routine),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.statusColors.success,
                )
            }
            TaskCardActionFeedback(row)

            AgentLiveMissionActions(
                row = row,
                canSteer = canSteer,
                isSucceeded = isSucceeded,
                onToggleSteering = {
                    steeringOpen = !steeringOpen
                    steeringSubmitted = false
                },
                onOpenSteeringQueue = { onOpenSteeringQueue(row) },
                onContinue = { confirmingAction = AgentBotUiState.TaskAction.CONTINUE },
                onRetry = { confirmingAction = AgentBotUiState.TaskAction.RETRY },
                onSaveAsRoutine = { onSaveAsRoutine(row.taskId) },
                onOpenDetails = onOpenDetails,
                onCancel = { confirmingAction = AgentBotUiState.TaskAction.CANCEL },
            )
        }
    }

    AgentLiveMissionConfirmation(
        action = confirmingAction?.takeIf { it in row.actions && row.actionFeedback?.pending != true },
        onDismiss = { confirmingAction = null },
        onContinue = { onContinue(row.taskId) },
        onRetry = { onRetry(row.taskId) },
        onCancel = { onCancel(row.taskId) },
    )
}

@Composable
private fun AgentLiveMissionHeader(
    row: AgentBotUiState.TaskRow,
    badgeColor: androidx.compose.ui.graphics.Color,
    onOpenDetails: (String) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .heightIn(min = MuseIconSizes.touchTarget)
            .clip(MuseShapes.semiLarge)
            .clickable(
                onClickLabel = stringResource(R.string.agent_task_open_details_action),
                role = Role.Button,
                onClick = { onOpenDetails(row.taskId) },
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        Icon(
            imageVector = if (row.status == BotTaskStatus.SUCCEEDED) MuseIcons.circleCheck else MuseIcons.rocket,
            contentDescription = null,
            tint = badgeColor,
            modifier = Modifier.size(MuseIconSizes.iconSmall),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = row.goal.ifBlank { stringResource(R.string.agent_screen_task_details) },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = agentTaskProgressSummary(row),
                style = MaterialTheme.typography.labelSmall,
                color = badgeColor,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = MuseIcons.chevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(MuseIconSizes.iconSmall),
        )
    }
}

@Composable
private fun AgentLiveMissionDisplay(
    display: LiveMissionProgressBus.ActiveVirtualDisplay,
    onOpen: () -> Unit,
    showExecutionDetails: Boolean,
) {
    Surface(
        shape = MuseShapes.pill,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = MuseAlpha.statusTint),
        modifier = Modifier
            .fillMaxWidth()
            .clip(MuseShapes.pill)
            .clickable(
                onClickLabel = stringResource(R.string.agent_task_open_live_display),
                role = Role.Button,
                onClick = onOpen,
            ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = MusePaddings.contentGap, vertical = MusePaddings.tightGap),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Icon(
                imageVector = MuseIcons.computer,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(MuseIconSizes.iconSmall),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.agent_task_open_live_display),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (showExecutionDetails && display.packageName.isNotBlank()) {
                    Text(
                        text = listOf(display.packageName, display.action).filter(String::isNotBlank).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(
                imageVector = MuseIcons.chevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconTiny),
            )
        }
    }
}

@Composable
private fun AgentLiveMissionSteering(
    visible: Boolean,
    draft: String,
    enabled: Boolean,
    onDraftChange: (String) -> Unit,
    onOpenVoice: (() -> Unit)?,
    submitLabel: Int,
    onSubmit: (String) -> Unit,
) {
    AnimatedVisibility(visible = visible) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        ) {
            MuseTextField(
                value = draft,
                onValueChange = onDraftChange,
                placeholder = { Text(stringResource(R.string.agent_hub_mission_steer_hint)) },
                modifier = Modifier.weight(1f),
                enabled = enabled,
                maxLines = 2,
            )
            if (onOpenVoice != null) {
                MuseTactileButton(
                    icon = MuseIcons.microphone,
                    onClick = onOpenVoice,
                    enabled = enabled,
                    contentDescription = stringResource(R.string.agent_steer_voice_title),
                )
            }
            MuseCapsuleButton(
                text = stringResource(submitLabel),
                onClick = { draft.trim().takeIf(String::isNotBlank)?.let(onSubmit) },
                enabled = enabled && draft.isNotBlank(),
                fillWidth = false,
                size = MuseButtonSize.Compact,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AgentLiveMissionActions(
    row: AgentBotUiState.TaskRow,
    canSteer: Boolean,
    isSucceeded: Boolean,
    onToggleSteering: () -> Unit,
    onOpenSteeringQueue: () -> Unit,
    onContinue: () -> Unit,
    onRetry: () -> Unit,
    onSaveAsRoutine: () -> Unit,
    onOpenDetails: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val pending = row.actionFeedback?.pending == true
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.labelVerticalGap),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
    ) {
        if (canSteer) {
            MuseCapsuleButton(
                text = stringResource(R.string.agent_hub_mission_steer),
                onClick = onToggleSteering,
                leadingIcon = MuseIcons.edit,
                variant = IosCapsuleButtonVariant.Secondary,
                fillWidth = false,
                size = MuseButtonSize.Compact,
            )
            if (row.pendingSteerCount > 0) {
                MuseCapsuleButton(
                    text = stringResource(R.string.agent_hub_mission_steered_badge, row.pendingSteerCount),
                    onClick = onOpenSteeringQueue,
                    variant = IosCapsuleButtonVariant.Secondary,
                    fillWidth = false,
                    size = MuseButtonSize.Compact,
                )
            }
        }
        if (AgentBotUiState.TaskAction.CONTINUE in row.actions) {
            MuseCapsuleButton(
                text = stringResource(R.string.agent_bot_continue),
                onClick = onContinue,
                enabled = !pending,
                leadingIcon = MuseIcons.play,
                fillWidth = false,
                size = MuseButtonSize.Compact,
            )
        } else if (row.status == BotTaskStatus.NEEDS_USER) {
            MuseCapsuleButton(
                text = stringResource(R.string.agent_task_decision_action),
                onClick = { onOpenDetails(row.taskId) },
                leadingIcon = MuseIcons.edit,
                fillWidth = false,
                size = MuseButtonSize.Compact,
            )
        }
        if (AgentBotUiState.TaskAction.RETRY in row.actions) {
            MuseCapsuleButton(
                text = stringResource(R.string.agent_screen_retry_task),
                onClick = onRetry,
                enabled = !pending,
                leadingIcon = MuseIcons.refresh,
                variant = IosCapsuleButtonVariant.Secondary,
                fillWidth = false,
                size = MuseButtonSize.Compact,
            )
        }
        row.retryTaskId?.let { retryTaskId ->
            MuseCapsuleButton(
                text = stringResource(R.string.agent_task_open_retry),
                onClick = { onOpenDetails(retryTaskId) },
                variant = IosCapsuleButtonVariant.Secondary,
                fillWidth = false,
                size = MuseButtonSize.Compact,
            )
        }
        if (AgentBotUiState.TaskAction.VERIFY in row.actions) {
            MuseCapsuleButton(
                text = stringResource(R.string.agent_screen_verify_result),
                onClick = { onOpenDetails(row.taskId) },
                leadingIcon = MuseIcons.search,
                fillWidth = false,
                size = MuseButtonSize.Compact,
            )
        }
        if (isSucceeded && !row.savedAsRoutine && !io.zer0.muse.data.agentbot.isScopedRoutineTaskLink(row.requestMessageId)) {
            MuseCapsuleButton(
                text = stringResource(R.string.agent_hub_mission_save_routine),
                onClick = onSaveAsRoutine,
                enabled = !pending,
                leadingIcon = MuseIcons.bookmark,
                variant = IosCapsuleButtonVariant.Secondary,
                fillWidth = false,
                size = MuseButtonSize.Compact,
            )
        }
        if (AgentBotUiState.TaskAction.CANCEL in row.actions) {
            MuseCapsuleButton(
                text = stringResource(R.string.agent_task_stop),
                onClick = onCancel,
                enabled = !pending,
                variant = IosCapsuleButtonVariant.Text,
                fillWidth = false,
                size = MuseButtonSize.Compact,
            )
        }
    }
}

@Composable
internal fun AgentLiveMissionConfirmation(
    action: AgentBotUiState.TaskAction?,
    onDismiss: () -> Unit,
    onContinue: () -> Unit,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
) {
    val title: Int
    val body: Int
    val confirm: Int
    val perform: () -> Unit
    when (action) {
        AgentBotUiState.TaskAction.CONTINUE -> {
            title = R.string.agent_bot_prompt_approved_retry
            body = R.string.agent_bot_continue_confirm
            confirm = R.string.agent_bot_continue
            perform = onContinue
        }
        AgentBotUiState.TaskAction.RETRY -> {
            title = R.string.agent_screen_retry_task_confirm
            body = R.string.agent_screen_retry_task_confirm_body
            confirm = R.string.agent_screen_retry_task
            perform = onRetry
        }
        AgentBotUiState.TaskAction.CANCEL -> {
            title = R.string.agent_task_stop_confirm
            body = R.string.agent_task_stop_effects
            confirm = R.string.agent_task_stop
            perform = onCancel
        }
        AgentBotUiState.TaskAction.VERIFY, null -> return
    }
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(title),
        content = {
            Text(
                text = stringResource(body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        confirmText = stringResource(confirm),
        onConfirm = {
            onDismiss()
            perform()
        },
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = onDismiss,
        destructive = action == AgentBotUiState.TaskAction.CANCEL,
    )
}

@Composable
internal fun TaskCardActionFeedback(row: AgentBotUiState.TaskRow) {
    val feedback = row.actionFeedback ?: return
    val text = when (feedback.operation) {
        AgentBotUiState.TaskCardOperation.RETRY ->
            if (feedback.pending) R.string.agent_task_retry_preparing else R.string.agent_task_retry_failed
        AgentBotUiState.TaskCardOperation.CANCEL ->
            if (feedback.pending) R.string.agent_bot_status_cancelling else R.string.agent_task_stop_failed
        AgentBotUiState.TaskCardOperation.SAVE_ROUTINE ->
            if (feedback.pending) R.string.agent_task_routine_saving else R.string.agent_task_routine_save_failed
    }
    Text(
        stringResource(text),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.labelSmall,
        color = if (feedback.pending) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
    )
}

/** Background decisions apply to the requested tool call. */
@Composable
fun AgentInlineApprovalCard(
    row: AgentBotUiState.ApprovalRow,
    onDecide: (AgentBotUiState.ApprovalRow, Boolean) -> Unit,
    onOpenTask: (String) -> Unit,
    modifier: Modifier = Modifier,
    submission: AgentApprovalFeedback.Submission? = null,
    assistantName: String = "",
    taskLabel: String = "",
    deviceLabel: String = "",
) {
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val nowMillis by produceState(System.currentTimeMillis(), row.approvalId, row.expiresAt, lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            value = System.currentTimeMillis()
            while (row.expiresAt > value) {
                delay(minOf(row.expiresAt - value, 15_000L))
                value = System.currentTimeMillis()
            }
        }
    }
    val expired = row.expiresAt > 0 && nowMillis >= row.expiresAt
    var clicked by remember(row.approvalId, row.argumentsHash, row.resourceVersion) { mutableStateOf(false) }
    LaunchedEffect(submission) {
        if (submission == AgentApprovalFeedback.Submission.FAILED) clicked = false
    }
    val effectiveSubmission = submission ?: if (clicked) AgentApprovalFeedback.Submission.SAVING else null
    val showActions = !expired && submission != AgentApprovalFeedback.Submission.RECORDED &&
        (!clicked || submission == AgentApprovalFeedback.Submission.SAVING)
    val canDecide = effectiveSubmission != AgentApprovalFeedback.Submission.SAVING

    fun decide(allow: Boolean) {
        if (row.expiresAt > 0L && System.currentTimeMillis() >= row.expiresAt) return
        if (clicked || expired || submission == AgentApprovalFeedback.Submission.SAVING ||
            submission == AgentApprovalFeedback.Submission.RECORDED
        ) return
        clicked = true
        onDecide(row, allow)
    }
    val (riskColor, riskContainer) = when (row.risk.uppercase()) {
        "HIGH", "CRITICAL" -> MaterialTheme.statusColors.error to MaterialTheme.statusColors.errorContainer
        "NORMAL" -> MaterialTheme.statusColors.warning to MaterialTheme.statusColors.warningContainer
        else -> MaterialTheme.statusColors.info to MaterialTheme.statusColors.infoContainer
    }
    Surface(
        shape = MuseShapes.semiLarge,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = MuseElevation.medium,
        border = BorderStroke(
            width = MuseBorderWidth.thin,
            color = riskColor.copy(alpha = MuseAlpha.mutedSurface),
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            AgentApprovalHeader(row = row, riskColor = riskColor, riskContainer = riskContainer, onOpenTask = onOpenTask)
            BotApprovalContext(
                toolName = row.toolName,
                preview = row.argumentsPreview,
                resourceScope = row.resourceScope,
                assistantName = assistantName,
                taskLabel = taskLabel,
                deviceLabel = deviceLabel,
            )
            AgentApprovalStatus(row.expiresAt, nowMillis, expired, effectiveSubmission)
            if (showActions) {
                AgentApprovalActions(
                    enabled = canDecide,
                    onApprove = { decide(true) },
                    onDeny = { decide(false) },
                )
            }
        }
    }
}

@Composable
private fun AgentApprovalStatus(expiresAt: Long, now: Long, expired: Boolean, submission: AgentApprovalFeedback.Submission?) {
    val text = when {
        submission == AgentApprovalFeedback.Submission.RECORDED -> return
        submission == AgentApprovalFeedback.Submission.SAVING -> stringResource(R.string.agent_approval_saving_decision)
        expired -> stringResource(R.string.agent_history_approval_expired)
        submission == AgentApprovalFeedback.Submission.FAILED -> stringResource(R.string.agent_approval_decision_save_failed)
        expiresAt > 0 -> stringResource(
            R.string.agent_screen_approval_expiry,
            DateUtils.getRelativeTimeSpanString(expiresAt, now, DateUtils.MINUTE_IN_MILLIS),
        )
        else -> return
    }
    Text(
        text,
        modifier = if (submission != null || expired) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
        style = MaterialTheme.typography.labelSmall,
        color = if (submission == AgentApprovalFeedback.Submission.FAILED && !expired) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
    )
}

@Composable
internal fun rememberApprovalReceiptEmphasis(receipt: AgentApprovalFeedback.Receipt?): State<Float> {
    val reducedMotion = MuseMotion.isReducedMotion()
    val timing = MuseMotion.tween<Float>(MuseAnimation.FAST_MS, MuseAnimation.EaseOutCubic)
    val emphasis = remember { Animatable(0f) }
    var previous by remember { mutableStateOf(receipt) }
    LaunchedEffect(receipt, reducedMotion) {
        val animate = !reducedMotion && receipt != null && receipt != previous
        previous = receipt
        emphasis.snapTo(if (animate) 1f else 0f)
        if (animate) emphasis.animateTo(0f, timing)
    }
    return emphasis.asState()
}

@Composable
fun AgentApprovalReceipt(receipt: AgentApprovalFeedback.Receipt, onDismiss: () -> Unit) {
    AgentApprovalReceipt(receipt, emphasis = null, onDismiss = onDismiss)
}

@Composable
internal fun AgentApprovalReceipt(
    receipt: AgentApprovalFeedback.Receipt,
    emphasis: State<Float>?,
    taskLabel: String = "",
    onOpenTask: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val status = when (receipt.decision) {
        AgentApprovalFeedback.Decision.ALLOWED -> R.string.agent_history_approved
        AgentApprovalFeedback.Decision.DENIED -> R.string.agent_history_denied
        AgentApprovalFeedback.Decision.EXPIRED -> R.string.agent_history_approval_expired
        AgentApprovalFeedback.Decision.INVALIDATED -> R.string.agent_history_approval_invalidated
        AgentApprovalFeedback.Decision.CANCELLED -> R.string.agent_history_approval_cancelled
        AgentApprovalFeedback.Decision.ALREADY_DECIDED -> R.string.agent_bot_error_already_decided
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.semiLarge,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = MuseElevation.medium,
    ) {
        val color = MaterialTheme.colorScheme.onSurface
        val feedback = if (emphasis == null || MuseMotion.isReducedMotion()) {
            Modifier
        } else {
            Modifier.drawBehind {
                val strength = emphasis.value
                if (strength > 0f) drawRect(color.copy(alpha = MuseAlpha.statusTint * strength))
            }
        }
        Row(
            modifier = feedback.padding(MusePaddings.contentGap),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }) {
                Text(agentApprovalToolLabel(receipt.toolName), style = MaterialTheme.typography.titleSmall)
                if (taskLabel.isNotBlank()) {
                    Text(
                        safeBotApprovalValue(taskLabel),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    stringResource(status),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (onOpenTask != null) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.agent_screen_open_task),
                        onClick = onOpenTask,
                        variant = IosCapsuleButtonVariant.Secondary,
                        fillWidth = false,
                        size = MuseButtonSize.Compact,
                        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                        labelMaxLines = 2,
                    )
                }
            }
            MuseTactileButton(
                icon = MuseIcons.x,
                contentDescription = stringResource(R.string.common_close),
                onClick = onDismiss,
                compact = true,
            )
        }
    }
}

@Composable
private fun AgentApprovalHeader(
    row: AgentBotUiState.ApprovalRow,
    riskColor: androidx.compose.ui.graphics.Color,
    riskContainer: androidx.compose.ui.graphics.Color,
    onOpenTask: (String) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        Icon(
            imageVector = MuseIcons.shieldCheck,
            contentDescription = null,
            tint = riskColor,
            modifier = Modifier.size(MuseIconSizes.iconMedium),
        )
        Text(
            text = agentApprovalToolLabel(row.toolName),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Surface(shape = MuseShapes.pill, color = riskContainer) {
            Text(
                text = agentApprovalRiskLabel(row.risk),
                style = MaterialTheme.typography.labelSmall,
                color = riskColor,
                modifier = Modifier.padding(horizontal = MusePaddings.contentGap, vertical = MusePaddings.tinyGap),
            )
        }
        MuseTactileButton(
            icon = MuseIcons.chevronRight,
            contentDescription = stringResource(R.string.agent_screen_open_task),
            onClick = { onOpenTask(row.taskId) },
            compact = true,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AgentApprovalActions(enabled: Boolean, onApprove: () -> Unit, onDeny: () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        MuseCapsuleButton(
            text = stringResource(R.string.agent_mcp_approval_allow_once),
            onClick = onApprove,
            enabled = enabled,
            leadingIcon = MuseIcons.check,
            fillWidth = false,
            size = MuseButtonSize.Compact,
        )
        MuseCapsuleButton(
            text = stringResource(R.string.agent_bot_deny),
            onClick = onDeny,
            enabled = enabled,
            variant = IosCapsuleButtonVariant.Secondary,
            fillWidth = false,
            size = MuseButtonSize.Compact,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AgentForegroundMcpApprovalCard(
    request: AgentBotUiState.ForegroundMcpApproval,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
    modifier: Modifier = Modifier,
    showExecutionDetails: Boolean = false,
    assistantName: String = "",
    taskLabel: String = "",
    deviceLabel: String = "",
    scopeText: String = "",
) {
    val localMemory = request.serverId == null && request.toolName in io.zer0.muse.tools.MemoryActions.all
    val localClipboardRead = request.serverId == null && request.toolName == "clipboard_read"
    val localDisplayChange = request.serverId == null && request.toolName == io.zer0.muse.tools.AppUiVisibilityTool.NAME
    val deadline = request.deadlineUptimeMs
    var decided by remember(request.owner, request.requestId, deadline) { mutableStateOf(false) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val seconds = deadline?.let { end ->
        androidx.compose.runtime.key(request.owner, request.requestId, end) {
            produceState(foregroundSecondsLeft(end), lifecycle) {
                lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                    while (true) {
                        val now = System.nanoTime() / 1_000_000L
                        value = foregroundSecondsLeft(end, now)
                        if (value == 0L) break
                        delay((end - now - 1L) % 1_000L + 1L)
                    }
                }
            }.value
        }
    }
    fun maySubmit() = !decided && (deadline == null || foregroundSecondsLeft(deadline) > 0L)

    val title = if (request.serverId != null) {
        R.string.agent_mcp_approval_title
    } else {
        when (request.toolName) {
            io.zer0.muse.tools.AppUiVisibilityTool.NAME -> R.string.mu316_uitool_name
            "clipboard_read" -> R.string.tool_label_clipboard_read
            "clipboard_write" -> R.string.tool_label_clipboard_write
            "set_brightness" -> R.string.tool_label_set_brightness
            "set_volume" -> R.string.tool_label_set_volume
            else -> R.string.tool_approval_title
        }
    }
    val serverName = request.serverId?.let { id ->
        io.zer0.muse.ui.screen.rememberToolServerNames()[id]?.takeUnless { it == id }
    }
    Surface(
        shape = MuseShapes.semiLarge,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = MuseElevation.medium,
        border = BorderStroke(MuseBorderWidth.thin, MaterialTheme.statusColors.warning.copy(alpha = MuseAlpha.mutedSurface)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Text(
                text = stringResource(title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            BotApprovalMeta(
                assistantName = assistantName,
                taskLabel = taskLabel,
                deviceLabel = deviceLabel,
                scopeText = scopeText,
                external = request.serverId != null,
            )
            if (request.serverId != null && showExecutionDetails) {
                Text(
                    text = stringResource(
                        R.string.agent_mcp_approval_target,
                        safeBotApprovalValue(serverName ?: request.serverId),
                        safeBotApprovalValue(request.toolName),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            } else if (serverName != null) {
                Text(
                    text = stringResource(R.string.bot_approval_destination, safeBotApprovalValue(serverName)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            val purpose = when {
                localMemory -> request.purpose
                localDisplayChange || request.serverId != null -> safeBotApprovalValue(request.purpose)
                localClipboardRead -> stringResource(R.string.tool_clipboard_approval_read)
                request.toolName == "clipboard_write" -> stringResource(R.string.tool_clipboard_approval_write)
                else -> ""
            }
            if (purpose.isNotEmpty()) {
                Text(
                    text = purpose,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (localMemory) {
                Text(
                    text = request.argumentsJson,
                    modifier = Modifier.heightIn(max = MuseIconSizes.touchTarget * 4).verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            } else if (!localDisplayChange && (request.serverId != null || !request.toolName.startsWith("clipboard_"))) {
                BotApprovalContext(
                    toolName = request.toolName,
                    preview = request.argumentsJson,
                    external = request.serverId != null,
                    showMeta = false,
                )
            }
            if (!decided && seconds != null) {
                Text(
                    text = if (seconds == 0L) {
                        stringResource(R.string.agent_history_approval_expired)
                    } else {
                        stringResource(R.string.tool_approval_countdown, seconds.toInt())
                    },
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = if (seconds <= 10L) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (decided) {
                Text(
                    text = stringResource(R.string.agent_approval_saving_decision),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                MuseCapsuleButton(
                    text = stringResource(R.string.agent_mcp_approval_allow_once),
                    labelMaxLines = 3,
                    enabled = !decided && seconds != 0L,
                    onClick = {
                        if (maySubmit()) {
                            decided = true
                            onApprove()
                        }
                    },
                    leadingIcon = MuseIcons.check,
                    fillWidth = false,
                    size = MuseButtonSize.Compact,
                )
                MuseCapsuleButton(
                    text = stringResource(R.string.agent_mcp_approval_reject),
                    labelMaxLines = 3,
                    enabled = !decided && seconds != 0L,
                    onClick = {
                        if (maySubmit()) {
                            decided = true
                            onDeny()
                        }
                    },
                    variant = IosCapsuleButtonVariant.Secondary,
                    fillWidth = false,
                    size = MuseButtonSize.Compact,
                )
            }
        }
    }
}

/** 3. 可点选后续建议 / 决策卡片：轻点选项即自动发送继续推进。 */
@Composable
fun AgentChoiceCard(
    card: AgentBotUiState.MessageCardUi,
    onSelectOption: (String, AgentStreamCoordinator.ChoiceOption) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (card.options.isEmpty()) return
    val isResolved = card.status == BotCardStatus.RESOLVED

    Surface(
        shape = MuseShapes.semiLarge,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = MuseBorderWidth.hairline,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = MuseAlpha.subtleBorder),
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            if (card.title.isNotBlank()) {
                Text(
                    text = card.title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            card.options.forEachIndexed { index, option ->
                val selected = isResolved && card.selectedOptionId == option.id
                if (index > 0) {
                    MuseDivider(startIndent = MuseElevation.none)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MuseShapes.small)
                        .clickable(enabled = !isResolved) { onSelectOption(card.cardId, option) }
                        .padding(vertical = MusePaddings.contentGap, horizontal = MusePaddings.tightGap),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                ) {
                    Text(
                        text = option.label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else if (isResolved) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Surface(
                        shape = CircleShape,
                        color = if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = MuseAlpha.subtleBorder)
                        },
                        modifier = Modifier.size(MuseIconSizes.icon),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (selected) MuseIcons.check else MuseIcons.arrowRight,
                                contentDescription = if (selected) {
                                    stringResource(R.string.agent_hub_choice_selected)
                                } else {
                                    null
                                },
                                tint = if (selected) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                },
                                modifier = Modifier.size(MuseIconSizes.iconTiny),
                            )
                        }
                    }
                }
            }
        }
    }
}

internal const val AGENT_CUE_FOLLOWUP_PILL_TAG = "agent-cue-followup-pill"

/** 底部浮岛 1 行可跟进轻胶囊（方案 A）：常驻输入栏上方拇指热区，点击原地弹出完整处理 Sheet。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AgentCueFollowUpPillDock(
    cueCards: List<AgentBotUiState.MessageCardUi>,
    onSelectAction: (String, AgentStreamCoordinator.ChoiceOption) -> Unit,
    onDismiss: (String) -> Unit,
    modifier: Modifier = Modifier,
    alignedWidthPx: Int = 0,
) {
    val activeCue = cueCards.firstOrNull()
    var sheetCardId by remember { mutableStateOf<String?>(null) }
    val sheetCard = cueCards.firstOrNull { it.cardId == sheetCardId }
    val colors = MaterialTheme.colorScheme
    val accent = io.zer0.muse.ui.theme.LocalMuseAccentColors.current.accent
    val compact = LocalAgentCompactConversation.current
    val sidePadding = if (compact) MusePaddings.tightGap else MusePaddings.inputIslandHorizontal

    androidx.compose.animation.AnimatedVisibility(
        visible = activeCue != null,
        enter = MuseMotion.expandFadeEnter(MuseAnimation.FAST_MS),
        exit = MuseMotion.expandFadeExit(MuseAnimation.FAST_MS),
        modifier = modifier.fillMaxWidth(),
    ) {
        if (activeCue != null) {
            val title = activeCue.title.ifBlank { stringResource(R.string.agent_hub_cue_briefing_title) }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                    .padding(vertical = MuseSpacing.xxs),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = io.zer0.muse.ui.theme.MuseShapes.semiLarge,
                    color = colors.surface,
                    border = BorderStroke(MuseBorderWidth.hairline, accent.copy(alpha = 0.28f)),
                    shadowElevation = MuseElevation.low,
                    modifier = Modifier
                        .layout { measurable, constraints ->
                            val maximum = (constraints.maxWidth - sidePadding.roundToPx() * 2).coerceAtLeast(0)
                            val exact = (alignedWidthPx.takeIf { it > 0 } ?: maximum).coerceAtMost(maximum)
                            val child = measurable.measure(constraints.copy(minWidth = exact, maxWidth = exact))
                            layout(child.width, child.height) { child.placeRelative(0, 0) }
                        }
                        .heightIn(min = MuseIconSizes.touchTarget)
                        .testTag(AGENT_CUE_FOLLOWUP_PILL_TAG)
                        .clip(io.zer0.muse.ui.theme.MuseShapes.semiLarge)
                        .clickable(
                            role = androidx.compose.ui.semantics.Role.Button,
                            onClick = { sheetCardId = activeCue.cardId },
                        ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = MuseSpacing.md, end = MuseSpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        Icon(
                            imageVector = MuseIcons.sparkle,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(MuseIconSizes.iconSmallTiny),
                        )
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (cueCards.size > 1) {
                            Box(
                                modifier = Modifier
                                    .clip(io.zer0.muse.ui.theme.MuseShapes.pill)
                                    .background(colors.surfaceContainerHigh)
                                    .padding(horizontal = MuseSpacing.xs, vertical = MuseSpacing.xxs),
                            ) {
                                Text(
                                    text = "+${cueCards.size - 1}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                        IconButton(
                            onClick = { onDismiss(activeCue.cardId) },
                            modifier = Modifier.size(MuseIconSizes.touchTarget),
                        ) {
                            Icon(
                                imageVector = MuseIcons.x,
                                contentDescription = stringResource(R.string.common_close),
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(MuseIconSizes.iconTiny),
                            )
                        }
                    }
                }
            }
        }
    }

    if (sheetCard != null) {
        io.zer0.muse.ui.common.form.MuseBottomSheet(
            onDismissRequest = { sheetCardId = null },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.sm)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    Icon(
                        imageVector = MuseIcons.sparkle,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(MuseIconSizes.iconSmall),
                    )
                    Text(
                        text = sheetCard.title.ifBlank { stringResource(R.string.agent_hub_cue_briefing_title) },
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (sheetCard.subtitle.isNotBlank()) {
                    Text(
                        text = sheetCard.subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    sheetCard.options.forEachIndexed { idx, action ->
                        MuseCapsuleButton(
                            text = action.label,
                            onClick = {
                                sheetCardId = null
                                onSelectAction(sheetCard.cardId, action)
                            },
                            variant = if (idx == 0) IosCapsuleButtonVariant.Primary else IosCapsuleButtonVariant.Secondary,
                            fillWidth = false,
                            size = MuseButtonSize.Medium,
                        )
                    }
                    MuseCapsuleButton(
                        text = stringResource(R.string.common_close),
                        onClick = {
                            val id = sheetCard.cardId
                            sheetCardId = null
                            onDismiss(id)
                        },
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                        size = MuseButtonSize.Medium,
                    )
                }
            }
        }
    }
}

/** 4. 主动简报 / 建议行动卡（Cue Briefing）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AgentCueBriefingCard(
    card: AgentBotUiState.MessageCardUi,
    onSelectAction: (String, AgentStreamCoordinator.ChoiceOption) -> Unit,
    onDismiss: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = MuseShapes.semiLarge,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = MuseAlpha.statusTint),
        border = BorderStroke(
            width = MuseBorderWidth.hairline,
            color = MaterialTheme.colorScheme.primary.copy(alpha = MuseAlpha.handle),
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.labelVerticalGap),
            ) {
                Icon(
                    imageVector = MuseIcons.sun,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                )
                Text(
                    text = card.title.ifBlank { stringResource(R.string.agent_hub_cue_briefing_title) },
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                MuseTactileButton(
                    icon = MuseIcons.x,
                    contentDescription = stringResource(R.string.common_close),
                    onClick = { onDismiss(card.cardId) },
                    compact = true,
                )
            }
            if (card.subtitle.isNotBlank()) {
                Text(
                    text = card.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (card.options.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                ) {
                    card.options.forEach { action ->
                        MuseCapsuleButton(
                            text = action.label,
                            onClick = { onSelectAction(card.cardId, action) },
                            variant = IosCapsuleButtonVariant.Secondary,
                            fillWidth = false,
                            size = MuseButtonSize.Compact,
                        )
                    }
                }
            }
        }
    }
}

/** 5. 流内富产物 / 暂存工作区变更交付卡。 */
@Composable
fun AgentArtifactDeliveryCard(
    candidate: AgentBotUiState.CandidateRow,
    onOpen: (String) -> Unit,
    onDiscard: suspend (String) -> Boolean,
    modifier: Modifier = Modifier,
) {
    var confirmDiscard by remember(candidate.stagedId) { mutableStateOf(false) }
    if (confirmDiscard) {
        WorkbenchDeleteDialog(
            targetId = candidate.stagedId,
            title = stringResource(R.string.agent_bot_discard),
            itemName = candidate.targetRef,
            delete = { onDiscard(candidate.stagedId) },
            onDismiss = { confirmDiscard = false },
        )
    }
    Surface(
        shape = MuseShapes.semiLarge,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = MuseBorderWidth.hairline,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = MuseAlpha.subtleBorder),
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MusePaddings.cardInner),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Box(
                modifier = Modifier
                    .size(MuseIconSizes.topBarSolid)
                    .clip(MuseShapes.medium)
                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = MuseAlpha.subtleBorder)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = MuseIcons.fileText,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                )
            }
            Text(
                text = candidate.targetRef,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            MuseCapsuleButton(
                text = stringResource(R.string.agent_screen_open_artifact),
                onClick = { onOpen(candidate.stagedId) },
                variant = IosCapsuleButtonVariant.Secondary,
                fillWidth = false,
                size = MuseButtonSize.Compact,
            )
            MuseTactileButton(
                icon = MuseIcons.trash,
                contentDescription = stringResource(R.string.agent_bot_discard),
                onClick = { confirmDiscard = true },
                compact = true,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AgentReconnectCard(
    card: AgentBotUiState.MessageCardUi,
    fixActions: Map<ReconnectActionKind, () -> Unit>,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    feedback: AgentReconnectFeedback.CardState? = null,
) {
    val payload = remember(card.payloadJson) { ReconnectCardPayload.decode(card.payloadJson) }
    val reason = payload?.reason?.takeIf { it.isNotBlank() } ?: card.subtitle
    val repairAction = when (card.reconnectTarget) {
        ReconnectTarget.COMPUTE_NODE -> ReconnectActionKind.COMPUTE_NODE
        ReconnectTarget.TASK -> payload?.taskRepairAction()
        null -> null
    }
    val onFix = repairAction?.let(fixActions::get)
    val enabled = feedback?.pending != true
    var confirmRetry by rememberSaveable(card.cardId, card.updatedAt) { mutableStateOf(false) }
    Surface(
        shape = MuseShapes.semiLarge,
        color = MaterialTheme.statusColors.warningContainer.copy(alpha = MuseAlpha.statusTint),
        border = BorderStroke(
            width = MuseBorderWidth.thin,
            color = MaterialTheme.statusColors.warning.copy(alpha = MuseAlpha.handle),
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                Icon(
                    imageVector = MuseIcons.wrench,
                    contentDescription = null,
                    tint = MaterialTheme.statusColors.warning,
                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                )
                Text(
                    text = if (card.reconnectTarget == ReconnectTarget.COMPUTE_NODE) {
                        stringResource(R.string.agent_reconnect_node_title)
                    } else {
                        card.title.ifBlank { stringResource(R.string.agent_reconnect_title) }
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                MuseTactileButton(
                    icon = MuseIcons.x,
                    contentDescription = stringResource(R.string.agent_reconnect_dismiss_cd),
                    onClick = onDismiss,
                    enabled = enabled,
                    compact = true,
                )
            }
            if (reason.isNotBlank()) {
                Text(
                    text = reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ReconnectCardStatus(feedback)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                if (onFix != null) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.agent_reconnect_fix),
                        onClick = onFix,
                        enabled = enabled,
                        leadingIcon = MuseIcons.wrench,
                        fillWidth = false,
                        size = MuseButtonSize.Compact,
                    )
                }
                val action = when (card.reconnectTarget) {
                    ReconnectTarget.TASK -> R.string.agent_screen_retry_task
                    ReconnectTarget.COMPUTE_NODE -> R.string.agent_reconnect_check_connection
                    null -> null
                }
                if (action != null) {
                    MuseCapsuleButton(
                        text = stringResource(action),
                        onClick = {
                            if (card.reconnectTarget == ReconnectTarget.TASK) confirmRetry = true else onRetry()
                        },
                        enabled = enabled,
                        variant = if (onFix != null) IosCapsuleButtonVariant.Secondary else IosCapsuleButtonVariant.Primary,
                        leadingIcon = MuseIcons.refresh,
                        fillWidth = false,
                        size = MuseButtonSize.Compact,
                    )
                }
            }
        }
    }
    if (enabled && confirmRetry) {
        AgentLiveMissionConfirmation(
            action = AgentBotUiState.TaskAction.RETRY,
            onDismiss = { confirmRetry = false },
            onContinue = {},
            onRetry = onRetry,
            onCancel = {},
        )
    }
}

@Composable
private fun ReconnectCardStatus(state: AgentReconnectFeedback.CardState?) {
    val label = when (state) {
        AgentReconnectFeedback.CardState.CHECKING -> R.string.agent_reconnect_checking
        AgentReconnectFeedback.CardState.QUEUING -> R.string.agent_reconnect_queuing
        AgentReconnectFeedback.CardState.DISMISSING -> return
        AgentReconnectFeedback.CardState.NODE_OFFLINE -> R.string.agent_reconnect_still_offline
        AgentReconnectFeedback.CardState.NODE_UNAVAILABLE -> R.string.agent_reconnect_node_unavailable
        AgentReconnectFeedback.CardState.TASK_UNAVAILABLE -> R.string.agent_reconnect_task_unavailable
        AgentReconnectFeedback.CardState.CHANGED -> R.string.agent_reconnect_changed
        AgentReconnectFeedback.CardState.RETRY_FAILED -> R.string.agent_reconnect_attempt_failed
        AgentReconnectFeedback.CardState.DISMISS_FAILED -> R.string.agent_reconnect_dismiss_failed
        null -> return
    }
    Text(
        stringResource(label),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodySmall,
        color = if (state.pending) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
    )
}

@Composable
fun AgentReconnectReceipt(receipt: AgentReconnectFeedback.Receipt, onOpenTask: (String) -> Unit, onDismiss: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.semiLarge,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = MuseElevation.medium,
    ) {
        Column(Modifier.padding(MusePaddings.contentGap)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val label = when (receipt) {
                    AgentReconnectFeedback.Receipt.NodeOnline -> R.string.agent_reconnect_online
                    is AgentReconnectFeedback.Receipt.TaskQueued -> R.string.agent_reconnect_queued
                }
                Text(
                    stringResource(label),
                    modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium,
                )
                MuseTactileButton(
                    icon = MuseIcons.x,
                    onClick = onDismiss,
                    contentDescription = stringResource(R.string.common_close),
                    compact = true,
                )
            }
            if (receipt is AgentReconnectFeedback.Receipt.TaskQueued) {
                MuseCapsuleButton(
                    text = stringResource(R.string.agent_task_open_retry),
                    onClick = { onOpenTask(receipt.taskId) },
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                    size = MuseButtonSize.Compact,
                )
            }
        }
    }
}

/** 7. 新跟进项确认卡：批准后才开始在后台巡检，避免模型自说自话建任务。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AgentWatcherConfirmCard(
    card: AgentBotUiState.MessageCardUi,
    onSelectOption: (String, AgentStreamCoordinator.ChoiceOption) -> Unit,
    onDismiss: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isResolved = card.status == BotCardStatus.RESOLVED
    val watcherDetails = remember(card.cardId, card.options) {
        val json = card.options.firstOrNull()?.prompt
            ?.let { runCatching { kotlinx.serialization.json.Json.parseToJsonElement(it).jsonObject }.getOrNull() }
        val target = json?.get("computeTarget")?.jsonPrimitive?.contentOrNull.orEmpty()
        val interval = json?.get("intervalMinutes")?.jsonPrimitive?.intOrNull
        val kind = json?.get("scriptKind")?.jsonPrimitive?.contentOrNull.orEmpty()
        val script = json?.get("script")?.jsonPrimitive?.contentOrNull.orEmpty()
        val webhook = json?.get("webhookUrl")?.jsonPrimitive?.contentOrNull.orEmpty()
        val destination = runCatching { android.net.Uri.parse(webhook).host.orEmpty() }.getOrDefault("")
        listOf(target, interval?.toString().orEmpty(), script, destination, kind)
    }
    var scriptExpanded by rememberSaveable(card.cardId) { mutableStateOf(false) }
    Surface(
        shape = MuseShapes.semiLarge,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = MuseAlpha.statusTint),
        border = BorderStroke(
            width = MuseBorderWidth.hairline,
            color = MaterialTheme.colorScheme.primary.copy(alpha = MuseAlpha.handle),
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            WatcherConfirmHeader(card = card, onDismiss = onDismiss)
            WatcherConfirmDetails(
                card = card,
                watcherDetails = watcherDetails,
                scriptExpanded = scriptExpanded,
                onToggleScript = { scriptExpanded = !scriptExpanded },
            )
            WatcherConfirmOptions(
                card = card,
                isResolved = isResolved,
                onSelectOption = onSelectOption,
            )
        }
    }
}

@Composable
private fun WatcherConfirmHeader(card: AgentBotUiState.MessageCardUi, onDismiss: (String) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        Icon(
            imageVector = MuseIcons.timer,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(MuseIconSizes.iconMedium),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = card.title.ifBlank { stringResource(R.string.agent_watcher_confirm_card_title) },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.agent_watcher_confirm_badge),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        MuseTactileButton(
            icon = MuseIcons.x,
            contentDescription = stringResource(R.string.agent_watcher_confirm_dismiss_cd),
            onClick = { onDismiss(card.cardId) },
            compact = true,
        )
    }
}

@Composable
private fun WatcherConfirmDetails(
    card: AgentBotUiState.MessageCardUi,
    watcherDetails: List<String>,
    scriptExpanded: Boolean,
    onToggleScript: () -> Unit,
) {
    if (card.subtitle.isNotBlank()) {
        Text(
            text = card.subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
        )
    }
    val intervalMinutes = watcherDetails[1].toIntOrNull()
    Text(
        text = stringResource(
            R.string.agent_watcher_confirm_schedule,
            intervalMinutes ?: AgentWatcherEngine.DEFAULT_INTERVAL_MINUTES,
            stringResource(
                if (watcherDetails[0].equals("cloud", ignoreCase = true)) {
                    R.string.agent_follow_up_watcher_target_cloud
                } else {
                    R.string.agent_follow_up_watcher_target_local
                },
            ),
        ),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val isGitHub = watcherDetails[4] == io.zer0.muse.data.agentbot.GitHubPullRequestWatcher.KIND
    val hasExternalWebhook = watcherDetails[0].equals("cloud", ignoreCase = true) && watcherDetails[3].isNotBlank()
    Text(
        text = when {
            isGitHub -> stringResource(R.string.github_pr_watcher_confirmation)
            hasExternalWebhook -> stringResource(R.string.agent_watcher_confirm_notification, watcherDetails[3])
            else -> stringResource(R.string.agent_watcher_confirm_notification_app)
        },
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (!isGitHub && watcherDetails[2].isNotBlank()) {
        MuseCapsuleButton(
            text = stringResource(
                if (scriptExpanded) R.string.agent_watcher_confirm_hide_script else R.string.agent_watcher_confirm_show_script,
            ),
            onClick = onToggleScript,
            variant = IosCapsuleButtonVariant.Text,
            fillWidth = false,
            size = MuseButtonSize.Compact,
        )
        if (scriptExpanded) {
            Text(
                text = watcherDetails[2],
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (!isGitHub) {
        Text(
            text = stringResource(R.string.agent_watcher_confirm_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WatcherConfirmOptions(
    card: AgentBotUiState.MessageCardUi,
    isResolved: Boolean,
    onSelectOption: (String, AgentStreamCoordinator.ChoiceOption) -> Unit,
) {
    if (card.options.isEmpty()) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.labelVerticalGap),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
    ) {
        card.options.forEachIndexed { index, option ->
            MuseCapsuleButton(
                text = option.label,
                onClick = { onSelectOption(card.cardId, option) },
                enabled = !isResolved,
                leadingIcon = if (index == 0) MuseIcons.check else null,
                variant = if (index == 0) IosCapsuleButtonVariant.Primary else IosCapsuleButtonVariant.Text,
                fillWidth = false,
                size = MuseButtonSize.Compact,
            )
        }
    }
}

@Composable
internal fun agentTaskProgressSummary(row: AgentBotUiState.TaskRow): String {
    val status = row.needsUser?.let { agentPromptLabel(it) } ?: agentStatusLabel(row.status)
    val note = remember(row.note) { ToolDataPrivacy.redactText(row.note).trim() }
    return if (note.isBlank() || note == status) status else "$status · $note"
}

@Composable
internal fun agentStatusLabel(status: String): String = when (status) {
    BotTaskStatus.QUEUED -> stringResource(R.string.agent_bot_status_queued)
    BotTaskStatus.RUNNING -> stringResource(R.string.agent_bot_status_running)
    BotTaskStatus.REVIEWING -> stringResource(R.string.agent_bot_status_reviewing)
    BotTaskStatus.WAITING_APPROVAL -> stringResource(R.string.agent_bot_status_waiting_approval)
    BotTaskStatus.WAITING_RESOURCE -> stringResource(R.string.agent_bot_status_waiting_resource)
    BotTaskStatus.CANCEL_REQUESTED -> stringResource(R.string.agent_bot_status_cancelling)
    BotTaskStatus.SUCCEEDED -> stringResource(R.string.common_done)
    BotTaskStatus.PARTIAL -> stringResource(R.string.agent_bot_status_partial)
    BotTaskStatus.FAILED -> stringResource(R.string.agent_bot_status_failed)
    BotTaskStatus.CANCELLED -> stringResource(R.string.agent_bot_status_cancelled)
    BotTaskStatus.NEEDS_USER -> stringResource(R.string.agent_bot_status_needs_user)
    BotTaskStatus.UNKNOWN -> stringResource(R.string.agent_bot_status_unknown)
    else -> stringResource(R.string.agent_bot_status_unknown)
}

@Composable
internal fun agentApprovalRiskLabel(risk: String): String = when (risk.uppercase()) {
    "LOW" -> stringResource(R.string.agent_screen_risk_low)
    "NORMAL" -> stringResource(R.string.agent_screen_risk_standard)
    "HIGH" -> stringResource(R.string.agent_screen_risk_high)
    "CRITICAL" -> stringResource(R.string.agent_screen_risk_critical)
    else -> stringResource(R.string.agent_screen_risk_unknown)
}

@Composable
internal fun agentApprovalToolLabel(toolName: String): String = when (toolName) {
    WorkspaceTool.NAME_WRITE -> stringResource(R.string.agent_screen_tool_write)
    WorkspaceTool.NAME_EDIT -> stringResource(R.string.agent_screen_tool_edit)
    WorkspaceTool.NAME_DELETE -> stringResource(R.string.agent_screen_tool_delete)
    WorkspaceTool.NAME_MKDIR -> stringResource(R.string.agent_screen_tool_create_folder)
    WorkspaceTool.NAME_MOVE -> stringResource(R.string.agent_screen_tool_move)
    WorkspaceTool.NAME_COPY -> stringResource(R.string.agent_screen_tool_copy)
    WorkspaceTool.NAME_LIST -> stringResource(R.string.agent_screen_tool_list)
    WorkspaceTool.NAME_READ -> stringResource(R.string.agent_screen_tool_read)
    WorkspaceTool.NAME_GREP -> stringResource(R.string.agent_screen_tool_search)
    WorkspaceTool.NAME_MOUNTS -> stringResource(R.string.agent_screen_tool_mounts)
    "send_sms" -> stringResource(R.string.tool_label_send_sms)
    "clipboard_read" -> stringResource(R.string.tool_label_clipboard_read)
    "clipboard_write" -> stringResource(R.string.tool_label_clipboard_write)
    "set_brightness" -> stringResource(R.string.tool_label_set_brightness)
    "set_volume" -> stringResource(R.string.tool_label_set_volume)
    else -> safeBotApprovalValue(toolName.replace('_', ' '))
}

@Composable
internal fun agentPromptLabel(prompt: AgentBotPrompt): String = when (prompt) {
    AgentBotPrompt.APPROVED_AWAITING_RETRY -> stringResource(R.string.agent_bot_prompt_approved_retry)
    AgentBotPrompt.NEEDS_DECISION -> stringResource(R.string.agent_bot_status_needs_user)
    AgentBotPrompt.VERIFY_RESULT -> stringResource(R.string.agent_bot_prompt_verify_result)
}
