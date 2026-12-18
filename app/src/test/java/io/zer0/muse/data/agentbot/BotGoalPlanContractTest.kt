package io.zer0.muse.data.agentbot

import io.zer0.common.AppJson
import io.zer0.muse.data.AgentTeam
import io.zer0.muse.data.MultiAgentConfig
import io.zer0.muse.tools.ExplicitDelegationOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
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

    @Test
    fun repeatConfirmationIdentityDependsOnThePreviousTaskAndIgnoresStorageGeneration() {
        val scope = BotGoalScope("bot", "session", "default", 1)
        val plan = BotGoalPlan("proposal", 1, "Title", listOf("Step"), "source")

        val first = botGoalMessageId(scope, plan)
        val repeat = botGoalMessageId(scope, plan, previousTaskId = "prior")

        assertNotEquals(first, repeat)
        assertEquals(repeat, botGoalMessageId(scope.copy(generation = 9), plan, previousTaskId = "prior"))
        assertNotEquals(repeat, botGoalMessageId(scope, plan, previousTaskId = "other"))
        assertNotEquals(goalPlanTaskId(first.toString(), team = false), goalPlanTaskId(first.toString(), team = true))
    }

    @Test
    fun legacyBindingWithoutSourceSnapshotKeepsItsOriginalShape() {
        val accepted = AcceptedBotGoalPlan(
            plan = BotGoalPlan("proposal", 1, "Title", listOf("Step"), "source"),
            goalId = "goal",
            target = null,
            reviewerId = null,
            origin = ExplicitDelegationOrigin("bot", "session", "confirm", "confirm", "confirm", "default"),
        )
        val legacyJson = """
            {"accepted":{"plan":{"id":"proposal","revision":1,"title":"Title","steps":["Step"],"sourceMessageId":"source"},
            "goalId":"goal","target":null,"reviewerId":null,
            "origin":{"botId":"bot","sessionId":"session","turnId":"confirm","branchId":"confirm","messageId":"confirm","spaceId":"default"}},
            "userMessageDigest":"digest"}
        """.trimIndent()

        val decoded = AppJson.decodeFromString(BotGoalPlanBinding.serializer(), legacyJson)

        assertEquals(accepted, decoded.accepted)
        assertEquals("digest", decoded.userMessageDigest)
        assertNull(decoded.source)
        assertFalse(decoded.sourceRequired)
    }

    @Test
    fun sourceSnapshotRoundTripsRealMessageAndMaterialFields() {
        val source = BotGoalPlanSourceSnapshot(
            proposalSeq = 12L,
            proposalVariantGroupId = "proposal-variants",
            proposalVariantIndex = 1,
            proposalVariantCount = 2,
            proposalContentDigest = "digest-proposal",
            requestMessageId = "request-1",
            requestSeq = 11L,
            requestVariantGroupId = "request-variants",
            requestVariantIndex = 0,
            requestVariantCount = 3,
            requestContentDigest = "digest-request",
            requestImageDigest = "digest-images",
            materials = listOf(
                BotGoalPlanMaterialSnapshot(
                    attachmentId = "attachment-1",
                    workspacePath = "attachments/report.pdf",
                    attachmentSize = 128L,
                ),
                BotGoalPlanMaterialSnapshot(
                    knowledgeDocId = "doc-1",
                    knowledgeUpdatedAt = 99L,
                    knowledgeContentHash = "doc-hash",
                ),
            ),
        )
        val binding = BotGoalPlanBinding(
            accepted = AcceptedBotGoalPlan(
                plan = BotGoalPlan("proposal", 1, "Title", listOf("Step"), "proposal-message"),
                goalId = "goal",
                target = null,
                reviewerId = null,
                origin = ExplicitDelegationOrigin("bot", "session", "confirm", "confirm", "confirm", "default"),
            ),
            userMessageDigest = "digest-confirm",
            source = source,
            sourceRequired = true,
        )

        val decoded = AppJson.decodeFromString(
            BotGoalPlanBinding.serializer(),
            AppJson.encodeToString(BotGoalPlanBinding.serializer(), binding),
        )

        assertEquals(binding, decoded)
        assertTrue(decoded.sourceRequired)
        assertTrue(requireNotNull(decoded.source).isComplete())
    }

    @Test
    fun incompleteSourceSnapshotIsRejected() {
        val complete = BotGoalPlanSourceSnapshot(
            proposalContentDigest = "digest-proposal",
            requestMessageId = "request-1",
            requestContentDigest = "digest-request",
            requestImageDigest = "digest-images",
        )

        assertTrue(complete.isComplete())
        assertFalse(complete.copy(requestMessageId = "").isComplete())
        assertFalse(complete.copy(requestContentDigest = "").isComplete())
        assertFalse(complete.copy(requestImageDigest = "").isComplete())
        assertFalse(complete.copy(proposalVariantCount = 0).isComplete())
        assertFalse(complete.copy(materials = listOf(BotGoalPlanMaterialSnapshot())).isComplete())
        assertFalse(
            complete.copy(materials = listOf(BotGoalPlanMaterialSnapshot(knowledgeDocId = "doc-1"))).isComplete(),
        )
        assertTrue(
            complete.copy(
                materials = listOf(
                    BotGoalPlanMaterialSnapshot(attachmentId = "attachment-1"),
                    BotGoalPlanMaterialSnapshot(
                        knowledgeDocId = "doc-1",
                        knowledgeUpdatedAt = 1L,
                        knowledgeContentHash = "doc-hash",
                    ),
                ),
            ).isComplete(),
        )
    }
}

