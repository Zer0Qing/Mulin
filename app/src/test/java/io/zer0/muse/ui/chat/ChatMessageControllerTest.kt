package io.zer0.muse.ui.chat

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.data.chat.ConversationTreeSnapshotStore
import io.zer0.muse.data.session.MessageHistoryCursor
import io.zer0.muse.data.session.MessageHistoryPage
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.tools.SkillExecutor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatMessageControllerTest {

    private class ScopedAccessor(
        initial: ChatUiState,
        override val coroutineScope: CoroutineScope,
        initialMessages: List<UIMessage> = emptyList(),
    ) : ChatStateAccessor {
        private val state = MutableStateFlow(initial)
        private val messages = MutableStateFlow(initialMessages)
        override val snapshot: ChatUiState get() = state.value
        override fun update(transform: (ChatUiState) -> ChatUiState) = state.update(transform)
        override val messagesSnapshot: List<UIMessage> get() = messages.value
        override fun updateMessages(transform: (List<UIMessage>) -> List<UIMessage>) = messages.update(transform)
    }

    private fun controller(
        scope: CoroutineScope,
        repo: SessionRepository,
        messages: List<UIMessage> = emptyList(),
        state: ChatUiState = ChatUiState(),
        treeSnapshotStore: ConversationTreeSnapshotStore? = null,
    ) = ChatMessageController(
        accessor = ScopedAccessor(state, scope, messages),
        sessionRepository = repo,
        skillExecutor = mockk<SkillExecutor>(relaxed = true),
        treeState = MutableStateFlow(ConversationTree()),
        treeSnapshotStore = treeSnapshotStore,
    )

    @Test
    fun `loadMessagesPaged returns empty when no messages`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        coEvery { repo.readChatHistoryPage("s1", null, 50) } returns MessageHistoryPage(emptyList(), null)
        val (messages, older) = controller(this, repo).loadMessagesPaged("s1")
        assertTrue(messages.isEmpty())
        assertEquals(null, older)
    }

    @Test
    fun `loadMessagesPaged keeps the repository cursor even when hydration adds rows`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val cursor = MessageHistoryCursor(52, 10, "raw window boundary")
        val page = List(51) { UIMessage(role = MessageRole.USER, content = "m$it") }
        coEvery { repo.readChatHistoryPage("s1", null, 50) } returns MessageHistoryPage(page, cursor)
        val (messages, older) = controller(this, repo).loadMessagesPaged("s1")
        assertEquals(51, messages.size)
        assertEquals(cursor, older)
    }

    @Test
    fun `restoreAgentPlansForSession returns empty when no tool messages`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        coEvery { repo.getToolCallMessages("s1") } returns emptyList()
        val plans = controller(this, repo).restoreAgentPlansForSession("s1", emptyList())
        assertTrue(plans.isEmpty())
    }

    @Test
    fun `loadMoreHistory with no messages is a no-op`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        controller(this, repo).loadMoreHistory()
        advanceUntilIdle()
        coVerify(exactly = 0) { repo.readChatHistoryPage(any(), any(), any()) }
    }

    @Test
    fun `stepping from a message in an empty tree is a no-op`() = runTest {
        val c = controller(this, mockk<SessionRepository>(relaxed = true))
        c.stepMessageVersion("s1", kotlin.uuid.Uuid.random(), 1)
        assertTrue(c.treeState.value.userNodes.isEmpty())
    }

    @Test
    fun `a late history page cannot change another conversation or its loading state`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val page = CompletableDeferred<MessageHistoryPage>()
        val old = UIMessage(role = MessageRole.USER, content = "first conversation", seq = 51)
        val new = UIMessage(role = MessageRole.USER, content = "second conversation", seq = 52)
        val accessor = ScopedAccessor(ChatUiState().copy(currentSessionId = "s1", hasMoreHistory = true), this, listOf(old))
        val cursor = MessageHistoryCursor(51, old.createdAt, old.id.toString())
        coEvery { repo.readChatHistoryPage("s1", cursor, 50) } coAnswers { page.await() }
        val c = ChatMessageController(accessor, repo, mockk(relaxed = true), MutableStateFlow(ConversationTree()), null)
        c.adoptHistoryPage("s1", MessageHistoryPage(listOf(old), cursor))
        c.loadMoreHistory()
        advanceUntilIdle()
        assertTrue(accessor.snapshot.isLoadingMore)

        accessor.update { it.copy(currentSessionId = "s2", isLoadingMore = true) }
        accessor.updateMessages { listOf(new) }
        page.complete(MessageHistoryPage(listOf(UIMessage(role = MessageRole.USER, content = "old page", seq = 1)), null))
        advanceUntilIdle()

        assertEquals(listOf(new), accessor.messagesSnapshot)
        assertTrue(accessor.snapshot.isLoadingMore)
        coVerify(exactly = 0) { repo.getToolCallMessages(any()) }
    }

    @Test
    fun `invalidating the read in the same conversation still clears its loading indicator`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val page = CompletableDeferred<MessageHistoryPage>()
        val latest = UIMessage(role = MessageRole.USER, content = "latest", seq = 51)
        val accessor = ScopedAccessor(ChatUiState().copy(currentSessionId = "s1", hasMoreHistory = true), this, listOf(latest))
        val cursor = MessageHistoryCursor(51, latest.createdAt, latest.id.toString())
        coEvery { repo.readChatHistoryPage("s1", cursor, 50) } coAnswers { page.await() }
        val c = ChatMessageController(accessor, repo, mockk(relaxed = true), MutableStateFlow(ConversationTree()), null)
        c.adoptHistoryPage("s1", MessageHistoryPage(listOf(latest), cursor))
        var valid = true
        c.loadMoreHistory(isCurrentSession = { valid })
        advanceUntilIdle()
        valid = false
        page.complete(MessageHistoryPage(listOf(UIMessage(role = MessageRole.USER, content = "obsolete", seq = 1)), null))
        advanceUntilIdle()

        assertEquals(listOf(latest), accessor.messagesSnapshot)
        assertFalse(accessor.snapshot.isLoadingMore)
        assertTrue(accessor.snapshot.hasMoreHistory)
    }

    @Test
    fun `a failed automatic page leaves the history button ready for a manual retry`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val latest = UIMessage(role = MessageRole.USER, content = "latest", seq = 51)
        val old = UIMessage(role = MessageRole.USER, content = "previous", seq = 50)
        val accessor = ScopedAccessor(ChatUiState().copy(currentSessionId = "s1", hasMoreHistory = true), this, listOf(latest))
        val cursor = MessageHistoryCursor(51, latest.createdAt, latest.id.toString())
        coEvery { repo.readChatHistoryPage("s1", cursor, 50) } throws IllegalStateException("read failed") andThen
            MessageHistoryPage(listOf(old), null)
        coEvery { repo.getToolCallMessages("s1") } returns emptyList()
        val tree = MutableStateFlow(ConversationTree())
        val c = ChatMessageController(accessor, repo, mockk(relaxed = true), tree, null)
        c.adoptHistoryPage("s1", MessageHistoryPage(listOf(latest), cursor))
        var failures = 0

        c.loadMoreHistory(automatic = true, onFailure = { failures++ })
        advanceUntilIdle()
        c.loadMoreHistory(automatic = true, onFailure = { failures++ })
        advanceUntilIdle()
        assertEquals(1, failures)
        assertFalse(accessor.snapshot.isLoadingMore)
        assertTrue(accessor.snapshot.hasMoreHistory)
        coVerify(exactly = 1) { repo.readChatHistoryPage("s1", cursor, 50) }

        c.loadMoreHistory()
        advanceUntilIdle()
        assertEquals(listOf(old.id, latest.id), accessor.messagesSnapshot.map { it.id })
        assertEquals(1, accessor.snapshot.lastHistoryLoadCount)
        assertFalse(accessor.snapshot.hasMoreHistory)
    }

    @Test
    fun reflectionCollapseUsesTheVisibleStreamingDefaultThenHonorsUserChoice() = runTest {
        val accessor = ScopedAccessor(ChatUiState().copy(isStreaming = true), this)
        val controller = ChatMessageController(
            accessor,
            mockk(relaxed = true),
            mockk(relaxed = true),
            MutableStateFlow(ConversationTree()),
            null,
        )
        controller.toggleMessageReflectionExpanded("reply", defaultExpanded = true)
        assertEquals(false, accessor.snapshot.messageExpandedStates["reply"]?.isReflectionExpanded)
        controller.toggleMessageReflectionExpanded("reply", defaultExpanded = true)
        assertEquals(true, accessor.snapshot.messageExpandedStates["reply"]?.isReflectionExpanded)
    }

    @Test
    fun `version arrows act only on the currently visible message in their conversation`() = runTest {
        val user = UIMessage(role = MessageRole.USER, content = "question")
        val first =
            UIMessage(role = MessageRole.ASSISTANT, content = "first", variantGroupId = "replies", parentGroupId = user.id.toString())
        val second = first.copy(id = kotlin.uuid.Uuid.random(), content = "second", variantIndex = 1)
        val tree = MutableStateFlow(ConversationTree.build(listOf(user, first, second)))
        val accessor = ScopedAccessor(ChatUiState().copy(currentSessionId = "s1"), this, tree.value.displayMessages)
        val c = ChatMessageController(accessor, mockk(relaxed = true), mockk(relaxed = true), tree, null)

        c.stepMessageVersion("old-session", second.id, -1)
        assertEquals(second.id, accessor.messagesSnapshot.last().id)
        accessor.update { it.copy(isStreaming = true) }
        c.stepMessageVersion("s1", second.id, -1)
        assertEquals(second.id, accessor.messagesSnapshot.last().id)
        accessor.update { it.copy(isStreaming = false) }
        c.stepMessageVersion("s1", second.id, -1)
        assertEquals(first.id, accessor.messagesSnapshot.last().id)
        c.stepMessageVersion("s1", second.id, 1)
        assertEquals(first.id, accessor.messagesSnapshot.last().id)
    }

    @Test
    fun `rebuildConversationTree saves agent snapshot under agent session`() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val snapshots = mockk<ConversationTreeSnapshotStore>(relaxed = true)
        val state =
            ChatUiState(
                sessionState = ChatSessionState(currentSessionId = "task-1"),
                agentState = ChatAgentState(isAgentMode = true, agentSessionId = "agent-1"),
            )
        val message = UIMessage(role = MessageRole.USER, content = "hello")

        controller(this, repo, listOf(message), state, snapshots).rebuildConversationTree()
        advanceUntilIdle()

        coVerify(timeout = 2_000) { snapshots.save("agent-1", any()) }
    }

    @Test
    fun reopeningLongStraightHistoryUsesOnlyThePageUnlessRestoringPosition() = runTest {
        val repo = mockk<SessionRepository>(relaxed = true)
        val rows = List(150) { UIMessage(role = MessageRole.USER, content = "m$it") }
        val ids = rows.map { it.id.toString() }
        val snapshot = ConversationTree.build(rows).copy(snapshotVisibleIds = ids)
        val store = mockk<ConversationTreeSnapshotStore>()
        coEvery { store.loadForWindow("s", 50) } returns null
        coEvery { store.load("s") } returns snapshot
        val page = MessageHistoryPage(rows.takeLast(50), MessageHistoryCursor(100L, 1L, ids[100]))
        coEvery { repo.readChatHistoryPage("s", null, 50) } returns page
        coEvery { repo.readChatHistoryPage("s", null, 50, ids) } returns MessageHistoryPage(rows, null)
        val controller = controller(this, repo)
        assertEquals(page, controller.loadMessagesPaged("s", store.loadForWindow("s", 50)))
        assertEquals(rows, controller.loadMessagesPaged("s", store.load("s")).messages)
        coVerify(exactly = 1) { repo.readChatHistoryPage("s", null, 50, emptyList()) }
    }
}
