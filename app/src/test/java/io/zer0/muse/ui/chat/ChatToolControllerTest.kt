package io.zer0.muse.ui.chat

import io.mockk.mockk
import io.zer0.ai.core.UIMessage
import io.zer0.muse.tools.SessionPermissionStore
import io.zer0.muse.tools.ToolApprovalState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

@OptIn(ExperimentalCoroutinesApi::class)
class ChatToolControllerTest {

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

    private fun controller(
        scope: CoroutineScope,
        state: ChatUiState,
        results: ConcurrentHashMap<String, CompletableDeferred<ToolApprovalState>>,
    ): Pair<ChatToolController, ScopedAccessor> {
        val accessor = ScopedAccessor(state, scope)
        return ChatToolController(accessor, mockk<SessionPermissionStore>(relaxed = true), results, null) to accessor
    }

    @Test
    fun failedPolicyWriteReportsFailureAndDoesNotChangeThisApproval() = runTest {
        val pending = PendingToolApproval("tap", "screen_tap", "{}")
        val accessor = ScopedAccessor(ChatUiState().copy(pendingToolApprovals = listOf(pending)), this)
        val results = ConcurrentHashMap<String, CompletableDeferred<ToolApprovalState>>()
        val approval = CompletableDeferred<ToolApprovalState>()
        results["tap"] = approval
        val store = mockk<io.zer0.muse.tools.ToolConfigStore>()
        val policy = io.zer0.muse.tools.ToolApprovalPolicy.ALWAYS_ALLOW
        io.mockk.coEvery { store.setPolicy("screen_tap", policy) } throws java.io.IOException("disk")
        var failures = 0
        val controller = ChatToolController(accessor, mockk(relaxed = true), results, store) { failures++ }
        controller.persistToolPolicy("tap", policy)
        controller.approveToolCall("tap")
        testScheduler.advanceUntilIdle()
        assertEquals(1, failures)
        assertTrue(approval.getCompleted() is ToolApprovalState.Approved)
    }

    @Test
    fun userAnswerClassificationSeparatesPolicyAndTimeoutFromLocalDevice() = runTest {
        io.zer0.muse.data.agentbot.ApprovalAnswerDevice.clear()
        val pending = PendingToolApproval(
            toolCallId = "c3", toolName = "shell", argumentsPreview = "{}", requestId = "req-3", sessionId = "s3",
        )
        val state = ChatUiState().copy(currentSessionId = "s3", pendingToolApprovals = listOf(pending))
        val results = ConcurrentHashMap<String, CompletableDeferred<ToolApprovalState>>()
        results["req-3"] = CompletableDeferred()
        val accessor = ScopedAccessor(state, this)
        val controller = ChatToolController(
            accessor = accessor,
            sessionPermissionStore = mockk(relaxed = true),
            approvalResults = results,
            toolConfigStore = null,
            settleInCoordinator = true,
        )
        assertTrue(ToolApprovalState.Approved().isUserAnswer())
        assertTrue(ToolApprovalState.Answered("x").isUserAnswer())
        assertTrue(ToolApprovalState.Denied("no").isUserAnswer())
        assertTrue(!ToolApprovalState.Denied("late", io.zer0.muse.tools.DenySource.TIMEOUT).isUserAnswer())
        assertTrue(!ToolApprovalState.Denied("changed", io.zer0.muse.tools.DenySource.POLICY).isUserAnswer())
        assertTrue(!ToolApprovalState.Auto.isUserAnswer())

        controller.denyToolCall("req-3", "no")
        assertEquals(
            io.zer0.muse.data.agentbot.ApprovalAnswerDevice.localLabel(),
            io.zer0.muse.data.agentbot.ApprovalAnswerDevice.labelFor("req-3"),
        )
        io.zer0.muse.data.agentbot.ApprovalAnswerDevice.forget("req-3")
        org.junit.Assert.assertNull(io.zer0.muse.data.agentbot.ApprovalAnswerDevice.labelFor("req-3"))
    }

    @Test
    fun `approveToolCall completes deferred as approved`() = runTest {
        val pending = PendingToolApproval(toolCallId = "c1", toolName = "web_search", argumentsPreview = "{}")
        val state = ChatUiState().copy(pendingToolApprovals = listOf(pending))
        val deferred = CompletableDeferred<ToolApprovalState>()
        val results = ConcurrentHashMap<String, CompletableDeferred<ToolApprovalState>>()
        results["c1"] = deferred
        val (c, accessor) = controller(this, state, results)
        c.approveToolCall("c1")
        assertTrue(accessor.snapshot.pendingToolApprovals.isEmpty())
        val outcome = deferred.getCompleted()
        assertTrue(outcome is ToolApprovalState.Approved)
    }

