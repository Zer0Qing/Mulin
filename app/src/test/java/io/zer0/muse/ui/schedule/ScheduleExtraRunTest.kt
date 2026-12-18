package io.zer0.muse.ui.schedule

import io.zer0.common.Logger
import io.zer0.muse.data.schedule.SCHEDULED_TASK_IN_PROGRESS
import io.zer0.muse.data.schedule.ScheduledTaskEntity
import io.zer0.muse.data.schedule.ScheduledTaskExecutionEntity
import io.zer0.muse.schedule.CronExpression
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleExtraRunTest {
    private val task = ScheduledTaskEntity(id = "task", name = "Daily check", nextRunAt = 200L, lastRunAt = 5L)
    private val missingRequest = ScheduleExtraRunRequest(task.createdAt, task.lastRunAt, requestedAt = 100L, receiptId = null)

    @Test
    fun futureSlotKeepsTheStoredTime() {
        assertEquals(
            ScheduleExtraRunCheck.Ready(ScheduleExtraRunPlan.Planned(200L), ScheduleExtraRunEffect.RequestModel, false),
            check(task, now = 199L),
        )
    }

    @Test
    fun confirmationAtOrAfterTheSlotCannotExecuteAnExtraRun() {
        assertTrue(check(task, now = 199L) is ScheduleExtraRunCheck.Ready)
        assertEquals(ScheduleExtraRunCheck.Due(200L), check(task, now = 200L))
        assertEquals(ScheduleExtraRunCheck.Due(200L), check(task, now = 201L))
    }

    @Test
    fun pausedTasksCanRunWithoutPresentingAnActiveSchedule() {
        for (at in listOf(200L, 1L, 0L, CronExpression.NO_MATCH)) {
            val paused = task.copy(enabled = false, nextRunAt = at)
            assertEquals(
                ScheduleExtraRunCheck.Ready(ScheduleExtraRunPlan.Paused, ScheduleExtraRunEffect.RequestModel, false),
                check(paused),
            )
            assertFalse(paused.enabled)
        }
    }

    @Test
    fun placeholdersNeverBecomeDisplayedTimes() {
        assertEquals(ScheduleExtraRunPlan.NoNext, task.copy(nextRunAt = CronExpression.NO_MATCH).extraRunPlan())
        assertEquals(ScheduleExtraRunPlan.NoNext, task.copy(nextRunAt = 0L).extraRunPlan())
        assertEquals(ScheduleExtraRunPlan.Running, task.copy(nextRunAt = SCHEDULED_TASK_IN_PROGRESS).extraRunPlan())
    }

    @Test
    fun freshClaimDeletionAndConfigurationEditsInvalidateConfirmation() {
        assertEquals(ScheduleExtraRunCheck.Claimed, check(task, current = task.copy(nextRunAt = SCHEDULED_TASK_IN_PROGRESS)))
        assertEquals(ScheduleExtraRunCheck.Changed, check(task, current = null))
        assertEquals(ScheduleExtraRunCheck.Changed, check(task, current = task.copy(enabled = false)))
        assertEquals(ScheduleExtraRunCheck.Changed, check(task, current = task.copy(prompt = "Different action")))
        assertEquals(ScheduleExtraRunCheck.Changed, check(task, current = task.copy(nextRunAt = 300L)))
    }

    @Test
    fun skippedAndMissedSlotsDoNotHideAnUnknownAction() {
        val unknown = execution("unknown", 5L, "unknown")
        val records = listOf(execution("missed", 8L, "missed"), execution("skip", 7L, "skipped"), unknown)
        assertEquals(ScheduleExtraRunCheck.Review(unknown), check(task, recent = records, now = 250L))
        assertEquals(ScheduleExtraRunCheck.Due(200L), check(task, recent = records, reviewed = setOf(unknown.id), now = 250L))
    }

    @Test
    fun anAcknowledgedReceiptDoesNotClearAnotherReceiptAtTheSameTime() {
        val first = execution("unknown-a", 5L, "unknown")
        val second = execution("unknown-b", 5L, "result_unknown")
        val records = listOf(execution("other", 6L, "unknown").copy(taskId = "different-task"), first, second)
        assertEquals(ScheduleExtraRunCheck.Review(first), check(task, recent = records))
        assertEquals(ScheduleExtraRunCheck.Review(second), check(task, recent = records, reviewed = setOf(first.id)))
        assertTrue(check(task, recent = records, reviewed = setOf(first.id, second.id)) is ScheduleExtraRunCheck.Ready)
    }

    @Test
    fun aNewerFailureDoesNotHideAnUnknownAction() {
        val first = execution("recent-unknown", 6L, "unknown")
        val second = execution("older-unknown", 5L, "unknown")
        val records = listOf(execution("failed", 7L, "failed"), first, second)
        assertEquals(ScheduleExtraRunCheck.Review(first), check(task, recent = records))
        assertEquals(ScheduleExtraRunCheck.Review(second), check(task, recent = records, reviewed = setOf(first.id)))
    }

    @Test
    fun aMissingRequestAndAnUnknownReceiptNeedIndependentReviews() {
        val unknown = execution("unknown", 5L, "unknown")
        val paused = task.copy(enabled = false)
        val records = listOf(unknown)
        assertEquals(ScheduleExtraRunCheck.Review(unknown), check(paused, recent = records, request = missingRequest))
        assertEquals(
            ScheduleExtraRunCheck.ReviewMissingReceipt,
            check(paused, recent = records, reviewed = setOf(unknown.id), request = missingRequest),
        )
        assertEquals(
            ScheduleExtraRunCheck.Review(unknown),
            check(paused, recent = records, request = missingRequest, reviewedMissingReceipt = true),
        )
        assertEquals(
            ScheduleExtraRunCheck.Ready(ScheduleExtraRunPlan.Paused, ScheduleExtraRunEffect.RequestModel, false),
            check(paused, recent = records, reviewed = setOf(unknown.id), request = missingRequest, reviewedMissingReceipt = true),
        )
    }

    @Test
    fun cancellingBeforeFinalConfirmationDoesNotKeepEitherAcknowledgement() {
        val unknown = execution("unknown", 5L, "unknown")
        val records = listOf(unknown)
        val cancelledPreview = check(
            task,
            recent = records,
            reviewed = setOf(unknown.id),
            request = missingRequest,
            reviewedMissingReceipt = true,
        )
        assertTrue(cancelledPreview is ScheduleExtraRunCheck.Ready)
        assertEquals(ScheduleExtraRunCheck.Review(unknown), check(task, recent = records, request = missingRequest))
        assertEquals(ScheduleExtraRunCheck.ReviewMissingReceipt, check(task, reviewed = setOf(unknown.id), request = missingRequest))
    }

    @Test
    fun aLateUnknownReceiptInvalidatesReadyEvenAfterReviewingTheMissingRequest() {
        val late = execution("late", 110L, "unknown")
        assertEquals(ScheduleExtraRunCheck.ReviewMissingReceipt, check(task, request = missingRequest))
        assertTrue(check(task, request = missingRequest, reviewedMissingReceipt = true) is ScheduleExtraRunCheck.Ready)
        assertEquals(
            ScheduleExtraRunCheck.Review(late),
            check(task, recent = listOf(late), request = missingRequest, reviewedMissingReceipt = true),
        )
        assertEquals(
            ScheduleExtraRunCheck.ReviewMissingReceipt,
            check(task, recent = listOf(late), reviewed = setOf(late.id), request = missingRequest),
        )
    }

    @Test
    fun onlyTheTrackedIdCanSupplyTheReceiptForAKnownRequest() {
        val tracked = execution("tracked", 5L, "unknown")
        val unrelated = execution("unrelated", 9L, "success")
        val resumed = task.copy(lastRunAt = 8L)
        val request = missingRequest.copy(receiptId = tracked.id)
        assertEquals(
            ScheduleExtraRunCheck.ReviewMissingReceipt,
            check(resumed, recent = listOf(unrelated, tracked.copy(taskId = "elsewhere", status = "success")), request = request),
        )
        assertEquals(ScheduleExtraRunCheck.Review(tracked), check(resumed, recent = listOf(unrelated, tracked), request = request))
        assertTrue(
            check(resumed, recent = listOf(unrelated, tracked.copy(status = "success")), request = request) is ScheduleExtraRunCheck.Ready,
        )
        assertEquals(ScheduleExtraRunCheck.ReviewMissingReceipt, check(resumed, recent = listOf(unrelated), request = missingRequest))
    }

    @Test
    fun aLaterSuccessDoesNotResolveAnUnknownActionFromTheRequestWindow() {
        val unknown = execution("unknown", 5L, "unknown")
        val laterSuccess = execution("success", 40L, "success")
        val resumed = task.copy(lastRunAt = 25L)
        assertEquals(
            ScheduleExtraRunCheck.Review(unknown),
            check(resumed, recent = listOf(laterSuccess, unknown), request = missingRequest),
        )
        assertEquals(
            ScheduleExtraRunCheck.ReviewMissingReceipt,
            check(resumed, recent = listOf(laterSuccess, unknown), reviewed = setOf(unknown.id), request = missingRequest),
        )
    }

    @Test
    fun olderHistoryOutsideTheCurrentRequestWindowDoesNotGateAPausedTask() {
        val oldUnknown = execution("historical", 4L, "unknown")
        val paused = task.copy(enabled = false)
        assertTrue(check(paused, recent = listOf(oldUnknown)) is ScheduleExtraRunCheck.Ready)
        assertEquals(ScheduleExtraRunCheck.ReviewMissingReceipt, check(paused, recent = listOf(oldUnknown), request = missingRequest))
        val replaced = paused.copy(createdAt = paused.createdAt + 1)
        assertTrue(check(replaced, recent = listOf(oldUnknown), request = missingRequest) is ScheduleExtraRunCheck.Ready)
    }

    @Test
    fun aCompletedExecutionWithPendingNoticeDoesNotRequireResultReview() {
        val completed = execution("completed", 6L, "success").copy(noticeTitle = "Notice", noticeDueAt = 10L)
        assertTrue(check(task, recent = listOf(completed)) is ScheduleExtraRunCheck.Ready)
    }

    @Test
    fun aLegacyUnconfirmedToolFailureStillRequiresReview() {
        val legacy = execution("legacy", 5L, "failed").copy(
            errorMessage = "上次定时工具执行因中断未能确认结果。请先核实外部操作。",
        )
        assertEquals(ScheduleExtraRunCheck.Review(legacy), check(task, recent = listOf(legacy)))
    }

    @Test
    fun toolAndFollowUpPreviewComeFromTheStoredConfiguration() {
        val tool = task.copy(
            actionType = "call_tool",
            actionConfigJson = """{"type":"call_tool","config":{"toolId":" clipboard_write ","params":{"text":"test"}}}""",
            nextTaskIdsJson = """["next-task"]""",
        )
        assertEquals(
            ScheduleExtraRunCheck.Ready(ScheduleExtraRunPlan.Planned(200L), ScheduleExtraRunEffect.CallTool("clipboard_write"), true),
            check(tool),
        )
        Logger.withoutLogging {
            assertEquals(ScheduleExtraRunCheck.InvalidAction, check(tool.copy(actionConfigJson = "{}")))
        }
    }

    @Test
    fun previewSeparatesLegacyNoticeNoteAndRoutineEffects() {
        val cases = listOf(
            task.copy(actionType = "notify", prompt = "Reminder") to ScheduleExtraRunEffect.SendNotice,
            task.copy(actionType = "create_quick_note", prompt = "Note") to ScheduleExtraRunEffect.CreateNote,
            task.copy(id = "routine:check") to ScheduleExtraRunEffect.QueueRoutine,
        )
        for ((input, effect) in cases) {
            assertEquals(ScheduleExtraRunCheck.Ready(ScheduleExtraRunPlan.Planned(200L), effect, false), check(input))
        }
    }

    private fun check(
        expected: ScheduledTaskEntity,
        current: ScheduledTaskEntity? = expected,
        recent: List<ScheduledTaskExecutionEntity> = emptyList(),
        reviewed: Set<String> = emptySet(),
        now: Long = 100L,
        request: ScheduleExtraRunRequest? = null,
        reviewedMissingReceipt: Boolean = false,
    ) = checkScheduleExtraRun(expected, current, recent, ScheduleExtraRunReview(reviewed, reviewedMissingReceipt), now, request)

    private fun execution(id: String, at: Long, status: String) = ScheduledTaskExecutionEntity(
        id = id,
        taskId = task.id,
        executedAt = at,
        status = status,
    )
}
