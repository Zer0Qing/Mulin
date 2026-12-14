package io.zer0.muse.data.agentbot

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.ui.agentbot.goalPlanDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BotGoalPlanDraftTest {
    @Test
    fun committedAssistantDraftUsesCompleteDataAndKeepsConversationText() {
        val text = "Here is the draft.\n\n${planBlock()}\n\nYou can review it now."
        val message = UIMessage(role = MessageRole.ASSISTANT, content = text).toAgentTranscriptMessage()
        val draft = requireNotNull(message.goalPlanDraft())

        assertEquals("Compare Android clients", draft.plan.title)
        assertEquals(message.messageId, draft.plan.sourceMessageId)
        assertEquals(listOf("Check sources", "Draft the comparison"), draft.plan.steps)
        assertEquals("research/clients.md", draft.workspaceMarkdownPath)
        assertTrue(draft.executionBrief.contains("Official sources only"))
        assertTrue(draft.executionBrief.contains("Include a link for each finding"))
        assertEquals("Here is the draft.\n\nYou can review it now.", draft.withoutPlanBlock(text))
    }

    @Test
    fun ordinaryChecklistAndUntrustedRolesStayOutsideTheDraftPath() {
        val checklist = """
            ```a2ui
            {"version":"1.0","createSurface":{"surfaceId":"task","catalogId":"muse://task-cards/v1","components":[{"id":"root","component":"Checklist","title":"Task plan","items":["Check sources"]}]}}
            ```
        """.trimIndent()
        assertNull(BotGoalPlanDraft.read("assistant-row", checklist))
        assertNull(BotGoalPlanDraft.read("assistant-row", "# Task plan\n- [ ] Check sources"))
        for (role in listOf(MessageRole.USER, MessageRole.SYSTEM, MessageRole.TOOL)) {
            assertNull(UIMessage(role = role, content = planBlock()).toAgentTranscriptMessage().goalPlanDraft())
        }
    }

    @Test
    fun rejectsNestedDuplicateIncompleteAndInvalidFileProposals() {
        val valid = planBlock()
        val candidates = listOf(
            valid.lineSequence().joinToString("\n") { "> $it" },
            valid.lineSequence().joinToString("\n") { "  $it" },
            "````markdown\n$valid\n````",
            "$valid\n$valid",
            valid.removeSuffix("```"),
            planBlock(payload.replace("\"Check sources\",\"Draft the comparison\"", "")),
            planBlock(payload.replace(",\"workspaceMarkdownPath\":", ",\"unrecognizedPath\":")),
            planBlock(payload.replace("research/clients.md", "../clients.md")),
            planBlock(payload.replace("research/clients.md", "research/clients.txt")),
        )
        candidates.forEach { assertNull(it, BotGoalPlanDraft.read("row", it)) }
    }

    @Test
    fun exactSameVersionIsStableAndScopeOrAcceptanceChangesItsIdentity() {
        val original = requireNotNull(BotGoalPlanDraft.read("row", planBlock()))
        val formatted = requireNotNull(BotGoalPlanDraft.read("row", planBlock("  $payload  ")))
        val changed = requireNotNull(BotGoalPlanDraft.read("row", planBlock(payload.replace("finding", "conclusion"))))
        val otherSource = requireNotNull(BotGoalPlanDraft.read("another-row", planBlock()))
        val changedPath = requireNotNull(BotGoalPlanDraft.read("row", planBlock(payload.replace("clients.md", "comparison.md"))))

        assertEquals(original.plan, formatted.plan)
        assertEquals(original.plan.steps, changed.plan.steps)
        assertNotEquals(original.plan.id, changed.plan.id)
        assertNotEquals(original.plan.id, otherSource.plan.id)
        assertNotEquals(original.plan.id, changedPath.plan.id)
    }

    @Test
    fun favoriteSnapshotCannotBeReadBackAsAnExecutableDraft() {
        val original = requireNotNull(BotGoalPlanDraft.read("row", planBlock()))
        val snapshot = "```${BotGoalPlanDraft.SNAPSHOT_LANGUAGE}\n${original.snapshot}\n```"

        assertNull(BotGoalPlanDraft.read("favorite-row", snapshot))
        val saved = BotGoalPlanDraft.readSnapshot("favorite-row", snapshot)
        assertNotNull(saved)
        assertEquals(original.workspaceMarkdownPath, saved?.workspaceMarkdownPath)
        assertEquals(original.executionBrief, saved?.executionBrief)
        assertNull(BotGoalPlanDraft.readSnapshot("favorite-row", "Discussion\n$snapshot"))
    }

    private fun planBlock(json: String = payload): String = "```bot-goal-plan\n$json\n```"

    private val payload = """{"schema":1,"title":"Compare Android clients","objective":"Compare pricing and features","scope":"Official sources only","steps":["Check sources","Draft the comparison"],"deliverable":"A Markdown report","acceptance":["Include a link for each finding"],"workspaceMarkdownPath":"research/clients.md"}"""
}
