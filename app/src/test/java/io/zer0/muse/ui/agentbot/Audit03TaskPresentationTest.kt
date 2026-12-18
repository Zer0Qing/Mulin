package io.zer0.muse.ui.agentbot

import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.TaskHistoryEntry
import io.zer0.muse.data.agentbot.TaskHistoryEvent
import org.junit.Assert.assertEquals
import org.junit.Test

class Audit03TaskPresentationTest {

    @Test
    fun `last updated comes from newest saved history entry and ignores empty timestamps`() {
        assertEquals(0L, taskHistoryLastUpdatedAt(emptyList()))
        assertEquals(0L, taskHistoryLastUpdatedAt(listOf(TaskHistoryEntry(0L, TaskHistoryEvent.Planned))))
        assertEquals(
            500L,
            taskHistoryLastUpdatedAt(
                listOf(
                    TaskHistoryEntry(100L, TaskHistoryEvent.Planned),
                    TaskHistoryEntry(500L, TaskHistoryEvent.InstructionsUpdated),
                    TaskHistoryEntry(300L, TaskHistoryEvent.InstructionsReceived),
                ),
            ),
        )
    }

    @Test
    fun `running task steer says supplement while queued task says next round`() {
        assertEquals(R.string.audit03_steer_supplement_running, taskSteerSubmitLabel(BotTaskStatus.RUNNING))
        assertEquals(R.string.audit03_steer_next_round, taskSteerSubmitLabel(BotTaskStatus.QUEUED))
        assertEquals(R.string.audit03_steer_next_round, taskSteerSubmitLabel(BotTaskStatus.WAITING_APPROVAL))
        assertEquals(R.string.audit03_steer_next_round, taskSteerSubmitLabel(BotTaskStatus.WAITING_RESOURCE))
    }

    @Test
    fun `task status groups separate waiting stuck delivered and running`() {
        assertEquals(TaskAttentionGroup.WAITING_USER, taskAttentionGroup(BotTaskStatus.NEEDS_USER))
        assertEquals(TaskAttentionGroup.WAITING_USER, taskAttentionGroup(BotTaskStatus.WAITING_APPROVAL))
        assertEquals(TaskAttentionGroup.STUCK, taskAttentionGroup(BotTaskStatus.WAITING_RESOURCE))
        assertEquals(TaskAttentionGroup.STUCK, taskAttentionGroup(BotTaskStatus.UNKNOWN))
        assertEquals(TaskAttentionGroup.STUCK, taskAttentionGroup(BotTaskStatus.PARTIAL))
        assertEquals(TaskAttentionGroup.STUCK, taskAttentionGroup(BotTaskStatus.CANCEL_REQUESTED))
        assertEquals(TaskAttentionGroup.DELIVERED, taskAttentionGroup(BotTaskStatus.SUCCEEDED))
        assertEquals(TaskAttentionGroup.DELIVERED, taskAttentionGroup(BotTaskStatus.FAILED))
        assertEquals(TaskAttentionGroup.DELIVERED, taskAttentionGroup(BotTaskStatus.CANCELLED))
        assertEquals(TaskAttentionGroup.RUNNING, taskAttentionGroup(BotTaskStatus.RUNNING))
        assertEquals(TaskAttentionGroup.RUNNING, taskAttentionGroup(BotTaskStatus.QUEUED))
    }
}
