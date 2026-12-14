package io.zer0.muse.ui.agentbot

import androidx.annotation.StringRes
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotLivePhase
import io.zer0.muse.data.agentbot.BotTaskStatus

@StringRes
internal fun BotLiveRow.confirmedStatusLabel(): Int = when (state.phase) {
    BotLivePhase.QUEUED -> R.string.agent_bot_status_queued
    BotLivePhase.WAITING_RESULT -> R.string.ux91_wake_waiting_result
    BotLivePhase.RUNNING -> when (task.status) {
        BotTaskStatus.WAITING_APPROVAL -> R.string.agent_bot_status_waiting_approval
        BotTaskStatus.WAITING_RESOURCE -> R.string.agent_bot_status_waiting_resource
        BotTaskStatus.REVIEWING -> R.string.agent_bot_status_reviewing
        BotTaskStatus.NEEDS_USER -> R.string.agent_bot_status_needs_user
        else -> R.string.agent_bot_status_running
    }
    BotLivePhase.PAUSED -> R.string.routine_workflow_paused
    BotLivePhase.USER_CONTROL -> R.string.channel_badge_manual_paused
    BotLivePhase.NEEDS_CONFIRMATION -> R.string.agent_bot_status_needs_user
    BotLivePhase.RECOVERY -> R.string.agent_bot_status_reviewing
    BotLivePhase.CANCELLED -> R.string.agent_bot_status_cancelled
    BotLivePhase.FINISHED -> when (task.status) {
        BotTaskStatus.SUCCEEDED -> R.string.proactive_ledger_status_done
        BotTaskStatus.PARTIAL -> R.string.agent_bot_status_partial
        BotTaskStatus.FAILED -> R.string.agent_bot_status_failed
        BotTaskStatus.CANCELLED -> R.string.agent_bot_status_cancelled
        else -> R.string.agent_bot_status_unknown
    }
}
