package io.zer0.muse.ui.schedule

import io.zer0.muse.data.schedule.ScheduledTaskExecutionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleExecutionGroupsTest {
    @Test
    fun `seven consecutive successful runs collapse into one expandable group`() {
        val runs = (1..7).map { execution("run-$it", "success") }
        val collapsed = groupScheduleExecutions(runs, groupExpanded = false)
        assertEquals(1, collapsed.size)
        val group = collapsed.single() as ScheduleHistoryEntry.Group
        assertEquals(7, group.count)
        assertEquals("run-1", group.latest.id)

        val expanded = groupScheduleExecutions(runs, groupExpanded = true)
        // 展开后组行仍在，组内其余 6 次逐条列出，不重复最近一次。
        assertEquals(1, expanded.count { it is ScheduleHistoryEntry.Group })
        assertEquals(6, expanded.count { it is ScheduleHistoryEntry.Single })
    }

    @Test
    fun `failed and unknown runs stay outside the group`() {
        val runs = listOf(
            execution("fail", "failed"),
            execution("ok-1", "success"),
            execution("ok-2", "success"),
            execution("unknown", "result_unknown"),
            execution("ok-3", "success"),
        )
        val entries = groupScheduleExecutions(runs, groupExpanded = false)
        assertTrue(entries.first() is ScheduleHistoryEntry.Single)
        assertEquals("fail", (entries.first() as ScheduleHistoryEntry.Single).execution.id)
        assertTrue(entries.any { it is ScheduleHistoryEntry.Group && it.count == 2 })
        assertTrue(entries.any { it is ScheduleHistoryEntry.Single && it.execution.id == "unknown" })
        assertTrue(entries.any { it is ScheduleHistoryEntry.Single && it.execution.id == "ok-3" })
    }

    @Test
    fun `single run never becomes a group`() {
        val entries = groupScheduleExecutions(listOf(execution("only", "success")), groupExpanded = false)
        assertEquals(1, entries.size)
        assertTrue(entries.single() is ScheduleHistoryEntry.Single)
    }

    private fun execution(id: String, status: String) = ScheduledTaskExecutionEntity(
        id = id,
        taskId = "task",
        status = status,
    )
}
