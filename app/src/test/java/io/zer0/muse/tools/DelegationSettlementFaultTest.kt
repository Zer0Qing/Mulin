package io.zer0.muse.tools

import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

class DelegationSettlementFaultTest {
    @get:Rule val temporary = TemporaryFolder()

    private val origin = DelegationOrigin(DelegationOrigin.Surface.CHAT, "chat", "assistant", "turn", "anchor", "run")
    private val policy = DelegationPauseManager.PausePolicy(autoTimeoutSec = 30)

    @Test
    fun synchronousDecisionsAndParentCancellationReachColdReadback() = runBlocking<Unit> {
        val disk = temporary.newFolder("journal")
        val manager = DelegationPauseManager(terminalJournal = WorkflowJournal(disk))
        val accepted = request("pause-a", "parent")
        val child = request("pause-b", "parent")
        val nested = request("pause-c", "pause-b")
        val leaf = request("pause-leaf", "parent/member").copy(taskId = "parent/member")
        val first = async { manager.awaitPauseDecision(accepted, policy) }
        val second = async { manager.awaitPauseDecision(child, policy) }
        val third = async { manager.awaitPauseDecision(nested, policy) }
        val fourth = async { manager.awaitPauseDecision(leaf, policy) }
        awaitPauses(manager, accepted, child, nested, leaf)

        assertTrue(manager.submitDecision(accepted.requestId, approve(), origin))
        manager.cancelDelegation("parent")
        assertFalse(manager.submitDecision(child.requestId, approve(), origin))
        assertEquals(DelegationPauseManager.TerminalStatus.APPROVED, first.await().terminalStatus)
        assertEquals(DelegationPauseManager.TerminalStatus.CANCELLED, second.await().terminalStatus)
        assertEquals(DelegationPauseManager.TerminalStatus.CANCELLED, third.await().terminalStatus)
        assertEquals(DelegationPauseManager.TerminalStatus.CANCELLED, fourth.await().terminalStatus)
        assertFalse(manager.isCancelled("parent-lookalike/member"))

        val restarted = DelegationPauseManager(terminalJournal = WorkflowJournal(disk))
        assertEquals(DelegationPauseManager.TerminalStatus.APPROVED, awaitOnDisk(restarted, accepted).status)
        assertEquals(DelegationPauseManager.TerminalStatus.CANCELLED, awaitOnDisk(restarted, child).status)
        assertEquals(child.requestId, awaitOnDisk(restarted, nested).parentRequestId)
        assertEquals(DelegationPauseManager.TerminalStatus.CANCELLED, awaitOnDisk(restarted, leaf).status)
        assertNull(restarted.queryTerminalRecord(accepted.requestId, origin.copy(sessionId = "foreign")))
        assertFalse(restarted.submitDecision(accepted.requestId, approve(), origin))
        val alreadySettled = runCatching { restarted.awaitPauseDecision(accepted, policy) }.exceptionOrNull()
        assertTrue(alreadySettled is IllegalStateException)
        assertTrue(restarted.activePauses.value.isEmpty())
        val journalText = disk.listFiles().orEmpty().joinToString { it.readText() }
        assertFalse(journalText.contains("fixture-body"))
        assertFalse(journalText.contains("approvalId"))
    }

    @Test
    fun cancellationOfAcceptedSubmitterStillFinishesItsWaiter() = runBlocking<Unit> {
        val journal = WorkflowJournal(temporary.newFolder("journal"))
        val manager = DelegationPauseManager(terminalJournal = journal)
        val pause = request("pause-cancelled-submitter", "parent")
        val waiting = async { manager.awaitPauseDecision(pause, policy) }
        awaitPauses(manager, pause)
        val lockEntered = CompletableDeferred<Unit>()
        val unlock = CompletableDeferred<Unit>()
        val blocker = async {
            journal.withDecisionLock {
                lockEntered.complete(Unit)
                unlock.await()
            }
        }
        lockEntered.await()
        val submitter = async(start = CoroutineStart.UNDISPATCHED) {
            manager.submitDecisionAndRecord(pause.requestId, approve(), origin)
        }
        try {
            assertEquals(DelegationPauseManager.TerminalStatus.APPROVED, manager.terminalRecord(pause.requestId)?.status)
            submitter.cancel(CancellationException("cancel after reservation"))
            assertFalse(manager.submitDecision(pause.requestId, reject(), origin))
        } finally {
            unlock.complete(Unit)
        }
        blocker.await()
        withTimeout(5_000) { submitter.join() }
        assertTrue(submitter.isCancelled)
        assertEquals(DelegationPauseManager.TerminalStatus.APPROVED, withTimeout(5_000) { waiting.await() }.terminalStatus)
        assertEquals(DelegationPauseManager.TerminalStatus.APPROVED,
            DelegationPauseManager(terminalJournal = journal).queryTerminalRecord(pause.requestId, origin)?.status)
    }

