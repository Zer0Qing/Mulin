package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ChatOutboxOwnershipTest {
    @Test
    fun onlyTheCurrentRequestReleasesItsSessionForQueuedSends() = runBlocking {
        val state = ChatGenerationState()
        val original = request("first")
        val other = request("other")
        val queued = request("first")
        assertTrue(state.claimOutbox(original))
        assertTrue(state.claimOutbox(other))
        assertFalse(state.claimOutbox(queued))
        state.releaseOutbox(queued)
        assertSame(original, state.activeOutboxRequests["first"])
        assertEquals(setOf("first", "other"), state.busyOutboxSessions.first())

        state.releaseOutbox(original)
        assertEquals(setOf("other"), state.busyOutboxSessions.first())
        assertTrue(state.claimOutbox(queued))
        state.releaseOutbox(original)
        assertSame(queued, state.activeOutboxRequests["first"])
        assertEquals(setOf("first", "other"), state.busyOutboxSessions.first())
        state.releaseOutbox(other)
        state.releaseOutbox(queued)
        assertTrue(state.busyOutboxSessions.first().isEmpty())
    }

    private fun request(sessionId: String) = SendRequest(
        sessionId = sessionId,
        userMessage = UIMessage(role = MessageRole.USER, content = "Follow-up"),
        assistantMessageId = Uuid.random(),
        outboxId = Uuid.random().toString(),
    )
}
