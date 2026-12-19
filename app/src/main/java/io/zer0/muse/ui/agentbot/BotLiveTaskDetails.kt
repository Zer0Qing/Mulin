package io.zer0.muse.ui.agentbot

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.BotLiveActionKind
import io.zer0.muse.data.agentbot.BotLiveActionReceipt
import io.zer0.muse.data.agentbot.BotLiveActionStatus
import io.zer0.muse.data.agentbot.BotLiveCommand
import io.zer0.muse.data.agentbot.BotLiveCommandKind
import io.zer0.muse.data.agentbot.BotLiveEnvironment
import io.zer0.muse.data.agentbot.BotLivePhase
import io.zer0.muse.data.agentbot.BotLiveState
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import io.zer0.muse.data.primaryLocale

@Composable
internal fun BotLiveTaskDetails(
    row: BotLiveRow,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onShowList: (() -> Unit)?,
    onSelect: () -> Unit,
    onControl: (BotLiveRow, BotLiveCommandKind) -> Unit,
    webEnabled: Boolean = true,
    assistantName: String? = null,
    identity: String? = null,
    command: BotLiveCommand? = null,
    recordedTask: AgentBotUiState.TaskRow? = null,
    onHidePlan: (() -> Unit)? = null,
    onOpenTask: (() -> Unit)? = null,
    onViewPlan: (() -> Unit)? = null,
) {
    var cancelSnapshot by remember { mutableStateOf<BotLiveState?>(null) }
    val active = row.acceptsInterjection()
    val status = if (!row.state.revoked && BotTaskStatus.isTerminal(row.task.status)) {
        agentStatusLabel(row.task.status)
    } else {
        stringResource(row.statusLabel(enabled, command))
    }
    val cancelLabel =
        if (row.state.unresolvedActions > 0) R.string.mu316_detail_end_task else R.string.bot_live_panel_cancel
    MuseBottomSheet(
        onDismissRequest = onDismiss,
        returnToBottom = true,
        headerContent = { BotTaskDetailHeader(onDismiss, R.string.agent_screen_task_details) },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().testTag("bot_live_panel_detail"),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            key(row.task.taskId) { TaskDetailGoal(row.task.goal) }
            TaskDetailStatus(status)
            LiveTaskOutcome(row, assistantName, enabled, webEnabled)
            BotLiveTaskApprovals(row, active, assistantName, onOpenTask)
            BotLiveTaskControls(row, enabled, command, cancelLabel, onSelect, onControl) {
                cancelSnapshot = row.state
            }
            if (onViewPlan != null) {
                Ui106BotDeskRow(
                    title = stringResource(R.string.bot98_planbar_view_plan),
                    modifier = Modifier.testTag("bot_live_panel_view_plan"),
                    onClick = onViewPlan,
                )
            }
            BotLiveFilePanel(row)
            if (active) {
                BotLiveWebPanel(row)
                BotLiveNodePanel(row)
            }
            BotLiveExecutionRecord(row, enabled, identity, recordedTask)
            BotLiveTaskLinks(onOpenTask, onShowList, onHidePlan)
        }
    }
    val snapshot = cancelSnapshot ?: return
    val sameVersion = active && snapshot.binding == row.state.binding && snapshot.stateVersion == row.state.stateVersion
    MuseDialog(
        onDismissRequest = { cancelSnapshot = null },
        title = stringResource(cancelLabel),
        content = {
            BotLivePanelNote(
                stringResource(
                    if (sameVersion) R.string.bot_live_panel_cancel_note else R.string.bot_live_panel_changed,
                ),
            )
        },
        confirmText = stringResource(cancelLabel),
        confirmEnabled = sameVersion,
        confirmModifier = Modifier.testTag("bot_live_panel_confirm_cancel"),
        onConfirm = {
            cancelSnapshot = null
            if (sameVersion) onControl(row, BotLiveCommandKind.CANCEL)
        },
        destructive = true,
    )
}