    @Test
    fun `denyToolCall completes deferred as denied`() = runTest {
        val pending = PendingToolApproval(toolCallId = "c2", toolName = "shell", argumentsPreview = "{}")
        val state = ChatUiState().copy(pendingToolApprovals = listOf(pending))
        val deferred = CompletableDeferred<ToolApprovalState>()
        val results = ConcurrentHashMap<String, CompletableDeferred<ToolApprovalState>>()
        results["c2"] = deferred
        val (c, _) = controller(this, state, results)
        c.denyToolCall("c2", "user rejected")
        val outcome = deferred.getCompleted()
        assertEquals(ToolApprovalState.Denied("user rejected"), outcome)
    }

    @Test
    fun wrongSessionAndStaleRequestCannotApproveOrGrantAndSelectedImageSurvivesRestore() = runTest {
        val a = PendingToolApproval("same", "generate_image", "{}", sessionId = "a", requestId = "one")
        val b = a.copy(sessionId = "b", requestId = "two")
        val state = ChatUiState().copy(currentSessionId = "b")
        assertTrue(state.publishApproval(a).pendingToolApprovals.isEmpty())
        val accessor = ScopedAccessor(state.publishApproval(b).publishApproval(b), this)
        val records = mutableMapOf("one" to a, "two" to b)
        val results = ConcurrentHashMap<String, CompletableDeferred<ToolApprovalState>>()
        results["one"] = CompletableDeferred()
        results["two"] = CompletableDeferred()
        val permissions = mockk<SessionPermissionStore>(relaxed = true)
        val controller = ChatToolController(accessor, permissions, results, null, records)
        controller.setToolApprovalReferenceImage("two", "data:image/png;base64,QQ==")
        assertEquals(1, accessor.snapshot.pendingToolApprovals.size)
        accessor.update { it.copy(currentSessionId = "a") }
        controller.approveToolCall("two")
        controller.allowToolForSession("two")
        io.mockk.verify(exactly = 0) { permissions.allowToolForSession(any(), any()) }
        assertTrue(results.getValue("two").isActive)
        accessor.update { it.copy(currentSessionId = "b", pendingToolApprovals = listOf(records.getValue("two"))) }
        controller.allowToolForSession("two")
        controller.approveToolCall("two")
        io.mockk.verify(exactly = 1) { permissions.allowToolForSession("b", "generate_image") }
        val approved = results.getValue("two").await() as? ToolApprovalState.Approved
        assertEquals("data:image/png;base64,QQ==", approved?.argOverrides?.get("reference_image"))
        assertTrue(results.getValue("one").isActive)
    }

    @Test
    fun discardOnlyPublishesSuccessfulCountInOriginalChat() = runTest {
        val accessor = ScopedAccessor(ChatUiState().copy(currentSessionId = "a", pendingToolCallCount = 3), this)
        var failures = 0
        discardChatToolRecords(accessor, "a", { error("write") }) { failures++ }
        assertEquals(1, failures)
        assertEquals(3, accessor.snapshot.pendingToolCallCount)
        discardChatToolRecords(accessor, "a", {
            accessor.update { it.copy(currentSessionId = "b", pendingToolCallCount = 7) }
            0
        }) { failures++ }
        assertEquals(7, accessor.snapshot.pendingToolCallCount)
        discardChatToolRecords(accessor, "b", { 1 }) { failures++ }
        assertEquals(1, accessor.snapshot.pendingToolCallCount)
    }

    @Test
    fun countdownDoesNotResetOrConsumePausedTime() = runTest {
        val ticks = mutableListOf<Long>()
        var slice = 0
        val outcome = awaitApprovalOutcome(
            timeoutMs = 600,
            pauseBudgetMs = 1000,
            pauseSignals = { ApprovalPause(false, slice in 1..2) },
            isStillRegistered = { true },
            onRemaining = { ticks += it },
            awaitOutcome = {
                slice++
                null
            },
        )
        assertEquals(ApprovalWaitOutcome.TimedOut, outcome)
        assertEquals(5, slice)
        assertEquals(listOf(400L, 200L, 0L), ticks)
    }

    @Test
    fun taskRowsCountEveryJobAndOnlyUncoveredThreads() {
        val active = listOf("linked", "orphan").map {
            io.zer0.muse.data.subagent.SubagentThreadStore.ThreadEntry(it, "agent", "chat", 1)
        }
        val pending = listOf("linked", "linked", null).mapIndexed { index, id ->
            io.zer0.muse.tools.DeferredResultStore.DeferredTask(
                "job-$index",
                "chat",
                id,
                null,
                "",
                io.zer0.muse.tools.DeferredResultStore.TaskStatus.PENDING,
            )
        }
        val activity = SubagentActivity(active, pending)
        assertEquals(4, activity.count)
        assertEquals("orphan", activity.orphanThreads.single().threadId)
    }
}
