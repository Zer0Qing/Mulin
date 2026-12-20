package io.zer0.muse.ui.agentbot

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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotLiveActionConfirmations
import io.zer0.muse.data.agentbot.BotLiveActionKind
import io.zer0.muse.data.agentbot.BotLiveActionReceipt
import io.zer0.muse.data.agentbot.BotLiveActionStatus
import io.zer0.muse.data.agentbot.BotLiveBinding
import io.zer0.muse.data.agentbot.BotLiveEnvironment
import io.zer0.muse.data.agentbot.BotLiveFeatures
import io.zer0.muse.data.agentbot.BotLivePendingAction
import io.zer0.muse.data.agentbot.BotReportRegion
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal enum class BotLiveApprovalOutcome { HANDLED, PAGE_CHANGED, EXPIRED }

internal fun botLiveApprovalOutcome(
    completed: Boolean,
    current: Boolean,
    pageCurrent: Boolean,
    stillWaiting: Boolean,
): BotLiveApprovalOutcome? = when {
    completed -> BotLiveApprovalOutcome.HANDLED
    !current -> null
    !pageCurrent -> BotLiveApprovalOutcome.PAGE_CHANGED
    !stillWaiting -> BotLiveApprovalOutcome.EXPIRED
    else -> null
}

/** 已处理或另一端已结算的确认单不再留在待处理区；只由当前持有者且版本匹配的确认单可展示。 */
internal fun botLivePendingVisible(
    matched: Boolean,
    enabled: Boolean,
    web: Boolean,
    revoked: Boolean,
    hasPendingControl: Boolean,
): Boolean = matched && enabled && web && !revoked && !hasPendingControl

/** 离线或另一端已处理时只展示已保存的最后更新时间，不冒充实时待确认。 */
internal fun botLiveOfflineUpdatedAt(current: Boolean, storedUpdatedAt: Long?): Long =
    if (current) 0L else storedUpdatedAt?.takeIf { it > 0L } ?: 0L

private suspend fun BotLivePendingAction.outcome(binding: BotLiveBinding): BotLiveApprovalOutcome? = botLiveApprovalOutcome(
    completed = response.isCompleted,
    current = BotLiveEnvironment.isCurrent(binding),
    pageCurrent = page.current(),
    stillWaiting = BotLiveActionConfirmations.contains(this),
)

private fun BotLiveApprovalOutcome.messageRes(): Int = when (this) {
    BotLiveApprovalOutcome.HANDLED -> R.string.apcard_handled
    BotLiveApprovalOutcome.PAGE_CHANGED, BotLiveApprovalOutcome.EXPIRED -> R.string.bot_live_approval_stale
}

