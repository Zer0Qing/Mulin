package io.zer0.muse.ui.schedule

import io.zer0.muse.automation.core.AutomationExecutionState
import io.zer0.muse.data.schedule.ScheduledTaskNoticeStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScheduleReceiptMotionTest {
    private val first = ScheduleReceiptMark("second", 20L, AutomationExecutionState.FAILED, missed = false, notice = null)
    private val older = first.copy(id = "first", at = 10L)

    @Test fun openingExpandingOrReorderingHistoryDoesNotReplayReceipts() {
        assertNull(changedScheduleReceipt(null, listOf(first)))
        assertNull(changedScheduleReceipt(listOf(first), listOf(first, older)))
        assertNull(changedScheduleReceipt(listOf(first, older), listOf(older)))
        assertNull(changedScheduleReceipt(listOf(first, older), listOf(first, older)))
    }

    @Test fun onlyTheNewLiveReceiptGetsPickedOnInsertionOrRetry() {
        val retry = first.copy(id = "third", state = AutomationExecutionState.COMPLETED)
        assertEquals(first.id, changedScheduleReceipt(emptyList(), listOf(first)))
        assertEquals(retry.id, changedScheduleReceipt(listOf(first), listOf(retry, first, older)))
        assertEquals(retry.id, changedScheduleReceipt(listOf(first), listOf(retry.copy(at = 21L), first)))
    }

    @Test fun changedOutcomeOrNoticeRefreshesTheSameReceipt() {
        val cancelled = older.copy(state = AutomationExecutionState.CANCELLED)
        assertEquals(older.id, changedScheduleReceipt(listOf(first, older), listOf(first, cancelled)))

        val pending = first.copy(notice = ScheduledTaskNoticeStatus.PENDING)
        val sent = pending.copy(notice = ScheduledTaskNoticeStatus.SENT)
        assertEquals(first.id, changedScheduleReceipt(listOf(pending), listOf(sent)))
    }
}
