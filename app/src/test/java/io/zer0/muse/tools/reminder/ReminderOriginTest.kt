package io.zer0.muse.tools.reminder

import io.zer0.muse.tools.ToolExecutionContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderOriginTest {
    @Test fun bindMatchesTheActualOwnerAndRechecksDeletionAndReassignment() = runBlocking {
        var loaded: ReminderOriginRead = ReminderOriginRead.Found(ReminderChatOwner("assistant-one", canOpen = true))
        val resolver = ReminderOriginResolver { loaded }
        val bound = requireNotNull(resolver.capture("chat", null))
        assertEquals("assistant-one", bound.assistantId)
        assertEquals(ReminderOriginAccess.CHAT, resolver.verify(bound))
        assertFalse(requireNotNull(resolver.capture("chat", "assistant-two")).canOpenChat)

        loaded = ReminderOriginRead.Found(ReminderChatOwner("assistant-two", canOpen = true))
        assertEquals(ReminderOriginAccess.RECORD, resolver.verify(bound))
        loaded = ReminderOriginRead.Missing
        assertEquals(ReminderOriginAccess.RECORD, resolver.verify(bound))
        loaded = ReminderOriginRead.Unavailable
        assertEquals(ReminderOriginAccess.UNAVAILABLE, resolver.verify(bound))
        assertNull(resolver.capture(null, "assistant-one"))
    }

    @Test fun originMatchingAndReplayKeyDoNotMixDifferentChatsOrRequestVersions() {
        val first = ReminderOrigin("chat-one", "assistant-one", true)
        assertFalse(first.sameSource(first.copy(sessionId = "chat-two")))
        assertFalse(first.sameSource(first.copy(assistantId = "assistant-two")))
        assertTrue(first.sameSource(first.copy(canOpenChat = false)))
        val execution = ToolExecutionContext("chat", "", sessionId = first.sessionId, requestUserMessageId = "message-version")
        val same = reminderReplayKey(execution, "title", "body", "2027-01-01 09:00")
        assertEquals(same, reminderReplayKey(execution, "title", "body", "2027-01-01 09:00"))
        assertNotEquals(same, reminderReplayKey(execution.copy(requestUserMessageId = "other"), "title", "body", "2027-01-01 09:00"))
        assertNotEquals(same, reminderReplayKey(execution, "title", "body", "2027-01-01 09:01"))
    }
}
