package io.zer0.muse.data.chat

import io.zer0.ai.core.AttachmentRef
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.UIMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ConversationBranchProjectionTest {
    private val original = UIMessage(role = MessageRole.USER, content = "BRANCH-Q-ORIGINAL", seq = 1)
    private val answers = (1..3).map { version ->
        UIMessage(
            role = MessageRole.ASSISTANT,
            content = "ANSWER-$version",
            seq = 1L + version,
            variantGroupId = "first-answer",
            variantIndex = version - 1,
            parentGroupId = original.id.toString(),
            modelId = "fixture-model-$version",
            mood = "MOOD-$version",
            reasoning = "SUMMARY-$version",
            reasoningReceiptJson = "reasoning-$version",
            durationMs = 1000L * version,
            reasoningDurationMs = 500L * version,
            promptTokens = 100 * version,
            completionTokens = 10 * version,
        )
    }
    private val firstChild = question("BRANCH-Q-FOLLOW2", 5, answers[1])
    private val firstChildAnswer = answer("REPLY-FOLLOW2", 6, firstChild)
    private val edited = original.copy(
        id = Uuid.random(),
        content = "BRANCH-Q-EDITED",
        seq = 7,
        variantGroupId = original.id.toString(),
        variantIndex = 1,
    )
    private val editedAnswer = answer("REPLY-EDITED", 8, edited)
    private val editedChild = question("BRANCH-Q-BCHILD", 9, editedAnswer)
    private val editedChildAnswer = answer("REPLY-BCHILD", 10, editedChild)
    private val history = listOf(original) + answers + listOf(firstChild, firstChildAnswer, edited, editedAnswer, editedChild, editedChildAnswer)

    @Test
    fun selectedAnswerAndEditedPromptEachOwnTheirDescendants() {
        val tree = ConversationTree.build(history)
        answers.forEachIndexed { index, actual ->
            val selected = requireNotNull(tree.selectMessageVersion(actual.id))
            val messages = selected.displayMessages
            val expected = listOf(original, actual) + if (index == 1) listOf(firstChild, firstChildAnswer) else emptyList()
            assertEquals(expected.map { it.id }, messages.map { it.id })
            assertEquals(actual.copy(variantCount = 3), messages[1])
            val reopened = ConversationTree.build(history, selected)
            assertEquals(messages, reopened.displayMessages)
            val follow = question("BRANCH-Q-WARMUP", 20, messages.last())
            assertEquals(
                messages.map { it.content } + follow.content,
                projectChatWarmupHistory(history, messages + follow).map { it.content },
            )
        }
        val alternate = requireNotNull(tree.selectMessageVersion(editedChild.id))
        assertEquals(listOf(edited, editedAnswer, editedChild, editedChildAnswer).map { it.id }, alternate.displayMessages.map { it.id })
        assertEquals(history.map { it.id }.toSet(), alternate.allFlatMessages.map { it.id }.toSet())
    }

    @Test
    fun lateToolCardIsVisibleOnlyWithItsOwnAnswerAfterRestore() {
        val second = answers[1]
        val card = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "",
            seq = 11,
            parentMessageId = second.id.toString(),
            toolCallInfo = ToolCallInfo("fixture", "{}", "ok", true),
        )
        val tree = requireNotNull(ConversationTree.build(history).selectMessageVersion(answers.first().id))
        val otherBranch = ConversationTree.build(history + card, tree)
        assertEquals(listOf(original.id, answers.first().id), otherBranch.displayMessages.map { it.id })
        val selected = requireNotNull(otherBranch.selectMessageVersion(second.id))
        assertTrue(selected.displayMessages.any { it.id == card.id })
        assertEquals(
            listOf(second.id, firstChildAnswer.id),
            selected.displayMessages.filter {
                it.role == MessageRole.ASSISTANT && it.toolCallInfo == null
            }.map { it.id },
        )
        assertNotEquals(tree.draftBranchId, selected.draftBranchId)
    }

    @Test
    fun attachedPlainReceiptCannotBecomeTheNextQuestionParent() {
        val first = answers.first()
        val second = answers[1]
        val receipt = UIMessage(role = MessageRole.ASSISTANT, content = "Late receipt", seq = 11)
            .asDelegationReceipt(first.id.toString())
        val inputReceipt = UIMessage(role = MessageRole.ASSISTANT, content = "Input receipt", seq = 12)
            .asDelegationReceipt(original.id.toString())
        val rows = listOf(original, first, second, receipt, inputReceipt)
        val originalBranch = requireNotNull(ConversationTree.build(rows).selectMessageVersion(first.id))
        assertTrue(originalBranch.displayMessages.any { it.id == receipt.id })
        assertEquals(first.id.toString(), originalBranch.continuationParentId)
        val alternate = requireNotNull(originalBranch.selectMessageVersion(second.id))
        val follow = question("FOLLOW-OTHER", 20, second).copy(parentMessageId = alternate.continuationParentId)
        assertEquals(second.id.toString(), follow.parentMessageId)
        val reopened = ConversationTree.build(rows + follow, alternate)
        assertEquals(listOf(original.id, second.id, follow.id), reopened.displayMessages.forChatRequest().map { it.id })
        assertEquals(
            listOf(original.id, second.id, follow.id),
            projectChatWarmupHistory(rows + follow, reopened.displayMessages).map { it.id },
        )
        assertTrue(requireNotNull(reopened.selectMessageVersion(first.id)).displayMessages.any { it.id == receipt.id })
    }

    @Test
    fun ambiguousLegacyDescendantsStayInHistoryWithoutGuessedParent() {
        val legacy = firstChild.copy(parentMessageId = null)
        val rows = listOf(original) + answers + listOf(legacy, firstChildAnswer)
        val tree = ConversationTree.build(rows)
        for (reply in answers) {
            val selected = requireNotNull(tree.selectMessageVersion(reply.id))
            assertEquals(listOf(original.id, reply.id), selected.displayMessages.map { it.id })
        }
        assertEquals(
            listOf(legacy.id, firstChildAnswer.id),
            requireNotNull(tree.selectMessageVersion(legacy.id)).displayMessages.map { it.id },
        )
        assertEquals(rows.size, tree.allFlatMessages.size)
    }

    @Test
    fun editingDescendantRetainsExactPredecessorAndAttachmentIdentity() {
        val attachment = AttachmentRef(id = "branch-fixture-attachment", name = "original.txt")
        val source = firstChild.copy(attachments = listOf(attachment))
        val tree = requireNotNull(
            ConversationTree.build(history.map { if (it.id == source.id) source else it })
                .selectMessageVersion(source.id),
        )
        val edit = requireNotNull(tree.editUserMessage(source.id, "BRANCH-Q-CHILDEDIT"))
        assertEquals(answers[1].id.toString(), edit.newUserMessage.parentMessageId)
        assertEquals(listOf(attachment), edit.newUserMessage.attachments)
        assertEquals(
            listOf(original.id, answers[1].id, edit.newUserMessage.id, edit.newAssistantPlaceholder.id),
            edit.tree.displayMessages.map { it.id },
        )
    }

    private fun question(body: String, seq: Long, predecessor: UIMessage) = UIMessage(
        role = MessageRole.USER,
        content = body,
        seq = seq,
        parentMessageId = predecessor.id.toString(),
    )

    private fun answer(body: String, seq: Long, question: UIMessage) = UIMessage(
        role = MessageRole.ASSISTANT,
        content = body,
        seq = seq,
        parentGroupId = question.id.toString(),
    )
}
