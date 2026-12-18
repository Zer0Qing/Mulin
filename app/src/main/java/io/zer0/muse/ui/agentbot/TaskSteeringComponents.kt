package io.zer0.muse.ui.agentbot

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.TaskSteeringEvent
import io.zer0.muse.data.agentbot.TaskSteeringNotExecutedReason
import io.zer0.muse.data.agentbot.TaskSteeringOutcome

internal sealed interface TaskSteeringStage {
    data class Queued(val count: Int) : TaskSteeringStage
    data class Received(val count: Int) : TaskSteeringStage
    data class NotExecuted(val count: Int, val reason: TaskSteeringNotExecutedReason) : TaskSteeringStage
}

/**
 * 已排队来自待接收队列，已收到或未执行来自最近一次有依据的结果。
 */
internal fun taskSteeringStage(pendingCount: Int, outcome: TaskSteeringOutcome?): TaskSteeringStage? {
    if (pendingCount > 0) return TaskSteeringStage.Queued(pendingCount)
    return when (val latest = outcome?.events?.lastOrNull()) {
        is TaskSteeringEvent.Received -> TaskSteeringStage.Received(latest.count)
        is TaskSteeringEvent.NotExecuted -> TaskSteeringStage.NotExecuted(latest.texts.size, latest.reason)
        null -> null
    }
}

internal sealed interface TaskStopStage {
    data object Stopping : TaskStopStage
    data object Stopped : TaskStopStage
    data object StoppedWithEffects : TaskStopStage
    data object NeedsVerification : TaskStopStage
}

/**
 * 只有执行端完成结算才进入停止成功；等待确认和结果不明分开呈现。
 */
internal fun taskStopStage(status: String, stopRecorded: Boolean = false): TaskStopStage? = when (status) {
    BotTaskStatus.CANCEL_REQUESTED -> TaskStopStage.Stopping
    BotTaskStatus.CANCELLED -> TaskStopStage.Stopped
    BotTaskStatus.PARTIAL -> if (stopRecorded) TaskStopStage.StoppedWithEffects else null
    BotTaskStatus.UNKNOWN -> TaskStopStage.NeedsVerification
    else -> null
}

/** 正在做的任务插话是补充；尚未开工的排队任务只能下一轮再发。 */
internal fun taskSteerSubmitLabel(status: String): Int = if (status == BotTaskStatus.RUNNING) {
    R.string.audit03_steer_supplement_running
} else {
    R.string.audit03_steer_next_round
}

internal fun TaskSteeringNotExecutedReason.labelResource(): Int = when (this) {
    TaskSteeringNotExecutedReason.CANCELLED -> R.string.agent_task_steering_not_executed_cancelled
    TaskSteeringNotExecutedReason.TASK_ENDED -> R.string.agent_task_steering_not_executed_task_ended
    TaskSteeringNotExecutedReason.ATTEMPT_ENDED -> R.string.agent_task_steering_not_executed_attempt_ended
    TaskSteeringNotExecutedReason.TARGET_CHANGED -> R.string.agent_task_steering_not_executed_target_changed
}

@Composable
internal fun TaskSteeringStatusLine(
    pendingCount: Int,
    outcome: TaskSteeringOutcome?,
    modifier: Modifier = Modifier,
) {
    val stage = taskSteeringStage(pendingCount, outcome) ?: return
    val text = when (stage) {
        is TaskSteeringStage.Queued -> stringResource(R.string.agent_task_steering_stage_queued, stage.count)
        is TaskSteeringStage.Received -> stringResource(R.string.agent_task_steering_stage_received, stage.count)
        is TaskSteeringStage.NotExecuted -> stringResource(
            R.string.agent_task_steering_stage_not_executed_detail,
            stringResource(R.string.agent_task_steering_stage_not_executed, stage.count),
            stringResource(stage.reason.labelResource()),
        )
    }
    Text(
        text = text,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun TaskStopStatusLine(
    status: String,
    stopRecorded: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val stage = taskStopStage(status, stopRecorded) ?: return
    val text = when (stage) {
        TaskStopStage.Stopping -> stringResource(R.string.agent_task_stop_status_stopping)
        TaskStopStage.Stopped -> stringResource(R.string.agent_task_stop_status_stopped)
        TaskStopStage.StoppedWithEffects -> stringResource(R.string.agent_task_stop_status_stopped_with_effects)
        TaskStopStage.NeedsVerification -> stringResource(R.string.agent_task_stop_status_needs_verification)
    }
    Text(
        text = text,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
