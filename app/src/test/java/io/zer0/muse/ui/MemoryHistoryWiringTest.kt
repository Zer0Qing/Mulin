package io.zer0.muse.ui

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.memory.runtime.ConversationMemoryAuthorization
import io.zer0.memory.runtime.MemoryScopeKey
import io.zer0.muse.memory.ConversationMemoryHistory
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class MemoryHistoryWiringTest {

    @Test
    fun `session end memory uses the authorized history snapshot`() {
        val viewModel = locate("src/main/java/io/zer0/muse/ui/chat/ChatViewModel.kt")
        val stream = locate("src/main/java/io/zer0/muse/ui/chat/ChatStreamCoordinator.kt")
        val generation = locate("src/main/java/io/zer0/muse/ui/chat/ChatGenerationController.kt")
        val settings = locate("src/main/java/io/zer0/muse/ui/settings/MemorySettingsPage.kt")
        val sessionEnd = stream.substringAfter("fun notifySessionEndForCurrent()").substringBefore("private fun scheduleMemorySave")

        assertTrue(viewModel.contains("sessionRepository.getAllMessagesForWarmup(sessionId)"))
        assertTrue(stream.contains("sessionRepository.getAllMessagesForWarmup(sessionId)"))
        assertTrue(sessionEnd.contains("memoryHistory.current(sessionId)"))
        assertTrue(sessionEnd.contains("messages = snapshot.messages"))
        assertTrue(sessionEnd.contains("isAuthorized = snapshot.authorization::isCurrent"))
        assertFalse(sessionEnd.contains("getAllMessagesForWarmup"))
        assertTrue(generation.contains("recordMemoryTurn(state, finalReply)"))
        assertTrue(settings.contains("conversationRecallEnabled"))
    }

    @Test
    fun revokingOneSessionPreventsItsOldTurnsFromEnteringNewHistory() = runTest {
        val history = ConversationMemoryHistory()
        val scope = MemoryScopeKey("history-test-assistant", "main", "default")
        val session = "memory-history-revoked"
        val other = "memory-history-independent"
        val user = UIMessage(role = MessageRole.USER, content = "Before permission changed")
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = "Previous reply")
        val ticket = checkNotNull(ConversationMemoryAuthorization.capture(scope.assistantId, session))
        val otherTicket = checkNotNull(ConversationMemoryAuthorization.capture(scope.assistantId, other))
        assertEquals(listOf(user, reply), history.record(session, scope, ticket, user, reply)?.messages)
        assertEquals(listOf(user, reply), history.record(other, scope, otherTicket, user, reply)?.messages)

        ConversationMemoryAuthorization.changeSession(session) {
            assertNull(history.current(session))
            assertNull(history.record(session, scope, ticket, user, reply))
        }
        assertEquals(listOf(user, reply), history.current(other)?.messages)
        assertNull(history.current(session))

        val newUser = UIMessage(role = MessageRole.USER, content = "After permission changed")
        val newReply = UIMessage(role = MessageRole.ASSISTANT, content = "New reply")
        val newTicket = checkNotNull(ConversationMemoryAuthorization.capture(scope.assistantId, session))
        assertEquals(listOf(newUser, newReply), history.record(session, scope, newTicket, newUser, newReply)?.messages)
    }

    private fun locate(relativePath: String): String {
        val candidates =
            listOf(
                Path.of(relativePath),
                Path.of("app").resolve(relativePath),
            )
        val path = candidates.firstOrNull(Files::exists)
            ?: error("Unable to locate $relativePath from ${System.getProperty("user.dir")}")
        return Files.newBufferedReader(path).use { it.readText() }
    }
}
