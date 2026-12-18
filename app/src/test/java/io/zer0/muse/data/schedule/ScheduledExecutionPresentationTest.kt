package io.zer0.muse.data.schedule

import io.zer0.muse.automation.core.AutomationExecutionPresentation
import io.zer0.muse.automation.core.AutomationExecutionState
import org.junit.Assert.assertEquals
import org.junit.Test

class ScheduledExecutionPresentationTest {
    private val receipt = ScheduledTaskExecutionEntity(id = "fixture-run", taskId = "fixture-task")

    @Test
    fun completedRunCanHavePendingDeliveryWithoutLosingItsCompletionState() {
        assertEquals(
            AutomationExecutionPresentation(AutomationExecutionState.COMPLETED, noticePending = true),
            receipt.copy(noticeTitle = "fixture", noticeDueAt = 20L).executionPresentation(),
        )
    }

    @Test
    fun undispatchedAndUnconfirmedReceiptsStayDistinctFromSuccess() {
        for (status in listOf("not_dispatched", "stopped")) {
            assertEquals(AutomationExecutionState.NOT_DISPATCHED, receipt.copy(status = status).executionPresentation().state)
        }
        assertEquals(AutomationExecutionState.RESULT_UNKNOWN, receipt.copy(status = "unknown").executionPresentation().state)
        assertEquals(
            AutomationExecutionState.RESULT_UNKNOWN,
            receipt.copy(status = SCHEDULED_TOOL_DISPATCHED).executionPresentation().state,
        )
        assertEquals(
            AutomationExecutionState.RESULT_UNKNOWN,
            receipt.copy(status = "failed", errorMessage = "上次定时工具执行因中断未能确认结果。请先核实外部操作。")
                .executionPresentation().state,
        )
    }
}
