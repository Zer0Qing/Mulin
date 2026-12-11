package io.zer0.muse.data.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import kotlin.uuid.Uuid
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatMessageDeletionTest {
    @Test
    fun deletingAnEarlierHiddenVersionKeepsTheSelectedVersion() {
        val user = UIMessage(role = MessageRole.USER, content = "Question")
        val replies = List(3) { index ->
            UIMessage(role = MessageRole.ASSISTANT, content = "Reply $index", variantGroupId = "replies", variantIndex = index)
        }
        val tree = ConversationTree.build(listOf(user) + replies).selectAssistantVariant(user.id.toString(), "replies", 1)

        assertEquals(replies[1].id, tree.removeMessage(replies[0].id).displayMessages.last().id)
        assertEquals(replies[0].id, tree.removeMessage(replies[1].id).displayMessages.last().id)
    }

    @Test
    fun deletingOneQuestionVersionKeepsAmbiguousLegacyRepliesAndDeletesOnlyItsOwnChildren() {
        val original = address("USER", 1, group = "questions")
        val edited = address("USER", 2, group = "questions", index = 1)
        val legacyReply = address("ASSISTANT", 3, parent = "questions")
        val legacyTool = address("TOOL", 4, owner = legacyReply.id)
        val editedReply = address("ASSISTANT", 5, parent = edited.id)
        val editedTool = address("TOOL", 6, owner = editedReply.id)
        val originalReply = address("ASSISTANT", 7, parent = original.id)

        val rows = listOf(original, edited, legacyReply, legacyTool, editedReply, editedTool, originalReply)
        val plan = planChatMessageDeletion(rows, setOf(edited.id), false, ConversationTree())

        assertEquals(setOf(edited.id, editedReply.id, editedTool.id), plan.ids)
        assertEquals(originalReply.id, plan.previewId)
    }

    @Test
    fun deletingFromAnEditedReplyUsesItsPlaceInTheConversation() {
        val original = address("USER", 1)
        val firstReply = address("ASSISTANT", 2, group = "replies", parent = original.id)
        val newQuestion = address("USER", 3, time = 1)
        val newReply = address("ASSISTANT", 4, time = 1, parent = newQuestion.id)
        val oldReplyEdit = address("ASSISTANT", 5, time = 100, group = "replies", index = 1, parent = original.id)

        val rows = listOf(original, firstReply, newQuestion, newReply, oldReplyEdit)
        val plan = planChatMessageDeletion(rows, setOf(oldReplyEdit.id), true, ConversationTree())

        assertEquals(setOf(firstReply.id, newQuestion.id, newReply.id, oldReplyEdit.id), plan.ids)
        assertEquals(original.id, plan.previewId)
    }

    @Test
    fun deletingFromAnOpeningIncludesItsOlderVersionAndLaterTurns() {
        val greeting = address("ASSISTANT", 1)
        val first = address("ASSISTANT", 2, group = "opening")
        val question = address("USER", 3)
        val answer = address("ASSISTANT", 4, parent = question.id)
        val latest = address("ASSISTANT", 5, group = "opening", index = 1)
        val history = listOf(greeting, first, question, answer, latest)

        val plan = planChatMessageDeletion(history, setOf(latest.id), true, ConversationTree())
        assertEquals(setOf(first.id, latest.id, question.id, answer.id), plan.ids)
        assertEquals(greeting.id, plan.previewId)
    }

    private fun address(
        role: String,
        seq: Long,
        time: Long = seq,
        group: String? = null,
        index: Int = 0,
        parent: String? = null,
        owner: String? = null,
    ) = ChatMessageAddress(Uuid.random().toString(), role, time, seq, 0L, group, index, parent, owner)
}
