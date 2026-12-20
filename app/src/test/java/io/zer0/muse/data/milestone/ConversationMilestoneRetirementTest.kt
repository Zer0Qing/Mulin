package io.zer0.muse.data.milestone

import io.zer0.muse.data.proactive.PendingThoughtEntity
import io.zer0.muse.data.proactive.ProactiveOutcomeEntity
import io.zer0.muse.data.proactive.ThoughtKind
import io.zer0.muse.data.proactive.ThoughtSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationMilestoneRetirementTest {

    @Test
    fun `legacy automatic conversation milestones retire by their source metadata`() {
        val legacy = listOf(
            thought("first", ThoughtKind.FOLLOW_UP, ThoughtSource.MILESTONE, "初次对话"),
            thought("msg-100", ThoughtKind.MILESTONE, ThoughtSource.MILESTONE, "第 100 条消息"),
            thought("msg-1000", ThoughtKind.MILESTONE, ThoughtSource.MILESTONE, "第 1000 条消息"),
            thought("days", ThoughtKind.MILESTONE, ThoughtSource.MILESTONE, "相伴第 7 天"),
        )

        legacy.forEach { entry ->
            assertTrue(entry.id, CompanionshipMilestones.isRetired(entry))
        }
    }

    @Test
    fun `user authored reminders and ordinary conversation keep milestone wording`() {
        val userWritten = thought(
            "manual",
            ThoughtKind.REMINDER,
            ThoughtSource.USER_DEFINED,
            "相伴第 100 天时提醒我准备礼物",
        )
        val ordinary = thought(
            "ordinary",
            ThoughtKind.FOLLOW_UP,
            ThoughtSource.CONVERSATION,
            "第 100 条消息这个说法只是普通聊天",
        )

        assertFalse(CompanionshipMilestones.isRetired(userWritten))
        assertFalse(CompanionshipMilestones.isRetired(ordinary))
    }

    @Test
    fun `outcome retirement follows the pending thought instead of preview wording`() = runBlocking {
        val legacy = thought(
            "legacy",
            ThoughtKind.MILESTONE,
            ThoughtSource.MILESTONE,
            "普通文字",
        )
        val userWritten = thought(
            "manual",
            ThoughtKind.MILESTONE,
            ThoughtSource.USER_DEFINED,
            "相伴第 100 天",
        )
        val ordinary = thought(
            "ordinary",
            ThoughtKind.FOLLOW_UP,
            ThoughtSource.CONVERSATION,
            "第 100 条消息",
        )
        val thoughts = listOf(legacy, userWritten, ordinary).associateBy { it.id }
        suspend fun lookup(id: String): PendingThoughtEntity? = thoughts[id]

        assertTrue(CompanionshipMilestones.isRetired(outcome("old", legacy.id, "普通文字"), ::lookup))
        assertFalse(
            CompanionshipMilestones.isRetired(outcome("manual-outcome", userWritten.id, "相伴第 100 天"), ::lookup),
        )
        assertFalse(
            CompanionshipMilestones.isRetired(outcome("ordinary-outcome", ordinary.id, "第 100 条消息"), ::lookup),
        )
    }

    private fun thought(
        id: String,
        kind: ThoughtKind,
        source: ThoughtSource,
        seed: String,
    ) = PendingThoughtEntity(
        id = id,
        kind = kind.name,
        source = source.name,
        seed = seed,
    )

    private fun outcome(id: String, thoughtId: String, preview: String) = ProactiveOutcomeEntity(
        id = id,
        thoughtId = thoughtId,
        kind = ThoughtKind.MILESTONE.name,
        notificationPreview = preview,
    )
}
