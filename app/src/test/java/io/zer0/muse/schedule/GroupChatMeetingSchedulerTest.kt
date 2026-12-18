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
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.data.groupchat.GroupSharedDoc
import io.zer0.muse.data.routing.UtilityModelBinding
import io.zer0.muse.session.ConversationSessionManager
import io.zer0.muse.ui.groupchat.GroupChatActivityHub
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
class GroupChatMeetingSchedulerTest {
    @Test
    fun voteCountsPersistedRepliesAndBlocksConcurrentMeetingAction() = runTest {
        val chat = GroupChatEntity(id = "meeting", name = "Review", memberIdsJson = """["a","b","c"]""")
        val groups = mockk<GroupChatRepository>().apply {
            stubDefaultParticipation(chat.id)
            stubNoPublicQuoteSources(chat.id)
        }
        coEvery { groups.getChat(chat.id) } returns chat
        every { groups.parseMemberIds(chat) } returns listOf("a", "a", "b", "c")
        coEvery { groups.getRecentPublicMessages(chat.id, 10) } returns emptyList()
        val messages = mutableListOf<Pair<String, String>>()
        coEvery {
            groups.sendMessage(chat.id, any(), any(), any(), any(), messageType = any(), expectedWriteGeneration = any())
        } coAnswers {
            if (arg<String>(2) == "b") return@coAnswers null
            messages += arg<String>(2) to arg<String>(4)
            "message-${messages.size}"
        }
        val assistants = mockk<AssistantRepository>()
        val memberModel = Model("chat", providerId = "member")
        val globalModel = Model("chat", providerId = "global")
        val memberProvider = ProviderConfig("member", "Member provider", models = listOf(memberModel))
        val globalProvider = ProviderConfig("global", "Global provider", models = listOf(globalModel))
        coEvery { assistants.getById("a") } returns AssistantEntity(
            id = "a", name = "First", providerId = memberProvider.id, modelId = memberModel.id,
        )
        coEvery { assistants.getById("b") } returns AssistantEntity(id = "b", name = "Second")
        coEvery { assistants.getById("c") } returns AssistantEntity(id = "c", name = "Disabled", enabled = false)
        val model = mockk<ChatService>()
        val finishFirstVote = CompletableDeferred<Unit>()
        coEvery {
            model.streamChat(
                messages = any(), model = memberModel, temperature = any(), maxTokens = any(),
                providerConfig = memberProvider, reasoningLevel = ReasoningLevel.OFF,
            )
        } returns flow {
            emit(ChatStreamEvent.ContentDelta("In favor"))
            finishFirstVote.await()
            emit(ChatStreamEvent.Done("stop"))
        }
        coEvery {
            model.streamChat(
                messages = any(), model = globalModel, temperature = any(), maxTokens = any(),
                providerConfig = globalProvider, reasoningLevel = ReasoningLevel.OFF,
            )
        } returns flowOf(ChatStreamEvent.ContentDelta("Against"), ChatStreamEvent.Done("stop"))
        val settings = mockk<SettingsRepository>()
        every { settings.providersFlow } returns flowOf(listOf(memberProvider, globalProvider))
        every { settings.activeProviderIdFlow } returns flowOf(globalProvider.id)
        every { settings.selectedModelIdFlow } returns flowOf(globalModel.id)
        every { settings.defaultChatBindingFlow } returns flowOf(UtilityModelBinding(globalProvider.id, globalModel.id))
        val context = mockk<Context>()
        every { context.getString(R.string.groupchat_vote_running) } returns "Voting"
        every { context.getString(R.string.groupchat_meeting_system) } returns "System"
        every { context.getString(R.string.groupchat_vote_started, "Agenda") } returns "Started"
        every { context.getString(R.string.groupchat_vote_results, 1, 2) } returns "Received 1 of 2 votes"
        val scheduler = GroupChatScheduler(
            groupChatRepository = groups,
            assistantRepository = assistants,
            chatService = model,
            settings = settings,
            appScope = backgroundScope,
            appContext = context,
            chatGenerationManager = ChatGenerationManager(this, ConversationSessionManager(backgroundScope)),
            visionBridge = mockk(),
            ragService = mockk(),
            skillExecutor = mockk(),
            activityHub = GroupChatActivityHub(),
        )
        val issues = mutableListOf<GroupMeetingIssue>()

        assertNull(scheduler.launchVote(chat.id, "Agenda", issues::add))
        assertEquals(GroupMeetingIssue.BUSY, scheduler.launchVote(chat.id, "Agenda", issues::add))
        assertEquals(GroupMeetingIssue.BUSY, scheduler.launchSummary(chat.id))
        runCurrent()
        assertEquals(listOf("system" to "Started"), messages)
        assertEquals(GroupMeetingIssue.BUSY, scheduler.launchSummary(chat.id))
        finishFirstVote.complete(Unit)
        runCurrent()

        assertEquals(listOf("system" to "Started", "a" to "In favor", "system" to "Received 1 of 2 votes"), messages)
        assertTrue(issues.isEmpty())
        coVerify(exactly = 2) {
            model.streamChat(
                messages = any(),
                model = any(),
                temperature = any(),
                maxTokens = any(),
                providerConfig = any(),
                reasoningLevel = any(),
            )
        }
        coVerify(exactly = 1) {
            groups.sendMessage(
                chat.id,
                "assistant",
                "b",
                "Second",
                "Against",
                messageType = "vote",
                expectedWriteGeneration = any(),
            )
        }
        coVerify(exactly = 0) {
            groups.sendMessage(chat.id, "assistant", "c", any(), any(), messageType = any(), expectedWriteGeneration = any())
        }
    }

