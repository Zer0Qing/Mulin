package io.zer0.muse.ui.schedule

import io.zer0.muse.data.schedule.ScheduleRetryBoundary

import io.zer0.common.Logger
import io.zer0.muse.automation.core.AutomationExecutionState
import io.zer0.muse.data.quicknote.Ui107NoteTaskSource
import io.zer0.muse.data.schedule.AutomationConfig.toIdsList
import io.zer0.muse.data.schedule.SCHEDULED_TASK_IN_PROGRESS
import io.zer0.muse.data.schedule.ScheduledTaskAction
import io.zer0.muse.data.schedule.ScheduledTaskEntity
import io.zer0.muse.data.schedule.ScheduledTaskExecutionEntity
import io.zer0.muse.data.schedule.decodeActionForExecution
import io.zer0.muse.data.schedule.executionPresentation
import io.zer0.muse.schedule.ScheduledTaskRunner

internal sealed interface ScheduleExtraRunPlan {
    data object Paused : ScheduleExtraRunPlan
    data object NoNext : ScheduleExtraRunPlan
    data object Running : ScheduleExtraRunPlan
    data class Planned(val at: Long) : ScheduleExtraRunPlan
}

internal fun ScheduledTaskEntity.extraRunPlan(): ScheduleExtraRunPlan = when {
    !enabled -> ScheduleExtraRunPlan.Paused
    nextRunAt == SCHEDULED_TASK_IN_PROGRESS -> ScheduleExtraRunPlan.Running
    nextRunAt <= 0 || ScheduledTaskRunner.isPlaceholderNextRun(nextRunAt) -> ScheduleExtraRunPlan.NoNext
    else -> ScheduleExtraRunPlan.Planned(nextRunAt)
}

internal sealed interface ScheduleExtraRunEffect {
    data object RequestModel : ScheduleExtraRunEffect
    data object CreateNote : ScheduleExtraRunEffect
    data object SendNotice : ScheduleExtraRunEffect
    data object QueueRoutine : ScheduleExtraRunEffect
    data class CallTool(val id: String) : ScheduleExtraRunEffect
}

internal sealed interface ScheduleExtraRunCheck {
    data object Checking : ScheduleExtraRunCheck
    data object ReadFailed : ScheduleExtraRunCheck
    data object Changed : ScheduleExtraRunCheck
    data object Claimed : ScheduleExtraRunCheck
    data object InvalidAction : ScheduleExtraRunCheck
    data object ReviewMissingReceipt : ScheduleExtraRunCheck
    data class RetryBlocked(val boundary: ScheduleRetryBoundary) : ScheduleExtraRunCheck
    data class Due(val at: Long) : ScheduleExtraRunCheck
    data class Review(val execution: ScheduledTaskExecutionEntity) : ScheduleExtraRunCheck
    data class Ready(
        val plan: ScheduleExtraRunPlan,
        val effect: ScheduleExtraRunEffect,
        val hasFollowUpTasks: Boolean,
    ) : ScheduleExtraRunCheck
}

internal data class ScheduleExtraRunRequest(
    val taskCreatedAt: Long,
    val previousRunAt: Long,
    val requestedAt: Long,
    val receiptId: String?,
)

internal data class ScheduleExtraRunReview(
    val reviewedIds: Set<String> = emptySet(),
    val reviewedMissingReceipt: Boolean = false,
)

internal fun checkScheduleExtraRun(
    expected: ScheduledTaskEntity,
    current: ScheduledTaskEntity?,
    recentExecutions: List<ScheduledTaskExecutionEntity>,
    review: ScheduleExtraRunReview,
    now: Long,
    unconfirmedRequest: ScheduleExtraRunRequest? = null,
): ScheduleExtraRunCheck {
    if (current?.nextRunAt == SCHEDULED_TASK_IN_PROGRESS) return ScheduleExtraRunCheck.Claimed
    if (current != expected) return ScheduleExtraRunCheck.Changed

    val request = unconfirmedRequest?.takeIf { it.taskCreatedAt == current.createdAt }
    val requestAnchor = request?.let { it.previousRunAt.takeIf { at -> at > 0 } ?: it.requestedAt }
    val currentAnchor = current.lastRunAt.takeIf { it > 0 }
    val relevantSince = listOfNotNull(requestAnchor, currentAnchor).minOrNull()
    val taskExecutions = recentExecutions.filter { it.taskId == current.id }
    val trackedReceipt = taskExecutions.firstOrNull { it.id == request?.receiptId }
    // Use the claim time to scope history. Only an exact receipt identifies a request.
    val unreviewed = taskExecutions.asSequence()
        .filter { it.id == trackedReceipt?.id || (relevantSince != null && it.executedAt >= relevantSince) }
        .firstOrNull {
            it.id !in review.reviewedIds && it.executionPresentation().state == AutomationExecutionState.RESULT_UNKNOWN
        }
    if (unreviewed != null) return ScheduleExtraRunCheck.Review(unreviewed)
    if (request != null && trackedReceipt == null && !review.reviewedMissingReceipt) {
        return ScheduleExtraRunCheck.ReviewMissingReceipt
    }

    val plan = current.extraRunPlan()
    if (plan is ScheduleExtraRunPlan.Planned && plan.at <= now) return ScheduleExtraRunCheck.Due(plan.at)

    val effect = if (current.id.startsWith("routine:")) {
        ScheduleExtraRunEffect.QueueRoutine
    } else if (current.actionType == Ui107NoteTaskSource.ACTION_TYPE) {
        ScheduleExtraRunEffect.RequestModel
    } else {
        val action = try {
            current.decodeActionForExecution()
        } catch (error: IllegalArgumentException) {
            Logger.w("ScheduledTasks", "Could not preview task action: ${error.javaClass.simpleName}")
            return ScheduleExtraRunCheck.InvalidAction
        }
        when (action) {
            ScheduledTaskAction.ModelPrompt -> ScheduleExtraRunEffect.RequestModel
            is ScheduledTaskAction.QuickNote -> ScheduleExtraRunEffect.CreateNote
            is ScheduledTaskAction.Notification -> ScheduleExtraRunEffect.SendNotice
            is ScheduledTaskAction.ToolCall -> ScheduleExtraRunEffect.CallTool(action.toolId)
        }
    }
    return ScheduleExtraRunCheck.Ready(plan, effect, current.nextTaskIdsJson.toIdsList().isNotEmpty())
}
