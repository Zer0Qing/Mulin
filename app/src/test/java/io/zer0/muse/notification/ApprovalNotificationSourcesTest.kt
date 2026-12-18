package io.zer0.muse.notification

import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.data.agentbot.ApprovalAnswerDevice
import io.zer0.muse.data.agentbot.ApprovalRequestEntity
import io.zer0.muse.data.agentbot.ApprovalStatus
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ApprovalNotificationSourcesTest {

    private val agentReceipt = ApprovalReceiptLocation.AgentTask("session-a", "task-a")

    @Test
    fun `agent mapping distinguishes withdrawn, stale and settled approvals`() {
        val pending = approval()
        assertEquals(
            ApprovalNotificationState.Pending(2_000L, agentReceipt),
            mapAgentApprovalState(pending, stillCurrent = true, canDecide = true, receipt = agentReceipt),
        )
        assertEquals(
            ApprovalNotificationState.Closed(ApprovalClosedStatus.INVALIDATED, agentReceipt),
            mapAgentApprovalState(pending, stillCurrent = false, canDecide = true, receipt = agentReceipt),
        )
        assertEquals(
            ApprovalNotificationState.Closed(ApprovalClosedStatus.WITHDRAWN, agentReceipt),
            mapAgentApprovalState(pending, stillCurrent = true, canDecide = false, receipt = agentReceipt),
        )
        assertEquals(
            ApprovalNotificationState.Closed(
                ApprovalClosedStatus.EXPIRED,
                agentReceipt,
                expiredReason = "timeout",
            ),
            mapAgentApprovalState(
                approval(status = ApprovalStatus.EXPIRED),
                stillCurrent = true,
                canDecide = true,
                receipt = agentReceipt,
            ),
        )
    }

    @Test
    fun `agent approval reports the explicitly registered answer device and unknown otherwise`() {
        ApprovalAnswerDevice.clear()
        val answered = approval(status = ApprovalStatus.APPROVED).copy(decisionActor = "user")
        assertEquals(
            ApprovalNotificationState.Closed(
                ApprovalClosedStatus.APPROVED,
                agentReceipt,
                answeredDevice = ANSWERED_DEVICE_UNKNOWN,
            ),
            mapAgentApprovalState(answered, stillCurrent = true, canDecide = true, receipt = agentReceipt),
        )

        ApprovalAnswerDevice.record(answered.approvalId, "子奇的电脑")
        assertEquals(
            ApprovalNotificationState.Closed(
                ApprovalClosedStatus.APPROVED,
                agentReceipt,
                answeredDevice = "子奇的电脑",
            ),
            mapAgentApprovalState(answered, stillCurrent = true, canDecide = true, receipt = agentReceipt),
        )
        ApprovalAnswerDevice.clear()
    }

    @Test
    fun `forgotten answer device falls back to unknown`() {
        ApprovalAnswerDevice.clear()
        val answered = approval(status = ApprovalStatus.APPROVED).copy(decisionActor = "user")
        ApprovalAnswerDevice.record(answered.approvalId, "手机 A")
        ApprovalAnswerDevice.forget(answered.approvalId)
        assertEquals(
            ApprovalNotificationState.Closed(
                ApprovalClosedStatus.APPROVED,
                agentReceipt,
                answeredDevice = ANSWERED_DEVICE_UNKNOWN,
            ),
            mapAgentApprovalState(answered, stillCurrent = true, canDecide = true, receipt = agentReceipt),
        )
    }

    @Test
    fun `chat mapping never turns an old pending record back into an actionable notice`() {
        assertEquals(
            ApprovalNotificationState.Pending(
                2_000L,
                ApprovalReceiptLocation.ChatMessage("session-a", "assistant-message-a"),
            ),
            mapChatApprovalState(
                sessionId = "session-a",
                record = call(PendingToolCallStore.APPROVAL_PENDING, assistantMessageId = "assistant-message-a"),
                live = true,
                canDecide = true,
                expiresAtEpochMs = 2_000L,
            ),
        )
        assertEquals(
            ApprovalNotificationState.Closed(
                ApprovalClosedStatus.NO_LONGER_ACTIONABLE,
                ApprovalReceiptLocation.ChatConversation("session-a"),
            ),
            mapChatApprovalState(
                sessionId = "session-a",
                record = call(PendingToolCallStore.APPROVAL_PENDING),
                live = false,
                canDecide = true,
            ),
        )
        assertEquals(
            ApprovalNotificationState.Closed(
                ApprovalClosedStatus.WITHDRAWN,
                ApprovalReceiptLocation.ChatConversation("session-a"),
            ),
            mapChatApprovalState(
                sessionId = "session-a",
                record = call(PendingToolCallStore.APPROVAL_PENDING),
                live = true,
                canDecide = false,
            ),
        )
        assertEquals(
            ApprovalNotificationState.Closed(
                ApprovalClosedStatus.EXPIRED,
                ApprovalReceiptLocation.ChatConversation("session-a"),
                expiredReason = "timeout",
            ),
            mapChatApprovalState(
                sessionId = "session-a",
                record = call(PendingToolCallStore.ABORTED, abortReason = "approval_timed_out"),
                live = false,
                canDecide = true,
            ),
        )
        assertEquals(
            ApprovalNotificationState.Closed(
                ApprovalClosedStatus.WITHDRAWN,
                ApprovalReceiptLocation.ChatConversation("session-a"),
            ),
            mapChatApprovalState(
                sessionId = "session-a",
                record = call(PendingToolCallStore.ABORTED, abortReason = "policy_denied"),
                live = false,
                canDecide = true,
            ),
        )
    }

    @Test
    fun `reconnected request binding makes the old notice scope-changed`() = runTest {
        val sessions = mockk<SessionRepository>()
        coEvery { sessions.getSessionById("session-a") } returns SessionEntity(
            id = "session-a",
            title = "fixture",
            createdAt = 1L,
            updatedAt = 2L,
            assistantId = "assistant-a",
        )
        val source = ChatApprovalNotificationStateSource(
            sessions = sessions,
            liveApproval = { true },
            requireRequestBinding = true,
            loadCalls = {
                listOf(
                    call(PendingToolCallStore.APPROVAL_PENDING).copy(
                        approvalRequestId = "approval-reconnected",
                        approvalAssistantId = "assistant-a",
                    ),
                )
            },
        )
        val identity = ApprovalNotificationIdentity(
            assistantId = "assistant-a",
            sessionId = "session-a",
            approvalId = "approval-a",
            actionId = "call-a",
        )
        assertEquals(ApprovalNotificationState.ScopeChanged, source.read(identity))
    }

    @Test
    fun `chat source verifies the session assistant before reading its calls`() = runTest {
        val sessions = mockk<SessionRepository>()
        coEvery { sessions.getSessionById("session-a") } returns SessionEntity(
            id = "session-a",
            title = "fixture",
            createdAt = 1L,
            updatedAt = 2L,
            assistantId = "assistant-b",
        )
        var loaded = false
        val source = ChatApprovalNotificationStateSource(
            sessions = sessions,
            liveApproval = { true },
            loadCalls = {
                loaded = true
                listOf(call(PendingToolCallStore.APPROVAL_PENDING))
            },
        )
        val identity = ApprovalNotificationIdentity(
            assistantId = "assistant-a",
            sessionId = "session-a",
            approvalId = "approval-a",
            actionId = "call-a",
        )
        assertEquals(ApprovalNotificationState.ScopeChanged, source.read(identity))
        assertFalse(loaded)
    }

    @Test
    fun `cleared chat recovery record returns to the original conversation without reviving approval`() =
        runTest {
            val sessions = mockk<SessionRepository>()
            coEvery { sessions.getSessionById("session-a") } returns SessionEntity(
                id = "session-a",
                title = "fixture",
                createdAt = 1L,
                updatedAt = 2L,
                assistantId = "assistant-a",
            )
            val source = ChatApprovalNotificationStateSource(
                sessions = sessions,
                liveApproval = { true },
                loadCalls = { emptyList() },
            )
            val identity = ApprovalNotificationIdentity(
                assistantId = "assistant-a",
                sessionId = "session-a",
                approvalId = "approval-a",
                actionId = "call-a",
            )
            assertEquals(
                ApprovalNotificationState.Closed(
                    ApprovalClosedStatus.NO_LONGER_ACTIONABLE,
                    ApprovalReceiptLocation.ChatConversation("session-a"),
                ),
                source.read(identity),
            )
        }

    private fun approval(status: String = ApprovalStatus.PENDING) = ApprovalRequestEntity(
        approvalId = "approval-a",
        botId = "assistant-a",
        originSessionId = "session-a",
        taskId = "task-a",
        toolCallId = "call-a",
        status = status,
        expiresAt = 2_000L,
    )

    private fun call(
        state: String,
        assistantMessageId: String? = null,
        abortReason: String? = null,
    ) = PendingToolCallStore.PendingToolCall(
        chatId = "session-a",
        toolCallId = "call-a",
        toolName = "fixture",
        arguments = "{}",
        createdAt = 1L,
        executionState = state,
        abortReason = abortReason,
        assistantMessageId = assistantMessageId,
    )
}
