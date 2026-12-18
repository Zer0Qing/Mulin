package io.zer0.muse.tools

import io.zer0.ai.core.DelegationCallState
import io.zer0.muse.ui.chat.boundPauseRequestForDecision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class DelegationPauseTerminalBehaviorTest {

    @Test
    fun `production decision binding rejects reconstructed origin or request content`() {
        val origin = origin()
        val request = pause("pause-production-binding", "task-binding", origin)
        val active = mapOf(request.requestId to request)

        assertEquals(request, boundPauseRequestForDecision(active, request))
        assertNull(
            boundPauseRequestForDecision(
                active,
                request.copy(origin = origin.copy(sessionId = "other")),
            ),
        )
        assertNull(
            boundPauseRequestForDecision(
                active,
                request.copy(taskDescription = "reconstructed"),
            ),
        )
    }

    @Test
    fun `bound origin records only the first effective decision without text`() = runTest {
        val records = mutableListOf<DelegationPauseManager.TerminalRecord>()
        val manager = DelegationPauseManager(onTerminalRecord = { records += it }, now = { 42L })
        val origin = origin()
        val request = pause("pause-approval", "task-1", origin).copy(
            taskTitle = "SECRET-TITLE",
            taskDescription = "SECRET-DESCRIPTION",
            reason = "SECRET-REASON",
            intermediateResult = "SECRET-INTERMEDIATE",
        )
        var recordedBeforeResume = false
        val waiting = async {
            val response = manager.awaitPauseDecision(request, longPolicy())
            recordedBeforeResume = records.isNotEmpty()
            response
        }
        eventually { request.requestId in manager.activePauses.value }

        val approval = DelegationPauseManager.PauseResponse(
            decision = DelegationPauseManager.PauseDecision.APPROVE,
            modifiedInput = "SECRET-MODIFIED",
        )
        assertFalse(manager.submitDecision(request.requestId, approval))
        assertFalse(manager.submitDecision(request.requestId, approval, origin.copy(sessionId = "other")))
        assertTrue(records.isEmpty())

        assertTrue(manager.submitDecision(request.requestId, approval, origin))
        val response = waiting.await()
        assertEquals(DelegationPauseManager.TerminalStatus.APPROVED, response.terminalStatus)
        assertEquals(DelegationCallState.RUNNING, response.delegationCallState())
        assertTrue(recordedBeforeResume)
        assertFalse(manager.submitDecision(request.requestId, approval, origin))
        assertFalse(
            manager.submitDecision(
                request.requestId,
                DelegationPauseManager.PauseResponse(DelegationPauseManager.PauseDecision.REJECT),
                origin,
            ),
        )

        val record = records.single()
        assertEquals(request.requestId, record.requestId)
        assertEquals(request.taskId, record.taskId)
        assertEquals(origin, record.origin)
        assertEquals(DelegationPauseManager.TerminalStatus.APPROVED, record.status)
        assertEquals(42L, record.recordedAt)
        assertFalse(record.toString().contains("SECRET"))
        assertEquals(record, manager.terminalRecord(request.requestId))
    }

    @Test
    fun `plain pause records only terminal identity and status`() = runTest {
        val records = mutableListOf<DelegationPauseManager.TerminalRecord>()
        val manager = DelegationPauseManager(onTerminalRecord = { records += it })
        val request = pause("pause-plain", "task-2", origin = null)
        val waiting = async { manager.awaitPauseDecision(request, longPolicy()) }
        eventually { request.requestId in manager.activePauses.value }

        assertTrue(
            manager.submitDecision(
                request.requestId,
                DelegationPauseManager.PauseResponse(DelegationPauseManager.PauseDecision.APPROVE),
            ),
        )
        waiting.await()

        val record = records.single()
        assertEquals(DelegationPauseManager.TerminalStatus.APPROVED, record.status)
    }

    @Test
    fun `modified continuation stays distinct from approval`() = runTest {
        val records = mutableListOf<DelegationPauseManager.TerminalRecord>()
        val manager = DelegationPauseManager(onTerminalRecord = { records += it })
        val origin = origin()
        val request = pause("pause-modify", "task-modify", origin).copy(
            options = listOf(DelegationPauseManager.PauseOption.MODIFY, DelegationPauseManager.PauseOption.REJECT),
        )
        val waiting = async { manager.awaitPauseDecision(request, longPolicy()) }
        eventually { request.requestId in manager.activePauses.value }

        assertTrue(
            manager.submitDecision(
                request.requestId,
                DelegationPauseManager.PauseResponse(
                    decision = DelegationPauseManager.PauseDecision.MODIFY,
                    modifiedInput = "SECRET-MODIFIED",
                ),
                origin,
            ),
        )
        val response = waiting.await()

        assertEquals(DelegationPauseManager.TerminalStatus.MODIFIED, response.terminalStatus)
        assertEquals(DelegationPauseManager.TerminalStatus.MODIFIED, records.single().status)
        assertFalse(records.single().toString().contains("SECRET"))
    }

    @Test
    fun `reject and timeout remain distinct and late decisions cannot replace them`() = runTest {
        val rejectedRecords = mutableListOf<DelegationPauseManager.TerminalRecord>()
        val rejectedManager = DelegationPauseManager(onTerminalRecord = { rejectedRecords += it })
        val origin = origin()
        val rejectedRequest = pause("pause-reject", "task-3", origin)
        val rejectedWaiting = async {
            rejectedManager.awaitPauseDecision(rejectedRequest, longPolicy())
        }
        eventually { rejectedRequest.requestId in rejectedManager.activePauses.value }
        assertTrue(
            rejectedManager.submitDecision(
                rejectedRequest.requestId,
                DelegationPauseManager.PauseResponse(DelegationPauseManager.PauseDecision.REJECT),
                origin,
            ),
        )
        rejectedWaiting.await()

        val timedRecords = mutableListOf<DelegationPauseManager.TerminalRecord>()
        val timedManager = DelegationPauseManager(onTerminalRecord = { timedRecords += it })
        val timedRequest = pause("pause-timeout", "task-4", origin)
        val timed = timedManager.awaitPauseDecision(
            timedRequest,
            DelegationPauseManager.PausePolicy(autoTimeoutSec = 0),
        )

        assertEquals(DelegationPauseManager.TerminalStatus.REJECTED, rejectedRecords.single().status)
        assertEquals(DelegationPauseManager.TerminalStatus.TIMED_OUT, timedRecords.single().status)
        assertEquals(DelegationPauseManager.TerminalStatus.TIMED_OUT, timed.terminalStatus)
        assertFalse(
            timedManager.submitDecision(
                timedRequest.requestId,
                DelegationPauseManager.PauseResponse(DelegationPauseManager.PauseDecision.APPROVE),
                origin,
            ),
        )
        assertEquals(DelegationPauseManager.TerminalStatus.TIMED_OUT, timedRecords.single().status)
    }

    @Test
    fun `user cancel and caller cancel are recorded once as cancellation`() = runTest {
        val userRecords = mutableListOf<DelegationPauseManager.TerminalRecord>()
        val userManager = DelegationPauseManager(onTerminalRecord = { userRecords += it })
        val origin = origin()
        val userRequest = pause("pause-cancel", "task-5", origin)
        val userWaiting = async { userManager.awaitPauseDecision(userRequest, longPolicy()) }
        eventually { userRequest.requestId in userManager.activePauses.value }

        userManager.cancelDelegation(userRequest.requestId)
        val userResponse = userWaiting.await()
        userManager.cancelDelegation(userRequest.requestId)

        assertEquals(DelegationPauseManager.TerminalStatus.CANCELLED, userRecords.single().status)
        assertEquals(DelegationPauseManager.TerminalStatus.CANCELLED, userResponse.terminalStatus)
        assertEquals(DelegationCallState.CANCELLED, userResponse.delegationCallState())

        val callerRecords = mutableListOf<DelegationPauseManager.TerminalRecord>()
        val callerManager = DelegationPauseManager(onTerminalRecord = { callerRecords += it })
        val callerRequest = pause("pause-caller-cancel", "task-6", origin)
        val callerWaiting = async { callerManager.awaitPauseDecision(callerRequest, longPolicy()) }
        eventually { callerRequest.requestId in callerManager.activePauses.value }

        callerWaiting.cancel(CancellationException("caller cancelled"))
        var rethrown = false
        try {
            callerWaiting.await()
        } catch (error: CancellationException) {
            rethrown = true
        }

        assertTrue(rethrown)
        assertEquals(DelegationPauseManager.TerminalStatus.CANCELLED, callerRecords.single().status)
        assertFalse(
            callerManager.submitDecision(
                callerRequest.requestId,
                DelegationPauseManager.PauseResponse(DelegationPauseManager.PauseDecision.APPROVE),
                origin,
            ),
        )
    }

    @Test
    fun `revocation requires the bound identity and is distinct from cancellation`() = runTest {
        val records = mutableListOf<DelegationPauseManager.TerminalRecord>()
        val manager = DelegationPauseManager(onTerminalRecord = { records += it })
        val origin = origin()
        val request = pause("pause-revoke", "task-7", origin)
        val waiting = async { manager.awaitPauseDecision(request, longPolicy()) }
        eventually { request.requestId in manager.activePauses.value }

        assertFalse(manager.revokeDelegation(request.requestId, origin.copy(sessionId = "other")))
        assertFalse(manager.isCancelled(request.requestId))
        assertTrue(records.isEmpty())

        assertTrue(manager.revokeDelegation(request.requestId, origin))
        val response = waiting.await()

        assertEquals(DelegationPauseManager.TerminalStatus.REVOKED, records.single().status)
        assertEquals(DelegationPauseManager.TerminalStatus.REVOKED, response.terminalStatus)
        assertEquals(DelegationCallState.POLICY_BLOCKED, response.delegationCallState())
        assertFalse(manager.revokeDelegation(request.requestId, origin))
        manager.clearCancellation(request.requestId)
        assertTrue(manager.isCancelled(request.requestId))
        assertFalse(manager.clearRevocation(request.requestId, origin.copy(sessionId = "other")))
        assertTrue(manager.isCancelled(request.requestId))
        assertFalse(
            manager.submitDecision(
                request.requestId,
                DelegationPauseManager.PauseResponse(DelegationPauseManager.PauseDecision.APPROVE),
                origin,
            ),
        )
        assertEquals(DelegationPauseManager.TerminalStatus.REVOKED, records.single().status)
    }

    @Test
    fun `later revocation cannot rewrite approval and blocks a reused delegation id`() = runTest {
        val records = mutableListOf<DelegationPauseManager.TerminalRecord>()
        val manager = DelegationPauseManager(onTerminalRecord = { records += it })
        val origin = origin()
        val request = pause("pause-approved", "task-8", origin)
        val waiting = async { manager.awaitPauseDecision(request, longPolicy()) }
        eventually { request.requestId in manager.activePauses.value }
        assertTrue(
            manager.submitDecision(
                request.requestId,
                DelegationPauseManager.PauseResponse(DelegationPauseManager.PauseDecision.APPROVE),
                origin,
            ),
        )
        waiting.await()

        assertFalse(manager.revokeDelegation(request.requestId, origin))
        assertEquals(DelegationPauseManager.TerminalStatus.APPROVED, records.single().status)
        assertTrue(manager.isCancelled(request.requestId))

        val reused = pause("pause-reused", "task-8/child", origin).copy(
            parentRequestId = request.requestId,
        )
        val blocked = manager.awaitPauseDecision(reused, longPolicy())
        assertEquals(DelegationPauseManager.TerminalStatus.REVOKED, blocked.terminalStatus)
        assertEquals(
            listOf(
                DelegationPauseManager.TerminalStatus.APPROVED,
                DelegationPauseManager.TerminalStatus.REVOKED,
            ),
            records.map { it.status },
        )
    }

    @Test
    fun `terminal query after restart is read only and cannot restore approval`() = runTest {
        val records = mutableListOf<DelegationPauseManager.TerminalRecord>()
        val original = DelegationPauseManager(onTerminalRecord = { records += it })
        val origin = origin()
        val request = pause("pause-restart", "task-9", origin)
        val waiting = async { original.awaitPauseDecision(request, longPolicy()) }
        eventually { request.requestId in original.activePauses.value }
        assertTrue(
            original.submitDecision(
                request.requestId,
                DelegationPauseManager.PauseResponse(DelegationPauseManager.PauseDecision.APPROVE),
                origin,
            ),
        )
        waiting.await()

        val restartedRecords = mutableListOf<DelegationPauseManager.TerminalRecord>()
        val restarted = DelegationPauseManager(onTerminalRecord = { restartedRecords += it })

        assertNull(restarted.terminalRecord(request.requestId))
        assertTrue(restarted.activePauses.value.isEmpty())
        assertTrue(restartedRecords.isEmpty())
        assertEquals(DelegationPauseManager.TerminalStatus.APPROVED, records.single().status)

        var refusedReplay = false
        try {
            original.awaitPauseDecision(request, longPolicy())
        } catch (error: IllegalStateException) {
            refusedReplay = true
        }
        assertTrue(refusedReplay)
        assertEquals(1, records.size)
    }

    @Test(timeout = 15_000L)
    fun `durable pause terminal survives restart without restoring execution authority`() = runBlocking {
        val directory = Files.createTempDirectory("delegation-pause-terminal").toFile()
        try {
            val journal = WorkflowJournal(directory)
            val first = DelegationPauseManager(terminalJournal = journal)
            val origin = origin()
            val request = pause("pause-durable", "task-durable", origin)
            val waiting = async(start = CoroutineStart.UNDISPATCHED) {
                first.awaitPauseDecision(request, longPolicy())
            }
            first.activePauses.first { request.requestId in it }

            assertTrue(
                first.submitDecisionAndRecord(
                    request.requestId,
                    DelegationPauseManager.PauseResponse(DelegationPauseManager.PauseDecision.APPROVE),
                    origin,
                ),
            )
            waiting.await()

            val restarted = DelegationPauseManager(terminalJournal = journal)
            val stored = restarted.queryTerminalRecord(request.requestId, origin)
            assertEquals(DelegationPauseManager.TerminalStatus.APPROVED, stored?.status)
            assertTrue(restarted.activePauses.value.isEmpty())
            assertNull(restarted.queryTerminalRecord(request.requestId, origin.copy(sessionId = "other")))
            assertFalse(
                restarted.submitDecisionAndRecord(
                    request.requestId,
                    DelegationPauseManager.PauseResponse(DelegationPauseManager.PauseDecision.APPROVE),
                    origin.copy(sessionId = "other"),
                ),
            )
            assertFalse(
                restarted.submitDecisionAndRecord(
                    request.requestId,
                    DelegationPauseManager.PauseResponse(DelegationPauseManager.PauseDecision.REJECT),
                    origin,
                ),
            )

            var refusedReplay = false
            try {
                restarted.awaitPauseDecision(request, longPolicy())
            } catch (error: IllegalStateException) {
                refusedReplay = true
            }
            assertTrue(refusedReplay)
            assertTrue(restarted.activePauses.value.isEmpty())
            assertEquals(DelegationPauseManager.TerminalStatus.APPROVED, stored?.status)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test(timeout = 15_000L)
    fun `durable submit rejects a different bound origin and writes only the winner`() = runBlocking {
        val directory = Files.createTempDirectory("delegation-pause-origin").toFile()
        try {
            val journal = WorkflowJournal(directory)
            val manager = DelegationPauseManager(terminalJournal = journal)
            val origin = origin()
            val request = pause("pause-origin", "task-origin", origin)
            val waiting = async(start = CoroutineStart.UNDISPATCHED) {
                manager.awaitPauseDecision(request, longPolicy())
            }
            manager.activePauses.first { request.requestId in it }

            assertFalse(
                manager.submitDecisionAndRecord(
                    request.requestId,
                    DelegationPauseManager.PauseResponse(DelegationPauseManager.PauseDecision.APPROVE),
                    origin.copy(sessionId = "other"),
                ),
            )
            assertNull(manager.queryTerminalRecord(request.requestId, origin))
            assertTrue(
                manager.submitDecisionAndRecord(
                    request.requestId,
                    DelegationPauseManager.PauseResponse(DelegationPauseManager.PauseDecision.REJECT),
                    origin,
                ),
            )
            waiting.await()
            assertEquals(
                DelegationPauseManager.TerminalStatus.REJECTED,
                manager.queryTerminalRecord(request.requestId, origin)?.status,
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `terminal cache stays bounded while recent results remain readable`() = runTest {
        val manager = DelegationPauseManager()
        val origin = origin()
        repeat(260) { index ->
            val request = pause("pause-bounded-$index", "task-$index", origin)
            val waiting = async(start = CoroutineStart.UNDISPATCHED) {
                manager.awaitPauseDecision(request, longPolicy())
            }
            assertTrue(
                manager.submitDecision(
                    request.requestId,
                    DelegationPauseManager.PauseResponse(DelegationPauseManager.PauseDecision.APPROVE),
                    origin,
                ),
            )
            waiting.await()
        }

        assertNull(manager.terminalRecord("pause-bounded-0"))
        assertEquals(
            DelegationPauseManager.TerminalStatus.APPROVED,
            manager.terminalRecord("pause-bounded-259")?.status,
        )
    }

    private fun origin() = DelegationOrigin(
        surface = DelegationOrigin.Surface.CHAT,
        sessionId = "session",
        assistantId = "assistant",
        turnId = "turn",
        anchorMessageId = "message",
        runId = "run",
    )

    private fun pause(
        requestId: String,
        taskId: String,
        origin: DelegationOrigin?,
    ) = DelegationPauseManager.PauseRequest(
        requestId = requestId,
        taskId = taskId,
        taskTitle = "task",
        taskDescription = "description",
        targetType = "assistant",
        targetName = "assistant",
        reason = "reason",
        origin = origin,
    )

    private fun longPolicy() = DelegationPauseManager.PausePolicy(autoTimeoutSec = 60)

    private suspend fun eventually(condition: () -> Boolean) {
        repeat(10) {
            if (condition()) return
            delay(1)
        }
        assertTrue("condition was not reached", condition())
    }
}
