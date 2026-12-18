package io.zer0.muse.data

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.chat.ConversationTreeSnapshotStore
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BriefingDiscussionSessionTest {
    private val settings = mockk<SettingsRepository>(relaxed = true)
    private val sessions = mockk<SessionRepository>(relaxed = true)
    private val assistants = mockk<AssistantRepository>()
    private val trees = mockk<ConversationTreeSnapshotStore>(relaxed = true)
    private val knownSpaces = setOf("default", "work")

    private fun conversations() = BriefingConversations(settings, sessions, assistants, trees) { it in knownSpaces }

    private suspend fun assertNothingWritten() {
        coVerify(exactly = 0) { sessions.createSession(any(), any(), any(), any()) }
        coVerify(exactly = 0) { sessions.renameSession(any(), any()) }
        coVerify(exactly = 0) { sessions.openBriefingConversation(any(), any(), any(), any()) }
        coVerify(exactly = 0) { sessions.appendMessage(any(), any()) }
        coVerify(exactly = 0) { sessions.saveInputDraft(any(), any()) }
        coVerify(exactly = 0) { settings.saveBriefingContinuation(any(), any()) }
    }

    @Test
    fun enabledAssistantInCurrentSpaceGetsAnIndependentBlankSessionWithConfirmedTitle() = runTest {
        every { settings.currentSpaceIdFlow } returns flowOf("work")
        // 个人记忆关闭不影响新建讨论会话。
        coEvery { assistants.getById("bot-a") } returns AssistantEntity("bot-a", "助手", enabled = true, memoryEnabled = false)
        coEvery { sessions.createSession(assistantId = "bot-a") } returns "new-session"

        assertEquals("new-session", conversations().discussionSession("work", "bot-a", "  讨论标题  "))

        coVerify(exactly = 1) { sessions.createSession(assistantId = "bot-a") }
        coVerify(exactly = 1) { sessions.renameSession("new-session", "讨论标题") }
        coVerify(exactly = 0) { sessions.openBriefingConversation(any(), any(), any(), any()) }
        coVerify(exactly = 0) { sessions.appendMessage(any(), any()) }
        coVerify(exactly = 0) { sessions.saveInputDraft(any(), any()) }
        coVerify(exactly = 0) { settings.saveBriefingContinuation(any(), any()) }
    }

    @Test
    fun disabledAssistantCannotStartADiscussionSession() = runTest {
        every { settings.currentSpaceIdFlow } returns flowOf("default")
        coEvery { assistants.getById("bot-a") } returns AssistantEntity("bot-a", "助手", enabled = false)

        assertNull(conversations().discussionSession("default", "bot-a", "讨论标题"))
        assertNothingWritten()
    }

    @Test
    fun missingAssistantCannotStartADiscussionSession() = runTest {
        every { settings.currentSpaceIdFlow } returns flowOf("default")
        coEvery { assistants.getById("ghost") } returns null

        assertNull(conversations().discussionSession("default", "ghost", "讨论标题"))
        assertNothingWritten()
    }

    @Test
    fun spaceMustBeCurrentAndKnown() = runTest {
        every { settings.currentSpaceIdFlow } returns flowOf("default")
        coEvery { assistants.getById("bot-a") } returns AssistantEntity("bot-a", "助手", enabled = true)

        assertNull(conversations().discussionSession("work", "bot-a", "讨论标题"))
        every { settings.currentSpaceIdFlow } returns flowOf("deleted-space")
        assertNull(conversations().discussionSession("deleted-space", "bot-a", "讨论标题"))
        assertNothingWritten()
    }

    @Test
    fun blankTitleCannotStartADiscussionSession() = runTest {
        every { settings.currentSpaceIdFlow } returns flowOf("default")
        coEvery { assistants.getById("bot-a") } returns AssistantEntity("bot-a", "助手", enabled = true)

        assertNull(conversations().discussionSession("default", "bot-a", "   "))
        assertNothingWritten()
    }

    @Test
    fun restoreWindowBlocksNewDiscussionSessions() = runTest {
        every { settings.currentSpaceIdFlow } returns flowOf("default")
        coEvery { assistants.getById("bot-a") } returns AssistantEntity("bot-a", "助手", enabled = true)

        check(ProcessWriteGate.begin())
        try {
            assertNull(conversations().discussionSession("default", "bot-a", "讨论标题"))
        } finally {
            ProcessWriteGate.end()
        }
        assertNothingWritten()
    }
}
