package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import kotlin.uuid.Uuid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ChatBranchComposerDraftTest {
    @Test
    fun restoresOnlyVisibleQuoteAndKeepsOrderedAttachmentsWithoutReimport() {
        val source = Uuid.random()
        val quote = ChatReplyDraft(source, MessageRole.ASSISTANT, "source", null)
        val draft = ChatInputDraft(text = "draft", imageRefs = listOf("second", "first"), reply = quote)

        val restored = draft.forBranch("branch-b", emptySet())
        assertEquals("branch-b", restored.branchId)
        assertEquals(listOf("second", "first"), restored.imageRefs)
        assertNull(restored.reply)
        assertEquals(quote, draft.forBranch("branch-a", setOf(source)).reply)
        assertEquals(restored, ChatInputDraft.decode(restored.encode()))
    }

    @Test
    fun explicitlyRestoredBranchTextIsNotMistakenForLegacyDuplicate() {
        val text = "current draft matches a previous send"
        val restored = ChatInputDraft(text = text).forBranch("branch-a", emptySet())
        assertNotNull(restored.revision)
        assertEquals(text, restored.forRestore(listOf(text), text).text)
        assertEquals("", ChatInputDraft(text = text).forRestore(listOf(text), text).text)
    }
}
