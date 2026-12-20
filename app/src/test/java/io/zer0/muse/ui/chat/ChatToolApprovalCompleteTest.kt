package io.zer0.muse.ui.chat

import io.mockk.mockk
import io.zer0.ai.core.UIMessage
import io.zer0.muse.tools.DenySource
import io.zer0.muse.tools.SessionPermissionStore
import io.zer0.muse.tools.ToolApprovalState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

@OptIn(ExperimentalCoroutinesApi::class)
class ChatToolApprovalCompleteTest {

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

    private fun pending(
        requestId: String = "req-1",
        toolCallId: String = "call-1",
        sessionId: String = "session-a",
        toolName: String = "shell",
    ) = PendingToolApproval(
        toolCallId = toolCallId,
        toolName = toolName,
        argumentsPreview = "{\"password\":\"secret-preview\"}",
        argumentsFull = mapOf("password" to "secret-full"),
        referenceImageOverride = "data:image/png;base64,secret-image",
        sessionId = sessionId,
        requestId = requestId,
    )

    @Test
    fun winningApproveRecordsIdentityOnceAndNeverEchoesSensitiveParameters() = runTest {
        val approval = pending()
        val accessor = ScopedAccessor(
            ChatUiState().copy(currentSessionId = "session-a", pendingToolApprovals = listOf(approval)),
            this,
        )
        val deferred = CompletableDeferred<ToolApprovalState>()
        val results = ConcurrentHashMap<String, CompletableDeferred<ToolApprovalState>>()
        results["req-1"] = deferred
        val persisted = mutableListOf<Pair<String, ToolApprovalState>>()
        val resolved = mutableListOf<ResolvedToolApproval>()
        val reconciled = mutableListOf<ResolvedToolApproval>()
        val records = mutableMapOf("req-1" to approval)
        val controller = ChatToolController(
            accessor = accessor,
            sessionPermissionStore = mockk(relaxed = true),
            approvalResults = results,
            toolConfigStore = null,
            records = records,
            persistDecision = { record, decision -> persisted += record.requestId to decision },
            reconcileApprovalNotification = { reconciled += it },
            onApprovalResolved = { resolved += it },
        )

        controller.approveToolCall("req-1")
        controller.approveToolCall("req-1")
        controller.denyToolCall("req-1", "late-deny")
        advanceUntilIdle()

        assertTrue(deferred.getCompleted() is ToolApprovalState.Approved)
        assertTrue(accessor.snapshot.pendingToolApprovals.isEmpty())
        assertFalse(records.containsKey("req-1"))
        assertEquals(1, persisted.size)
        assertEquals("req-1", persisted.single().first)
        assertTrue(persisted.single().second is ToolApprovalState.Approved)
        assertEquals(1, resolved.size)
        assertEquals("session-a", resolved.single().sessionId)
        assertEquals("req-1", resolved.single().requestId)
        assertEquals("call-1", resolved.single().toolCallId)
        assertEquals("shell", resolved.single().toolName)
        assertEquals(ToolApprovalCardState.APPROVED, resolved.single().state)
        assertEquals(1, reconciled.size)
        assertEquals("session-a", reconciled.single().sessionId)
        assertEquals("call-1", reconciled.single().toolCallId)
        assertEquals(ToolApprovalCardState.APPROVED, reconciled.single().state)
        val rendered = resolved.single().toString() + reconciled.single().toString()
        assertFalse(rendered.contains("secret-preview"))
        assertFalse(rendered.contains("secret-full"))
        assertFalse(rendered.contains("secret-image"))
        assertFalse(rendered.contains("late-deny"))
    }

    @Test
    fun winningDenyRecordsDeniedStateAndNeverEchoesTheReason() = runTest {
        val approval = pending(requestId = "req-deny", toolCallId = "call-deny")
        val accessor = ScopedAccessor(
            ChatUiState().copy(currentSessionId = "session-a", pendingToolApprovals = listOf(approval)),
            this,
        )
        val deferred = CompletableDeferred<ToolApprovalState>()
        val results = ConcurrentHashMap<String, CompletableDeferred<ToolApprovalState>>()
        results["req-deny"] = deferred
        val resolved = mutableListOf<ResolvedToolApproval>()
        val persisted = mutableListOf<ToolApprovalState>()
        val controller = ChatToolController(
            accessor = accessor,
            sessionPermissionStore = mockk(relaxed = true),
            approvalResults = results,
            toolConfigStore = null,
            records = mutableMapOf("req-deny" to approval),
            persistDecision = { _, decision -> persisted += decision },
            onApprovalResolved = { resolved += it },
        )

        controller.denyToolCall("req-deny", "secret-deny-reason")
        controller.approveToolCall("req-deny")
        advanceUntilIdle()

        val outcome = deferred.getCompleted() as? ToolApprovalState.Denied ?: error("Expected a denied outcome")
        assertEquals("secret-deny-reason", outcome.reason)
        assertEquals(DenySource.USER, outcome.source)
        assertEquals(1, persisted.size)
        assertEquals(ToolApprovalCardState.DENIED, resolved.single().state)
        assertFalse(resolved.single().toString().contains("secret-deny-reason"))
    }

