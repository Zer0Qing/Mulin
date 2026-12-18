package io.zer0.muse.ui.groupchat

import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.schedule.GroupMeetingAction
import io.zer0.muse.schedule.GroupRoundPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GroupChatLiveReplyTest {
    private val active = GroupChatUiState(
        historyChatId = "group",
        isAgentResponding = true,
        currentSpeakerId = "a",
        currentTurnStartedAt = 100L,
    )
    private val reasoning = GroupChatActivityHub.StreamingReasoning("Consider the options", startedAtMs = 101L)
    private val saved = GroupChatMessageEntity("message", "group", "assistant", "a", "A", "Reply", timestamp = 120L)

    @Test
    fun `only visible reasoning and nonblank content advance the waiting phase`() {
        val waiting = active.copy(
            chatPreferences = ChatPreferences(showReasoning = false),
            streamingReasoning = reasoning,
            streamingContent = " ",
        )

        assertEquals(GroupLiveReplyPhase.WAITING, waiting.liveReplyFor("group")?.phase)
        assertEquals(
            GroupLiveReplyPhase.REASONING,
            waiting.copy(chatPreferences = ChatPreferences(showReasoning = true)).liveReplyFor("group")?.phase,
        )
        assertEquals(GroupLiveReplyPhase.REPLYING, waiting.copy(streamingContent = "Reply").liveReplyFor("group")?.phase)
    }

    @Test
    fun `a saved reply ends only its own speaker and visibility phase`() {
        val state = active.copy(currentMessages = listOf(saved), streamingContent = "Reply")
        assertNull(state.liveReplyFor("group"))
        assertEquals("b", state.copy(currentSpeakerId = "b").liveReplyFor("group")?.speakerId)
        assertEquals("a", state.copy(currentTurnStartedAt = 130L).liveReplyFor("group")?.speakerId)
        assertEquals(true, state.copy(isWhispering = true).liveReplyFor("group")?.whisper)
        assertEquals(GroupMeetingAction.VOTE, state.copy(meetingAction = GroupMeetingAction.VOTE).liveReplyFor("group")?.meetingAction)
    }

    @Test
    fun `a skipped or failed speaker stops waiting while an earlier error cannot suppress the next turn`() {
        for (status in listOf(AgentActivityStatus.NO_REPLY, AgentActivityStatus.ERROR)) {
            val state = active.copy(activities = listOf(AgentActivity("a", "A", status, updatedAt = 110L)))
            assertNull(state.liveReplyFor("group"))
            assertEquals(GroupLiveReplyPhase.WAITING, state.copy(currentTurnStartedAt = 120L).liveReplyFor("group")?.phase)
        }
    }

    @Test
    fun `handoff excludes the prior speaker reasoning and preserves a fallback without a speaker`() {
        val state = active.copy(
            currentSpeakerId = "b",
            currentTurnStartedAt = 140L,
            streamingReasoning = reasoning,
            chatPreferences = ChatPreferences(showReasoning = true),
            activities = listOf(AgentActivity("b", "B", AgentActivityStatus.VIEWING, updatedAt = 141L)),
        )
        assertEquals("B", state.liveReplyFor("group")?.speakerName)
        assertEquals(GroupLiveReplyPhase.WAITING, state.liveReplyFor("group")?.phase)
        assertEquals(GroupLiveReplyPhase.REASONING, state.copy(currentSpeakerId = null).liveReplyFor("group")?.phase)
        assertNull(state.liveReplyFor("other group"))
        assertNull(state.copy(roundPhase = GroupRoundPhase.PAUSED).liveReplyFor("group"))
        assertNull(state.copy(stoppingGeneration = true).liveReplyFor("group"))
    }
}
