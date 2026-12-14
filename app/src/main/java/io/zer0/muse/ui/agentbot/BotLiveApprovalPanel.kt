package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotLiveActionConfirmations
import io.zer0.muse.data.agentbot.BotLiveActionKind
import io.zer0.muse.data.agentbot.BotLiveActionReceipt
import io.zer0.muse.data.agentbot.BotLiveActionStatus
import io.zer0.muse.data.agentbot.BotLiveEnvironment
import io.zer0.muse.data.agentbot.BotLiveFeatures
import io.zer0.muse.data.agentbot.BotLivePendingAction
import io.zer0.muse.data.agentbot.BotLiveState
import io.zer0.muse.data.agentbot.BotReportRegion
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch

@Composable
internal fun BotLiveApprovalPanel(row: BotLiveRow) {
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
        flags.enabled && flags.web && !state.revoked && !state.hasPendingControl &&
            it.matches(binding, state.stateVersion, state.controlSequence)
    }
    val visibleReceipts = unresolved.filter { it.taskId == binding.taskId && it.generation == binding.generation }
    if (visiblePending == null && visibleReceipts.isEmpty()) return

    CardGroup {
        if (visiblePending != null) {
            content(key = visiblePending.receipt.confirmationId) {
                BotLiveApprovalRequest(visiblePending, state)
            }
        }
        visibleReceipts.forEach { receipt ->
            content(key = receipt.actionId) {
                BotLiveUnresolvedApproval(receipt, state) {
                    BotLiveEnvironment.isCurrent(binding) && ledger.unresolvedActions(binding).any { it == receipt } &&
                        ledger.abandonUnknownAction(binding, receipt.actionId, state.stateVersion)
                }
            }
        }
    }
}

@Composable
private fun BotLiveApprovalRequest(action: BotLivePendingAction, state: BotLiveState) {
    val scope = rememberCoroutineScope()
    var busy by remember(action) { mutableStateOf(false) }
    var stale by remember(action) { mutableStateOf(false) }
    val binding = state.binding

    fun decide(allow: Boolean) {
        if (busy || stale) return
        busy = true
        scope.launch {
            try {
                val accepted = when {
                    !BotLiveEnvironment.isCurrent(binding) -> false
                    allow -> action.approve(binding, state.stateVersion, state.controlSequence)
                    else -> action.decline(binding, state.stateVersion, state.controlSequence)
                }
                stale = !accepted
            } finally {
                busy = false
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
        Text(action.origin, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (stale) {
            Text(stringResource(R.string.bot_live_approval_stale), style = MaterialTheme.typography.bodySmall)
        } else {
            MuseCapsuleButton(
                text = stringResource(R.string.bot_live_approval_allow_download),
                onClick = { decide(allow = true) },
                enabled = !busy,
                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                labelMaxLines = 2,
            )
            MuseCapsuleButton(
                text = stringResource(R.string.bot_live_approval_skip_download),
                onClick = { decide(allow = false) },
                enabled = !busy,
                variant = IosCapsuleButtonVariant.Secondary,
                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                labelMaxLines = 2,
            )
        }
    }
}

@Composable
private fun BotLiveUnresolvedApproval(receipt: BotLiveActionReceipt, state: BotLiveState, onAbandon: suspend () -> Boolean) {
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