    @Test
    fun expiredAndCancelledRequestsCannotBeApprovedOrWriteATerminalResult() = runTest {
        val expiredPending = pending(requestId = "req-expired", toolCallId = "call-expired")
        val cancelledPending = pending(requestId = "req-cancelled", toolCallId = "call-cancelled")
        val accessor = ScopedAccessor(
            ChatUiState().copy(
                currentSessionId = "session-a",
                pendingToolApprovals = listOf(expiredPending, cancelledPending),
            ),
            this,
        )
        val expired = CompletableDeferred<ToolApprovalState>()
        expired.complete(ToolApprovalState.Denied("Approval timed out", source = DenySource.TIMEOUT))
        val results = ConcurrentHashMap<String, CompletableDeferred<ToolApprovalState>>()
        results["req-expired"] = expired
        val persisted = mutableListOf<String>()
        val resolved = mutableListOf<String>()
        val controller = ChatToolController(
            accessor = accessor,
            sessionPermissionStore = mockk(relaxed = true),
            approvalResults = results,
            toolConfigStore = null,
            records = mutableMapOf(
                "req-expired" to expiredPending,
                "req-cancelled" to cancelledPending,
            ),
            persistDecision = { record, _ -> persisted += record.requestId },
            onApprovalResolved = { resolved += it.requestId },
        )

        controller.approveToolCall("req-expired")
        controller.denyToolCall("req-expired", "late")
        controller.approveToolCall("req-cancelled")
        advanceUntilIdle()

        val expiredOutcome = expired.getCompleted() as? ToolApprovalState.Denied ?: error("Expected a timed-out outcome")
        assertEquals(DenySource.TIMEOUT, expiredOutcome.source)
        assertTrue(persisted.isEmpty())
        assertTrue(resolved.isEmpty())
        assertFalse(results.containsKey("req-cancelled"))
    }

    @Test
    fun sessionSwitchBlocksStaleDecisionAndKeepsOriginalSessionRecord() = runTest {
        val approval = pending(requestId = "req-a", toolCallId = "call-a", sessionId = "session-a")
        val accessor = ScopedAccessor(
            ChatUiState().copy(currentSessionId = "session-b", pendingToolApprovals = listOf(approval)),
            this,
        )
        val deferred = CompletableDeferred<ToolApprovalState>()
        val results = ConcurrentHashMap<String, CompletableDeferred<ToolApprovalState>>()
        results["req-a"] = deferred
        val persisted = mutableListOf<String>()
        val resolved = mutableListOf<ResolvedToolApproval>()
        val records = mutableMapOf("req-a" to approval)
        val controller = ChatToolController(
            accessor = accessor,
            sessionPermissionStore = mockk(relaxed = true),
            approvalResults = results,
            toolConfigStore = null,
            records = records,
            persistDecision = { record, _ -> persisted += record.sessionId.orEmpty() },
            onApprovalResolved = { resolved += it },
        )

        controller.approveToolCall("req-a")
        assertTrue(deferred.isActive)
        accessor.update { it.copy(isSwitchingSession = true) }
        controller.denyToolCall("req-a", "switching")
        assertTrue(deferred.isActive)
        accessor.update {
            it.copy(
                isSwitchingSession = false,
                currentSessionId = "session-a",
                pendingToolApprovals = listOf(approval),
            )
        }
        controller.approveToolCall("req-a")
        advanceUntilIdle()

        assertTrue(deferred.getCompleted() is ToolApprovalState.Approved)
        assertEquals(listOf("session-a"), persisted)
        assertEquals(1, resolved.size)
        assertEquals("session-a", resolved.single().sessionId)
        assertFalse(records.containsKey("req-a"))
    }

