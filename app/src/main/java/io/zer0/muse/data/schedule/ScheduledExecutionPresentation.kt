package io.zer0.muse.data.schedule

import io.zer0.muse.automation.core.AutomationExecutionPresentation
import io.zer0.muse.automation.core.AutomationExecutionState
import io.zer0.muse.schedule.ScheduledTaskRunner

internal fun ScheduledTaskExecutionEntity.executionPresentation(): AutomationExecutionPresentation {
    val state = when (status) {
        "success" -> AutomationExecutionState.COMPLETED
        "skipped", ScheduledTaskRunner.STATUS_MISSED -> AutomationExecutionState.SKIPPED
        "cancelled" -> AutomationExecutionState.CANCELLED
        "not_dispatched", ScheduledTaskRunner.STATUS_STOPPED -> AutomationExecutionState.NOT_DISPATCHED
        SCHEDULED_TOOL_DISPATCHED, "result_unknown", ScheduledTaskRunner.STATUS_UNKNOWN -> AutomationExecutionState.RESULT_UNKNOWN
        "failed", ScheduledTaskRunner.STATUS_PERMISSION_EXPIRED -> if (errorMessage == LEGACY_UNCONFIRMED_TOOL_RESULT) {
            AutomationExecutionState.RESULT_UNKNOWN
        } else {
            AutomationExecutionState.FAILED
        }
        else -> AutomationExecutionState.RESULT_UNKNOWN
    }
    return AutomationExecutionPresentation(
        state,
        noticePending = scheduledNoticeStatus in setOf(ScheduledTaskNoticeStatus.PENDING, ScheduledTaskNoticeStatus.RETRY),
    )
}

private const val LEGACY_UNCONFIRMED_TOOL_RESULT = "上次定时工具执行因中断未能确认结果。请先核实外部操作。"
