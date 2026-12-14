package io.zer0.muse.data.agentbot

import io.zer0.muse.data.AgentTeam
import io.zer0.muse.data.MultiAgentConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BotGoalPlanContractTest {
    @Test
    fun commandIdentityIsStableAcrossStorageGenerationsAndDistinctAcrossVersionsAndConversations() {
        val scope = BotGoalScope("bot", "session", "default", 1)
        val plan = BotGoalPlan("proposal", 1, "Title", listOf("Step"), "source")
        val stable = botGoalMessageId(scope, plan)
        assertEquals(stable, botGoalMessageId(scope.copy(generation = 2), plan))
        assertNotEquals(stable, botGoalMessageId(scope.copy(botId = "other-bot"), plan))
        assertNotEquals(stable, botGoalMessageId(scope.copy(sessionId = "other-session"), plan))
        assertNotEquals(stable, botGoalMessageId(scope, plan.copy(revision = 2)))
        assertNotEquals(stable, botGoalMessageId(scope, plan.copy(sourceMessageId = "other-source")))
    }

    @Test
    fun teamOptionsRequireDistinctEligibleReviewerAndAnExecutableMember() {
        val labels = mapOf("owner" to "Owner", "a" to "A", "b" to "B")
        val config = MultiAgentConfig(
            teams = listOf(
                AgentTeam(id = "valid", name = "Valid", memberIds = listOf("a", "b")),
                AgentTeam(id = "solo", name = "Solo", memberIds = listOf("a")),
                AgentTeam(id = "owner", name = "Owner member", memberIds = listOf("owner", "a")),
                AgentTeam(id = "revoked", name = "Revoked member", memberIds = listOf("a", "revoked")),
            ),
        )
        val option = goalTeamOptions(config, "owner", labels).single()
        assertEquals("valid", option.id)
        assertEquals(listOf("a", "b"), option.reviewers.map { it.id })
        assertTrue(goalTeamOptions(config.copy(enabled = false), "owner", labels).isEmpty())
    }

    @Test
    fun completedTaskAloneCannotMarkStepsVerified() {
        assertEquals(BotGoalStepState.PENDING, projectGoalStep("Unverified", 0, null, BotTaskStatus.SUCCEEDED).state)
        assertEquals(BotGoalStepState.STOPPED, projectGoalStep("Stopped", 0, null, BotTaskStatus.CANCELLED).state)
        val verified = BotGoalStepRecord(0, 1, BotGoalStepState.VERIFIED, "Evidence")
        assertEquals(
            BotGoalStepProgress(0, "Verified", BotGoalStepState.VERIFIED, "Evidence"),
            projectGoalStep("Verified", 0, verified, BotTaskStatus.CANCELLED),
        )
    }
}
