package io.zer0.muse.ui.common.chat

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.InquiryMission
import io.zer0.muse.data.session.ActionResult
import io.zer0.muse.data.session.TaskFollowUp
import io.zer0.muse.ui.agentbot.BotLiveRow
import io.zer0.muse.ui.agentbot.confirmedStatusLabel

internal fun TaskFollowUp.actionLabel(): Int? = when (result) {
    ActionResult.TIMED_OUT -> R.string.task_inquiry_timeout
    ActionResult.CONFIRMED -> R.string.task_inquiry_confirmed
    ActionResult.ENDED -> R.string.task_inquiry_ended
    ActionResult.WAITING, ActionResult.INTERRUPTED ->
        if (website) R.string.task_inquiry_site else R.string.task_inquiry_interrupted
    null -> null
}

/** The only durable fallback belongs to the question. A live gate or published answer already has its own UI. */
@Composable
internal fun TaskFollowUp.ShowTaskNote(active: Boolean) {
    val resource = when {
        !active && !published && result != null -> actionLabel()
        notificationMissed -> R.string.task_inquiry_notification
        else -> null
    }
    if (resource != null) Text(stringResource(resource), style = MaterialTheme.typography.bodyMedium)
}

internal fun taskFeedback(
    context: Context,
    missions: List<InquiryMission>?,
    foreground: Int?,
    selected: Boolean = false,
): String {
    val target = missions?.singleOrNull()
    val label = taskFeedbackLabel(missions, foreground, selected)
    val text = context.getString(label)
    return if (target != null && target.total > 0 && target.steps in 0..target.total &&
        label != R.string.task_inquiry_choose && label != R.string.task_inquiry_unknown
    ) "$text · ${target.steps}/${target.total}" else text
}

internal fun taskFeedbackLabel(missions: List<InquiryMission>?, foreground: Int?, selected: Boolean): Int {
    val unknown = R.string.task_inquiry_unknown
    val target = missions?.singleOrNull()
    return when {
        selected && target == null -> unknown
        !selected && foreground != null && missions.isNullOrEmpty() -> foreground
        missions.isNullOrEmpty() -> unknown
        target == null || !selected && foreground != null -> R.string.task_inquiry_choose
        target.live != null -> BotLiveRow(target.task, target.live).confirmedStatusLabel()
        else -> when (target.task.status) {
            BotTaskStatus.QUEUED -> R.string.agent_bot_status_queued
            BotTaskStatus.RUNNING -> R.string.agent_bot_status_running
            BotTaskStatus.WAITING_RESOURCE -> R.string.agent_bot_status_waiting_resource
            BotTaskStatus.WAITING_APPROVAL -> R.string.agent_bot_status_waiting_approval
            BotTaskStatus.REVIEWING -> R.string.agent_bot_status_reviewing
            BotTaskStatus.SUCCEEDED -> R.string.bot98_goalstore_completed
            BotTaskStatus.FAILED -> R.string.agent_bot_status_failed
            BotTaskStatus.PARTIAL -> R.string.agent_bot_status_partial
            BotTaskStatus.NEEDS_USER -> R.string.agent_bot_status_needs_user
            BotTaskStatus.CANCELLED -> R.string.agent_bot_status_cancelled
            BotTaskStatus.CANCEL_REQUESTED -> R.string.agent_bot_status_cancelling
            else -> unknown
        }
    }
}