@Composable
private fun LiveTaskOutcome(row: BotLiveRow, assistantName: String?, enabled: Boolean, webEnabled: Boolean) {
    if (row.state.revoked) {
        BotLivePanelNote(stringResource(R.string.ux89_tasks_reauthorize))
        return
    }
    if (!row.acceptsInterjection() || (enabled && webEnabled)) return
    val assistant = assistantName ?: stringResource(R.string.assistant_repo_default_name)
    val reason = if (enabled) R.string.ux89_tasks_web_disabled else R.string.ux89_tasks_bot_disabled
    BotLivePanelNote(stringResource(reason, assistant))
}

@Composable
private fun BotLiveTaskApprovals(
    row: BotLiveRow,
    active: Boolean,
    assistantName: String? = null,
    onOpenTask: (() -> Unit)? = null,
) {
    if (row.state.unresolvedActions <= 0) {
        if (active) BotLiveApprovalPanel(row, assistantName, onOpenTask)
        return
    }
    var expanded by rememberSaveable(row.task.taskId, row.task.revision) { mutableStateOf(false) }
    Ui106BotDeskRow(
        title = stringResource(R.string.bot_live_panel_review),
        expanded = expanded,
        onClick = { expanded = !expanded },
        modifier = Modifier.testTag("bot_live_panel_review"),
    )
    if (expanded) {
        if (row.state.revoked) Ux89TaskRevokedReceipts(row.state) else BotLiveApprovalPanel(row, assistantName, onOpenTask)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BotLiveTaskControls(
    row: BotLiveRow,
    enabled: Boolean,
    command: BotLiveCommand?,
    @StringRes cancelLabel: Int,
    onSelect: () -> Unit,
    onControl: (BotLiveRow, BotLiveCommandKind) -> Unit,
    onCancel: () -> Unit,
) {
    val primaryControl = row.primaryControl(enabled)
    val canCancel = row.acceptsInterjection()
    if (primaryControl == null && !canCancel) return

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
    ) {
        if (primaryControl != null) {
            MuseCapsuleButton(
                text = stringResource(row.controlLabel(primaryControl, command)),
                onClick = { onControl(row, primaryControl) },
                size = MuseButtonSize.Compact,
                fillWidth = false,
                labelMaxLines = Int.MAX_VALUE,
                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
            )
        }
        if (enabled && canCancel) {
            MuseCapsuleButton(
                text = stringResource(R.string.bot_live_panel_interject),
                onClick = onSelect,
                variant = IosCapsuleButtonVariant.Secondary,
                size = MuseButtonSize.Compact,
                fillWidth = false,
                labelMaxLines = Int.MAX_VALUE,
                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget).testTag("bot_live_panel_interject"),
            )
        }
        if (canCancel) {
            MuseCapsuleButton(
                text = stringResource(cancelLabel),
                onClick = onCancel,
                variant = IosCapsuleButtonVariant.Secondary,
                size = MuseButtonSize.Compact,
                fillWidth = false,
                destructive = true,
                labelMaxLines = Int.MAX_VALUE,
                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget).testTag("bot_live_panel_cancel"),
            )
        }
    }
}

@Composable
private fun BotLiveExecutionRecord(
    row: BotLiveRow,
    enabled: Boolean,
    identity: String?,
    recordedTask: AgentBotUiState.TaskRow?,
) {
    val canShowWork = enabled && row.ux89CanShowWork()
    if (recordedTask?.steps.isNullOrEmpty() && identity == null && !canShowWork &&
        row.state.confirmedSteps <= 0 && row.state.updatedAt <= 0
    ) return

    var showFinishedWork by rememberSaveable(row.task.taskId, row.task.revision) { mutableStateOf(false) }
    Ui106BotDeskDisclosure(title = stringResource(R.string.agent_history_title), animateExpansion = true) {
        identity?.let { BotLivePanelNote(it) }
        if (row.state.confirmedSteps > 0) {
            BotLivePanelNote(stringResource(R.string.bot_live_panel_confirmed_steps, row.state.confirmedSteps))
        }
        if (row.state.updatedAt > 0) {
            BotLivePanelNote(stringResource(R.string.bot_live_panel_updated, botLiveTime(row.state.updatedAt)))
        }
        recordedTask?.let { BotPlanBarRecordedSteps(it) }
        if (canShowWork) {
            if (row.state.phase == BotLivePhase.FINISHED && !showFinishedWork) {
                MuseTextAction(stringResource(R.string.ux89_tasks_show_work), { showFinishedWork = true })
            } else {
                BotLiveWorkPanel(row)
            }
        }
    }
}

