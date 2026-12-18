package io.zer0.muse.ui

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.ui.chat.messageCopyText
import io.zer0.muse.ui.chat.messageReasoningCopyText
import io.zer0.muse.ui.chat.selectedMessageCopyText
import org.junit.Assert.assertEquals
import org.junit.Test

class MessageCopyTextTest {

    @Test
    fun `copy excludes internal markup and task cards from the assistant body`() {
        val message = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "<think>hidden</think>\n\nAnswer\n\n```a2ui\n{\"internal\":true}\n```",
            reasoning = "Separate thought",
        )

        assertEquals("Answer", messageCopyText(message))
        assertEquals("Separate thought", messageReasoningCopyText(message))
    }

    @Test
    fun `copy leaves reasoning available through its own action when there is no body`() {
        val message = UIMessage(role = MessageRole.ASSISTANT, content = "", reasoning = "thinking")

        assertEquals("", messageCopyText(message))
        assertEquals("thinking", messageReasoningCopyText(message))
    }

    @Test
    fun `copy preserves the authored markup and includes the quote once`() {
        val literal = "<think>Example markup</think>"
        val expected = "> Origin\n\n$literal"
        val message = UIMessage(role = MessageRole.USER, content = literal, quotedContent = "Origin")

        assertEquals(expected, messageCopyText(message))
        assertEquals(expected, messageCopyText(message.copy(content = expected)))
    }

    @Test
    fun `copy selection follows conversation order and leaves out messages without text`() {
        val user = UIMessage(role = MessageRole.USER, content = "Question")
        val skipped = UIMessage(role = MessageRole.ASSISTANT, content = "Not selected")
        val reasoningOnly = UIMessage(role = MessageRole.ASSISTANT, content = "", reasoning = "Private")
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = "Answer")
        val selected = setOf(reply.id.toString(), reasoningOnly.id.toString(), user.id.toString())

        val text = selectedMessageCopyText(listOf(user, skipped, reasoningOnly, reply), selected) { role ->
            when (role) {
                MessageRole.USER -> "用户"
                MessageRole.ASSISTANT -> "助手"
                MessageRole.TOOL, MessageRole.SYSTEM -> error("Unexpected role for clipboard")
            }
        }

        assertEquals("用户\nQuestion\n\n助手\nAnswer", text)
    }
}
