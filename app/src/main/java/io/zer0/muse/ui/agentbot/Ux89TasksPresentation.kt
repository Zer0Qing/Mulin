package io.zer0.muse.ui.agentbot

import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotLiveActionKind
import io.zer0.muse.data.agentbot.BotLiveActionReceipt
import io.zer0.muse.data.agentbot.BotLiveActionStatus
import io.zer0.muse.data.agentbot.BotLiveCommand
import io.zer0.muse.data.agentbot.BotLiveCommandKind
import io.zer0.muse.data.agentbot.BotLiveCommandStatus
import io.zer0.muse.data.agentbot.BotLivePhase
import io.zer0.muse.data.agentbot.BotTaskStatus

internal fun BotLiveRow.ux89CanChoose(): Boolean = !state.phase.terminal && !state.revoked && !BotTaskStatus.isTerminal(task.status) &&
    task.status != BotTaskStatus.CANCEL_REQUESTED

internal fun BotLiveRow.ux89CanShowWork(): Boolean =
    !state.revoked && !state.hasPendingControl && state.unresolvedActions == 0 && state.binding.runId.isNotBlank() &&
        (
            state.phase == BotLivePhase.RUNNING && ux89CanChoose() ||
                state.phase == BotLivePhase.FINISHED && task.status == BotTaskStatus.SUCCEEDED
            )

internal fun BotLiveRow.ux89MatchesPendingDownload(receipt: BotLiveActionReceipt, now: Long): Boolean =
    ux89CanChoose() && !state.hasPendingControl && state.unresolvedActions == 0 && state.phase == BotLivePhase.RUNNING &&
        receipt.kind == BotLiveActionKind.DOWNLOAD && receipt.status == BotLiveActionStatus.PREPARED &&
        receipt.taskId == state.binding.taskId && receipt.runId == state.binding.runId &&
        receipt.revision == state.binding.revision && receipt.generation == state.binding.generation &&
        receipt.processId == state.processId && receipt.stateVersion == state.stateVersion &&
        receipt.controlSequence == state.controlSequence && now < receipt.approvalExpiresAt

internal fun BotLiveRow.ux89ControlLabel(command: BotLiveCommand?): Int? {
    if (command == null || command.taskId != task.taskId || command.sequence != state.controlSequence) return null
    return when {
        state.hasPendingControl && command.status in setOf(BotLiveCommandStatus.RECEIVED, BotLiveCommandStatus.CLAIMED) ->
            when (command.kind) {
                BotLiveCommandKind.PAUSE -> R.string.ux89_tasks_pausing
                BotLiveCommandKind.CANCEL -> R.string.bot_live_panel_cancelling
                BotLiveCommandKind.FREEZE -> R.string.ux89_tasks_holding
                BotLiveCommandKind.RESUME, BotLiveCommandKind.AMEND, BotLiveCommandKind.TAKEOVER,
                BotLiveCommandKind.RETURN, BotLiveCommandKind.REVOKE,
                -> null
            }
        !state.hasPendingControl && state.phase == BotLivePhase.NEEDS_CONFIRMATION &&
            command.kind == BotLiveCommandKind.FREEZE && command.status == BotLiveCommandStatus.APPLIED &&
            command.inputRevision == state.lastInputSequence -> R.string.ux89_tasks_held
        else -> null
    }
}

internal fun ux89TaskDuplicateOrdinal(group: List<BotLiveRow>, row: BotLiveRow): Int? {
    val matching = group.filter { it.task.createdAt.coerceAtLeast(0) / 1_000 == row.task.createdAt.coerceAtLeast(0) / 1_000 }
        .sortedBy { it.task.taskId }
    if (matching.size < 2 && row.task.createdAt > 0) return null
    return (matching.indexOf(row) + 1).takeIf { it > 0 }
}