@Composable
private fun BotLiveTaskLinks(onOpenTask: (() -> Unit)?, onShowList: (() -> Unit)?, onHidePlan: (() -> Unit)?) {
    if (onOpenTask == null && onShowList == null && onHidePlan == null) return

    Ui106BotDeskSurface {
        Column {
            if (onOpenTask != null) Ui106BotDeskRow(stringResource(R.string.mu316_detail_execution), onClick = onOpenTask)
            if (onShowList != null) {
                if (onOpenTask != null) MuseDivider(startIndent = MuseSpacing.md)
                Ui106BotDeskRow(stringResource(R.string.bot_live_panel_tasks), onClick = onShowList)
            }
            if (onHidePlan != null) {
                if (onOpenTask != null || onShowList != null) MuseDivider(startIndent = MuseSpacing.md)
                Ui106BotDeskRow(stringResource(R.string.mu317_oldfix_dismiss_task_card), onClick = onHidePlan)
            }
        }
    }
}

@Composable
internal fun BotLiveTaskAccessPanels(row: BotLiveRow) {
    if (row.acceptsInterjection()) {
        if (row.state.unresolvedActions == 0) BotLiveApprovalPanel(row)
        BotLiveWebPanel(row)
    }
}

@Composable
private fun Ux89TaskRevokedReceipts(state: BotLiveState) {
    val receipts = key(state.binding, state.stateVersion) {
        val observed by produceState(emptyList<BotLiveActionReceipt>(), state) {
            val ledger = BotLiveEnvironment.repository.liveLedger ?: return@produceState
            value = resultOf {
                if (ledger.get(state.binding.taskId) != state) return@resultOf emptyList()
                val unresolved = ledger.unresolvedActions(state.binding)
                unresolved.takeIf { ledger.get(state.binding.taskId) == state }.orEmpty()
            }.onError { _, error ->
                Logger.w("BotLiveChat", "Could not read unresolved task receipts", error)
            }.getOrNull().orEmpty()
        }
        observed
    }
    receipts.forEach { receipt ->
        val action = when (receipt.kind) {
            BotLiveActionKind.DOWNLOAD -> R.string.bot_live_approval_kind_download
            BotLiveActionKind.SUBMIT -> R.string.bot_live_approval_kind_submit
            BotLiveActionKind.SEND -> R.string.bot_live_approval_kind_send
            BotLiveActionKind.DELETE -> R.string.bot_live_approval_kind_delete
            BotLiveActionKind.SAVE -> R.string.bot_live_approval_kind_save
            BotLiveActionKind.REMOTE -> R.string.bot_live_approval_kind_remote
            BotLiveActionKind.WRITE -> R.string.bot_live_approval_kind_write
        }
        val label = if (receipt.status == BotLiveActionStatus.SENT) {
            R.string.ux89_tasks_sent_unverified
        } else {
            R.string.bot_live_approval_unknown
        }
        BotLivePanelNote(stringResource(label, stringResource(action)))
    }
}

@Composable
internal fun BotLivePanelHeading(text: String) {
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
}

@Composable
internal fun BotLivePanelNote(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun BotLivePanelAction(@StringRes label: Int, onClick: () -> Unit, modifier: Modifier = Modifier, destructive: Boolean = false) {
    MuseCapsuleButton(
        text = stringResource(label),
        onClick = onClick,
        modifier = modifier.heightIn(min = MuseIconSizes.touchTarget),
        variant = IosCapsuleButtonVariant.Secondary,
        destructive = destructive,
        labelMaxLines = Int.MAX_VALUE,
    )
}

@Composable
internal fun botLiveTime(timestamp: Long): String = botLiveTime(timestamp, includeSeconds = false)

@Composable
internal fun botLiveTime(timestamp: Long, includeSeconds: Boolean): String {
    val locale = LocalConfiguration.current.primaryLocale()
    return remember(timestamp, locale, includeSeconds) {
        val timeStyle = if (includeSeconds) DateFormat.MEDIUM else DateFormat.SHORT
        DateFormat.getDateTimeInstance(DateFormat.SHORT, timeStyle, locale).format(Date(timestamp))
    }
}
