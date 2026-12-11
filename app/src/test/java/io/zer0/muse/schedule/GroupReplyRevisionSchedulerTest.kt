package io.zer0.muse.schedule

import android.content.Context
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ReasoningLevel
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.groupchat.GroupChatEntity
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.data.groupchat.GroupChatRevisionSource
import io.zer0.muse.session.ConversationSessionManager
import io.zer0.muse.ui.groupchat.GroupChatActivityHub
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GroupReplyRevisionSchedulerTest {
    @Test
    fun duplicateTapIsRejectedAndStoppingDiscardsTheInFlightText() = runTest {
        val fixture = Fixture(this, flow {
            emit(ChatStreamEvent.ContentDelta("Partial revision"))
            awaitCancellation()
        })
        assertNull(fixture.start())
        runCurrent()
        assertEquals(GroupReplyRevisionIssue.BUSY, fixture.start())
        val runs = fixture.scheduler.generationProgress.value
        assertEquals(1, runs.size)
        fixture.scheduler.stopVisibleGenerations(fixture.chat.id, runs.keys)
        runCurrent()
        assertTrue(fixture.scheduler.generationProgress.value.isEmpty())
        assertTrue(fixture.issues.isEmpty())
        fixture.assertNothingSaved()
        fixture.verifySingleModelRequest()
    }

    @Test
    fun interruptedStreamNeverPublishesItsPartialReply() = runTest {
        val fixture = Fixture(this, flowOf(
            ChatStreamEvent.ContentDelta("Partial revision"),
            ChatStreamEvent.StreamInterrupted("Fixture disconnected"),
        ))
        assertNull(fixture.start())
        runCurrent()
        assertEquals(listOf(GroupReplyRevisionIssue.FAILED), fixture.issues)
        fixture.assertNothingSaved()
        fixture.verifySingleModelRequest()
    }

    @Test
    fun reachingTheTokenLimitDoesNotPublishThePartialReply() = runTest {
        val fixture = Fixture(this, flowOf(
            ChatStreamEvent.ContentDelta("Partial revision"),
            ChatStreamEvent.Done("length"),
        ))
        assertNull(fixture.start())
        runCurrent()
        assertEquals(listOf(GroupReplyRevisionIssue.FAILED), fixture.issues)
        fixture.assertNothingSaved()
    }

    private class Fixture(scope: TestScope, stream: Flow<ChatStreamEvent>) {
        val chat = GroupChatEntity("group", "Revision fixture", memberIdsJson = "[\"member\"]")
        private val source = GroupChatRevisionSource("original", "member", "Original reply", 1)
        private val model = Model("text", providerId = "provider")
        private val provider = ProviderConfig(model.providerId, "Fixture provider", models = listOf(model))
        private val assistant = AssistantEntity("member", "Reviewer", reasoningLevel = "OFF")
        private val groups = mockk<GroupChatRepository>()
        private val service = mockk<ChatService>()
        val issues = mutableListOf<GroupReplyRevisionIssue>()
        private val saved = mutableListOf<String>()
        val scheduler: GroupChatScheduler

        init {
            coEvery { groups.getChat(chat.id) } returns chat
            every { groups.parseMemberIds(chat) } returns listOf(assistant.id)
            coEvery { groups.readRevisionSource(chat.id, source.id) } returns source
            coEvery { groups.readRevisionHistory(chat.id, source, any()) } returns emptyList()
            val members = mockk<AssistantRepository>()
            coEvery { members.getById(assistant.id) } returns assistant
            val settings = mockk<SettingsRepository>()
            every { settings.providersFlow } returns flowOf(listOf(provider))
            every { settings.activeProviderIdFlow } returns flowOf(provider.id)
            every { settings.selectedModelIdFlow } returns flowOf(model.id)
            val context = mockk<Context>()
            every { context.getString(R.string.groupchat_revision_running) } returns "Writing"
            coEvery {
                service.streamChat(
                    messages = any(), model = model, temperature = any(), maxTokens = any(),
                    reasoningLevel = ReasoningLevel.OFF, providerConfig = provider,
                )
            } returns stream
            scheduler = GroupChatScheduler(
                groups, members, service, settings, scope.backgroundScope, context,
                ChatGenerationManager(scope, ConversationSessionManager(scope.backgroundScope)),
                visionBridge = mockk(), ragService = mockk(), skillExecutor = mockk(), activityHub = GroupChatActivityHub(),
            )
        }

        fun start() = scheduler.launchReplyRevision(chat.id, source.id, issues::add, saved::add)

        fun assertNothingSaved() {
            assertTrue(saved.isEmpty())
            coVerify(exactly = 0) {
                groups.sendMessage(
                    chat.id, "assistant", assistant.id, any(), any(), mood = any(), reasoning = any(), replyToId = source.id,
                    messageId = any(), expectedWriteGeneration = any(), revisionSource = source,
                )
            }
        }

        fun verifySingleModelRequest() = coVerify(exactly = 1) {
            service.streamChat(
                messages = any(), model = model, temperature = any(), maxTokens = any(),
                reasoningLevel = ReasoningLevel.OFF, providerConfig = provider,
            )
        }
    }
}
