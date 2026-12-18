package io.zer0.muse.ui.chat

import io.zer0.common.Logger
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.notification.ApprovalNotificationIdentity
import io.zer0.muse.notification.readChatApprovalDecision
import io.zer0.muse.notification.recordChatApprovalDecision
import io.zer0.muse.tools.WorkflowJournal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class ChatApprovalSettlementFaultTest {
    @get:Rule val temporary = TemporaryFolder()

    private val identity = ApprovalNotificationIdentity("assistant", "chat", "approval", actionId = "call")
    private val priorCipher = PendingToolCallStore.persistenceCipher
    private var priorDirectory: File? = null
    private var failRecoveryWrite = false
    private lateinit var journalDir: File

    @Before
    fun setup() {
        journalDir = temporary.newFolder("journal")
        priorDirectory = PendingToolCallStore.swapStorageDirectory(temporary.newFolder("recovery"))
        PendingToolCallStore.persistenceCipher = object : SecureKeyCipher {
            override suspend fun encrypt(plain: String): String {
                if (failRecoveryWrite) throw IOException("fixture recovery interrupted")
                return plain.reversed()
            }
            override suspend fun decrypt(stored: String) = stored.reversed()
            override suspend fun decryptOrNull(stored: String) = decrypt(stored)
        }
    }

    @After
    fun restoreCipher() {
        PendingToolCallStore.persistenceCipher = priorCipher
        PendingToolCallStore.swapStorageDirectory(priorDirectory)
    }

    @Test
    fun journalSurvivesRecoveryWriteFailureAndFirstDecisionCannotBeReplaced() = runBlocking<Unit>(Logger.mutedContext()) {
        saveBound()
        val journal = WorkflowJournal(journalDir)
        failRecoveryWrite = true
        val failure = runCatching {
            settle("user_denied") { journal.recordChatApprovalDecision(identity, it) }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertNull(PendingToolCallStore.getForChat("chat").single().approvalDecision)

        val restarted = WorkflowJournal(journalDir)
        assertEquals("user_denied", restarted.readChatApprovalDecision(identity))
        assertNull(restarted.readChatApprovalDecision(identity.copy(approvalId = "wrong")))
        failRecoveryWrite = false
        assertTrue(settle("approval_cancelled") { restarted.recordChatApprovalDecision(identity, it) })
        val recovered = PendingToolCallStore.getForChat("chat").single()
        assertEquals(PendingToolCallStore.ABORTED, recovered.executionState)
        assertEquals("user_denied", recovered.approvalDecision)
        assertFalse(settle("approved") { error("Second decision must not write the journal") })
        assertFalse(PendingToolCallStore.bindChatApproval("chat", "call", "new", "assistant"))
        PendingToolCallStore.clearResolved("chat", setOf("call"))
        assertEquals("user_denied", restarted.readChatApprovalDecision(identity))
        assertFalse(journalDir.listFiles().orEmpty().joinToString { it.readText() }.contains("fixture-body"))
    }

    @Test
    fun journalCancellationStillStoresClosedRecoveryAndPropagatesCancellation() = runBlocking<Unit> {
        saveBound()
        val injected = CancellationException("fixture journal cancelled")
        val error = runCatching { settle("approval_cancelled") { throw injected } }.exceptionOrNull()
        assertTrue(error is CancellationException)
        assertTrue(error === injected || error?.cause === injected)
        assertEquals(injected.message, error?.message)
        val recovered = PendingToolCallStore.getForChat("chat").single()
        assertEquals(PendingToolCallStore.ABORTED, recovered.executionState)
        assertEquals("approval_cancelled", recovered.approvalDecision)
        assertNull(WorkflowJournal(journalDir).readChatApprovalDecision(identity))
    }

    @Test
    fun wrongOrMissingApprovalBindingCannotCreateAJournalReceipt() = runBlocking<Unit> {
        PendingToolCallStore.save(bound().copy(approvalRequestId = null, approvalAssistantId = null))
        val journal = WorkflowJournal(journalDir)
        assertFalse(settle("approved") { journal.recordChatApprovalDecision(identity, it) })
        assertNull(journal.readChatApprovalDecision(identity))
        assertTrue(PendingToolCallStore.bindChatApproval("chat", "call", "approval", "assistant"))
        assertFalse(PendingToolCallStore.resolveChatApproval("chat", "call", "approval", "foreign", "approved") {
            error("A mismatched owner cannot write")
        })
        assertTrue(settle("approved") { journal.recordChatApprovalDecision(identity, it) })
        val awaiting = PendingToolCallStore.getForChat("chat").single()
        assertEquals(PendingToolCallStore.APPROVAL_PENDING, awaiting.executionState)
        assertEquals("approved", awaiting.approvalDecision)
        assertNull(awaiting.result)
    }

    private suspend fun saveBound() = PendingToolCallStore.save(bound())

    private fun bound() = PendingToolCallStore.PendingToolCall(
        chatId = "chat", toolCallId = "call", toolName = "fixture", arguments = "fixture-body", createdAt = 1,
        executionState = PendingToolCallStore.APPROVAL_PENDING, approvalRequestId = "approval",
        approvalAssistantId = "assistant",
    )

    private suspend fun settle(decision: String, write: suspend (String) -> String) =
        PendingToolCallStore.resolveChatApproval("chat", "call", "approval", "assistant", decision, write)
}
