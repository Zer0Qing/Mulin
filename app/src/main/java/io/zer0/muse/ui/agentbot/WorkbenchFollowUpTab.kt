package io.zer0.muse.ui.agentbot

import android.text.format.DateUtils
import android.view.Display
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.automation.AutomationRuntime
import io.zer0.muse.automation.ui.VirtualDisplayHandoffPanel
import io.zer0.muse.automation.vdisplay.UiAgentDisplayControl
import io.zer0.muse.automation.vdisplay.VirtualDisplayHandoffRegistry
import io.zer0.muse.data.agentbot.AgentBotProjection
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.AgentGoalEntity
import io.zer0.muse.data.agentbot.AgentGoalMilestone
import io.zer0.muse.data.agentbot.AgentGoalStatus
import io.zer0.muse.data.agentbot.AgentWatcherEntity
import io.zer0.muse.data.agentbot.AgentWatcherStatus
import io.zer0.muse.data.agentbot.BotCardKind
import io.zer0.muse.data.agentbot.BotCardStatus
import io.zer0.muse.data.agentbot.GitHubPullRequestWatcher
import io.zer0.muse.data.agentbot.LiveMissionProgressBus
import io.zer0.muse.data.agentbot.ReconnectActionKind
import io.zer0.muse.data.agentbot.isWaitingForRemoteStop
import io.zer0.muse.tools.ToolDataPrivacy
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.SectionLabel
import io.zer0.muse.ui.common.state.MuseProgressBar
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.semiLarge
import io.zer0.muse.ui.theme.statusColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private const val FOLLOW_UP_TAG = "WorkbenchFollowUpTab"

private val followUpJson = Json { ignoreUnknownKeys = true }

@Composable
fun WorkbenchFollowUpTab(
    projection: AgentBotProjection?,
    showExecutionDetails: Boolean,
    watchers: List<AgentWatcherEntity>,
    githubScheduleEnabled: Boolean,
    goals: List<AgentGoalEntity>,
    sandboxLogs: List<LiveMissionProgressBus.SandboxLogLine>,
    activeVirtualDisplays: List<LiveMissionProgressBus.ActiveVirtualDisplay>,
    onOpenLiveDisplay: (LiveMissionProgressBus.ActiveVirtualDisplay) -> Unit,
    onOpenTask: (String) -> Unit,
    onSteerTask: suspend (AgentBotUiState.TaskRow, String) -> Boolean,
    onOpenSteeringQueue: (AgentBotUiState.TaskRow) -> Unit,
    onVoiceSteerTask: (String) -> Unit,
    onSaveTaskAsRoutine: (String) -> Unit,
    onContinueTask: (String) -> Unit,
    onRetryTask: (String) -> Unit,
    onCancelTask: (String) -> Unit,
    approvalFeedback: AgentApprovalFeedback,
    onDismissApprovalReceipt: (AgentApprovalFeedback.Receipt) -> Unit,
    onDecideApproval: (AgentBotUiState.ApprovalRow, Boolean) -> Unit,
    onClearSandboxLogs: () -> Unit,
    watcherFeedback: AgentWatcherFeedback,
    onWatcherAction: (AgentWatcherEntity, WatcherCardAction) -> Unit,
    onDismissEndedWatcher: (AgentWatcherFeedback.EndedReceipt) -> Unit,
    onToggleGoalMilestone: (goalId: String, milestoneId: String, done: Boolean) -> Unit,
    onRefineGoalInChat: (goalId: String, title: String) -> Unit,
    reconnectFeedback: AgentReconnectFeedback,
    reconnectFixActions: Map<ReconnectActionKind, () -> Unit>,
    onRetryReconnect: (AgentBotUiState.MessageCardUi) -> Unit,
    onDismissReconnect: (AgentBotUiState.MessageCardUi) -> Unit,
    onDismissReconnectReceipt: (AgentReconnectFeedback.Receipt) -> Unit,
    modifier: Modifier = Modifier,
    showEmptyTasks: Boolean = true,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.sectionGap),
    ) {
        WorkbenchPendingSection(
            projection = projection,
            onOpenTask = onOpenTask,
            approvalFeedback = approvalFeedback,
            onDismissApprovalReceipt = onDismissApprovalReceipt,
            onDecideApproval = onDecideApproval,
            reconnectFeedback = reconnectFeedback,
            reconnectFixActions = reconnectFixActions,
            onRetryReconnect = onRetryReconnect,
            onDismissReconnect = onDismissReconnect,
            onDismissReconnectReceipt = onDismissReconnectReceipt,
        )
        WorkbenchLiveSection(
            projection = projection,
            showExecutionDetails = showExecutionDetails,
            sandboxLogs = sandboxLogs,
            activeVirtualDisplays = activeVirtualDisplays,
            onOpenLiveDisplay = onOpenLiveDisplay,
            onOpenTask = onOpenTask,
            onSteerTask = onSteerTask,
            onOpenSteeringQueue = onOpenSteeringQueue,
            onVoiceSteerTask = onVoiceSteerTask,
            onSaveTaskAsRoutine = onSaveTaskAsRoutine,
            onContinueTask = onContinueTask,
            onRetryTask = onRetryTask,
            onCancelTask = onCancelTask,
            onClearSandboxLogs = onClearSandboxLogs,
            showEmptyTasks = showEmptyTasks,
        )
        if (watchers.isNotEmpty() || watcherFeedback.ended != null) {
            WorkbenchWatchersSection(
                watchers = watchers,
                githubScheduleEnabled = githubScheduleEnabled,
                feedback = watcherFeedback,
                onAction = onWatcherAction,
                onDismissEnded = onDismissEndedWatcher,
            )
        }
        if (goals.isNotEmpty()) WorkbenchGoalsSection(goals, onToggleGoalMilestone, onRefineGoalInChat)
    }
}

