package io.zer0.muse.data.session

import io.zer0.ai.core.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionForkPathTest {
    @Test
    fun retryAnchorDoesNotCopyEarlierCommittedSiblingOrItsContinuation() {
        val question = row("q1", MessageRole.USER, 1)
        val oldReply = row("a1", MessageRole.ASSISTANT, 2).copy(parentGroupId = "q1", variantGroupId = "a1")
        val otherQuestion = row("q2", MessageRole.USER, 3).copy(parentMessageId = "a1")
        val otherReply = row("a2", MessageRole.ASSISTANT, 4).copy(parentGroupId = "q2")
        val chosen = row("a3", MessageRole.ASSISTANT, 5).copy(
            parentGroupId = "q1",
            variantGroupId = "a1",
            variantIndex = 1,
        )
        val prefix = listOf(question, oldReply, otherQuestion, otherReply, chosen)
        assertEquals(listOf(question, chosen), selectSessionForkMessages(prefix, chosen.id))
        assertEquals(listOf(question, oldReply, otherQuestion, otherReply), selectSessionForkMessages(prefix, otherReply.id))
    }

    @Test
    fun legacyLinearRowsRetainTheirOrderAndOriginalMetadata() {
        val question = row("legacy-q", MessageRole.USER, 1).copy(attachmentsJson = "[legacy]")
        val reply = row("legacy-a", MessageRole.ASSISTANT, 2).copy(replyToMessageId = question.id)
        val prefix = listOf(question, reply)
        assertEquals(prefix, selectSessionForkMessages(prefix, reply.id))
    }

    @Test
    fun deletedAnchorOrExplicitParentCannotBeCopied() {
        val question = row("q", MessageRole.USER, 1).copy(deletedAt = 40)
        val reply = row("a", MessageRole.ASSISTANT, 2).copy(parentMessageId = "q")
        assertNull(selectSessionForkMessages(listOf(question, reply), question.id))
        assertNull(selectSessionForkMessages(listOf(question, reply), reply.id))
    }

    @Test
    fun includesOnlyToolCardOwnedByTheChosenReply() {
        val question = row("q1", MessageRole.USER, 1)
        val oldTool = row("tool1", MessageRole.ASSISTANT, 2).copy(parentMessageId = "a1", toolCallInfoJson = toolPayload)
        val old = row("a1", MessageRole.ASSISTANT, 3).copy(parentGroupId = "q1", variantGroupId = "a1")
        val newTool = row("tool2", MessageRole.ASSISTANT, 4).copy(parentMessageId = "a2", toolCallInfoJson = toolPayload)
        val chosen = row("a2", MessageRole.ASSISTANT, 5).copy(parentGroupId = "q1", variantGroupId = "a1", variantIndex = 1)
        assertEquals(
            listOf(question, newTool, chosen),
            selectSessionForkMessages(listOf(question, oldTool, old, newTool, chosen), chosen.id),
        )
    }

    private val toolPayload =
        """{"toolName":"fixture","arguments":"{}","result":"done","isSuccess":true}"""

    private fun row(id: String, role: MessageRole, seq: Long) =
        MessageEntity(id, "source", role.name, id, createdAt = seq, seq = seq, commitSeq = seq)
}