@Composable
internal fun BotLiveApprovalPanel(
    row: BotLiveRow,
    assistantName: String? = null,
    onOpenTask: (() -> Unit)? = null,
) {
    val state = row.state
    val binding = state.binding
    val ledger = BotLiveEnvironment.repository.liveLedger ?: return
    val flags by remember(binding.botId) { BotLiveFeatures.observe(binding.botId) }.collectAsState()
    val pending by remember(binding) { BotLiveActionConfirmations.observe(binding) }.collectAsState(initial = null)
    val unresolved by produceState<List<BotLiveActionReceipt>>(emptyList(), binding, state.stateVersion, state.unresolvedActions) {
        value = if (state.unresolvedActions > 0 && BotLiveEnvironment.isCurrent(binding)) {
            ledger.unresolvedActions(binding)
        } else {
            emptyList()
        }
    }
    val visiblePending = pending?.takeIf {
        botLivePendingVisible(
            matched = it.matches(binding, state.stateVersion, state.controlSequence),
            enabled = flags.enabled,
            web = flags.web,
            revoked = state.revoked,
            hasPendingControl = state.hasPendingControl,
        )
    }
    val visibleReceipts = unresolved.filter { it.taskId == binding.taskId && it.generation == binding.generation }
    // 离线或另一端已处理的确认单：带最后更新时间提示，不再冒充实时待确认。
    val updatedAt by produceState(0L, binding, state.stateVersion) {
        val current = BotLiveEnvironment.isCurrent(binding)
        value = botLiveOfflineUpdatedAt(current, if (current) null else ledger.get(binding.taskId)?.updatedAt)
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    var lastPending by remember(binding) { mutableStateOf<BotLivePendingAction?>(null) }
    var outcome by remember(binding) { mutableStateOf<BotLiveApprovalOutcome?>(null) }
    LaunchedEffect(pending, visiblePending) {
        if (visiblePending != null) {
            lastPending = visiblePending
            outcome = null
        } else if (pending == null) {
            val finished = lastPending
            if (finished != null) {
                outcome = finished.outcome(binding)
                lastPending = null
            }
        }
    }
    LaunchedEffect(outcome) {
        if (outcome != null) {
            kotlinx.coroutines.delay(3_500L)
            outcome = null
        }
    }
    if (visiblePending == null && visibleReceipts.isEmpty() && outcome == null && updatedAt == 0L) return

    CardGroup {
        if (visiblePending != null) {
            content(key = visiblePending.receipt.confirmationId) {
                BotLiveApprovalRequest(visiblePending, row, assistantName, onOpenTask)
            }
        }
        outcome?.let { finished ->
            content(key = "live-approval-outcome:${binding.taskId}:${binding.runId}:${binding.generation}") {
                BotLiveApprovalOutcomeCard(finished, row, assistantName, onOpenTask, onDismiss = { outcome = null })
            }
        }
        if (updatedAt > 0L) {
            content(key = "live-approval-updated:${binding.taskId}:$updatedAt") {
                Text(
                    text = stringResource(
                        R.string.audit03_approval_updated_at,
                        android.text.format.DateUtils.formatDateTime(
                            context,
                            updatedAt,
                            android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME,
                        ),
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        visibleReceipts.forEach { receipt ->
            content(key = receipt.actionId) {
                BotLiveUnresolvedApproval(receipt, row, assistantName, onOpenTask) {
                    BotLiveEnvironment.isCurrent(binding) && ledger.unresolvedActions(binding).any { it == receipt } &&
                        ledger.abandonUnknownAction(binding, receipt.actionId, state.stateVersion)
                }
            }
        }
    }
}

@Composable
private fun BotLiveApprovalRequest(
    action: BotLivePendingAction,
    row: BotLiveRow,
    assistantName: String?,
    onOpenTask: (() -> Unit)?,
) {
    val state = row.state
    val binding = state.binding
    val scope = rememberCoroutineScope()
    var submitting by remember(action) { mutableStateOf(false) }
    var accepted by remember(action) { mutableStateOf(false) }
    var outcome by remember(action) { mutableStateOf<BotLiveApprovalOutcome?>(null) }

    fun decide(allow: Boolean) {
        if (submitting || accepted || outcome != null) return
        submitting = true
        scope.launch {
            try {
                val ok = when {
                    !BotLiveEnvironment.isCurrent(binding) -> false
                    allow -> action.approve(binding, state.stateVersion, state.controlSequence)
                    else -> action.decline(binding, state.stateVersion, state.controlSequence)
                }
                if (ok) {
                    accepted = true
                } else {
                    outcome = action.outcome(binding) ?: BotLiveApprovalOutcome.EXPIRED
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("BotLiveApproval", "Unable to save live approval action: ${action.receipt.actionId}", error)
                outcome = BotLiveApprovalOutcome.EXPIRED
            } finally {
                submitting = false
            }
        }
    }

    Column(Modifier.padding(MuseSpacing.md), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        Text(stringResource(R.string.bot_live_approval_download_title), style = MaterialTheme.typography.titleSmall)
        Text(
            stringResource(
                R.string.bot_live_approval_download_scope,
                stringResource(reportRegionLabel(action.region)),
                action.month.toString(),
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
        BotLiveApprovalMeta(row, assistantName)
        Text(
            text = stringResource(R.string.bot_approval_target, safeBotApprovalValue(action.origin)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val messageRes = when {
            outcome != null -> outcome?.messageRes()
            accepted -> R.string.apcard_handled
            submitting -> R.string.agent_approval_saving_decision
            else -> null
        }
        if (messageRes != null) {
            Text(
                text = stringResource(messageRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        } else {
            MuseCapsuleButton(
                text = stringResource(R.string.bot_live_approval_allow_download),
                onClick = { decide(allow = true) },
                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                labelMaxLines = 2,
            )
            MuseCapsuleButton(
                text = stringResource(R.string.bot_live_approval_skip_download),
                onClick = { decide(allow = false) },
                variant = IosCapsuleButtonVariant.Secondary,
                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                labelMaxLines = 2,
            )
        }
        if (onOpenTask != null) {
            MuseCapsuleButton(
                text = stringResource(R.string.agent_screen_open_task),
                onClick = onOpenTask,
                variant = IosCapsuleButtonVariant.Secondary,
                leadingIcon = MuseIcons.chevronRight,
                fillWidth = false,
                size = MuseButtonSize.Compact,
                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                labelMaxLines = 2,
            )
        }
    }
}

@Composable
private fun BotLiveUnresolvedApproval(
    receipt: BotLiveActionReceipt,
    row: BotLiveRow,
    assistantName: String?,
    onOpenTask: (() -> Unit)?,
    onAbandon: suspend () -> Boolean,
) {
    val state = row.state
    val scope = rememberCoroutineScope()
    var review by remember(receipt, state.stateVersion) { mutableStateOf(false) }
    var busy by remember(receipt, state.stateVersion) { mutableStateOf(false) }
    var stale by remember(receipt, state.stateVersion) { mutableStateOf(false) }
    val action = stringResource(actionLabel(receipt.kind))
    val sent = receipt.status == BotLiveActionStatus.SENT
    Column(Modifier.padding(MuseSpacing.md), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        Text(
            stringResource(if (sent) R.string.bot_live_approval_checking else R.string.bot_live_approval_unknown, action),
            style = MaterialTheme.typography.titleSmall,
        )
        BotLiveApprovalMeta(row, assistantName)
        if (stale) Text(stringResource(R.string.bot_live_approval_stale), style = MaterialTheme.typography.bodySmall)
        if (!sent) {
            MuseCapsuleButton(
                text = stringResource(R.string.bot_live_approval_review),
                onClick = { review = true },
                variant = IosCapsuleButtonVariant.Secondary,
                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                labelMaxLines = 2,
            )
        }
        if (onOpenTask != null) {
            MuseCapsuleButton(
                text = stringResource(R.string.agent_screen_open_task),
                onClick = onOpenTask,
                variant = IosCapsuleButtonVariant.Secondary,
                leadingIcon = MuseIcons.chevronRight,
                fillWidth = false,
                size = MuseButtonSize.Compact,
                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                labelMaxLines = 2,
            )
        }
    }
    if (review) {
        MuseDialog(
            onDismissRequest = { review = false },
            title = stringResource(R.string.bot_live_approval_unknown, action),
            content = { Text(stringResource(R.string.bot_live_approval_abandon_effect), style = MaterialTheme.typography.bodyMedium) },
            confirmText = stringResource(R.string.bot_live_approval_abandon),
            confirmEnabled = !busy,
            onConfirm = {
                if (!busy) {
                    busy = true
                    scope.launch {
                        try {
                            stale = !onAbandon()
                            review = false
                        } finally {
                            busy = false
                        }
                    }
                }
            },
            destructive = true,
        )
    }
}

@Composable
private fun BotLiveApprovalOutcomeCard(
    outcome: BotLiveApprovalOutcome,
    row: BotLiveRow,
    assistantName: String?,
    onOpenTask: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    Column(Modifier.padding(MuseSpacing.md), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            Text(
                text = stringResource(outcome.messageRes()),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            )
            androidx.compose.material3.IconButton(onClick = onDismiss) {
                Icon(
                    imageVector = MuseIcons.x,
                    contentDescription = stringResource(R.string.common_close),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                )
            }
        }
        BotLiveApprovalMeta(row, assistantName)
        if (onOpenTask != null) {
            MuseCapsuleButton(
                text = stringResource(R.string.agent_screen_open_task),
                onClick = onOpenTask,
                variant = IosCapsuleButtonVariant.Secondary,
                leadingIcon = MuseIcons.chevronRight,
                fillWidth = false,
                size = MuseButtonSize.Compact,
                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                labelMaxLines = 2,
            )
        }
    }
}

@Composable
private fun BotLiveApprovalMeta(row: BotLiveRow, assistantName: String?) {
    BotApprovalMeta(
        assistantName = assistantName.orEmpty(),
        taskLabel = row.task.goal,
        scopeText = row.task.resourceScope,
    )
}

private fun actionLabel(kind: BotLiveActionKind): Int = when (kind) {
    BotLiveActionKind.DOWNLOAD -> R.string.bot_live_approval_kind_download
    BotLiveActionKind.SUBMIT -> R.string.bot_live_approval_kind_submit
    BotLiveActionKind.SEND -> R.string.bot_live_approval_kind_send
    BotLiveActionKind.DELETE -> R.string.bot_live_approval_kind_delete
    BotLiveActionKind.SAVE -> R.string.bot_live_approval_kind_save
    BotLiveActionKind.REMOTE -> R.string.bot_live_approval_kind_remote
    BotLiveActionKind.WRITE -> R.string.bot_live_approval_kind_write
}

private fun reportRegionLabel(region: String): Int = when (BotReportRegion.entries.firstOrNull { it.canonical == region }) {
    BotReportRegion.EAST_CHINA -> R.string.bot_live_approval_east_china
    BotReportRegion.SOUTH_CHINA -> R.string.bot_live_approval_south_china
    BotReportRegion.NORTH_CHINA -> R.string.bot_live_approval_north_china
    BotReportRegion.CENTRAL_CHINA -> R.string.bot_live_approval_central_china
    BotReportRegion.SOUTHWEST_CHINA -> R.string.bot_live_approval_southwest_china
    BotReportRegion.NORTHWEST_CHINA -> R.string.bot_live_approval_northwest_china
    BotReportRegion.NORTHEAST_CHINA -> R.string.bot_live_approval_northeast_china
    BotReportRegion.NATIONWIDE, null -> R.string.bot_live_approval_nationwide
}
