package io.zer0.muse.ui.chat

import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.common.Logger
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.notification.ANSWERED_DEVICE_UNKNOWN
import io.zer0.muse.notification.ApprovalClosedStatus
import io.zer0.muse.notification.ApprovalNotificationIdentity
import io.zer0.muse.notification.ApprovalNotificationState
import io.zer0.muse.notification.ApprovalReceiptLocation
import io.zer0.muse.notification.ChatApprovalNotificationStateSource
import io.zer0.muse.notification.recordChatApprovalDecision
import io.zer0.muse.tools.WorkflowJournal
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class ChatApprovalColdReadFaultTest {
    @get:Rule val temporary = TemporaryFolder()

    private val identity = ApprovalNotificationIdentity("assistant", "chat", "approval", actionId = "call")
    private val sessions = mockk<SessionRepository>().also { repository ->
        coEvery { repository.getSessionById("chat") } returns SessionEntity(
            id = "chat", title = "fixture", createdAt = 1, updatedAt = 1, assistantId = "assistant",
        )
    }

    @Test
    fun unreadableRecoveryFileCannotHideAnExactTerminalReceipt() = runBlocking<Unit>(Logger.mutedContext()) {
        val dir = temporary.newFolder()
        WorkflowJournal(dir).recordChatApprovalDecision(identity, "approved")
        val restarted = stateSource(WorkflowJournal(dir)) { throw IOException("fixture recovery read failed") }
        assertEquals(
            ApprovalNotificationState.Closed(
                ApprovalClosedStatus.APPROVED,
                ApprovalReceiptLocation.ChatConversation("chat"),
                answeredDevice = ANSWERED_DEVICE_UNKNOWN,
            ),
            restarted.read(identity),
        )
        assertEquals(ApprovalNotificationState.ScopeChanged, restarted.read(identity.copy(assistantId = "foreign")))
    }

    @Test
    fun unreadableJournalUsesBoundRecoveryDecisionWithoutCheckingLiveAuthorization() = runBlocking<Unit>(Logger.mutedContext()) {
        val journal = WorkflowJournal(temporary.newFolder())
        assertTrue(journal.pathOf("chat-" + identity.requestKey.replace(':', '-')).mkdir())
        val recovered = stateSource(journal) { listOf(record(decision = "user_denied")) }
        assertEquals(
            ApprovalNotificationState.Closed(
                ApprovalClosedStatus.DENIED,
                ApprovalReceiptLocation.ChatMessage("chat", "receipt"),
                answeredDevice = ANSWERED_DEVICE_UNKNOWN,
            ),
            recovered.read(identity),
        )
        val pending = stateSource(journal) { listOf(record()) }
        assertEquals(
            ApprovalNotificationState.Closed(ApprovalClosedStatus.NO_LONGER_ACTIONABLE, ApprovalReceiptLocation.ChatMessage("chat", "receipt")),
            pending.read(identity),
        )
    }

    @Test
    fun previousReceiptCannotPointToAReboundRequest() = runBlocking<Unit> {
        val journal = WorkflowJournal(temporary.newFolder())
        journal.recordChatApprovalDecision(identity, "user_denied")
        val rebound = stateSource(journal) { listOf(record(requestId = "new-approval")) }
        assertEquals(
            ApprovalNotificationState.Closed(
                ApprovalClosedStatus.DENIED,
                ApprovalReceiptLocation.ChatConversation("chat"),
                answeredDevice = ANSWERED_DEVICE_UNKNOWN,
            ),
            rebound.read(identity),
        )
    }

    private fun stateSource(
        journal: WorkflowJournal,
        load: suspend (String) -> List<PendingToolCallStore.PendingToolCall>,
    ) = ChatApprovalNotificationStateSource(
        sessions = sessions,
        liveApproval = { error("A cold terminal receipt cannot check a live approval") },
        canDecide = { _, _ -> error("A cold terminal receipt cannot confer authority") },
        terminalJournal = journal,
        requireRequestBinding = true,
        loadCalls = load,
    )

    private fun record(requestId: String = "approval", decision: String? = null) = PendingToolCallStore.PendingToolCall(
        chatId = "chat", toolCallId = "call", toolName = "fixture", arguments = "{}", createdAt = 1,
        executionState = PendingToolCallStore.APPROVAL_PENDING,
        approvalRequestId = requestId, approvalAssistantId = "assistant", approvalDecision = decision,
        assistantMessageId = "receipt",
    )
}
