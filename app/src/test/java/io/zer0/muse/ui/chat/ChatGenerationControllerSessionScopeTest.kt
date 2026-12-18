package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatGenerationControllerSessionScopeTest {

    @Test
    fun `agent mode stop scope prefers agent session`() {
        val state = ChatUiState(
            sessionState = ChatSessionState(currentSessionId = "task-1"),
            agentState = ChatAgentState(isAgentMode = true, agentSessionId = "agent-1"),
        )

        assertEquals("agent-1", effectiveGenerationSessionId(state))
    }

    @Test
    fun `composer draft restores only into an empty matching composer`() {
        val empty = ChatUiState(
            sessionState = ChatSessionState(currentSessionId = "session-1"),
            inputState = ChatInputState(input = ""),
        )
        val typed = empty.copy(input = "new text")
        val withImage = empty.copy(pendingImages = listOf("img"))
        val withReply = empty.copy(replyingTo = UIMessage(role = MessageRole.ASSISTANT, content = "New quote"))

        assertTrue(canRestoreComposerDraft(empty, "session-1"))
        assertFalse(canRestoreComposerDraft(typed, "session-1"))
        assertFalse(canRestoreComposerDraft(withImage, "session-1"))
        assertFalse(canRestoreComposerDraft(withReply, "session-1"))
        assertFalse(canRestoreComposerDraft(empty, "other-session"))
    }

    @Test
    fun `optimistic rollback follows the effective agent session`() {
        val state = ChatUiState(
            sessionState = ChatSessionState(currentSessionId = "task-1"),
            agentState = ChatAgentState(isAgentMode = true, agentSessionId = "agent-1"),
        )

        assertTrue(shouldRollbackOptimisticSend(state, "agent-1"))
        assertFalse(shouldRollbackOptimisticSend(state, "task-1"))
    }
}
