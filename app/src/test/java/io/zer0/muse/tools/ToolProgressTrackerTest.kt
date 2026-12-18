package io.zer0.muse.tools

import io.zer0.muse.tools.ToolProgressTracker.Observation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 工具成功也可能原地打转：按“是否产生新结果”判断，不看成功/失败。
 */
class ToolProgressTrackerTest {

    private fun obs(tool: String, args: String, result: String) = Observation(tool, args, result)

    @Test
    fun `alternating A and B returning stale data stops`() {
        val tracker = ToolProgressTracker(stopThreshold = 3)
        val a = obs("list_dir", """{"path":"."}""", "old-listing")
        val b = obs("read_file", """{"path":"a.md"}""", "old-content")

        assertFalse(tracker.recordRound(listOf(a)).stop)
        assertFalse(tracker.recordRound(listOf(b)).stop)
        assertEquals(1, tracker.recordRound(listOf(a)).stalledRounds)
        assertEquals(2, tracker.recordRound(listOf(b)).stalledRounds)
        assertTrue("A 和 B 轮流返回旧数据应在阈值到达时停止", tracker.recordRound(listOf(a)).stop)
    }

    @Test
    fun `increasing page numbers count as progress and keep going`() {
        val tracker = ToolProgressTracker(stopThreshold = 2)
        for (page in 1..6) {
            val verdict = tracker.recordRound(
                listOf(obs("list_items", """{"page":$page}""", "page-$page")),
            )
            assertFalse("页码递增时不应停止", verdict.stop)
            assertEquals(0, verdict.stalledRounds)
        }
    }

    @Test
    fun `changed file version counts as progress`() {
        val tracker = ToolProgressTracker(stopThreshold = 2)
        val first = tracker.recordRound(listOf(obs("workspace_read", """{"path":"a.txt"}""", "v1")))
        val second = tracker.recordRound(listOf(obs("workspace_read", """{"path":"a.txt"}""", "v2")))
        val third = tracker.recordRound(listOf(obs("workspace_read", """{"path":"a.txt"}""", "v3")))

        assertFalse(first.stop)
        assertFalse(second.stop)
        assertFalse(third.stop)
    }

    @Test
    fun `rounds without successful observations reset the stall counter`() {
        val tracker = ToolProgressTracker(stopThreshold = 2)
        val same = obs("list_dir", "{}", "same")
        tracker.recordRound(listOf(same))
        assertEquals(1, tracker.recordRound(listOf(same)).stalledRounds)
        assertEquals(0, tracker.recordRound(emptyList()).stalledRounds)
        assertFalse(tracker.recordRound(listOf(same)).stop)
    }
}