    @Test
    fun interruptedTruncatedAndUnterminatedMeetingsNeverPublishPartialText() = runTest {
        val fixture = MeetingFixture(this)
        for (events in listOf(
            listOf(ChatStreamEvent.Error("offline")),
            listOf(ChatStreamEvent.StreamInterrupted("interrupted")),
            listOf(ChatStreamEvent.Done("length")),
            listOf(ChatStreamEvent.Done("tool_calls")),
            listOf(ChatStreamEvent.Done("content_filter")),
            emptyList(),
        )) {
            fixture.ending = events
            fixture.issues.clear()
            fixture.vote()
            runCurrent()
            fixture.summary()
            runCurrent()
            assertEquals(listOf(GroupMeetingIssue.VOTE_FAILED, GroupMeetingIssue.SUMMARY_FAILED), fixture.issues)
            assertTrue(fixture.published.isEmpty())
        }
        fixture.ending = listOf(ChatStreamEvent.Done("stop"))
        fixture.summary()
        runCurrent()
        assertEquals(listOf("a"), fixture.published)
    }

    @Test
    fun revokedVoterCannotPublishAndRemovedNextVoterIsNeverRequested() = runTest {
        val fixture = MeetingFixture(this)
        fixture.first = fixture.first.copy(
            systemPrompt = "Existing group behavior fixture",
            personaDefinition = "Unscoped persona fixture",
        )
        fixture.ids = listOf("a", "a", "b")
        fixture.wait = CompletableDeferred()
        fixture.vote()
        runCurrent()
        assertEquals(1, fixture.requests)
        assertTrue(fixture.requestText.single().contains(fixture.first.systemPrompt))
        assertTrue(!fixture.requestText.single().contains(fixture.first.personaDefinition))
        fixture.ids = listOf("a")
        fixture.first = fixture.first.copy(allowGroupChat = false)
        fixture.wait?.complete(Unit)
        runCurrent()
        assertTrue(fixture.published.isEmpty())
        assertEquals(1, fixture.requests)
        assertEquals(listOf(GroupMeetingIssue.VOTE_FAILED), fixture.issues)
    }

    @Test
    fun disabledSummarizerCannotPublishALateAnswer() = runTest {
        val fixture = MeetingFixture(this)
        fixture.wait = CompletableDeferred()
        fixture.summary()
        runCurrent()
        assertEquals(1, fixture.requests)
        fixture.first = fixture.first.copy(enabled = false)
        fixture.wait?.complete(Unit)
        runCurrent()
        assertTrue(fixture.published.isEmpty())
        assertEquals(listOf(GroupMeetingIssue.NO_MEMBERS), fixture.issues)
    }

