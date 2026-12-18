package io.zer0.muse.data.assistant

import org.junit.Assert.assertEquals
import org.junit.Test

class ConversationPromptTest {
    @Test
    fun includesPersonaBeforeSystemAndTemplateEvenWhenSystemIsBlank() {
        val assistant = AssistantEntity(
            id = "test", name = "fixture", personaDefinition = "  role  ",
            systemPrompt = "system", messageTemplate = "  template",
        )
        assertEquals("role\n\nsystem\n\n  template", assistant.conversationPrompt())
        assertEquals("role\n\n  template", assistant.copy(systemPrompt = " ").conversationPrompt())
        assertEquals("", AssistantEntity(id = "empty", name = "fixture").conversationPrompt())
    }
}
