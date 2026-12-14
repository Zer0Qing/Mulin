package io.zer0.muse.ui.agentbot

import io.zer0.muse.data.agentbot.AgentStreamCoordinator.ForegroundToolStep
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.StepExecutionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BotForegroundProcessTest {
    @Test
    fun outOfOrderReceiptsUpdateTheMatchingCallAndKeepItsFirstStart() {
        val first = ForegroundToolStep("first", "workspace_read", StepExecutionStatus.RUNNING, 100L)
        val second = ForegroundToolStep("second", first.toolName, StepExecutionStatus.RUNNING, 115L)
        val completed = first.copy(status = StepExecutionStatus.SUCCEEDED, endedAtElapsedMs = 150L)

        val turn = BotForegroundPresentation(startedAtElapsedMs = 80L)
            .withStep(first)
            .withStep(second)
            .withStep(first.copy(startedAtElapsedMs = 140L))
            .withStep(completed)
            .withStep(completed.copy(status = StepExecutionStatus.FAILED, endedAtElapsedMs = 160L))

        assertEquals(listOf("first", "second"), turn.steps.map { it.callId })
        assertEquals(listOf(StepExecutionStatus.SUCCEEDED, StepExecutionStatus.RUNNING), turn.steps.map { it.status })
        assertEquals(50L, turn.steps[0].durationMs)
        assertEquals("second", turn.runningStep?.callId)
        assertFalse(turn.needsVerification)
    }

    @Test
    fun finishingMarksEveryUnresolvedCallUnknownAndIgnoresLateChanges() {
        val first = ForegroundToolStep("first", "workspace_write", StepExecutionStatus.RUNNING, 15L)
        val second = ForegroundToolStep("second", "terminal_exec", StepExecutionStatus.RUNNING, 30L)
        val third = ForegroundToolStep("third", "calculator", StepExecutionStatus.FAILED, 40L, 50L)
        val stopped = BotForegroundPresentation(startedAtElapsedMs = 1L)
            .withStep(first).withStep(second).withStep(third).finish(65L)
            .withStep(first.copy(status = StepExecutionStatus.SUCCEEDED, endedAtElapsedMs = 70L))

        assertEquals(listOf(BotTaskStatus.UNKNOWN, BotTaskStatus.UNKNOWN, StepExecutionStatus.FAILED), stopped.steps.map { it.status })
        assertEquals(listOf(50L, 35L, 10L), stopped.steps.map { it.durationMs })
        assertEquals(65L, stopped.endedAtElapsedMs)
        assertEquals(2, stopped.unknownSteps)
        assertEquals(1, stopped.failedSteps)
        assertTrue(stopped.needsVerification)
    }

    @Test
    fun legacyCallbackMatchesTheOldestOpenCallWithTheGivenName() {
        val turn = BotForegroundPresentation()
            .withStep("workspace_read", StepExecutionStatus.RUNNING)
            .withStep("terminal_exec", StepExecutionStatus.RUNNING)
            .withStep("workspace_read", StepExecutionStatus.FAILED)

        assertEquals(listOf("workspace_read", "terminal_exec"), turn.steps.map { it.name })
        assertEquals(listOf(StepExecutionStatus.FAILED, StepExecutionStatus.RUNNING), turn.steps.map { it.status })
    }
}