    @Test
    fun receiptCanCommitWhileTheSameWorkflowLockStripeIsHeld() = runBlocking<Unit> {
        val journal = WorkflowJournal(temporary.newFolder("journal"))
        val manager = DelegationPauseManager(terminalJournal = journal)
        val pause = request("pause-lock-stripe", "parent")
        val receiptRun = runId(pause.requestId)
        val workflowRun = (0..255).map { "fixture-workflow-$it" }
            .first { (it.hashCode() and 31) == (receiptRun.hashCode() and 31) }
        val lockEntered = CompletableDeferred<Unit>()
        val unlock = CompletableDeferred<Unit>()
        val blocker = async {
            journal.withRunLock(workflowRun) {
                lockEntered.complete(Unit)
                unlock.await()
            }
        }
        lockEntered.await()
        val waiting = async { manager.awaitPauseDecision(pause, policy) }
        try {
            awaitPauses(manager, pause)
            val submitter = async { manager.submitDecisionAndRecord(pause.requestId, approve(), origin) }
            assertTrue(withTimeout(5_000) { submitter.await() })
            assertEquals(DelegationPauseManager.TerminalStatus.APPROVED, withTimeout(5_000) { waiting.await() }.terminalStatus)
        } finally {
            unlock.complete(Unit)
            blocker.await()
            waiting.cancel()
        }
    }

    @Test
    fun scopedMemberJobCancellationAndRevocationReachTheJournal() = runBlocking<Unit> {
        supervisorScope {
            val disk = temporary.newFolder("journal")
            val manager = DelegationPauseManager(terminalJournal = WorkflowJournal(disk))
            val child = request("pause-in-member", "member")
            val peer = request("peer-pause", "team", origin.copy(assistantId = "peer"))
            val member = async { manager.runTeamMember("member", origin) { manager.awaitPauseDecision(child, policy) } }
            val other = async { manager.awaitPauseDecision(peer, policy) }
            awaitPauses(manager, child, peer)
            assertFalse(manager.cancelActiveTeamMember("member", origin.copy(sessionId = "foreign")))
            assertTrue(manager.cancelActiveTeamMember("member", origin))
            withTimeout(5_000) { member.join() }
            assertTrue(member.isCancelled)
            assertFalse(manager.revokeDelegation("team", origin))
            assertTrue(manager.revokeDelegation("team", checkNotNull(peer.origin)))
            assertEquals(DelegationPauseManager.TerminalStatus.REVOKED, other.await().terminalStatus)

            val restarted = DelegationPauseManager(terminalJournal = WorkflowJournal(disk))
            assertEquals(DelegationPauseManager.TerminalStatus.CANCELLED, awaitOnDisk(restarted, child).status)
            assertEquals(DelegationPauseManager.TerminalStatus.REVOKED, awaitOnDisk(restarted, peer).status)
        }
    }

    @Test
    fun journalIoAndObserverCancellationCannotStrandABatch() = runBlocking<Unit>(Logger.mutedContext()) {
        val disk = temporary.newFolder("journal")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + Logger.mutedContext())
        try {
            val manager = DelegationPauseManager(
                terminalJournal = WorkflowJournal(disk), terminalScope = scope,
                onTerminalRecord = { throw CancellationException("observer cancelled") },
            )
            val a = request("damaged-journal", "parent")
            val b = request("healthy-journal", "parent")
            val first = async { manager.awaitPauseDecision(a, policy) }
            val second = async { manager.awaitPauseDecision(b, policy) }
            awaitPauses(manager, a, b)
            assertTrue(File(disk, runId(a.requestId) + ".jsonl").mkdir())
            val callbackError = runCatching { manager.cancelDelegation("parent") }.exceptionOrNull()
            assertTrue(callbackError is CancellationException)
            assertEquals(DelegationPauseManager.TerminalStatus.CANCELLED, withTimeout(5_000) { first.await() }.terminalStatus)
            assertEquals(DelegationPauseManager.TerminalStatus.CANCELLED, withTimeout(5_000) { second.await() }.terminalStatus)
            assertEquals(DelegationPauseManager.TerminalStatus.CANCELLED, awaitOnDisk(
                DelegationPauseManager(terminalJournal = WorkflowJournal(disk)), b,
            ).status)
            assertNotNull(manager.terminalRecord(a.requestId))
        } finally {
            scope.cancel()
        }
    }

    private fun request(id: String, parent: String, owner: DelegationOrigin = origin) =
        DelegationPauseManager.PauseRequest(
            id, id, "fixture", "fixture-body", "assistant", "fixture", "fixture-body",
            intermediateResult = "fixture-body", parentRequestId = parent, origin = owner,
        )

    private suspend fun awaitPauses(manager: DelegationPauseManager, vararg requests: DelegationPauseManager.PauseRequest) =
        withTimeout(5_000) {
            while (requests.any { it.requestId !in manager.activePauses.value }) delay(5)
        }

    private suspend fun awaitOnDisk(manager: DelegationPauseManager, request: DelegationPauseManager.PauseRequest) =
        withTimeout(5_000) {
            var record = manager.queryTerminalRecord(request.requestId, request.origin)
            while (record == null) {
                delay(5)
                record = manager.queryTerminalRecord(request.requestId, request.origin)
            }
            record
        }

    private fun approve() = DelegationPauseManager.PauseResponse(DelegationPauseManager.PauseDecision.APPROVE)
    private fun reject() = DelegationPauseManager.PauseResponse(DelegationPauseManager.PauseDecision.REJECT)
    private fun runId(id: String) = "pause-terminal-" +
        MessageDigest.getInstance("SHA-256").digest(id.encodeToByteArray()).joinToString("") { "%02x".format(it) }
}