    @Test
    fun memberContextIncludesSharedMaterialAndOnlyTheCurrentMembersNote() = runTest {
        val fixture = MeetingFixture(this)
        val chat = fixture.chat.copy(replyLengthMode = "detailed")
        every { fixture.groups.parseSharedDocs(chat) } returns listOf(GroupSharedDoc("doc", "Title", "Shared"))
        every { fixture.groups.parseMemberPrivateContext(chat) } returns mapOf("a" to "Note-A", "b" to "Note-B")
        val prompt = with(fixture.scheduler) { buildString { appendMemberContext(chat, fixture.first) } }
        assertTrue("Shared" in prompt && "Note-A" in prompt && "Note-B" !in prompt && "详尽" in prompt)
        assertEquals(listOf("generate_image"), groupToolIds("""["generate_image"]"""))
        assertEquals(emptyList<String>(), groupToolIds("[]"))
        assertNull(groupToolIds("broken"))
    }

    private class MeetingFixture(scope: TestScope) {
        val chat = GroupChatEntity("group", "Meeting", memberIdsJson = """["a"]""")
        val groups = mockk<GroupChatRepository>().apply {
            stubDefaultParticipation(chat.id)
            stubNoPublicQuoteSources(chat.id)
        }
        var first = AssistantEntity("a", "First")
        var ids = listOf("a")
        val issues = mutableListOf<GroupMeetingIssue>()
        val published = mutableListOf<String>()
        var ending: List<ChatStreamEvent> = listOf(ChatStreamEvent.Done("stop"))
        var wait: CompletableDeferred<Unit>? = null
        var requests = 0
        val requestText = mutableListOf<String>()
        val scheduler: GroupChatScheduler

        init {
            coEvery { groups.getChat(chat.id) } returns chat
            every { groups.parseMemberIds(chat) } answers { ids }
            coEvery { groups.getRecentPublicMessages(chat.id, any()) } returns listOf(
                GroupChatMessageEntity("source", chat.id, "user", "user", "User", "Agenda"),
            )
            coEvery {
                groups.sendMessage(chat.id, any(), any(), any(), any(), messageType = any(), expectedWriteGeneration = any())
            } coAnswers {
                if (arg<String>(1) == "assistant") published += arg<String>(2)
                "stored"
            }
            val members = mockk<AssistantRepository>()
            coEvery { members.getById("a") } answers { first }
            coEvery { members.getById("b") } returns AssistantEntity("b", "Second")
            val model = Model("chat", providerId = "member")
            val provider = ProviderConfig("member", "Provider", models = listOf(model))
            val settings = mockk<SettingsRepository>()
            every { settings.providersFlow } returns flowOf(listOf(provider))
            every { settings.activeProviderIdFlow } returns flowOf(provider.id)
            every { settings.selectedModelIdFlow } returns flowOf(model.id)
            every { settings.defaultChatBindingFlow } returns flowOf(null)
            val service = mockk<ChatService>()
            coEvery {
                service.streamChat(
                    messages = any(), model = model, temperature = any(), maxTokens = any(),
                    providerConfig = provider, reasoningLevel = ReasoningLevel.OFF,
                )
            } answers {
                requests++
                requestText += firstArg<List<io.zer0.ai.core.UIMessage>>().joinToString("\n") { it.content }
                flow<ChatStreamEvent> {
                    emit(ChatStreamEvent.ContentDelta("Reply"))
                    wait?.await()
                    for (event in ending) emit(event)
                }
            }
            val context = mockk<Context>()
            every { context.getString(R.string.groupchat_summary_running) } returns "Summary"
            every { context.getString(R.string.groupchat_vote_running) } returns "Vote"
            every { context.getString(R.string.groupchat_meeting_system) } returns "System"
            every { context.getString(R.string.groupchat_vote_started, "Agenda") } returns "Started"
            every { context.getString(R.string.groupchat_vote_results, 0, 1) } returns "0/1"
            every { context.getString(R.string.groupchat_vote_results, 0, 2) } returns "0/2"
            scheduler = GroupChatScheduler(
                groups, members, service, settings, scope.backgroundScope, context,
                ChatGenerationManager(scope, ConversationSessionManager(scope.backgroundScope)),
                visionBridge = mockk(), ragService = mockk(), skillExecutor = mockk(), activityHub = GroupChatActivityHub(),
            )
        }

        fun vote() = assertNull(scheduler.launchVote(chat.id, "Agenda", issues::add))
        fun summary() = assertNull(scheduler.launchSummary(chat.id, first.id, issues::add))
    }
}