    @Test
    fun concurrentApproveAndDenyOnlyOneDecisionTakesEffect() = runBlocking {
        repeat(40) { attempt ->
            val requestId = "req-race-$attempt"
            val approval = pending(requestId = requestId, toolCallId = "call-race-$attempt")
            val scope = CoroutineScope(Dispatchers.Unconfined)
            val accessor = ScopedAccessor(
                ChatUiState().copy(currentSessionId = "session-a", pendingToolApprovals = listOf(approval)),
                scope,
            )
            val deferred = CompletableDeferred<ToolApprovalState>()
            val results = ConcurrentHashMap<String, CompletableDeferred<ToolApprovalState>>()
            results[requestId] = deferred
            val persisted = java.util.concurrent.atomic.AtomicInteger()
            val resolved = java.util.concurrent.atomic.AtomicInteger()
            val controller = ChatToolController(
                accessor = accessor,
                sessionPermissionStore = mockk(relaxed = true),
                approvalResults = results,
                toolConfigStore = null,
                records = ConcurrentHashMap<String, PendingToolApproval>().apply { put(requestId, approval) },
                persistDecision = { _, _ -> persisted.incrementAndGet() },
                onApprovalResolved = { resolved.incrementAndGet() },
            )
            val barrier = java.util.concurrent.CyclicBarrier(2)
            val approve = Thread {
                barrier.await()
                controller.approveToolCall(requestId)
            }
            val deny = Thread {
                barrier.await()
                controller.denyToolCall(requestId, "no")
            }
            approve.start()
            deny.start()
            approve.join()
            deny.join()
            scope.cancel()

            assertTrue(deferred.isCompleted)
            assertEquals(1, persisted.get())
            assertEquals(1, resolved.get())
            assertTrue(accessor.snapshot.pendingToolApprovals.isEmpty())
        }
    }

    @Test
    fun notificationReconciliationRunsOutsideTheApprovalLock() = runBlocking {
        val approval = pending(requestId = "req-lock", toolCallId = "call-lock")
        val scope = CoroutineScope(Dispatchers.Default)
        val accessor = ScopedAccessor(
            ChatUiState().copy(currentSessionId = "session-a", pendingToolApprovals = listOf(approval)),
            scope,
        )
        val deferred = CompletableDeferred<ToolApprovalState>()
        val results = ConcurrentHashMap<String, CompletableDeferred<ToolApprovalState>>()
        results["req-lock"] = deferred
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val controller = ChatToolController(
            accessor = accessor,
            sessionPermissionStore = mockk(relaxed = true),
            approvalResults = results,
            toolConfigStore = null,
            records = mutableMapOf("req-lock" to approval),
            persistDecision = { _, _ -> },
            reconcileApprovalNotification = {
                entered.complete(Unit)
                release.await()
            },
        )

        controller.approveToolCall("req-lock")
        withTimeout(2_000) { entered.await() }
        val secondReturned = CompletableDeferred<Unit>()
        val second = Thread {
            controller.denyToolCall("req-lock", "late")
            secondReturned.complete(Unit)
        }
        second.start()
        withTimeout(2_000) { secondReturned.await() }
        release.complete(Unit)
        second.join()
        scope.cancel()

        assertTrue(deferred.getCompleted() is ToolApprovalState.Approved)
    }

    @Test
    fun dismissResolvedToolApprovalClearsTargetSessionOnly() = runTest {
        val r1 = ResolvedToolApproval("session-a", "req-1", "call-1", "browser_click", ToolApprovalCardState.APPROVED, 1L)
        val r2 = ResolvedToolApproval("session-a", "req-2", "call-2", "browser_type", ToolApprovalCardState.DENIED, 2L)
        val other = ResolvedToolApproval("session-b", "req-3", "call-3", "web_search", ToolApprovalCardState.APPROVED, 3L)
        val accessor = ScopedAccessor(
            ChatUiState().copy(currentSessionId = "session-a", resolvedToolApprovals = listOf(r1, r2, other)),
            this,
        )
        val controller = ChatToolController(
            accessor = accessor,
            sessionPermissionStore = mockk(relaxed = true),
            approvalResults = ConcurrentHashMap(),
            toolConfigStore = null,
        )

        controller.dismissResolvedToolApproval("session-a", "req-2")

        assertEquals(listOf(other), accessor.snapshot.resolvedToolApprovals)
    }
}