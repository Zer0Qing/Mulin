package io.zer0.muse.ui.chat

import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.ProactiveMessageConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.MessageHistoryPage
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.schedule.ChatGenerationManager
import io.zer0.muse.session.ConversationSessionManager
import io.zer0.muse.tools.SessionPermissionMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.uuid.Uuid

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ChatSessionControllerTest {

    private class ScopedAccessor(
        initial: ChatUiState,
        override val coroutineScope: CoroutineScope,
    ) : ChatStateAccessor {
        private val state = MutableStateFlow(initial)
        override val snapshot: ChatUiState get() = state.value
        override fun update(transform: (ChatUiState) -> ChatUiState) = state.update(transform)
        override val messagesSnapshot: List<UIMessage> get() = emptyList()
        override fun updateMessages(transform: (List<UIMessage>) -> List<UIMessage>) = Unit
    }

    private class FakeBridge : SessionFlowBridge {
        var detachCalled = false
        var stoppedSessions = mutableListOf<String?>()
        var suppressedSessions = mutableListOf<String?>()
        override suspend fun refreshContext() = Unit
        override fun detachStreaming() {
            detachCalled = true
        }
        override fun onForkError(throwable: Throwable) = Unit
        override fun stopGenerationForSession(sessionId: String?) {
            stoppedSessions += sessionId
        }
        override fun suppressSessionWrites(sessionId: String?) {
            suppressedSessions += sessionId
        }
    }

    private fun controller(
        scope: CoroutineScope,
        repo: SessionRepository,
        state: ChatUiState = ChatUiState(),
        bridge: SessionFlowBridge = FakeBridge(),
        treeSnapshotStore: io.zer0.muse.data.chat.ConversationTreeSnapshotStore? = null,
        accessor: ChatStateAccessor = ScopedAccessor(state, scope),
        sessionManager: ConversationSessionManager = mockk(relaxed = true),
        settings: SettingsRepository = mockk(relaxed = true),
        assistants: AssistantRepository = mockk {
            coEvery { getById(any()) } answers { AssistantEntity(firstArg(), firstArg()) }
        },
        flushComposerDraft: (ChatUiState) -> Deferred<Boolean>? = { null },
        generationManager: ChatGenerationManager = mockk(relaxed = true),
        messageController: ChatMessageController = mockk(relaxed = true),
        stateStore: ChatStateStore = ChatStateStore(),
        onModeSwitchFailed: (Boolean) -> Unit = {},
        onCancelApproval: (String?) -> Unit = {},
        awaitHandoff: suspend (String) -> Unit = {},
        onSend: () -> Unit = {},
    ) = ChatSessionController(
        accessor = accessor,
        sessionRepository = repo,
        sessionMemoryCache = mockk(relaxed = true),
        browserManagerRegistry = null,
        bridge = bridge,
        sessionDeps = SessionDeps(
            stateStore = stateStore,
            settings = settings,
            assistantRepository = assistants,
            sessionPermissionStore = mockk(relaxed = true),
            sessionManager = sessionManager,
            appContext = ApplicationProvider.getApplicationContext(),
            onStopTts = {},
            onDisposeAsr = {},
            onNotifySessionEnd = {},
            globalActiveProviderId = { null },
            globalSelectedModelId = { null },
            onSend = onSend,
            messageController = messageController,
            chatGenerationManager = generationManager,
            onClearDelegation = {},
            onCancelPendingApprovals = onCancelApproval,
            awaitSendHandoff = awaitHandoff,
            treeSnapshotStore = treeSnapshotStore,
            restorePendingApprovalsForSession = {},
            activeProviderForSession = { null },
            selectedModelForSession = { null },
            onSessionSwitched = {},
            requeueOutboxForSession = {},
            flushComposerDraft = flushComposerDraft,
            onModeSwitchFailed = onModeSwitchFailed,
        ),
    )

    @Test
    fun firstMessageInANewChatHasNoAncestorOrSelectionFromThePreviousRoom() = runTest {
        val question = UIMessage(role = MessageRole.USER, content = "previous question")
        val previous = ChatUiState().copy(
            currentSessionId = "old",
            pinnedMessageId = question.id,
            pinnedMessageContent = question.content,
            selectionMode = true,
            selectedMessageIds = setOf(question.id.toString()),
            inputHistory = listOf(question.content),
            replyingTo = question,
        )
        val accessor = ScopedAccessor(previous, this)
        val store = ChatStateStore()
        store.conversationTree.value = io.zer0.muse.data.chat.ConversationTree.build(listOf(question))
        val repo = mockk<SessionRepository>(relaxed = true)
        coEvery { repo.createSession(assistantId = "default") } returns "new"
        val settings = mockk<SettingsRepository>(relaxed = true)
        every { settings.defaultAssistantIdFlow } returns flowOf("default")
        every { settings.defaultSessionPermissionModeFlow } returns flowOf(SessionPermissionMode.ASK)
        var sent = false
        val controller = controller(this, repo, accessor = accessor, stateStore = store, settings = settings, onSend = {
            assertEquals("new", accessor.snapshot.currentSessionId)
            assertEquals(null, store.conversationTree.value.continuationParentId)
            assertEquals(null, accessor.snapshot.replyingTo)
            assertEquals(null, accessor.snapshot.pinnedMessageId)
            assertTrue(accessor.snapshot.inputHistory.isEmpty())
            assertTrue(accessor.snapshot.selectedMessageIds.isEmpty())
            assertFalse(accessor.snapshot.selectionMode)
            sent = true
        })
        controller.sendToNewChat("next").join()
        assertTrue(sent)
    }

    @Test
    fun notificationCannotReplaceTheVisibleConversationWhenTheTargetIsGone() = runTest {
        val repo = mockk<SessionRepository>()
        coEvery { repo.getSearchConversation("gone", null) } returns null
        val original = ChatUiState(sessionState = ChatSessionState(currentSessionId = "previous", sessionsError = "retry"))
        val accessor = ScopedAccessor(original, this)
        val controller = controller(this, repo, accessor = accessor)
        assertEquals(null, controller.switchToSearchSession("gone", null))
        assertEquals(original, accessor.snapshot)
    }

    @Test
    fun quickNoteCreationFailureKeepsTheOldChatAndSuccessfulRetrySendsOnce() = runTest {
        val accessor = ScopedAccessor(ChatUiState(sessionState = ChatSessionState(currentSessionId = "old")), this)
        val repo = mockk<SessionRepository>(relaxed = true)
        val settings = mockk<SettingsRepository>(relaxed = true)
        every { settings.defaultAssistantIdFlow } returns flowOf("default")
        every { settings.defaultSessionPermissionModeFlow } returns flowOf(SessionPermissionMode.ASK)
        val events = mutableListOf<String>()
        val controller = controller(this, repo, accessor = accessor, settings = settings, onSend = {
            events += "send:${accessor.snapshot.currentSessionId}:${accessor.snapshot.input}"
        })
        coEvery { repo.createSession(assistantId = "default") } throws IllegalStateException("storage unavailable")
        controller.sendToNewChat("A note") { events += "open" }.join()
        assertEquals("old", accessor.snapshot.currentSessionId)
        assertTrue(events.isEmpty())
        assertFalse(accessor.snapshot.isSwitchingSession)
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        assertEquals(
            context.getString(io.zer0.muse.R.string.chat_open_session_failed),
            io.zer0.muse.ui.common.feedback.MuseToast.message.value?.text,
        )

        coEvery { repo.createSession(assistantId = "default") } returns "new"
        controller.sendToNewChat("A note") { events += "open:${accessor.snapshot.currentSessionId}" }.join()
        assertEquals(listOf("open:new", "send:new:A note"), events)
    }

    @Test
    fun switchingWaitsForAcceptanceAndReattachesTheUnflushedReplyWithoutCancellingApprovals() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val manager = mockk<ChatGenerationManager>(relaxed = true)
        val history = mockk<ChatMessageController>(relaxed = true)
        val settings = mockk<SettingsRepository>(relaxed = true)
        every { settings.defaultSessionPermissionModeFlow } returns flowOf(SessionPermissionMode.ASK)
        val question = UIMessage(role = MessageRole.USER, content = "A")
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = "", parentGroupId = question.id.toString())
        val store = ChatStateStore()
        val initial = ChatStreamState(isStreaming = true, isWaitingFirstToken = true, replyProcessGenerationId = "turn")
        val live = ChatLiveReply("turn", io.zer0.common.ProcessWriteGate.generation, question.id, reply, initial)
        val accessor = ScopedAccessor(ChatUiState(streamState = initial, sessionState = ChatSessionState(currentSessionId = "A")), this)
        val handoff = CompletableDeferred<Unit>()
        val denied = mutableListOf<String?>()
        val bridge = FakeBridge()
        for (id in listOf("A", "B")) {
            coEvery { repo.getSessionById(id) } returns SessionEntity(id, id, 1, 1)
            coEvery { repo.getAssistantId(id) } returns "default"
            coEvery { repo.readComposerDraft(id) } returns ChatInputDraft("draft $id").withRevision().encode()
            every { manager.isStreaming(id) } answers { id == "A" && handoff.isCompleted }
            coEvery { history.loadMessagesPaged(id) } returns MessageHistoryPage(
                if (id == "A") listOf(question) else emptyList(), null,
            )
        }
        val controller = controller(
            this, repo, bridge = bridge, accessor = accessor, stateStore = store,
            generationManager = manager, messageController = history, settings = settings,
            onCancelApproval = { denied += it }, awaitHandoff = { handoff.await() },
        )
        controller.switchSession("B")
        runCurrent()
        assertEquals("A", accessor.snapshot.currentSessionId)
        store.liveReplies["A"] = live
        handoff.complete(Unit)
        advanceUntilIdle()
        assertEquals("B", accessor.snapshot.currentSessionId)
        assertEquals("draft B", accessor.snapshot.input)
        assertFalse(accessor.snapshot.isStreaming)
        assertEquals(null, accessor.snapshot.streamState.replyProcessGenerationId)
        live.publish(reply.id, "progress")
        live.updateStream { it.copy(isWaitingFirstToken = false) }
        controller.switchSession("A")
        advanceUntilIdle()
        assertEquals("draft A", accessor.snapshot.input)
        assertTrue(accessor.snapshot.isStreaming)
        assertFalse(accessor.snapshot.isWaitingFirstToken)
        assertEquals("turn", accessor.snapshot.streamState.replyProcessGenerationId)
        assertEquals(listOf("A", "progress"), store.messages.value.map { it.content })
        assertFalse("A" in denied)
        assertTrue(bridge.stoppedSessions.isEmpty())
    }

    @Test
    fun generationFinishingDuringConversationLoadDoesNotLeaveTheComposerBusy() = runTest {
        for (agent in listOf(false, true)) {
            val sessionId = if (agent) "agent" else "chat"
            val enteredDraftRead = CompletableDeferred<Unit>()
            val releaseDraftRead = CompletableDeferred<Unit>()
            val draft = "Unsent draft"
            val user = UIMessage(role = MessageRole.USER, content = "Question")
            val reply = UIMessage(role = MessageRole.ASSISTANT, content = "Finished while switching", createdAt = user.createdAt + 1)
            val repo = mockk<SessionRepository>(relaxed = true)
            coEvery { repo.getSessionById(sessionId) } returns SessionEntity(sessionId, sessionId, 1, 1, isAgentSession = agent)
            coEvery { repo.getAssistantId(sessionId) } returns "default"
            coEvery { repo.readComposerDraft(sessionId) } coAnswers {
                enteredDraftRead.complete(Unit)
                releaseDraftRead.await()
                ChatInputDraft(draft).withRevision().encode()
            }
            val settings = mockk<SettingsRepository>(relaxed = true)
            every { settings.defaultSessionPermissionModeFlow } returns flowOf(SessionPermissionMode.ASK)
            val generationManager = mockk<ChatGenerationManager>(relaxed = true)
            var active = true
            every { generationManager.isStreaming(sessionId) } answers { active }
            val messageController = mockk<ChatMessageController>(relaxed = true)
            coEvery { messageController.loadMessagesPaged(sessionId) } coAnswers {
                MessageHistoryPage(if (active) listOf(user) else listOf(user, reply), null)
            }
            val accessor = ScopedAccessor(ChatUiState(sessionState = ChatSessionState(currentSessionId = "other")), this)
            val stateStore = ChatStateStore()
            val controller = controller(
                this,
                repo,
                accessor = accessor,
                settings = settings,
                generationManager = generationManager,
                messageController = messageController,
                stateStore = stateStore,
            )

            controller.switchSession(sessionId)
            runCurrent()
            assertTrue(enteredDraftRead.isCompleted)
            active = false
            releaseDraftRead.complete(Unit)
            advanceUntilIdle()

            assertEquals(sessionId, effectiveChatSessionId(accessor.snapshot))
            assertFalse(accessor.snapshot.isStreaming)
            assertFalse(accessor.snapshot.isWaitingFirstToken)
            assertEquals(draft, accessor.snapshot.input)
            assertEquals(listOf(user.id, reply.id), stateStore.messages.value.map { it.id })
            coVerify(exactly = 2) { messageController.loadMessagesPaged(sessionId) }
        }
    }

    @Test
    fun `older new session cannot take focus back from a newer one`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val firstId = CompletableDeferred<String>()
        coEvery { repo.findReusableEmptySession(any()) } returns null
        coEvery { repo.createSession(assistantId = "first") } coAnswers { firstId.await() }
        coEvery { repo.createSession(assistantId = "second") } returns "session-2"
        val sessionManager = mockk<ConversationSessionManager>(relaxed = true)
        val settings = mockk<SettingsRepository>(relaxed = true)
        every { settings.defaultSessionPermissionModeFlow } returns flowOf(SessionPermissionMode.ASK)
        val accessor = ScopedAccessor(ChatUiState(sessionState = ChatSessionState(currentSessionId = "original")), this)
        val controller = controller(this, repo, accessor = accessor, sessionManager = sessionManager, settings = settings)
        val ready = mutableListOf<String>()

        controller.createNewSession(onReady = { ready += "first" }, assistantIdOverride = "first")
        runCurrent()
        verify(exactly = 0) { sessionManager.release("original") }

        controller.createNewSession(onReady = { ready += "second" }, assistantIdOverride = "second")
        runCurrent()
        firstId.complete("session-1")
        advanceUntilIdle()

        assertEquals("session-2", accessor.snapshot.currentSessionId)
        assertEquals(listOf("second"), ready)
        verify(exactly = 1) { sessionManager.release("original") }
        verify(exactly = 0) { sessionManager.acquire("session-1") }
        verify(exactly = 1) { sessionManager.acquire("session-2") }
    }

    @Test
    fun `new chat with confirmed screenshot only puts that image in its composer`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        coEvery { repo.createSession(assistantId = "default") } returns "new-draft"
        val settings = mockk<SettingsRepository>(relaxed = true)
        every { settings.defaultAssistantIdFlow } returns flowOf("default")
        every { settings.defaultSessionPermissionModeFlow } returns flowOf(SessionPermissionMode.ASK)
        val accessor = ScopedAccessor(
            ChatUiState(inputState = ChatInputState(input = "旧草稿", pendingImages = listOf("old"))),
            this,
        )
        val controller = controller(this, repo, accessor = accessor, settings = settings)

        controller.createNewSession(initialDraft = ChatInputDraft("屏幕资料"), initialImages = listOf("screenshot"))
        advanceUntilIdle()

        assertEquals("new-draft", accessor.snapshot.currentSessionId)
        assertEquals("屏幕资料", accessor.snapshot.input)
        assertEquals(listOf("screenshot"), accessor.snapshot.pendingImages)
        coVerify(exactly = 1) { repo.saveComposerDraft("new-draft", listOf("screenshot"), any()) }
    }

    @Test
    fun `desktop shortcut uses an enabled assistant and leaves the agent composer`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val enabled = AssistantEntity("preferred", "Preferred")
        val disabled = AssistantEntity("disabled", "Disabled", enabled = false)
        val assistants = mockk<AssistantRepository> {
            coEvery { getById("disabled") } returns disabled
            coEvery { getById("preferred") } returns enabled
        }
        val settings = mockk<SettingsRepository>(relaxed = true)
        every { settings.defaultAssistantIdFlow } returns flowOf(enabled.id)
        every { settings.defaultSessionPermissionModeFlow } returns flowOf(SessionPermissionMode.ASK)
        coEvery { repo.findReusableEmptySession(enabled.id) } returns "empty-task"
        val accessor = ScopedAccessor(
            ChatUiState(
                inputState = ChatInputState(input = "Old draft", pendingImages = listOf("old")),
                agentState = ChatAgentState(isAgentMode = true, agentSessionId = "old-agent"),
                isSwitchingSession = true,
            ),
            this,
        )
        var readySession: String? = null
        controller(this, repo, accessor = accessor, settings = settings, assistants = assistants).createNewSession(
            assistantIdOverride = disabled.id,
            onReady = { readySession = accessor.snapshot.currentSessionId },
        )
        advanceUntilIdle()

        assertEquals("empty-task", readySession)
        assertEquals(enabled.id, accessor.snapshot.currentAssistant?.id)
        assertFalse(accessor.snapshot.isAgentMode)
        assertFalse(accessor.snapshot.isSwitchingSession)
        assertTrue(accessor.snapshot.pendingImages.isEmpty())
        assertEquals("", accessor.snapshot.input)
        coVerify(exactly = 0) { repo.findReusableEmptySession(disabled.id) }
    }

    @Test
    fun `missing shortcut assistant does not create a session when all assistants are unavailable`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val assistants = mockk<AssistantRepository> {
            coEvery { getById(any()) } returns null
            coEvery { getAll() } returns emptyList()
        }
        val settings = mockk<SettingsRepository> {
            every { defaultAssistantIdFlow } returns flowOf("default")
        }
        val original = ChatUiState(sessionState = ChatSessionState(currentSessionId = "existing"))
        val accessor = ScopedAccessor(original, this)
        var ready = false
        controller(this, repo, accessor = accessor, settings = settings, assistants = assistants).createNewSession(
            assistantIdOverride = "deleted",
            onReady = { ready = true },
        )
        advanceUntilIdle()

        assertFalse(ready)
        assertEquals("existing", accessor.snapshot.currentSessionId)
        coVerify(exactly = 0) { repo.findReusableEmptySession(any()) }
    }

    @Test
    fun `returning to task mode withdraws a pending agent entry`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val accessor = ScopedAccessor(ChatUiState(), this)
        val controller = controller(this, repo, accessor = accessor)
        controller.setAgentMode(true)
        assertTrue(accessor.snapshot.isSwitchingSession)

        controller.setAgentMode(false)
        advanceUntilIdle()

        assertFalse(accessor.snapshot.isSwitchingSession)
        assertFalse(accessor.snapshot.isAgentMode)
        coVerify(exactly = 0) { repo.getRecentAgentByAssistant(any(), any()) }
    }

    @Test
    fun `a failed draft write leaves the original conversation open`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val original = ChatUiState(
            inputState = ChatInputState(input = "Keep this draft", pendingImages = listOf("original photo")),
            sessionState = ChatSessionState(currentSessionId = "task"),
        )
        val accessor = ScopedAccessor(original, this)
        val saving = CompletableDeferred<Boolean>()
        val controller = controller(this, repo, accessor = accessor, flushComposerDraft = { source ->
            assertEquals(original, source)
            saving
        })

        controller.setAgentMode(true, requestedSessionId = "agent")
        runCurrent()
        assertTrue(accessor.snapshot.isSwitchingSession)
        coVerify(exactly = 0) { repo.getSessionById("agent") }
        saving.complete(false)
        advanceUntilIdle()

        assertEquals(original, accessor.snapshot)
        coVerify(exactly = 0) { repo.getSessionById("agent") }
    }

    @Test
    fun `Agent assistant selection reports failure when the previous room draft cannot be saved`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val source = ChatUiState(
            agentState = ChatAgentState(isAgentMode = true, agentSessionId = "original-agent"),
            inputState = ChatInputState(input = "Old draft"),
        )
        val accessor = ScopedAccessor(source, this)
        val controller = controller(this, repo, accessor = accessor, flushComposerDraft = { CompletableDeferred(false) })

        assertEquals(null, controller.switchToAgentAssistant("other-assistant"))
        assertEquals(source, accessor.snapshot)
        coVerify(exactly = 0) { repo.createAgentSession(any()) }
    }

    @Test
    fun `disabling the chosen Agent assistant while loading keeps the original room`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val target = SessionEntity("new-room", "Next room", 1, 1, assistantId = "new-assistant", isAgentSession = true)
        coEvery { repo.getRecentAgentByAssistant("new-assistant", 1) } returns listOf(target)
        coEvery { repo.getAssistantId(target.id) } returns "new-assistant"
        coEvery { repo.getSearchConversation(target.id) } returns target
        val assistant = AssistantEntity("new-assistant", "New assistant")
        val assistants = mockk<AssistantRepository>()
        coEvery { assistants.getById(assistant.id) } returnsMany listOf(assistant, assistant, assistant.copy(enabled = false))
        val settings = mockk<SettingsRepository>(relaxed = true)
        every { settings.proactiveMessageConfigFlow } returns flowOf(ProactiveMessageConfig())
        every { settings.defaultSessionPermissionModeFlow } returns flowOf(SessionPermissionMode.ASK)
        val messages = mockk<ChatMessageController>(relaxed = true)
        coEvery { messages.loadMessagesPaged(target.id) } returns MessageHistoryPage(emptyList(), null)
        val source = ChatUiState(agentState = ChatAgentState(isAgentMode = true, agentSessionId = "old-room"))
        val accessor = ScopedAccessor(source, this)
        val controller =
            controller(this, repo, accessor = accessor, assistants = assistants, settings = settings, messageController = messages)

        assertEquals(null, controller.switchToAgentAssistant(assistant.id))
        assertEquals(source, accessor.snapshot)
        coVerify(exactly = 3) { assistants.getById(assistant.id) }
    }

    @Test
    fun `an inbox task opens its exact Agent session and does not enter an archived source`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val target = SessionEntity("task-room", "Task room", 1L, 1L, assistantId = "task-assistant", isAgentSession = true)
        coEvery { repo.getSearchConversation(target.id) } returns target
        coEvery { repo.getSearchConversation("archived-room") } returns target.copy(id = "archived-room", archived = true)
        coEvery { repo.getAssistantId(target.id) } returns target.assistantId
        val settings = mockk<SettingsRepository>(relaxed = true)
        every { settings.defaultSessionPermissionModeFlow } returns flowOf(SessionPermissionMode.ASK)
        val messages = mockk<ChatMessageController>(relaxed = true)
        coEvery { messages.loadMessagesPaged(target.id) } returns MessageHistoryPage(emptyList(), null)
        val source = ChatUiState(sessionState = ChatSessionState(currentSessionId = "ordinary-chat"))
        val accessor = ScopedAccessor(source, this)
        val controller = controller(this, repo, accessor = accessor, settings = settings, messageController = messages)

        assertEquals(null, controller.switchToAgentTaskSource("archived-room"))
        assertEquals(source, accessor.snapshot)
        assertTrue(controller.switchToAgentTaskSource(target.id) != null)
        assertTrue(accessor.snapshot.isAgentMode)
        assertEquals(target.id, accessor.snapshot.agentSessionId)
        assertEquals(target.assistantId, accessor.snapshot.currentAssistant?.id)
        coVerify(exactly = 0) { repo.createAgentSession(any()) }
    }

    @Test
    fun `folder conversation moved during loading cannot replace the open conversation`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val target = SessionEntity("target", "Target", 1L, 1L, folderId = "folder")
        coEvery { repo.getFolderConversation("target", "folder") } returnsMany listOf(target, null)
        coEvery { repo.getAssistantId("target") } returns "default"
        val settings = mockk<SettingsRepository>(relaxed = true)
        every { settings.defaultSessionPermissionModeFlow } returns flowOf(SessionPermissionMode.ASK)
        val page = mockk<ChatMessageController>(relaxed = true)
        coEvery { page.loadMessagesPaged("target") } returns MessageHistoryPage(emptyList(), null)
        val original = ChatUiState(sessionState = ChatSessionState(currentSessionId = "original"))
        val accessor = ScopedAccessor(original, this)
        val controller = controller(this, repo, settings = settings, accessor = accessor, messageController = page)

        assertEquals(null, controller.switchToFolderSession("target", "folder"))
        assertEquals(original, accessor.snapshot)
        coVerify(exactly = 2) { repo.getFolderConversation("target", "folder") }
    }

    @Test
    fun `a failed draft save from the drawer leaves agent focus and suppresses navigation`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val original = ChatUiState(
            inputState = ChatInputState(input = "Keep the agent draft"),
            sessionState = ChatSessionState(currentSessionId = "old-task"),
            agentState = ChatAgentState(isAgentMode = true, agentSessionId = "agent"),
        )
        val accessor = ScopedAccessor(original, this)
        val modeRequests = mutableListOf<Boolean>()
        val controller = controller(
            this,
            repo,
            accessor = accessor,
            flushComposerDraft = { CompletableDeferred(false) },
            onModeSwitchFailed = { modeRequests.add(it) },
        )

        assertEquals(null, controller.switchToTaskSession("new-task"))
        assertEquals(original, accessor.snapshot)
        assertTrue(modeRequests.isEmpty())
        coVerify(exactly = 0) { repo.getTaskConversation(any()) }
    }

    @Test
    fun briefingRejectsStoredAndLateDraftsAndActiveGenerationBeforeReplacingTheSource() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val target = SessionEntity("target", "Target", 1L, 1L)
        coEvery { repo.getAssistantId("target") } returns "default"
        val settings = mockk<SettingsRepository>(relaxed = true)
        every { settings.defaultSessionPermissionModeFlow } returns flowOf(SessionPermissionMode.ASK)
        val page = mockk<ChatMessageController>(relaxed = true)
        coEvery { page.loadMessagesPaged("target") } returns MessageHistoryPage(emptyList(), null)
        val original = ChatUiState(sessionState = ChatSessionState(currentSessionId = "original"))
        val accessor = ScopedAccessor(original, this)
        val manager = mockk<ChatGenerationManager>(relaxed = true)
        val controller = controller(
            this, repo, settings = settings, accessor = accessor, messageController = page, generationManager = manager,
        )
        coEvery { repo.getSearchConversation("target") } returns target.copy(inputDraft = "saved")
        assertEquals(null, controller.switchToBriefingSession("target") { true })
        assertEquals(original, accessor.snapshot)
        coEvery { repo.getSearchConversation("target") } returns target
        every { manager.isStreaming("target") } returns true
        assertEquals(null, controller.switchToBriefingSession("target") { true })
        assertEquals(original, accessor.snapshot)
        every { manager.isStreaming("target") } returns false
        coEvery { repo.readComposerDraft("target") } returns ChatInputDraft("late").withRevision().encode()
        assertEquals(null, controller.switchToBriefingSession("target") { true })
        assertEquals(original, accessor.snapshot)
        coEvery { repo.readComposerDraft("target") } returns ""
        var checks = 0
        assertEquals(null, controller.switchToBriefingSession("target") { ++checks == 1 })
        assertEquals(2, checks)
        assertEquals(original, accessor.snapshot)
        coVerify(exactly = 0) { repo.saveInputDraft(any(), any()) }
    }

    @Test
    fun `a message removed during search navigation cannot take over the previous conversation`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val hit = SessionEntity("hit", "Search result", 1L, 1L, archived = true)
        coEvery { repo.getSearchConversation("hit", "message") } returnsMany listOf(hit, null)
        coEvery { repo.getAssistantId("hit") } returns "default"
        val settings = mockk<SettingsRepository>(relaxed = true)
        every { settings.defaultSessionPermissionModeFlow } returns flowOf(SessionPermissionMode.ASK)
        val page = mockk<ChatMessageController>(relaxed = true)
        coEvery { page.loadMessagesPaged("hit") } returns MessageHistoryPage(emptyList(), null)
        val original = ChatUiState(sessionState = ChatSessionState(currentSessionId = "previous"))
        val accessor = ScopedAccessor(original, this)
        val controller = controller(this, repo, settings = settings, accessor = accessor, messageController = page)

        assertEquals(null, controller.switchToSearchSession("hit", "message"))
        assertEquals(original, accessor.snapshot)
        coVerify(exactly = 2) { repo.getSearchConversation("hit", "message") }
    }

    @Test
    fun `renameSession delegates to repository`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        controller(this, repo).renameSession("s1", "new title")
        advanceUntilIdle()
        coVerify { repo.renameSession("s1", "new title") }
    }

    @Test
    fun `setSessionIgnoreMemory with no session is a no-op`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        controller(this, repo).setSessionIgnoreMemory(true)
        advanceUntilIdle()
        coVerify(exactly = 0) { repo.setSessionIgnoreMemory(any(), any()) }
    }

    @Test
    fun `memory switch updates the displayed archived session after saving`() = runTest {
        val archived = SessionEntity("archived", "Archived chat", 1, 1, archived = true)
        val other = SessionEntity("other", "Other chat", 1, 1)
        val repo = mockk<SessionRepository>()
        coEvery { repo.setSessionIgnoreMemory(archived.id, true) } returns true
        val accessor = ScopedAccessor(
            ChatUiState(
                sessionState = ChatSessionState(
                    currentSessionId = archived.id,
                    sessions = listOf(other),
                    archivedSessions = listOf(archived),
                ),
            ),
            this,
        )

        controller(this, repo, accessor = accessor).setSessionIgnoreMemory(true, expectedSessionId = archived.id)
        advanceUntilIdle()

        coVerify(exactly = 1) { repo.setSessionIgnoreMemory(archived.id, true) }
        assertEquals(listOf(archived.copy(ignoreMemory = true)), accessor.snapshot.archivedSessions)
        assertEquals(listOf(other), accessor.snapshot.sessions)
    }

    @Test
    fun `memory switch keeps the stored state after a failed save and rejects an old session id`() = runTest {
        val active = SessionEntity("active", "Active chat", 1, 1)
        val repo = mockk<SessionRepository>()
        coEvery { repo.setSessionIgnoreMemory(active.id, true) } returns false
        val accessor = ScopedAccessor(
            ChatUiState(sessionState = ChatSessionState(currentSessionId = active.id, sessions = listOf(active))),
            this,
        )
        val controller = controller(this, repo, accessor = accessor)

        controller.setSessionIgnoreMemory(true, expectedSessionId = "previous")
        advanceUntilIdle()
        coVerify(exactly = 0) { repo.setSessionIgnoreMemory(any(), any()) }

        controller.setSessionIgnoreMemory(true, expectedSessionId = active.id)
        advanceUntilIdle()
        coVerify(exactly = 1) { repo.setSessionIgnoreMemory(active.id, true) }
        assertEquals(listOf(active), accessor.snapshot.sessions)
    }

    @Test
    fun `forkSessionFromMessage delegates to repository`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        coEvery { repo.forkSession("s1", any()) } returns "new1"
        // 让 switchSession 走"会话不存在"早退路径,避免触碰 settings 的 Flow 空流
        coEvery { repo.getSessionById("new1") } returns null
        controller(this, repo, ChatUiState(sessionState = ChatSessionState(currentSessionId = "s1")))
            .forkSessionFromMessage(Uuid.random())
        advanceUntilIdle()
        coVerify { repo.forkSession("s1", any()) }
    }

    @Test
    fun `forkSessionFromMessage in agent mode uses agent session`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        coEvery { repo.forkSession("agent-1", any()) } returns null
        val state = ChatUiState(
            sessionState = ChatSessionState(currentSessionId = "task-1"),
            agentState = ChatAgentState(isAgentMode = true, agentSessionId = "agent-1"),
        )

        controller(this, repo, state = state).forkSessionFromMessage(Uuid.random())
        advanceUntilIdle()

        coVerify { repo.forkSession("agent-1", any()) }
        coVerify(exactly = 0) { repo.forkSession("task-1", any()) }
    }

    // ── P0-5: 删除/归档会话必须停止在途生成 + 写抑制 ──

    @Test
    fun `deleteSession stops generation and suppresses writes`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val bridge = FakeBridge()
        controller(this, repo, bridge = bridge).deleteSession("s1")
        advanceUntilIdle()
        coVerify { repo.softDeleteSession("s1") }
        assertEquals(listOf("s1"), bridge.stoppedSessions)
        assertEquals(listOf("s1"), bridge.suppressedSessions)
    }

    /**
     * 删会话要**连对话树选择快照一起清掉**。
     *
     * 以前 `ConversationTreeSnapshotStore.delete()` 全仓零调用：每删一条会话就在
     * `filesDir/conversation_tree_snapshots/` 留一个孤儿文件，而重建同名会话时 `load`
     * 会把上一个会话的分支选中状态读回来 —— 用户看到"新会话自带一堆选中"且无从解释。
     * 这里用真 store（Robolectric 给的是真 filesDir），断言文件确实消失。
     */
    @Test
    fun `deleteSession also removes the conversation tree snapshot`() = runTest {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dir = java.io.File(context.filesDir, "conversation_tree_snapshots").apply { mkdirs() }
        val snapshotFile = java.io.File(dir, "s1.json").apply { writeText("{}") }
        assertTrue("前置条件：快照文件应当先存在", snapshotFile.exists())

        val repo = mockk<SessionRepository>(relaxed = true)
        controller(
            this,
            repo,
            treeSnapshotStore = io.zer0.muse.data.chat.ConversationTreeSnapshotStore(context),
        ).deleteSession("s1")
        advanceUntilIdle()

        coVerify { repo.softDeleteSession("s1") }
        // store 里是 `withContext(Dispatchers.IO)`，跑在真实 IO 线程上；
        // runTest 的 advanceUntilIdle 只推进虚拟时钟，不等真线程 —— 所以要显式等一会儿，
        // 否则这条断言会跑在删除完成之前（第一次就这么红的）。
        val deadline = System.currentTimeMillis() + 3_000
        while (snapshotFile.exists() && System.currentTimeMillis() < deadline) {
            kotlinx.coroutines.delay(20)
        }
        assertFalse("删会话后快照文件必须跟着没（否则同名会话会读回旧选择）", snapshotFile.exists())
    }

    @Test
    fun `archive stops generation and suppresses writes`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val bridge = FakeBridge()
        controller(this, repo, bridge = bridge).setSessionArchived("s1", archived = true)
        advanceUntilIdle()
        coVerify { repo.setArchived("s1", true) }
        assertEquals(listOf("s1"), bridge.stoppedSessions)
        assertEquals(listOf("s1"), bridge.suppressedSessions)
    }

    @Test
    fun `batch archive reports only confirmed writes and waits for the repository`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val write = CompletableDeferred<Unit>()
        coEvery { repo.setArchived("first", true) } coAnswers { write.await() }
        coEvery { repo.setArchived("second", true) } throws IllegalStateException("write failed")
        coEvery { repo.getSessionById("first") } returns SessionEntity("first", "First", 0, 0, archived = true)
        coEvery { repo.getSessionById("second") } returns SessionEntity("second", "Second", 0, 0)
        val outcomes = mutableListOf<Set<String>>()

        controller(this, repo).editTaskSessions(ChatListEditOperation.Archive, linkedSetOf("first", "second")) {
            outcomes += it
        }
        runCurrent()
        assertTrue(outcomes.isEmpty())

        write.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(setOf("first")), outcomes)
        coVerify(exactly = 1) { repo.setArchived("second", true) }
    }

    @Test
    fun `archiving the last task keeps the draft on failure and only clears the editor once saved`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        var archived = false
        coEvery { repo.setArchived("last", true) } coAnswers { archived = true }
        coEvery { repo.getSessionById("last") } answers { SessionEntity("last", "Last chat", 0, 0, archived = archived) }
        every { repo.observeSessions() } returns flowOf(emptyList())
        val source = ChatUiState(
            sessionState = ChatSessionState(currentSessionId = "last"),
            inputState = ChatInputState(input = "Unsent note", pendingImages = listOf("photo")),
        )
        val accessor = ScopedAccessor(source, this)
        var draftSaved = false
        val controller = controller(this, repo, accessor = accessor, flushComposerDraft = { CompletableDeferred(draftSaved) })

        assertTrue(controller.applyTaskSessionEdit(ChatListEditOperation.Archive, setOf("last")).isEmpty())
        assertEquals(source, accessor.snapshot)
        coVerify(exactly = 0) { repo.setArchived("last", true) }

        draftSaved = true
        assertEquals(setOf("last"), controller.applyTaskSessionEdit(ChatListEditOperation.Archive, setOf("last")))
        assertEquals(null, accessor.snapshot.currentSessionId)
        assertEquals("", accessor.snapshot.input)
        assertTrue(accessor.snapshot.pendingImages.isEmpty())
    }

    @Test
    fun `deleting the last task clears its composer from the empty canvas`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        coEvery { repo.getSessionById("last") } returns SessionEntity("last", "Last chat", 0, 0, deletedAt = 1)
        every { repo.observeSessions() } returns flowOf(emptyList())
        val accessor = ScopedAccessor(
            ChatUiState(
                sessionState = ChatSessionState(currentSessionId = "last"),
                inputState = ChatInputState(input = "Private draft", pendingImages = listOf("photo")),
                selectionMode = true,
                selectedMessageIds = setOf("old-message"),
            ),
            this,
        )
        val controller = controller(this, repo, accessor = accessor)

        assertEquals(setOf("last"), controller.applyTaskSessionEdit(ChatListEditOperation.Delete, setOf("last")))
        assertEquals(null, accessor.snapshot.currentSessionId)
        assertEquals("", accessor.snapshot.input)
        assertTrue(accessor.snapshot.pendingImages.isEmpty())
        assertFalse(accessor.snapshot.selectionMode)
        assertTrue(accessor.snapshot.selectedMessageIds.isEmpty())
    }

    @Test
    fun `deleting the active task while viewing an agent preserves the agent room`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val fallback = SessionEntity("remaining", "Remaining", 0, 0)
        coEvery { repo.softDeleteSession("removed") } throws IllegalStateException("cleanup failed after committing")
        coEvery { repo.getSessionById("removed") } returns SessionEntity("removed", "Removed", 0, 0, deletedAt = 1)
        every { repo.observeSessions() } returns flowOf(listOf(fallback))
        val accessor = ScopedAccessor(
            ChatUiState(
                sessionState = ChatSessionState(currentSessionId = "removed"),
                agentState = ChatAgentState(isAgentMode = true, agentSessionId = "agent"),
            ),
            this,
        )
        val outcomes = mutableListOf<Set<String>>()

        controller(this, repo, accessor = accessor).editTaskSessions(ChatListEditOperation.Delete, setOf("removed")) {
            outcomes += it
        }
        advanceUntilIdle()

        assertEquals(listOf(setOf("removed")), outcomes)
        assertEquals("remaining", accessor.snapshot.currentSessionId)
        assertTrue(accessor.snapshot.isAgentMode)
        assertEquals("agent", accessor.snapshot.agentSessionId)
        coVerify(exactly = 0) { repo.getSessionById("remaining") }
    }

    @Test
    fun `unarchive does not suppress writes`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val bridge = FakeBridge()
        controller(this, repo, bridge = bridge).setSessionArchived("s1", archived = false)
        advanceUntilIdle()
        coVerify { repo.setArchived("s1", false) }
        assertTrue("取消归档不应触发写抑制", bridge.suppressedSessions.isEmpty())
        assertTrue("取消归档不应停止生成", bridge.stoppedSessions.isEmpty())
    }

    @Test
    fun `unarchive reports failure while the archived row remains unchanged`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        coEvery { repo.setArchived("kept", false) } throws IllegalStateException("archive write failed")
        coEvery { repo.getSessionById("kept") } returns SessionEntity("kept", "Kept", 0, 0, archived = true)
        val outcomes = mutableListOf<Boolean>()

        controller(this, repo).setSessionArchived("kept", archived = false) { outcomes += it }
        advanceUntilIdle()

        assertEquals(listOf(false), outcomes)
    }

    @Test
    fun forwardedTextUsesAnEnabledAssistantOrDoesNotSend() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val account = mockk<SettingsRepository>(relaxed = true)
        every { account.defaultAssistantIdFlow } returns flowOf("paused")
        every { account.defaultSessionPermissionModeFlow } returns flowOf(SessionPermissionMode.ASK)
        val enabled = AssistantEntity("other", "other")
        val paused = AssistantEntity("paused", "paused", enabled = false)
        val assistants = mockk<AssistantRepository>()
        coEvery { assistants.getById("default") } returns null
        coEvery { assistants.getById("paused") } returns paused
        coEvery { assistants.getById("other") } returns enabled
        coEvery { assistants.getAll() } returns listOf(paused)
        val accessor = ScopedAccessor(ChatUiState(), this)
        val sent = mutableListOf<String?>()
        val controller = controller(
            this,
            repo,
            accessor = accessor,
            settings = account,
            assistants = assistants,
            onSend = { sent += accessor.snapshot.currentAssistant?.id },
        )
        controller.sendToNewChat("note").join()
        assertTrue(sent.isEmpty())
        assertFalse(accessor.snapshot.isSwitchingSession)
        coVerify(exactly = 0) { repo.createSession(assistantId = any()) }
        coEvery { assistants.getAll() } returns listOf(paused, enabled)
        coEvery { repo.createSession(assistantId = "other") } returns "new"
        controller.sendToNewChat("note").join()
        assertEquals(listOf("other"), sent)
        coVerify(exactly = 0) { repo.createSession(assistantId = "paused") }
    }
}