@Composable
private fun WorkbenchPendingSection(
    projection: AgentBotProjection?,
    onOpenTask: (String) -> Unit,
    approvalFeedback: AgentApprovalFeedback,
    onDismissApprovalReceipt: (AgentApprovalFeedback.Receipt) -> Unit,
    onDecideApproval: (AgentBotUiState.ApprovalRow, Boolean) -> Unit,
    reconnectFeedback: AgentReconnectFeedback,
    reconnectFixActions: Map<ReconnectActionKind, () -> Unit>,
    onRetryReconnect: (AgentBotUiState.MessageCardUi) -> Unit,
    onDismissReconnect: (AgentBotUiState.MessageCardUi) -> Unit,
    onDismissReconnectReceipt: (AgentReconnectFeedback.Receipt) -> Unit,
) {
    val approvals = projection?.pendingApprovals.orEmpty()
    val reconnectCards = projection?.cards.orEmpty().filter { card ->
        card.kind == BotCardKind.RECONNECT && card.status == BotCardStatus.ACTIVE
    }
    val receipt = approvalFeedback.receipt
    val receiptEmphasis = key(projection?.assistantId, projection?.sessionId) { rememberApprovalReceiptEmphasis(receipt) }
    val reconnectReceipt = reconnectFeedback.receipt
    if (approvals.isEmpty() && reconnectCards.isEmpty() && receipt == null && reconnectReceipt == null) return

    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
        if (approvals.isNotEmpty() || reconnectCards.isNotEmpty()) {
            SectionLabel(text = stringResource(R.string.agent_follow_up_pending_title))
        }
        receipt?.let {
            AgentApprovalReceipt(
                receipt = it,
                emphasis = receiptEmphasis,
                taskLabel = projection?.taskRows?.firstOrNull { row -> row.taskId == it.taskId }?.goal.orEmpty(),
                onOpenTask = it.taskId.takeIf(String::isNotBlank)?.let { tid -> { onOpenTask(tid) } },
            ) { onDismissApprovalReceipt(it) }
        }
        approvals.forEach { approval ->
            AgentInlineApprovalCard(
                row = approval,
                onDecide = onDecideApproval,
                submission = approvalFeedback.submissions[approval.approvalId],
                onOpenTask = onOpenTask,
                taskLabel = projection?.taskRows?.firstOrNull { row -> row.taskId == approval.taskId }?.goal.orEmpty(),
                deviceLabel = approval.executionDevice?.let { approvalDeviceLabel(it) }.orEmpty(),
            )
        }
        reconnectReceipt?.let { AgentReconnectReceipt(it, onOpenTask) { onDismissReconnectReceipt(it) } }
        reconnectCards.forEach { card ->
            AgentReconnectCard(
                card = card,
                fixActions = reconnectFixActions,
                feedback = reconnectFeedback.cards[card.cardId],
                onRetry = { onRetryReconnect(card) },
                onDismiss = { onDismissReconnect(card) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorkbenchWatchersSection(
    watchers: List<AgentWatcherEntity>,
    githubScheduleEnabled: Boolean,
    feedback: AgentWatcherFeedback,
    onAction: (AgentWatcherEntity, WatcherCardAction) -> Unit,
    onDismissEnded: (AgentWatcherFeedback.EndedReceipt) -> Unit,
) {
    val nowMillis by produceState(System.currentTimeMillis(), watchers.isNotEmpty()) {
        while (watchers.isNotEmpty()) {
            value = System.currentTimeMillis()
            delay(30_000L)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
        feedback.ended?.let { receipt ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = MusePaddings.contentGap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.agent_watcher_ended_receipt, receipt.title),
                    modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                MuseTactileButton(
                    icon = MuseIcons.x,
                    contentDescription = stringResource(R.string.common_close),
                    onClick = { onDismissEnded(receipt) },
                    compact = true,
                )
            }
        }
        if (watchers.isNotEmpty()) {
            Ui106BotDeskSurface {
                Ui106BotDeskDisclosure(title = stringResource(R.string.agent_follow_up_watchers_title)) {
                    Column(
                        Modifier.padding(MusePaddings.contentGap),
                        verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                    ) {
                        watchers.forEach { watcher ->
                            key(watcher.watcherId, watcher.originSessionId, watcher.createdAt) {
                                WatcherCard(
                                    watcher = watcher,
                                    githubScheduleEnabled = githubScheduleEnabled,
                                    nowMillis = nowMillis,
                                    feedback = feedback.actions[watcher.watcherId],
                                    onAction = { onAction(watcher, it) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun WatcherCard(
    watcher: AgentWatcherEntity,
    githubScheduleEnabled: Boolean,
    nowMillis: Long,
    feedback: AgentWatcherFeedback.ActionState?,
    onAction: (WatcherCardAction) -> Unit,
) {
    val statusColor = watcherStatusColor(watcher.status)
    val pending = feedback != null && feedback.result == null
    var confirmEnd by rememberSaveable { mutableStateOf(false) }
    var showObservations by rememberSaveable(watcher.watcherId, watcher.createdAt) { mutableStateOf(false) }
    val automaticChecksOff = watcher.scriptKind == GitHubPullRequestWatcher.KIND && !githubScheduleEnabled
    Surface(
        shape = MuseShapes.semiLarge,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            WatcherCardHeader(watcher = watcher, statusColor = statusColor)
            Text(
                text = watcherLastCheckedLabel(watcher.lastCheckedAt, nowMillis),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (watcher.scriptKind == GitHubPullRequestWatcher.KIND && watcher.status == AgentWatcherStatus.ACTIVE) {
                if (automaticChecksOff && !isWatcherNotificationPausedBySchedule(watcher, githubScheduleEnabled)) {
                    Text(
                        stringResource(R.string.agent_watcher_automatic_checks_off),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (!automaticChecksOff && watcher.nextCheckAt > 0L) {
                    val next = DateUtils.getRelativeTimeSpanString(watcher.nextCheckAt, nowMillis, DateUtils.MINUTE_IN_MILLIS)
                    Text(
                        text = stringResource(R.string.github_pr_watcher_next_check, next.toString()),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            WatcherCardOutcome(watcher = watcher, githubScheduleEnabled = githubScheduleEnabled)
            if (watcher.computeTarget == "local" && watcher.originSessionId.isNotBlank() &&
                watcher.status != AgentWatcherStatus.ENDED && watcher.lastCheckedAt > 0L
            ) {
                io.zer0.muse.ui.common.form.MuseTextAction(
                    text = stringResource(R.string.ui107_bot_observations),
                    onClick = { showObservations = true },
                )
            }
            WatcherActionStatus(watcher, feedback)
            WatcherCardActions(
                watcher = watcher,
                enabled = !pending,
                notificationPaused = isWatcherNotificationPausedBySchedule(watcher, githubScheduleEnabled),
                onAction = { if (it == WatcherCardAction.END) confirmEnd = true else onAction(it) },
            )
        }
    }
    if (showObservations && watcher.status != AgentWatcherStatus.ENDED) {
        WatcherObservationsDialog(watcher, onClose = { showObservations = false })
    }
    if (confirmEnd && watcher.status != AgentWatcherStatus.ENDED && !pending) {
        MuseDialog(
            title = stringResource(R.string.agent_follow_up_watcher_end_confirm_title),
            onDismissRequest = { confirmEnd = false },
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                    Text(watcher.title, style = MaterialTheme.typography.titleSmall)
                    Text(
                        stringResource(R.string.agent_follow_up_watcher_end_confirm_body),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
            confirmText = stringResource(R.string.agent_follow_up_watcher_end),
            dismissText = stringResource(R.string.common_cancel),
            onConfirm = {
                confirmEnd = false
                onAction(WatcherCardAction.END)
            },
        )
    }
}

@Composable
private fun WatcherCardHeader(watcher: AgentWatcherEntity, statusColor: androidx.compose.ui.graphics.Color) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        Icon(
            imageVector = MuseIcons.timer,
            contentDescription = null,
            tint = statusColor,
            modifier = Modifier.size(MuseIconSizes.iconSmall),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = watcher.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(
                    R.string.agent_follow_up_watcher_meta,
                    watcherTargetLabel(watcher),
                    watcher.intervalMinutes,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val label = if (watcher.status == AgentWatcherStatus.ENDED && watcher.isWaitingForRemoteStop) {
            stringResource(R.string.agent_watcher_waiting_cloud_stop)
        } else {
            watcherStatusLabel(watcher.status)
        }
        StatusPill(label = label, color = statusColor)
    }
}

internal fun isWatcherNotificationPausedBySchedule(watcher: AgentWatcherEntity, githubScheduleEnabled: Boolean): Boolean =
    !githubScheduleEnabled &&
        watcher.scriptKind == GitHubPullRequestWatcher.KIND &&
        watcher.lastError.startsWith(AgentWatcherStatus.WATCHER_NOTIFY_PENDING_PREFIX)

@Composable
private fun WatcherCardOutcome(watcher: AgentWatcherEntity, githubScheduleEnabled: Boolean) {
    val pausedBySchedule = isWatcherNotificationPausedBySchedule(watcher, githubScheduleEnabled)
    val watcherErrorText = when {
        watcher.status == AgentWatcherStatus.PAUSED &&
            watcher.lastError.startsWith(AgentWatcherStatus.WATCHER_NOTIFY_PENDING_PREFIX) ->
            stringResource(R.string.agent_watcher_reminder_paused)
        pausedBySchedule -> stringResource(R.string.agent_follow_up_watcher_notify_paused)
        else -> when (watcher.lastError) {
            AgentWatcherStatus.ERROR_REMOTE_REVOCATION_PENDING -> stringResource(R.string.agent_follow_up_watcher_remote_pending)
            AgentWatcherStatus.ERROR_REMOTE_BINDING_UNKNOWN -> stringResource(R.string.agent_follow_up_watcher_remote_unknown)
            else -> when {
                watcher.lastError.startsWith(AgentWatcherStatus.WATCHER_NOTIFY_PENDING_PREFIX) ->
                    stringResource(R.string.agent_follow_up_watcher_notify_pending)
                watcher.lastError.isNotBlank() ->
                    stringResource(R.string.agent_follow_up_watcher_last_error, watcher.lastError)
                else -> null
            }
        }
    }
    when {
        watcherErrorText != null -> Text(
            text = watcherErrorText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.statusColors.error,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        watcher.lastResult.isNotBlank() -> Text(
            text = stringResource(
                R.string.agent_follow_up_watcher_last_result,
                if (watcher.scriptKind == GitHubPullRequestWatcher.KIND) {
                    GitHubPullRequestWatcher.describeSnapshot(watcher.lastResult, java.util.Locale.getDefault().language)
                } else {
                    watcher.lastResult
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun WatcherActionStatus(watcher: AgentWatcherEntity, feedback: AgentWatcherFeedback.ActionState?) {
    feedback ?: return
    val label = when (feedback.result) {
        null -> when (feedback.action) {
            WatcherCardAction.CHECK -> if (watcher.computeTarget.equals("cloud", ignoreCase = true)) {
                R.string.agent_watcher_cloud_syncing
            } else {
                R.string.agent_watcher_checking
            }
            WatcherCardAction.PAUSE -> R.string.agent_watcher_pausing
            WatcherCardAction.RESUME -> R.string.agent_watcher_resuming
            WatcherCardAction.END, WatcherCardAction.RETRY_STOP -> R.string.agent_watcher_stopping
        }
        AgentWatcherFeedback.Result.BASELINE_SAVED -> R.string.agent_watcher_baseline_saved
        AgentWatcherFeedback.Result.UNCHANGED -> R.string.agent_watcher_unchanged
        AgentWatcherFeedback.Result.CHANGED -> R.string.agent_watcher_changed
        AgentWatcherFeedback.Result.CLOUD_SYNCED -> R.string.agent_watcher_cloud_synced
        AgentWatcherFeedback.Result.REMINDER_SENT -> R.string.agent_watcher_reminder_sent
        AgentWatcherFeedback.Result.REMINDER_PENDING -> {
            if (watcher.lastError.startsWith(AgentWatcherStatus.WATCHER_NOTIFY_PENDING_PREFIX)) return
            R.string.agent_follow_up_watcher_notify_pending
        }
        AgentWatcherFeedback.Result.PAUSED, AgentWatcherFeedback.Result.RESUMED, AgentWatcherFeedback.Result.ENDED -> return
        AgentWatcherFeedback.Result.REMOTE_STOPPED -> R.string.agent_watcher_remote_stopped
        AgentWatcherFeedback.Result.REMOTE_PENDING -> {
            if (watcher.isWaitingForRemoteStop) return
            R.string.agent_follow_up_watcher_remote_pending
        }
        AgentWatcherFeedback.Result.UNAVAILABLE -> R.string.agent_watcher_action_unavailable
        AgentWatcherFeedback.Result.FAILED -> {
            if (feedback.action == WatcherCardAction.CHECK && watcher.lastError.isNotBlank()) return
            R.string.agent_watcher_action_failed
        }
    }
    Text(
        stringResource(label),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodySmall,
        color = if (feedback.result == AgentWatcherFeedback.Result.FAILED ||
            feedback.result == AgentWatcherFeedback.Result.UNAVAILABLE
        ) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WatcherCardActions(
    watcher: AgentWatcherEntity,
    enabled: Boolean,
    notificationPaused: Boolean,
    onAction: (WatcherCardAction) -> Unit,
) {
    val active = watcher.status == AgentWatcherStatus.ACTIVE
    if (watcher.status == AgentWatcherStatus.ENDED && !watcher.isWaitingForRemoteStop) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.labelVerticalGap),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
    ) {
        if (active) {
            val reminderPending = watcher.lastError.startsWith(AgentWatcherStatus.WATCHER_NOTIFY_PENDING_PREFIX)
            MuseCapsuleButton(
                text = stringResource(
                    when {
                        reminderPending -> R.string.agent_watcher_retry_reminder
                        watcher.computeTarget.equals("cloud", ignoreCase = true) -> R.string.agent_watcher_sync_cloud
                        else -> R.string.agent_follow_up_watcher_check_now
                    },
                ),
                onClick = { onAction(WatcherCardAction.CHECK) },
                enabled = enabled && !notificationPaused,
                leadingIcon = MuseIcons.refresh,
                variant = IosCapsuleButtonVariant.Secondary,
                fillWidth = false,
                size = MuseButtonSize.Compact,
            )
        }
        if (watcher.isWaitingForRemoteStop) {
            MuseCapsuleButton(
                text = stringResource(R.string.agent_watcher_retry_remote_stop),
                onClick = { onAction(WatcherCardAction.RETRY_STOP) },
                enabled = enabled,
                leadingIcon = MuseIcons.refresh,
                variant = IosCapsuleButtonVariant.Secondary,
                fillWidth = false,
                size = MuseButtonSize.Compact,
            )
        }
        if (watcher.status != AgentWatcherStatus.ENDED) {
            MuseCapsuleButton(
                text = stringResource(
                    if (active) R.string.agent_follow_up_watcher_pause else R.string.agent_follow_up_watcher_resume,
                ),
                onClick = { onAction(if (active) WatcherCardAction.PAUSE else WatcherCardAction.RESUME) },
                enabled = enabled,
                leadingIcon = if (active) MuseIcons.pause else MuseIcons.play,
                variant = IosCapsuleButtonVariant.Secondary,
                fillWidth = false,
                size = MuseButtonSize.Compact,
            )
            MuseCapsuleButton(
                text = stringResource(R.string.agent_follow_up_watcher_end),
                onClick = { onAction(WatcherCardAction.END) },
                enabled = enabled,
                leadingIcon = MuseIcons.trash,
                destructive = true,
                fillWidth = false,
                size = MuseButtonSize.Compact,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorkbenchGoalsSection(
    goals: List<AgentGoalEntity>,
    onToggleMilestone: (goalId: String, milestoneId: String, done: Boolean) -> Unit,
    onRefineInChat: (goalId: String, title: String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
        SectionLabel(text = stringResource(R.string.agent_follow_up_goals_title))
        goals.forEach { goal ->
            key(goal.goalId) {
                GoalCard(
                    goal = goal,
                    onToggleMilestone = { milestoneId, done -> onToggleMilestone(goal.goalId, milestoneId, done) },
                    onRefineInChat = { onRefineInChat(goal.goalId, goal.title) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GoalCard(goal: AgentGoalEntity, onToggleMilestone: (milestoneId: String, done: Boolean) -> Unit, onRefineInChat: () -> Unit) {
    val milestones = remember(goal.milestonesJson) { decodeGoalMilestones(goal.milestonesJson) }
    Ui106BotDeskSurface {
        Ui106BotDeskDisclosure(
            title = goal.title,
            detail = goalStatusLabel(goal.status) + " · " +
                stringResource(R.string.agent_follow_up_goal_progress, goal.progress),
        ) {
            Column(
                Modifier.padding(
                    start = MusePaddings.cardInner.calculateStartPadding(LocalLayoutDirection.current),
                    end = MusePaddings.cardInner.calculateEndPadding(LocalLayoutDirection.current),
                    bottom = MusePaddings.cardInner.calculateBottomPadding(),
                ),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                if (goal.description.isNotBlank()) {
                    Text(
                        text = goal.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                MuseProgressBar(
                    progress = goal.progress.coerceIn(0, 100) / 100f,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (milestones.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.agent_follow_up_goal_milestones),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    milestones.forEach { milestone ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                        ) {
                            MuseTactileButton(
                                icon = if (milestone.done) MuseIcons.circleCheck else MuseIcons.circle,
                                onClick = { onToggleMilestone(milestone.id, !milestone.done) },
                                contentDescription = milestone.title,
                                tint = if (milestone.done) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                size = MuseIconSizes.touchTarget,
                                iconSize = MuseIconSizes.iconSmall,
                            )
                            Text(
                                text = milestone.title,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (milestone.done) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                modifier = Modifier.weight(1f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.labelVerticalGap),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                ) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.agent_follow_up_goal_refine),
                        onClick = onRefineInChat,
                        leadingIcon = MuseIcons.edit,
                        variant = IosCapsuleButtonVariant.Secondary,
                        fillWidth = false,
                        size = MuseButtonSize.Compact,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorkbenchLiveSection(
    projection: AgentBotProjection?,
    showExecutionDetails: Boolean,
    sandboxLogs: List<LiveMissionProgressBus.SandboxLogLine>,
    activeVirtualDisplays: List<LiveMissionProgressBus.ActiveVirtualDisplay>,
    onOpenLiveDisplay: (LiveMissionProgressBus.ActiveVirtualDisplay) -> Unit,
    onOpenTask: (String) -> Unit,
    onSteerTask: suspend (AgentBotUiState.TaskRow, String) -> Boolean,
    onOpenSteeringQueue: (AgentBotUiState.TaskRow) -> Unit,
    onVoiceSteerTask: (String) -> Unit,
    onSaveTaskAsRoutine: (String) -> Unit,
    onContinueTask: (String) -> Unit,
    onRetryTask: (String) -> Unit,
    onCancelTask: (String) -> Unit,
    onClearSandboxLogs: () -> Unit,
    showEmptyTasks: Boolean,
) {
    var previewHandoff by remember(projection?.assistantId, projection?.sessionId) {
        mutableStateOf<VirtualDisplayHandoffRegistry.Handoff?>(null)
    }
    var terminalExpanded by rememberSaveable { mutableStateOf(false) }
    val handoffs by VirtualDisplayHandoffRegistry.handoffsFlow.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var filter by rememberSaveable(projection?.assistantId, projection?.sessionId) {
        mutableStateOf(Ui106WorkbenchFilter.ALL)
    }
    val pending = projection?.needsAction.orEmpty().distinctBy { it.taskId }
    val pendingIds = pending.mapTo(hashSetOf()) { it.taskId }
    val running = projection?.inProgress.orEmpty().filterNot { it.taskId in pendingIds }.distinctBy { it.taskId }
    val activeIds = running.mapTo(pendingIds.toHashSet()) { it.taskId }
    val history = projection?.recent.orEmpty().filterNot { it.taskId in activeIds }.distinctBy { it.taskId }
    val tasks = when (filter) {
        Ui106WorkbenchFilter.ALL -> pending + running + history
        Ui106WorkbenchFilter.PENDING -> pending
        Ui106WorkbenchFilter.RUNNING -> running
        Ui106WorkbenchFilter.FINISHED -> history
    }
    val taskIds = projection?.taskRows.orEmpty().mapTo(hashSetOf()) { it.taskId }
    val visibleDisplays = liveDisplaysInTaskScope(activeVirtualDisplays, taskIds)
    val activeDisplayIds = activeVirtualDisplays.mapTo(hashSetOf()) { it.displayId }
    val latestActiveDisplayIds by rememberUpdatedState(activeDisplayIds)
    val finishedDisplays = handoffs.filter {
        it.displayId > Display.DEFAULT_DISPLAY && it.displayId !in activeDisplayIds && !it.isExpired(System.currentTimeMillis())
    }

    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
        if (showEmptyTasks || pending.isNotEmpty() || running.isNotEmpty() || history.isNotEmpty()) {
            SectionLabel(text = stringResource(R.string.ui106_botdesk_recent_tasks))
        }
        if (pending.isNotEmpty() || running.isNotEmpty() || history.isNotEmpty()) {
            FlowRow(
                modifier = Modifier.selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                Ui106WorkbenchFilter.entries.forEach { option ->
                    val count = when (option) {
                        Ui106WorkbenchFilter.ALL -> pending.size + running.size + history.size
                        Ui106WorkbenchFilter.PENDING -> pending.size
                        Ui106WorkbenchFilter.RUNNING -> running.size
                        Ui106WorkbenchFilter.FINISHED -> history.size
                    }
                    MuseChip(
                        chipRole = MuseChipRole.RadioButton,
                        selected = filter == option,
                        label = stringResource(R.string.ui106_botdesk_filter_count, stringResource(option.label), count),
                        onClick = { filter = option },
                    )
                }
            }
        }
        if (tasks.isEmpty() && showEmptyTasks) {
            Text(
                text = stringResource(if (filter == Ui106WorkbenchFilter.ALL) R.string.agent_screen_empty
                    else R.string.ui106_botdesk_empty_filter),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(MusePaddings.contentGap),
            )
        } else if (tasks.isNotEmpty()) {
            LiveMissionTaskList(
                tasks = tasks,
                showExecutionDetails = showExecutionDetails,
                activeVirtualDisplays = visibleDisplays,
                onOpenTask = onOpenTask,
                onOpenLiveDisplay = onOpenLiveDisplay,
                onSteerTask = onSteerTask,
                onOpenSteeringQueue = onOpenSteeringQueue,
                onVoiceSteerTask = onVoiceSteerTask,
                onSaveTaskAsRoutine = onSaveTaskAsRoutine,
                onContinueTask = onContinueTask,
                onRetryTask = onRetryTask,
                onCancelTask = onCancelTask,
            )
        }
        for (display in visibleDisplays) {
            key(display.displayId, display.control) {
                LiveVirtualDisplayCard(
                    displayId = display.displayId,
                    packageName = display.packageName,
                    previewOpen = false,
                    finishedHandoff = false,
                    control = display.control,
                    showExecutionDetails = showExecutionDetails,
                    onVoiceSteer = display.taskId.takeIf { it.isNotBlank() }?.let { taskId -> { onVoiceSteerTask(taskId) } },
                    onTogglePreview = { onOpenLiveDisplay(display) },
                    onClose = {},
                )
            }
        }
        for (display in finishedDisplays) {
            LiveVirtualDisplayCard(
                displayId = display.displayId,
                packageName = display.packageName,
                previewOpen = previewHandoff == display,
                finishedHandoff = true,
                showExecutionDetails = showExecutionDetails,
                onTogglePreview = { previewHandoff = display.takeUnless { it == previewHandoff } },
                onClose = {
                    previewHandoff = null
                    scope.launch {
                        if (display.displayId in latestActiveDisplayIds) return@launch
                        val removed = VirtualDisplayHandoffRegistry.takeMatching(display, System.currentTimeMillis())
                        if (removed != null) AutomationRuntime.destroy(removed.displayId)
                    }
                },
                screenIsCurrent = {
                    display.displayId !in latestActiveDisplayIds && !display.isExpired(System.currentTimeMillis()) &&
                        display in VirtualDisplayHandoffRegistry.handoffsFlow.value
                },
            )
        }
        if (sandboxLogs.isNotEmpty()) {
            SandboxLogsCard(
                logs = sandboxLogs,
                expanded = terminalExpanded,
                onToggle = { terminalExpanded = !terminalExpanded },
                onClear = onClearSandboxLogs,
            )
        }
    }
}

private enum class Ui106WorkbenchFilter(val label: Int) {
    ALL(R.string.user_inbox_all),
    PENDING(R.string.agent_screen_needs_action),
    RUNNING(R.string.agent_screen_running),
    FINISHED(R.string.ui106_botdesk_finished),
}

@Composable
private fun LiveMissionTaskList(
    tasks: List<AgentBotUiState.TaskRow>,
    showExecutionDetails: Boolean,
    activeVirtualDisplays: List<LiveMissionProgressBus.ActiveVirtualDisplay>,
    onOpenTask: (String) -> Unit,
    onOpenLiveDisplay: (LiveMissionProgressBus.ActiveVirtualDisplay) -> Unit,
    onSteerTask: suspend (AgentBotUiState.TaskRow, String) -> Boolean,
    onOpenSteeringQueue: (AgentBotUiState.TaskRow) -> Unit,
    onVoiceSteerTask: (String) -> Unit,
    onSaveTaskAsRoutine: (String) -> Unit,
    onContinueTask: (String) -> Unit,
    onRetryTask: (String) -> Unit,
    onCancelTask: (String) -> Unit,
) {
    Ui106BotDeskSurface {
        Column {
            tasks.forEachIndexed { index, task ->
                key(task.taskId) {
                    if (index > 0) MuseDivider(startIndent = MusePaddings.contentGap)
                    Ui106BotDeskDisclosure(
                        title = remember(task.goal) { ToolDataPrivacy.redactText(task.goal).trim() }
                            .ifBlank { stringResource(R.string.agent_screen_task_details) },
                        detail = agentTaskProgressSummary(task),
                        onOpenCollapsedTask = { onOpenTask(task.taskId) },
                    ) {
                        Box(Modifier.padding(horizontal = MusePaddings.contentGap)) {
                            val display = activeVirtualDisplays.firstOrNull { it.taskId == task.taskId }
                            AgentLiveMissionCard(
                                row = task,
                                showExecutionDetails = showExecutionDetails,
                                onOpenDetails = onOpenTask,
                                onSteer = onSteerTask,
                                onOpenSteeringQueue = onOpenSteeringQueue,
                                onVoiceSteer = onVoiceSteerTask,
                                onSaveAsRoutine = onSaveTaskAsRoutine,
                                onContinue = onContinueTask,
                                onRetry = onRetryTask,
                                onCancel = onCancelTask,
                                activeVirtualDisplay = display,
                                onOpenVirtualDisplay = display?.let { { onOpenLiveDisplay(it) } },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun LiveVirtualDisplayCard(
    displayId: Int,
    packageName: String,
    previewOpen: Boolean,
    finishedHandoff: Boolean,
    onTogglePreview: (() -> Unit)?,
    onClose: () -> Unit,
    showExecutionDetails: Boolean = true,
    control: UiAgentDisplayControl? = null,
    onVoiceSteer: (() -> Unit)? = null,
    screenIsCurrent: () -> Boolean = { true },
) {
    val controlState = control?.state?.collectAsStateWithLifecycle()?.value?.takeIf { it.displayId == displayId }
    val userControlsScreen = controlState?.owner == UiAgentDisplayControl.Owner.USER
    val scope = rememberCoroutineScope()
    var changingOwner by remember(control) { mutableStateOf(false) }
    var ownerChangeFailed by remember(control) { mutableStateOf(false) }

    suspend fun runManualInput(action: suspend () -> Boolean): Boolean {
        if (!screenIsCurrent()) return false
        if (finishedHandoff) return action()
        val observed = controlState ?: return false
        return control.runForUser(observed) { screenIsCurrent() && action() }
    }

    Surface(
        shape = MuseShapes.semiLarge,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = MuseAlpha.mutedSurface),
        border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            if (onTogglePreview != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                ) {
                    Icon(
                        imageVector = MuseIcons.deviceMobile,
                        contentDescription = null,
                        tint = MaterialTheme.statusColors.info,
                        modifier = Modifier.size(MuseIconSizes.iconSmall),
                    )
                    Text(
                        text = packageName.takeIf { showExecutionDetails && it.isNotBlank() } ?: stringResource(R.string.bot_live_display),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    MuseCapsuleButton(
                        text = stringResource(
                            when {
                                previewOpen -> R.string.automation_vdisplay_hide_preview
                                finishedHandoff -> R.string.agent_hub_computer_vdisplay_takeover
                                else -> R.string.agent_task_open_live_display
                            },
                        ),
                        onClick = onTogglePreview,
                        variant = IosCapsuleButtonVariant.Secondary,
                        fillWidth = false,
                        size = MuseButtonSize.Compact,
                    )
                }
            }
            if (control != null && controlState != null &&
                controlState.owner != UiAgentDisplayControl.Owner.CLOSED && (previewOpen || userControlsScreen)
            ) {
                if (userControlsScreen || ownerChangeFailed) {
                    Text(
                        text = stringResource(
                            if (ownerChangeFailed) R.string.automation_vdisplay_control_changed else R.string.automation_vdisplay_user_controls,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (userControlsScreen && onVoiceSteer != null) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.agent_steer_voice_title),
                        onClick = onVoiceSteer,
                        variant = IosCapsuleButtonVariant.Secondary,
                        fillWidth = false,
                        size = MuseButtonSize.Compact,
                    )
                }
                MuseCapsuleButton(
                    text = stringResource(
                        if (userControlsScreen) R.string.automation_vdisplay_return_to_agent else R.string.automation_vdisplay_take_control,
                    ),
                    enabled = !changingOwner,
                    loading = changingOwner,
                    onClick = {
                        changingOwner = true
                        ownerChangeFailed = false
                        scope.launch {
                            try {
                                val changed = screenIsCurrent() && if (userControlsScreen) {
                                    control.returnToAssistant(controlState)
                                } else {
                                    control.takeOver(controlState)
                                }
                                ownerChangeFailed = !changed
                            } finally {
                                changingOwner = false
                            }
                        }
                    },
                    variant = IosCapsuleButtonVariant.Secondary,
                    fillWidth = false,
                    size = MuseButtonSize.Compact,
                )
            }
            if (previewOpen) {
                key(controlState?.revision) {
                    VirtualDisplayHandoffPanel(
                        displayId = displayId,
                        packageName = packageName,
                        displayTitle = if (showExecutionDetails) null else stringResource(R.string.bot_live_display),
                        screenshot = {
                            if (!screenIsCurrent()) {
                                null
                            } else {
                                AutomationRuntime.screenshot(displayId)?.takeIf { screenIsCurrent() }
                            }
                        },
                        tap = { x, y -> runManualInput { AutomationRuntime.tap(displayId, x, y) } },
                        swipe = { x1, y1, x2, y2 -> runManualInput { AutomationRuntime.swipe(displayId, x1, y1, x2, y2) } },
                        keyEvent = { name -> runManualInput { AutomationRuntime.keyEvent(displayId, name) } },
                        inputText = { text -> runManualInput { AutomationRuntime.inputText(displayId, text) } },
                        bringToMain = { screenIsCurrent() && AutomationRuntime.launchOnMain(packageName) },
                        onClose = onClose,
                        interactive = finishedHandoff || userControlsScreen,
                        showHandoffActions = finishedHandoff,
                    )
                }
            }
        }
    }
}

@Composable
private fun SandboxLogsCard(
    logs: List<LiveMissionProgressBus.SandboxLogLine>,
    expanded: Boolean,
    onToggle: () -> Unit,
    onClear: () -> Unit,
) {
    Surface(
        shape = MuseShapes.semiLarge,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = MuseAlpha.mutedSurface),
        border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().clickable(onClick = onToggle),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                Icon(
                    imageVector = MuseIcons.terminal,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                )
                Text(
                    text = stringResource(R.string.agent_follow_up_terminal_title),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = stringResource(R.string.agent_follow_up_terminal_lines, logs.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Icon(
                    imageVector = if (expanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconSmallTiny),
                )
            }
            if (expanded) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.agent_hub_computer_clear_logs),
                        onClick = onClear,
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                        size = MuseButtonSize.Compact,
                    )
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = MusePaddings.dialogContentMaxHeight)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                ) {
                    logs.takeLast(80).forEach { line ->
                        Text(
                            text = "[${line.source}] ${line.text}",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = if (line.isError) {
                                MaterialTheme.statusColors.error
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusPill(label: String, color: androidx.compose.ui.graphics.Color) {
    Surface(
        shape = MuseShapes.pill,
        color = color.copy(alpha = MuseAlpha.statusTint),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            modifier = Modifier.padding(
                horizontal = MusePaddings.contentGap,
                vertical = MusePaddings.tinyGap,
            ),
        )
    }
}

@Composable
private fun watcherStatusLabel(status: String): String = when (status) {
    AgentWatcherStatus.ACTIVE -> stringResource(R.string.agent_follow_up_watcher_status_active)
    AgentWatcherStatus.PAUSED -> stringResource(R.string.agent_follow_up_watcher_status_paused)
    AgentWatcherStatus.ERROR -> stringResource(R.string.agent_follow_up_watcher_status_error)
    AgentWatcherStatus.ENDED -> stringResource(R.string.agent_follow_up_watcher_status_ended)
    else -> stringResource(R.string.agent_follow_up_watcher_status_ended)
}

@Composable
private fun watcherStatusColor(status: String): androidx.compose.ui.graphics.Color = when (status) {
    AgentWatcherStatus.ACTIVE -> MaterialTheme.statusColors.success
    AgentWatcherStatus.PAUSED -> MaterialTheme.statusColors.warning
    AgentWatcherStatus.ERROR -> MaterialTheme.statusColors.error
    AgentWatcherStatus.ENDED -> MaterialTheme.statusColors.neutral
    else -> MaterialTheme.statusColors.neutral
}

@Composable
private fun watcherTargetLabel(watcher: AgentWatcherEntity): String = if (watcher.computeTarget.equals("cloud", ignoreCase = true)) {
    stringResource(R.string.agent_follow_up_watcher_target_cloud)
} else {
    stringResource(R.string.agent_follow_up_watcher_target_local)
}

@Composable
private fun watcherLastCheckedLabel(lastCheckedAt: Long, nowMillis: Long): String = if (lastCheckedAt > 0L) {
    stringResource(
        R.string.agent_follow_up_watcher_last_checked,
        DateUtils.getRelativeTimeSpanString(
            lastCheckedAt,
            nowMillis,
            DateUtils.MINUTE_IN_MILLIS,
        ).toString(),
    )
} else {
    stringResource(R.string.agent_follow_up_watcher_never_checked)
}

@Composable
private fun goalStatusLabel(status: String): String = when (status) {
    AgentGoalStatus.ACTIVE -> stringResource(R.string.agent_follow_up_goal_status_active)
    AgentGoalStatus.PAUSED -> stringResource(R.string.agent_follow_up_goal_status_paused)
    AgentGoalStatus.ACHIEVED -> stringResource(R.string.agent_follow_up_goal_status_achieved)
    AgentGoalStatus.ABANDONED -> stringResource(R.string.agent_follow_up_goal_status_abandoned)
    else -> stringResource(R.string.agent_follow_up_goal_status_active)
}

private fun decodeGoalMilestones(raw: String): List<AgentGoalMilestone> {
    val text = raw.trim()
    if (text.isBlank()) return emptyList()
    return runCatching {
        followUpJson.decodeFromString(ListSerializer(AgentGoalMilestone.serializer()), text)
    }.onFailure { error ->
        Logger.w(FOLLOW_UP_TAG, "解析目标里程碑失败: ${error.message}")
    }.getOrDefault(emptyList())
}
