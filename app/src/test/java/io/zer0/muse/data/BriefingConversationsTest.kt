package io.zer0.muse.data

import app.cash.turbine.test
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.data.chat.ConversationTreeSnapshotStore
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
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
        every { settings.hasDailyBriefingContent(entry) } returns true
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
    fun emptyBriefingCannotCreateAConversationOrSaveAMapping() = runTest {
        val entry = DailyBriefingRecord("2026-12-10", "", assistantId = "bot")
        every { settings.hasDailyBriefingContent(entry) } returns false
        assertNull(conversations.continueWith(entry, "bot", "title"))
        coVerify(exactly = 0) { sessions.openBriefingConversation(any(), any(), any(), any()) }
        coVerify(exactly = 0) { settings.saveBriefingContinuation(any(), any()) }
    }

    @Test
    fun deletedContinuationDoesNotWriteANewMappingAndCanBeRestored() = runTest {
        val entry = DailyBriefingRecord("2026-12-10", "body", assistantId = "bot")
        every { settings.hasDailyBriefingContent(entry) } returns true
        val id = entry.continuationId("bot")
        val deleted = SessionEntity(id, "title", 1, 1, assistantId = "bot", deletedAt = 2)
        coEvery { sessions.openBriefingConversation(id, "bot", "title", any()) } returnsMany listOf(false, true)
        coEvery { sessions.getSessionById(id) } returnsMany listOf(deleted, deleted.copy(deletedAt = null))
        assertNull(conversations.continueWith(entry, "bot", "title"))
        assertEquals(true, conversations.isDeletedContinuation(entry, "bot"))
        coVerify(exactly = 0) { settings.saveBriefingContinuation(any(), any()) }
        assertEquals(false, conversations.isDeletedContinuation(entry, "bot"))
        assertEquals(id, conversations.continueWith(entry, "bot", "title"))
        coVerify(exactly = 1) { settings.saveBriefingContinuation(id, entry.id) }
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
        coEvery { sessions.getBriefingTreeMessages(session.id) } returns listOf(originalQuestion)
        assertEquals(question.content, conversations.sourceExcerpt(source, "bot-a", "research"))
        val entry = DailyBriefingRecord("2026-12-10", "", assistantId = "bot-a", source = source)
        assertEquals(session.id, conversations.continueWith(entry, "bot-a", "Daily Highlights"))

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
        coEvery { sessions.getBriefingTreeMessages(session.id) } returns listOf(
            originalQuestion.copy(variantGroupId = "question", variantCount = 2),
            alternative.copy(variantIndex = 1, variantCount = 2),
        )
        assertNull(conversations.sourceExcerpt(source, "bot-a", "research"))
    }

    @Test
    fun sourceCardCannotStartAConversationWithAReplacementAssistant() = runTest {
        every { settings.currentSpaceIdFlow } returns flowOf("default")
        val entry = DailyBriefingRecord(
            "2026-12-10",
            "Private historical text",
            assistantId = "old",
            source = BriefingSource("session", "message", "default", briefingDigest("private")),
        )
        assertNull(conversations.continueWith(entry, "replacement", "Daily Highlights"))
        coVerify(exactly = 0) { sessions.openBriefingConversation(any(), any(), any(), any()) }
    }

    @Test
    fun sourceWithRevokedMemoryCannotBeOpenedOrSeeded() = runTest {
        every { settings.currentSpaceIdFlow } returns flowOf("default")
        every { settings.memoryEnabledFlow } returns flowOf(false)
        val entry = DailyBriefingRecord(
            "2026-12-10",
            "Historical text",
            assistantId = "original",
            source = BriefingSource("session", "message", "default", briefingDigest("private")),
        )

        assertEquals(false, conversations.canOpenSource(entry))
        assertNull(conversations.continueWith(entry, "original", "Daily Highlights"))
        coVerify(exactly = 0) { sessions.openBriefingConversation(any(), any(), any(), any()) }
    }

    @Test
    fun articleStopsResolvingWhenAnEditorialInputIsNoLongerAuthorized() = runTest {
        every { settings.memoryEnabledFlow } returns flowOf(true)
        every { settings.currentSpaceIdFlow } returns flowOf("default")
        every { settings.memoryPolicyChangedAtFlow } returns flowOf(0L)
        every { settings.currentSpaceChangedAtFlow } returns flowOf(0L)
        val session = SessionEntity("source", "Source", 1L, 3L, assistantId = "bot-a")
        val primary = MessageEntity(
            Uuid.random().toString(), session.id, MessageRole.USER.name, "The report draft is ready.", createdAt = 2L,
        )
        val other = MessageEntity(
            Uuid.random().toString(), session.id, MessageRole.USER.name, "The model needs an offline mode.", createdAt = 3L,
        )
        val source = BriefingSource(session.id, primary.id, "default", briefingDigest(primary.content))
        val comparisonInput = source.copy(messageId = other.id, contentDigest = briefingDigest(other.content))
        val entry = DailyBriefingRecord(
            "2026-12-10", "", assistantId = "bot-a", source = source, kind = BriefingKind.CONTENT,
            article = BriefingArticle(
                "Review the new draft", "The first version is ready for feedback.",
                suggestion = "Which requirement should I verify first?",
                editorial = BriefingEditorial(
                    BriefingEditorialLayout.NOTE, "draft review".briefingFingerprint(),
                    BriefingEditorialContext(comparisonInput, null),
                ),
            ),
        )
        coEvery { assistants.getById("bot-a") } returns AssistantEntity("bot-a", "Assistant")
        coEvery { sessions.getSessionById(session.id) } returns session
        coEvery { sessions.getMessageById(primary.id) } returns primary
        coEvery { sessions.getMessageById(other.id) } returns other
        coEvery { trees.load(session.id) } returns null
        coEvery { sessions.getBriefingTreeMessages(session.id) } returns listOf(
            UIMessage(id = Uuid.parse(primary.id), role = MessageRole.USER, content = primary.content),
            UIMessage(
                id = Uuid.parse(other.id), role = MessageRole.USER, content = other.content, parentMessageId = primary.id,
            ),
        )

        assertEquals(true, conversations.canOpenSource(entry))
        coEvery { sessions.getMessageById(other.id) } returns other.copy(deletedAt = 4L)
        assertEquals(false, conversations.canOpenSource(entry))
        assertNull(conversations.suggestionFor(entry, session.id))
    }

    @Test
    fun anOpenEntryLosesItsContentWhenMemoryIsTurnedOff() = runTest {
        val memory = MutableStateFlow(true)
        every { settings.memoryEnabledFlow } returns memory
        every { settings.currentSpaceIdFlow } returns flowOf("default")
        every { settings.memoryPolicyChangedAtFlow } returns flowOf(0L)
        every { settings.currentSpaceChangedAtFlow } returns flowOf(0L)
        val session = SessionEntity("source", "Source", 1L, 2L, assistantId = "bot-a")
        val question = MessageEntity(Uuid.random().toString(), session.id, MessageRole.USER.name, "Live source", createdAt = 2L)
        val source = BriefingSource(session.id, question.id, "default", briefingDigest(question.content))
        val entry = DailyBriefingRecord("2026-12-10", "", assistantId = "bot-a", source = source, kind = BriefingKind.CONTENT)
        coEvery { assistants.getById("bot-a") } returns AssistantEntity("bot-a", "Assistant")
        coEvery { sessions.getSessionById(session.id) } returns session
        coEvery { sessions.getMessageById(question.id) } returns question
        every { sessions.observeBriefingSourceChanges() } returns flowOf(setOf("messages"))
        every { trees.briefingSelectionChanges } returns MutableStateFlow(0L)
        coEvery { trees.load(session.id) } returns null
        coEvery { sessions.getBriefingTreeMessages(session.id) } returns listOf(
            UIMessage(id = Uuid.parse(question.id), role = MessageRole.USER, content = ""),
        )

        conversations.observeContent(entry, includeImage = false).filterNotNull()
            .distinctUntilChanged().test {
                assertEquals(BriefingConversations.Content.Available("Live source", null, sourceTitle = "Source"), awaitItem())
                memory.value = false
                assertEquals(BriefingConversations.Content.Unavailable, awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
    }
}
