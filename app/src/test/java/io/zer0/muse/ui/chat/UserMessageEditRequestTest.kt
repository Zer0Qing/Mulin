package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UserMessageEditRequestTest {
    @Test
    fun editingReplyExposesTheQuestionAndKeepsTheQuotedExcerpt() {
        val source = UIMessage(role = MessageRole.USER, content = buildQuotedContent("quoted text", "original question"))
        val request = UserMessageEditRequest(source, "session", 1, 1)

        assertEquals("original question", request.initialText)
        assertEquals("quoted text", request.quote)
        assertEquals(buildQuotedContent("quoted text", "new question"), request.editedContent("new question"))
        assertNull(request.editedContent(" original question "))
        assertNull(request.editedContent("  "))
    }

    @Test
    fun removingTheTextIsAllowedWhenTheEditedQuestionStillHasAnAttachment() {
        val source = UIMessage(role = MessageRole.USER, content = "image description", imageBase64List = listOf("fixture"))
        val request = UserMessageEditRequest(source, "session", 1, 1)

        assertEquals("", request.editedContent(" "))
    }
}
