package io.zer0.muse.ui.groupchat

import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.groupchat.groupMemberLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupWhisperDraftTest {
    @Test
    fun savedDraftKeepsTheGroupRecipientTextAndRetryIdTogether() {
        val draft = GroupWhisperDraft("group-a", "member-a", "合成草稿", "previous-attempt")
        val restored = requireNotNull(GroupWhisperDraft.restore("group-a", draft.save()))

        assertEquals(draft, restored)
        assertEquals("previous-attempt", restored.messageIdForSend())
        assertTrue(restored.canSend(recipientAvailable = true))
    }

    @Test
    fun anotherGroupCannotRestoreTheDraftEvenIfItHasTheSameMember() {
        val draft = GroupWhisperDraft("group-a", "shared-member", "group A draft", "previous-attempt")

        assertNull(GroupWhisperDraft.restore("group-b", draft.save()))
    }

    @Test
    fun malformedStateCannotRestoreAnUnaddressedDraft() {
        assertNull(GroupWhisperDraft.restore("group-a", listOf("group-a", "member-a", "draft")))
        assertNull(GroupWhisperDraft.restore("group-a", listOf("group-a", " ", "draft", "attempt")))
    }

    @Test
    fun openingAnotherRecipientOrReopeningTheSameRecipientStartsEmpty() {
        val first = GroupWhisperDraft("group-a", "member-a", "first draft", "previous-attempt")
        val second = GroupWhisperDraft(first.chatId, "member-b")
        val reopened = GroupWhisperDraft(first.chatId, first.recipientId)

        assertNotEquals(first.recipientId, second.recipientId)
        for (draft in listOf(second, reopened)) {
            assertEquals("", draft.text)
            assertNull(draft.messageId)
            assertFalse(draft.canSend(recipientAvailable = true))
        }
    }

    @Test
    fun sameNameMembersKeepDistinctLabelsAndDraftRecipients() {
        val first = AssistantEntity(id = "member-a", name = "Echo")
        val second = AssistantEntity(id = "member-b", name = "Echo")
        val members = listOf(first, second)

        assertEquals("Echo (member-a)", groupMemberLabel(first, members))
        assertEquals("Echo (member-b)", groupMemberLabel(second, members))
        assertEquals("Echo", groupMemberLabel(second, listOf(second)))
        val draft = GroupWhisperDraft("group-a", second.id, "for the second member")
        assertEquals(second.id, GroupWhisperDraft.restore("group-a", draft.save())?.recipientId)
        assertNotEquals(first.id, draft.recipientId)
    }

    @Test
    fun editingCreatesANewAttemptButAnUnchangedEditKeepsTheRetryId() {
        val draft = GroupWhisperDraft("group-a", "member-a", "original", "previous-attempt")
        val edited = draft.edit("updated")

        assertEquals("previous-attempt", draft.edit("original").messageIdForSend())
        assertEquals(draft.recipientId, edited.recipientId)
        assertEquals(draft.chatId, edited.chatId)
        assertEquals("updated", edited.text)
        assertNull(edited.messageId)
        assertNotEquals("previous-attempt", edited.messageIdForSend())
    }

    @Test
    fun unavailableRecipientsAndBlankMessagesCannotBeSent() {
        val draft = GroupWhisperDraft("group-a", "member-a", "a message")

        assertFalse(draft.canSend(recipientAvailable = false))
        assertFalse(draft.edit(" \n ").canSend(recipientAvailable = true))
    }
}
