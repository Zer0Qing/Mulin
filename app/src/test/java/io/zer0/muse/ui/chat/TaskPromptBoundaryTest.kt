package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.session.TaskFollowUp
import io.zer0.muse.data.session.TaskOrigin
import io.zer0.muse.transformer.TemplateTransformer
import io.zer0.muse.transformer.TransformContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class TaskPromptBoundaryTest {
    @Test
    fun t8NicknameIsAnInputToTheSystemTemplateOnlyAndNeverATaskReceipt() = runBlocking {
        val template = TemplateTransformer()
        val system = UIMessage(role = MessageRole.SYSTEM, content = "{{user_name}} / {{assistant_name}}")
        val user = UIMessage(role = MessageRole.USER, content = "fixture {{user_name}}")
        val syntheticReply = UIMessage(role = MessageRole.ASSISTANT, content = "Done")
        val messages = listOf(system, user, syntheticReply)
        val first = TransformContext(sessionId = "s1", extras = mapOf("user_nickname" to "Sample", "assistant_name" to "One"))
        val second = TransformContext(sessionId = "s2", extras = mapOf("assistant_name" to "Two"))
        val transformed = template.transform(messages, first)
        assertEquals("Sample / One", transformed.first().content)
        assertEquals(user, transformed[1])
        assertEquals(syntheticReply, transformed[2])
        assertNull(TaskFollowUp.read(transformed.last().content, TaskOrigin("s1", "One", "space", "q")))
        assertFalse(template.transform(messages, second).first().content.contains("Sample"))
        val noTemplate = listOf(system.copy(content = "plain"))
        assertEquals(noTemplate, template.transform(noTemplate, first))
    }
}
