package io.zer0.muse.ui.memory

import io.zer0.memory.fact.FactStore
import io.zer0.memory.runtime.MemoryScopeKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryImpressionReviewTest {
    private val owner = MemoryScopeKey("assistant-a", "assistant-a", "space-a")

    @Test
    fun onlySourceBackedProfileClaimsArePresentedForReview() {
        val summary = """
            ### Key Facts
            - learning to swim
            - owns a sailboat
            - learning to swim
            ### Timeline
            - fixed a flat tire
        """.trimIndent()
        val suggestions = projectMemoryImpressions(
            owner, "session-a", "Weeknotes", 4, "v4", summary,
            listOf(ImpressionEvidence("msg-a", "I'm learning to swim and fixed a flat tire today.")),
        )

        assertEquals(listOf("learning to swim"), suggestions.map { it.content })
        assertEquals(ImpressionEvidence("msg-a", "learning to swim"), suggestions.single().evidence)
        assertEquals(owner, suggestions.single().owner)
        assertEquals(4L, suggestions.single().summaryRevision)
    }

    @Test
    fun summaryRevisionsKeepTheDecisionKeyAndConversationsStayIndependent() {
        val summary = "### 重要事实\n- 最近在练习游泳\n### 事情经过"
        val messages = listOf(ImpressionEvidence("msg-a", "最近在练习游泳"))
        val original = projectMemoryImpressions(owner, "session-a", "A", 1, "v1", summary, messages).single()
        val updated = projectMemoryImpressions(owner, "session-a", "A", 2, "v2", summary, messages).single()
        val other = projectMemoryImpressions(owner, "session-b", "B", 2, "v2", summary, messages).single()

        assertEquals(original.key, updated.key)
        assertNotEquals(original.summaryFingerprint, updated.summaryFingerprint)
        assertNotEquals(original.key, other.key)
        assertTrue(FactStore.dismissedImpressionKey(original.key).startsWith(FactStore.IMPRESSION_DISMISS_PREFIX))
    }

    @Test
    fun knowledgeLinkBelongsOnlyToItsExactMemoryContext() {
        val link = MemoryKnowledgeLink("assistant-a", "space-a", "experience-a", "document-a", "revision-a")

        assertTrue(link.belongsTo("assistant-a", "space-a", "experience-a"))
        assertFalse(link.belongsTo("assistant-b", "space-a", "experience-a"))
        assertFalse(link.belongsTo("assistant-a", "space-b", "experience-a"))
        assertFalse(link.belongsTo("assistant-a", "space-a", "experience-b"))
    }
}
