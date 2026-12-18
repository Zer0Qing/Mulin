package io.zer0.muse.data.agentbot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BotGoalRepeatEvidenceTest {
    @Test
    fun eachPredecessorGetsOneStableMessageIdentityAcrossReloads() {
        val scope = BotGoalScope("bot", "chat", "default", 1L)
        val plan = BotGoalPlan("id", 1, "Plan", listOf("Read the source"), "source")
        val repeat = botGoalMessageId(scope, plan, "previous")
        assertNotEquals(botGoalMessageId(scope, plan), repeat)
        assertEquals(repeat, botGoalMessageId(scope.copy(generation = 2L), plan, "previous"))
        assertNotEquals(repeat, botGoalMessageId(scope, plan, "next"))
        assertNotEquals(repeat, botGoalMessageId(scope.copy(sessionId = "other"), plan, "previous"))
    }

    @Test
    fun completedWrapperNeedsTeamReviewAndAnUncertainEffectStaysBlocked() {
        val wrapper = TaskStepEntity(
            stepId = "node", toolName = "delegate_agent", sideEffect = StepSideEffect.NO_BLIND_REPLAY,
            finishedAt = 2L, status = StepExecutionStatus.SUCCEEDED, nodeId = "reviewed", assigneeBotId = "worker",
        )
        assertTrue(hasSettledRepeatStep(wrapper, reviewedTeamStep = true))
        assertFalse(hasSettledRepeatStep(wrapper, reviewedTeamStep = false))
        assertFalse(hasSettledRepeatStep(wrapper.copy(toolName = "workspace_write"), reviewedTeamStep = true))
        assertFalse(hasSettledRepeatStep(wrapper.copy(status = StepExecutionStatus.FAILED), reviewedTeamStep = true))
        assertFalse(hasSettledRepeatStep(wrapper.copy(finishedAt = 0L), reviewedTeamStep = true))
        assertFalse(hasSettledRepeatStep(wrapper.copy(status = StepExecutionStatus.RUNNING), reviewedTeamStep = true))
        assertTrue(hasSettledRepeatStep(wrapper.copy(sideEffect = StepSideEffect.RETRY_SAFE), reviewedTeamStep = false))
    }
}

