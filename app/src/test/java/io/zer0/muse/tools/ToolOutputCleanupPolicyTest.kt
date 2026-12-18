package io.zer0.muse.tools

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ToolOutputCleanupPolicyTest {

    private val now = 1_700_000_000_000L
    private val old = now - 48L * 60 * 60 * 1000

    @Test
    fun `active task defers the whole cleanup`() {
        val plan = planToolOutputCleanup(
            files = listOf(ToolOutputFile("tool_output_call-1_100.txt", old)),
            nowMs = now,
            retentionMs = 24L * 60 * 60 * 1000,
            activeTasks = 1,
        )
        assertTrue(plan.skippedActiveTasks)
        assertTrue(plan.delete.isEmpty())
    }

    @Test
    fun `delivered running recent and unknown files are preserved`() {
        val plan = planToolOutputCleanup(
            files = listOf(
                ToolOutputFile("tool_output_call-1_100.txt", old),
                ToolOutputFile("tool_output_call-2_100.txt", old),
                ToolOutputFile("tool_output_call-3_100.txt", old),
                ToolOutputFile("tool_output_call-4_100.txt", now),
                ToolOutputFile("tool_output_undated_100.txt", 0L),
                ToolOutputFile("main-session.json", old),
            ),
            nowMs = now,
            retentionMs = 24L * 60 * 60 * 1000,
            runningToolCallIds = setOf("call-2"),
            deliveredNames = setOf("tool_output_call-3_100.txt"),
        )
        assertEquals(listOf("tool_output_call-1_100.txt"), plan.delete)
        assertEquals(listOf("tool_output_call-3_100.txt"), plan.skippedDelivered)
        assertEquals(listOf("tool_output_call-2_100.txt"), plan.skippedRunning)
        assertEquals(listOf("tool_output_call-4_100.txt", "tool_output_undated_100.txt"), plan.skippedRecent)
        assertEquals(listOf("main-session.json"), plan.skippedUnknown)
    }

    @Test
    fun `cleanup entry honors safety boundary on disk`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(context.filesDir, "tool_outputs").apply { mkdirs() }
        val old = File(dir, "tool_output_call-old_1.txt").apply { writeText("x") }
        assertTrue(old.setLastModified(1_000L))
        val other = File(dir, "main-session.txt").apply { writeText("x") }
        assertTrue(other.setLastModified(1_000L))

        cleanupOldToolOutputs(context, retentionMs = 1_000L, activeTasks = 1)
        assertTrue("进行中任务时不应删除", old.exists())

        cleanupOldToolOutputs(context, retentionMs = 1_000L, deliveredNames = setOf(old.name))
        assertTrue("已交付文件不应删除", old.exists())

        cleanupOldToolOutputs(context, retentionMs = 1_000L)
        assertFalse("过期自有工具输出应清理", old.exists())
        assertTrue("主会话/未知文件不清理", other.exists())
        assertTrue(old.delete() || !old.exists())
        other.delete()
    }
}
