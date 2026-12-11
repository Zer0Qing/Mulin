package io.zer0.muse.tools

import io.zer0.muse.data.AgentTeam
import io.zer0.muse.data.MultiAgentConfig
import io.zer0.muse.tools.DelegationContract.DelegationRequest.TargetType
import io.zer0.muse.ui.chat.ChatOutboxPayload
import io.zer0.common.AppJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExplicitDelegationTargetTest {
    @Test
    fun selectionBindsTheTeamIdAndExecutableDefinitionAcrossOutboxRecovery() {
        val research = AgentTeam(id = "team-research", name = "Review", memberIds = listOf("research"))
        val review = AgentTeam(id = "team-review", name = "Review", memberIds = listOf("review"))
        val config = MultiAgentConfig(enabled = true, teams = listOf(research, review))
        val selected = ExplicitDelegationTarget.team(review, config, review.name)
        val input = ExplicitDelegation(selected, "Investigate the claim", "space-one", "source-bot", "message-one", "quoted detail")
        val restored = AppJson.decodeFromString<ChatOutboxPayload>(
            AppJson.encodeToString(ChatOutboxPayload(delegation = input, parentMessageId = "origin-reply")),
        )

        assertEquals(input, restored.delegation)
        assertEquals("origin-reply", restored.parentMessageId)
        assertTrue(selected.matches(config))
        assertFalse(selected.matches(config.copy(teams = listOf(research))))
        assertFalse(selected.matches(config.copy(teams = listOf(review.copy(memberIds = listOf("other-member"))))))
        assertFalse(selected.matches(config.copy(enabled = false)))
    }

    @Test
    fun ordinaryAssistantSelectionCarriesAnIdWithoutATeamRevision() {
        val config = MultiAgentConfig(enabled = true)
        val selected = ExplicitDelegationTarget(TargetType.ASSISTANT, "assistant-a", "Review")
        assertTrue(selected.matches(config))
        assertFalse(selected.copy(id = "").matches(config))
        assertFalse(selected.copy(teamRevision = "wrong").matches(config))
    }
}
