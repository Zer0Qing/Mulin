package io.zer0.muse.data

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.data.chat.ConversationTreeSnapshotStore
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.uuid.Uuid

class BriefingConversationsTest {
    private val settings = mockk<SettingsRepository>(relaxed = true)
    private val sessions = mockk<SessionRepository>()
    private val assistants = mockk<AssistantRepository>()
    private val trees = mockk<ConversationTreeSnapshotStore>()
    private val conversations = BriefingConversations(settings, sessions, assistants, trees)

    @Test
    fun continuationKeepsTheOriginalAssistantTextAndStableIdentity() = runTest {
        val entry = DailyBriefingRecord("2026-12-10", "原文\n第二行", assistantId = "bot-a")
        val id = entry.continuationId("bot-a")
        val firstMessage = slot<UIMessage>()
        coEvery { sessions.openBriefingConversation(id, "bot-a", "每日简报", capture(firstMessage)) } returns true
        assertEquals(id, conversations.continueWith(entry, "bot-a", "每日简报"))
        assertEquals(id, conversations.continueWith(entry, "bot-a", "每日简报"))
        assertEquals(entry.text, firstMessage.captured.content)
        assertEquals(MessageRole.ASSISTANT, firstMessage.captured.role)
        assertEquals(briefingSeedId(id), firstMessage.captured.id.toString())
        coVerify(exactly = 2) { settings.saveBriefingContinuation(id, entry.id) }
    }

    @Test
    fun excerptRequiresLiveSourceSpaceMemoryAndSelectedQuestion() = runTest {
        val memory = MutableStateFlow(true)
        val space = MutableStateFlow("research")
        every { settings.memoryEnabledFlow } returns memory
        every { settings.currentSpaceIdFlow } returns space
        every { settings.memoryPolicyChangedAtFlow } returns flowOf(0L)
        val spaceChangedAt = MutableStateFlow(0L)
        every { settings.currentSpaceChangedAtFlow } returns spaceChangedAt
        coEvery { assistants.getById("bot-a") } returns AssistantEntity("bot-a", "助手")
        val session = SessionEntity("source", "Source", 1L, 2L, assistantId = "bot-a")
        coEvery { sessions.getSessionById("source") } returns session
        val question = MessageEntity(Uuid.random().toString(), session.id, MessageRole.USER.name, "你要准备的材料", createdAt = 2L)
        val source = BriefingSource(session.id, question.id, space.value, briefingDigest(question.content))
        val originalQuestion = UIMessage(id = Uuid.parse(question.id), role = MessageRole.USER, content = question.content)
        coEvery { sessions.getMessageById(question.id) } returns question
        coEvery { trees.load(session.id) } returns null
        coEvery { sessions.getAllMessagesForWarmup(session.id) } returns listOf(originalQuestion)
        assertEquals(question.content, conversations.sourceExcerpt(source, "bot-a", "research"))

        memory.value = false
        assertNull(conversations.sourceExcerpt(source, "bot-a", "research"))
        memory.value = true
        space.value = "other"
        assertNull(conversations.sourceExcerpt(source, "bot-a", "research"))
        space.value = "research"
        spaceChangedAt.value = 3L
        assertNull(conversations.sourceExcerpt(source, "bot-a", "research"))
        spaceChangedAt.value = 0L
        coEvery { sessions.getMessageById(question.id) } returns question.copy(deletedAt = 3L)
        assertNull(conversations.sourceExcerpt(source, "bot-a", "research"))
        coEvery { sessions.getMessageById(question.id) } returns question.copy(variantGroupId = "question", variantCount = 2)
        val alternative = UIMessage(role = MessageRole.USER, content = "另一条问题", variantGroupId = "question")
        coEvery { trees.load(session.id) } returns ConversationTree.build(listOf(alternative))
        coEvery { sessions.getAllMessagesForWarmup(session.id) } returns listOf(
            originalQuestion.copy(variantGroupId = "question", variantCount = 2),
            alternative.copy(variantIndex = 1, variantCount = 2),
        )
        assertNull(conversations.sourceExcerpt(source, "bot-a", "research"))
    }
}
