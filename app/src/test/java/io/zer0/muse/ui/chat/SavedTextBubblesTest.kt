package io.zer0.muse.ui.chat

import io.zer0.muse.data.groupchat.GroupUserBubbleLayout
import io.zer0.muse.data.session.agentTextDraftItems
import io.zer0.muse.data.session.agentTextDraftRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedTextBubblesTest {
    @Test
    fun selectedBubblesKeepDraftOrderAndTheirIdsAfterEditing() {
        val first = SavedTextBubble("First\n\nparagraph")
        val second = SavedTextBubble("Second")
        val drafts = listOf(first, second)
        assertEquals(drafts, drafts.select(listOf(second.id, first.id)))
        assertTrue(drafts.select(listOf(second.id, second.id)).isEmpty())
        assertTrue(drafts.select(listOf(first.id, SavedTextBubble("foreign").id)).isEmpty())
        assertEquals(listOf(first.copy(text = "New"), second), drafts.edit(first.id, " New "))
        assertEquals(drafts, agentTextDraftRow("session", drafts).agentTextDraftItems("session"))
    }

    @Test
    fun groupLayoutKeepsBlankLinesAndUnicodeWithoutChangingTheOutgoingBody() {
        val drafts = listOf(SavedTextBubble("One\n\nTwo"), SavedTextBubble("三 ✨"), SavedTextBubble("Four"))
        val body = drafts.outgoingBody()
        val payload = GroupUserBubbleLayout(drafts.map { it.text.length }).encode()
        assertEquals("One\n\nTwo\n\n三 ✨\n\nFour", body)
        assertEquals(drafts.map { it.text }, GroupUserBubbleLayout.decode(payload)?.bodies(body))
        assertTrue(GroupUserBubbleLayout(listOf(1, 999)).bodies(body).isEmpty())
        assertTrue(GroupUserBubbleLayout.decode("[]") == null)
        assertEquals(drafts.map { it.text }, drafts.asUserBubbleParts().map { it.content })
    }

    @Test
    fun splitIsAPreviewOfTheSameDraftAndOrdinaryShortSentencesCanBeSplit() {
        val original = "第一句。第二句。第三句。"
        val preview = checkNotNull(textDraftSplitPreview("conversation-a", original))
        assertEquals("conversation-a", preview.recipient)
        assertEquals(original, preview.composer.input)
        assertEquals(listOf("第一句。", "第二句。", "第三句。"), preview.bubbles)
        assertEquals(null, textDraftSplitPreview("conversation-b", "一整句"))
    }
}
