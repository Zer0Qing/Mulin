package io.zer0.muse.data.agentbot

import io.zer0.muse.tools.TerminalExecTool
import io.zer0.muse.tools.WorkspaceTool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ForegroundToolReceiptTest {
    @Test
    fun terminalStatusDependsOnTheExitHeader() {
        assertEquals(StepExecutionStatus.SUCCEEDED, ForegroundToolReceipt.status(TerminalExecTool.NAME, "exit=0\nresult"))
        assertEquals(StepExecutionStatus.FAILED, ForegroundToolReceipt.status(TerminalExecTool.NAME, "exit=17\nresult"))
        assertEquals(StepExecutionStatus.FAILED, ForegroundToolReceipt.status(TerminalExecTool.NAME, "Error: command timed out"))
        assertEquals(BotTaskStatus.UNKNOWN, ForegroundToolReceipt.status(TerminalExecTool.NAME, "result\nexit=0"))
        assertEquals(BotTaskStatus.UNKNOWN, ForegroundToolReceipt.status(TerminalExecTool.NAME, "Error: [结果未知]"))
        assertEquals(StepExecutionStatus.CANCELLED, ForegroundToolReceipt.status(TerminalExecTool.NAME, "Error: [取消]"))
    }

    @Test
    fun submissionAndUnverifiedOutputsDoNotClaimCompletion() {
        assertEquals(ForegroundToolReceipt.SUBMITTED, ForegroundToolReceipt.status("terminal_job_start", "已提交：job_id=sample"))
        assertEquals(ForegroundToolReceipt.SUBMITTED, ForegroundToolReceipt.status("terminal_job_start", "job_id=job-123\nSubmitted."))
        assertEquals(ForegroundToolReceipt.RETURNED, ForegroundToolReceipt.status(WorkspaceTool.NAME_WRITE, "OK: 候选已暂存 sample"))
        assertEquals(ForegroundToolReceipt.RETURNED, ForegroundToolReceipt.status("custom", "A value was returned"))
        assertEquals(StepExecutionStatus.FAILED, ForegroundToolReceipt.status("custom", """{"ok":false}"""))
        assertFalse(ForegroundToolReceipt.counts("terminal_job_status"))
        assertFalse(ForegroundToolReceipt.counts(AgentStreamCoordinator.TOOL_MISSION_STATUS))
    }

    @Test
    fun publicTargetCanUseOnlyAVisibleMatchingBasename() {
        val args = """{"path":"nested/invoice.csv"}"""
        assertEquals("invoice.csv", ForegroundToolReceipt.publicTarget(WorkspaceTool.NAME_READ, args, "Read invoice.csv"))
        assertNull(ForegroundToolReceipt.publicTarget(WorkspaceTool.NAME_READ, args, "Read my file"))
        assertNull(ForegroundToolReceipt.publicTarget(WorkspaceTool.NAME_READ, args, "Read other-invoice.csv"))
        assertNull(ForegroundToolReceipt.publicTarget(WorkspaceTool.NAME_READ, """{"path":"private.key"}""", "Read private.key"))
        assertNull(ForegroundToolReceipt.publicTarget("custom", args, "Read invoice.csv"))
    }
}
