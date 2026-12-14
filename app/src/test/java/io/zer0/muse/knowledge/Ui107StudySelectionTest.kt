package io.zer0.muse.knowledge

import io.zer0.muse.data.knowledge.KnowledgeBodyIndexRow
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.knowledge.retrieval.KnowledgeDocumentSelection
import io.zer0.muse.ui.screen.knowledgeBodyMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ui107StudySelectionTest {
    @Test
    fun `batch draft selection preserves typed text and adds each document once in selection order`() {
        val first = KnowledgeDocEntity(id = "first", title = "First")
        val second = KnowledgeDocEntity(id = "folder/source #2", title = "Second")
        val third = KnowledgeDocEntity(id = "third", title = "Third")
        val draft = "Use this question. ${KnowledgeDocumentSelection.label(first)}"
        val updated = KnowledgeDocumentSelection.applyToDraft(
            draft, listOf(third, second, third), setOf(first.id),
        )
        assertTrue(updated.startsWith("Use this question."))
        assertFalse(updated.contains(KnowledgeDocumentSelection.label(first)))
        assertEquals(listOf(third.id, second.id), KnowledgeDocumentSelection.ids(updated))
        assertEquals(updated, KnowledgeDocumentSelection.applyToDraft(updated, listOf(third, second), emptySet()))
    }

    @Test
    fun `identical terms within one document have distinct destinations bound to the document version`() {
        val document = KnowledgeDocEntity(id = "original", title = "Test", content = "x needle and another needle", updatedAt = 15)
        val first = checkNotNull(knowledgeBodyMatch(document, emptyList(), null, listOf("needle")))
        assertEquals(listOf(2, 21), first.passages.map { it.bodyOffset })
        val keys = first.passages.map { it.jumpKey }.toSet()
        assertEquals(2, keys.size)
        val changed = checkNotNull(knowledgeBodyMatch(document.copy(updatedAt = 16), emptyList(), null, listOf("needle")))
        assertTrue(changed.passages.none { it.jumpKey in keys })
    }

    @Test
    fun `only chunks from the current body version contribute and legacy locations remain distinct`() {
        val doc = KnowledgeDocEntity(id = "indexed", title = "Log", updatedAt = 20, contentHash = "version")
        val rows = listOf(
            KnowledgeBodyIndexRow("active-a", 0, "first reading", "p2s1", 20, "version"),
            KnowledgeBodyIndexRow("active-b", 1, "second reading", "p3s1", 20, "version"),
            KnowledgeBodyIndexRow("old", 2, "stale reading", "p4s1", 10, "old-version"),
        )
        val match = checkNotNull(knowledgeBodyMatch(doc, rows, null, listOf("reading")))
        assertEquals(listOf("p2s1", "p3s1"), match.passages.map { it.locator })
        assertEquals(2, match.passages.map { it.jumpKey }.distinct().size)
    }
}
