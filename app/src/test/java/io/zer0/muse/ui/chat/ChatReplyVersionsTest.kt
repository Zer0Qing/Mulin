package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.chat.ConversationTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatReplyVersionsTest {
    @Test
    fun comparisonUsesOnlyVisibleReplyGroupFromTheExactPromptVersion() {
        val firstPrompt = UIMessage(role = MessageRole.USER, content = "Original question")
        val editedPrompt = UIMessage(role = MessageRole.USER, content = "Edited question")
        val oldAnswer = UIMessage(role = MessageRole.ASSISTANT, content = "Answer from original question")
        val first = UIMessage(role = MessageRole.ASSISTANT, content = "First edited answer")
        val second = UIMessage(role = MessageRole.ASSISTANT, content = "Second edited answer")
        val receipt = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "",
            toolCallInfo = ToolCallInfo("fixture", "{}", "done", true),
        )
        val tree = ConversationTree(
            userNodes = listOf(
                ConversationTree.UserNode(
                    userId = "question",
                    groupId = "prompt",
                    variants = listOf(
                        ConversationTree.UserVariant(
                            firstPrompt,
                            listOf(ConversationTree.AssistantNode("reply", listOf(oldAnswer))),
                        ),
                        ConversationTree.UserVariant(
                            editedPrompt,
                            listOf(ConversationTree.AssistantNode("reply", listOf(first, receipt, second))),
                        ),
                    ),
                ),
            ),
        )

        val comparison = requireNotNull(tree.replyVersionsFor(second.id))
        assertEquals(editedPrompt.id, comparison.question?.id)
        assertEquals(listOf(first.id, second.id), comparison.replies.map { it.id })
        assertEquals(second.id, comparison.selectedId)
        assertNull(tree.replyVersionsFor(first.id))
        assertNull(tree.replyVersionsFor(oldAnswer.id))

        val selected = requireNotNull(tree.selectMessageVersion(first.id))
        assertEquals(first.id, selected.replyVersionsFor(first.id)?.selectedId)
        assertEquals(listOf(editedPrompt.id, first.id), selected.displayMessages.map { it.id })
    }

    @Test
    fun standaloneAssistantVersionsUseTheOriginalMessageIds() {
        val first = UIMessage(role = MessageRole.ASSISTANT, content = "Opening")
        val second = UIMessage(role = MessageRole.ASSISTANT, content = "Revised opening")
        val tree = ConversationTree(standaloneAssistantNodes = listOf(ConversationTree.AssistantNode("openers", listOf(first, second))))

        val comparison = requireNotNull(tree.replyVersionsFor(second.id))
        assertNull(comparison.question)
        assertEquals(listOf(first.id, second.id), comparison.replies.map { it.id })
    }
}
