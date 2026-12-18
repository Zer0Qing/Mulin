package io.zer0.muse.ui.agentbot

import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.StepExecutionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BotConversationPresentationTest {
    @Test
    fun consecutiveCallsIncludeEachRealExecutionAndInterruptedResultStaysUncertain() {
        val turn = BotForegroundPresentation()
            .withStep("workspace_read", StepExecutionStatus.RUNNING)
            .withStep("workspace_read", StepExecutionStatus.SUCCEEDED)
            .withStep("workspace_list", StepExecutionStatus.RUNNING)
            .withStep("workspace_list", StepExecutionStatus.FAILED)
        assertEquals(listOf("workspace_read", "workspace_list"), turn.steps.map { it.name })
        assertFalse(turn.needsVerification)
        val stopped = turn.withStep("workspace_move", StepExecutionStatus.RUNNING)
            .withInterruptedStep()
            .copy(stopped = true)
        assertEquals(BotTaskStatus.UNKNOWN, stopped.steps.last().status)
        assertTrue(stopped.needsVerification)
        assertFalse(BotForegroundPresentation(stopped = true).needsVerification)
    }

    @Test
    fun existingUncertainTaskRetainsVerificationAndSuccessfulTraceDoesNotBecomeAnAction() {
        val task = AgentBotUiState.TaskRow(taskId = "task", goal = "goal", status = BotTaskStatus.SUCCEEDED)
        assertFalse(task.needsConversationAction())
        assertTrue(task.copy(status = BotTaskStatus.FAILED).needsConversationAction())
        assertTrue(
            task.copy(
                status = BotTaskStatus.UNKNOWN,
                needsUser = io.zer0.muse.data.agentbot.AgentBotPrompt.VERIFY_RESULT,
            ).needsConversationAction(),
        )
    }

    @Test
    fun terminalSourceRetainsOneRouteWhenThePlanOrFileIsHidden() {
        val row = AgentBotUiState.TaskRow("one", "goal", BotTaskStatus.SUCCEEDED)
        assertTrue(row.needsResultLink(showVerifiedOutputs = true))
        val withFile = row.copy(verifiedOutputs = listOf(AgentBotUiState.VerifiedOutput("id", "report")))
        assertFalse(withFile.needsResultLink(showVerifiedOutputs = true))
        assertTrue(withFile.needsResultLink(showVerifiedOutputs = false))
        assertTrue(row.copy(status = BotTaskStatus.UNKNOWN).needsResultLink(showVerifiedOutputs = false))
        assertFalse(row.copy(status = BotTaskStatus.FAILED).needsResultLink(showVerifiedOutputs = false))
        assertFalse(row.copy(status = BotTaskStatus.RUNNING).needsResultLink(showVerifiedOutputs = false))
    }

    @Test
    fun collapsedPlanKeepsOnlyUndismissedResultsInTheOriginalScope() {
        val task = AgentBotUiState.TaskRow("result", "work", BotTaskStatus.SUCCEEDED, requestMessageId = "source")
        val projection = io.zer0.muse.data.agentbot.AgentBotProjection(
            assistantId = "bot",
            sessionId = "session",
            recent = listOf(task, task.copy(taskId = "hidden"), task.copy(taskId = "shown")),
            needsAction = listOf(task.copy(taskId = "waiting", status = BotTaskStatus.NEEDS_USER)),
            hiddenConversationTaskIds = setOf("hidden"),
        )
        assertEquals(listOf(task), projection.collapsedResults("bot", "session", setOf("shown")))
        assertTrue(projection.collapsedResults("other", "session", emptySet()).isEmpty())
        assertTrue(projection.collapsedResults("bot", "other", emptySet()).isEmpty())
    }
}
