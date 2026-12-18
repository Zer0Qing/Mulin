package io.zer0.muse.data.schedule

import io.zer0.muse.schedule.ScheduledTaskRunner
import org.junit.Assert.assertEquals
import org.junit.Test

class Audit08ScheduleRetryBoundaryTest {
    private val task = ScheduledTaskEntity(
        id = "task",
        name = "Daily check",
        enabled = true,
        nextRunAt = 5_000L,
        retryCount = 0,
    )

    @Test
    fun missedPermissionExpiredAndFailureBackoffAreDistinctStates() {
        val missed = execution(status = ScheduledTaskRunner.STATUS_MISSED, stage = null)
        assertEquals(ScheduleRunBadge.MISSED, task.scheduleRunBadge(missed))
        assertEquals(ScheduleRetryBoundary.MissedWindow, scheduleRetryBoundary(task, missed, retried = null))

        val expired = execution(status = ScheduledTaskRunner.STATUS_PERMISSION_EXPIRED, stage = ScheduleRunStage.MODEL)
        assertEquals(ScheduleRunBadge.PERMISSION_EXPIRED, task.scheduleRunBadge(expired))
        assertEquals(ScheduleRetryBoundary.PermissionExpired, scheduleRetryBoundary(task, expired, retried = null))

        val legacySourceFailure = execution(status = "failed", stage = ScheduleRunStage.SOURCE)
        assertEquals(ScheduleRunBadge.PERMISSION_EXPIRED, task.scheduleRunBadge(legacySourceFailure))
        assertEquals(ScheduleRetryBoundary.PermissionExpired, scheduleRetryBoundary(task, legacySourceFailure, retried = null))

        val backoffTask = task.copy(retryCount = 2, nextRunAt = 6_000L)
        val failed = execution(status = "failed", stage = ScheduleRunStage.MODEL)
        assertEquals(ScheduleRunBadge.FAILURE_BACKOFF, backoffTask.scheduleRunBadge(failed))
        assertEquals(
            ScheduleRetryBoundary.BackoffPending(6_000L),
            scheduleRetryBoundary(backoffTask, failed, retried = null),
        )
    }

    @Test
    fun retryBoundarySeparatesSafeRetryFromExistingReceiptSaveFailureAndBusyTask() {
        val failed = execution(status = "failed", stage = ScheduleRunStage.MODEL)
        assertEquals(ScheduleRunBadge.FAILED, task.scheduleRunBadge(failed))
        assertEquals(ScheduleRetryBoundary.Allowed, scheduleRetryBoundary(task, failed, retried = null))

        val paused = task.copy(enabled = false, retryCount = 2)
        assertEquals(
            ScheduleRetryBoundary.Allowed,
            scheduleRetryBoundary(paused, failed, retried = null),
        )

        val retried = execution(id = "retry-receipt", status = "success", stage = null)
        assertEquals(
            ScheduleRetryBoundary.AlreadyRetried(retried.id),
            scheduleRetryBoundary(task, failed, retried),
        )

        val saveFailure = execution(status = "failed", stage = ScheduleRunStage.SAVE)
        assertEquals(
            ScheduleRetryBoundary.SaveStageCannotRetry,
            scheduleRetryBoundary(task, saveFailure, retried = null),
        )

        val busy = task.copy(nextRunAt = SCHEDULED_TASK_IN_PROGRESS)
        assertEquals(ScheduleRetryBoundary.TaskBusy, scheduleRetryBoundary(busy, failed, retried = null))
        assertEquals(ScheduleRetryBoundary.TaskUnavailable, scheduleRetryBoundary(null, failed, retried = null))
        assertEquals(
            ScheduleRetryBoundary.TaskUnavailable,
            scheduleRetryBoundary(task.copy(actionType = "ui107_group_task"), failed, retried = null),
        )

        val completed = execution(status = "success", stage = null)
        assertEquals(ScheduleRetryBoundary.NotFailed, scheduleRetryBoundary(task, completed, retried = null))
    }

    private fun execution(
        id: String = "run",
        status: String,
        stage: ScheduleRunStage?,
    ): ScheduledTaskExecutionEntity = ScheduledTaskExecutionEntity(
        id = id,
        taskId = task.id,
        executedAt = 10L,
        status = status,
        errorMessage = stage?.encode("failure detail").orEmpty(),
    )
}
