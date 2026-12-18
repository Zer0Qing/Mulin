package io.zer0.muse.tools

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class TeamBatchOrchestrationContractTest {

    @Test
    fun `partitionToolBatch caps parallel reads and strictly serializes writes`() {
        val calls = listOf(
            ScheduledToolCall("c1", "read_file", ToolCallAccessMode.READ_ONLY, "src/a.kt"),
            ScheduledToolCall("c2", "read_file", ToolCallAccessMode.READ_ONLY, "src/b.kt"),
            ScheduledToolCall("c3", "read_file", ToolCallAccessMode.READ_ONLY, "src/c.kt"),
            ScheduledToolCall("c4", "write_file", ToolCallAccessMode.WRITE, "src/dir/x.kt"),
            ScheduledToolCall("c5", "write_file", ToolCallAccessMode.WRITE, "src/dir/y.kt"),
            ScheduledToolCall("c6", "read_file", ToolCallAccessMode.READ_ONLY, "src/d.kt"),
            ScheduledToolCall("c7", "read_file", ToolCallAccessMode.READ_ONLY, "src/e.kt"),
        )

        val waves = partitionToolBatch(calls, maxParallelReads = 2)

        assertEquals(5, waves.size)
        assertEquals(ToolWaveMode.PARALLEL_READ, waves[0].mode)
        assertTrue(waves[0].parallelizable)
        assertEquals(listOf("c1", "c2"), waves[0].calls.map { it.callId })

        assertEquals(ToolWaveMode.PARALLEL_READ, waves[1].mode)
        assertEquals(listOf("c3"), waves[1].calls.map { it.callId })

        assertEquals(ToolWaveMode.SERIAL, waves[2].mode)
        assertFalse(waves[2].parallelizable)
        assertEquals(listOf("c4"), waves[2].calls.map { it.callId })

        assertEquals(ToolWaveMode.SERIAL, waves[3].mode)
        assertEquals(listOf("c5"), waves[3].calls.map { it.callId })

        assertEquals(ToolWaveMode.PARALLEL_READ, waves[4].mode)
        assertTrue(waves[4].parallelizable)
        assertEquals(listOf("c6", "c7"), waves[4].calls.map { it.callId })
    }

    @Test
    fun `executeToolBatch runs reads in parallel serializes writes preserves order and enforces approval`() = runBlocking {
        val bothReadsEntered = CompletableDeferred<Unit>()
        val readEnteredCount = AtomicInteger(0)
        val writeOrder = mutableListOf<String>()
        val activeWrites = AtomicInteger(0)
        val maxConcurrentWrites = AtomicInteger(0)

        val calls = listOf(
            ScheduledToolCall("r1", "read_file", ToolCallAccessMode.READ_ONLY, "docs/one.md"),
            ScheduledToolCall("r2", "read_file", ToolCallAccessMode.READ_ONLY, "docs/two.md"),
            ScheduledToolCall("w1", "write_file", ToolCallAccessMode.WRITE, "src/out/a.kt"),
            ScheduledToolCall(
                callId = "w2",
                toolName = "write_file",
                accessMode = ToolCallAccessMode.WRITE,
                resourceKey = "src/out/b.kt",
                approvalGate = ToolCallApprovalGate.REQUIRED_UNAPPROVED,
            ),
            ScheduledToolCall("w3", "write_file", ToolCallAccessMode.WRITE, "src/out/c.kt"),
            ScheduledToolCall("r3", "read_file", ToolCallAccessMode.READ_ONLY, "docs/fail.md"),
        )

        val outcomes = withTimeout(5_000L) {
            executeToolBatch(calls, maxParallelReads = 2) { call ->
                when (call.callId) {
                    "r1", "r2" -> {
                        if (readEnteredCount.incrementAndGet() == 2) {
                            bothReadsEntered.complete(Unit)
                        }
                        bothReadsEntered.await()
                        "ok:${call.callId}"
                    }
                    "w1", "w3" -> {
                        val concurrent = activeWrites.incrementAndGet()
                        maxConcurrentWrites.accumulateAndGet(concurrent) { prev, curr -> maxOf(prev, curr) }
                        writeOrder += call.callId
                        activeWrites.decrementAndGet()
                        "written:${call.callId}"
                    }
                    "r3" -> throw IllegalStateException("read failed")
                    else -> error("Unexpected call executed: ${call.callId}")
                }
            }
        }

        assertEquals(listOf("r1", "r2", "w1", "w2", "w3", "r3"), outcomes.map { it.callId })
        assertEquals(1, maxConcurrentWrites.get())
        assertEquals(listOf("w1", "w3"), writeOrder)
        assertTrue(outcomes[0] is ToolCallExecutionOutcome.Succeeded)
        assertTrue(outcomes[1] is ToolCallExecutionOutcome.Succeeded)
        assertTrue(outcomes[2] is ToolCallExecutionOutcome.Succeeded)
        assertTrue(outcomes[3] is ToolCallExecutionOutcome.ApprovalBlocked)
        assertTrue(outcomes[4] is ToolCallExecutionOutcome.Succeeded)
        val failedOutcome = outcomes[5] as? ToolCallExecutionOutcome.Failed
            ?: error("Expected Failed outcome at index 5")
        assertEquals("read failed", failedOutcome.reason)
    }

    @Test
    fun `hasDirectoryOrResourceConflict detects same directory ancestor and disjoint paths`() {
        assertTrue(hasDirectoryOrResourceConflict("app/src/a.kt", "app/src/b.kt"))
        assertTrue(hasDirectoryOrResourceConflict("app/src", "app/src/nested/c.kt"))
        assertTrue(hasDirectoryOrResourceConflict("app\\src\\a.kt", "app/src/a.kt"))
        assertTrue(hasDirectoryOrResourceConflict("", "app/src/a.kt"))
        assertFalse(hasDirectoryOrResourceConflict("app/dirA/a.kt", "app/dirB/b.kt"))
    }

    @Test
    fun `SubagentConcurrencyLimiter exposes RUNNING QUEUED CANCELLED COMPLETED states and releases slots`() = runBlocking {
        val limiter = SubagentConcurrencyLimiter(maxConcurrent = 1, maxTotalDispatches = 10)
        val t1Started = CompletableDeferred<Unit>()
        val releaseT1 = CompletableDeferred<Unit>()
        val t3Started = CompletableDeferred<Unit>()
        var t2Executed = false

        val job1 = launch(Dispatchers.Default) {
            val res = limiter.submit("t1", "first") {
                t1Started.complete(Unit)
                releaseT1.await()
                "done-1"
            }
            assertEquals(SubagentExecutionResult.Completed("t1", "done-1"), res)
        }
        withTimeout(3_000L) { t1Started.await() }
        assertEquals(SubagentTaskState.RUNNING, limiter.stateOf("t1"))

        val job2 = launch(Dispatchers.Default) {
            val res = limiter.submit("t2", "second") {
                t2Executed = true
                "done-2"
            }
            assertEquals(SubagentExecutionResult.Cancelled("t2"), res)
        }
        val job3 = launch(Dispatchers.Default) {
            val res = limiter.submit("t3", "third") {
                t3Started.complete(Unit)
                "done-3"
            }
            assertEquals(SubagentExecutionResult.Completed("t3", "done-3"), res)
        }

        // Wait until both t2 and t3 are queued behind t1.
        withTimeout(3_000L) {
            while (limiter.snapshot().queuedIds.size < 2) {
                kotlinx.coroutines.delay(10)
            }
        }
        val midSnapshot = limiter.snapshot()
        assertEquals(listOf("t1"), midSnapshot.runningIds)
        assertEquals(SubagentTaskState.QUEUED, midSnapshot.tasks["t2"]?.state)
        assertEquals(SubagentTaskState.QUEUED, midSnapshot.tasks["t3"]?.state)

        // Cancel queued task t2 and verify it never executes.
        assertTrue(limiter.cancel("t2"))
        assertEquals(SubagentTaskState.CANCELLED, limiter.stateOf("t2"))
        assertEquals(1, limiter.snapshot().tasks["t3"]?.queuePosition)

        releaseT1.complete(Unit)
        withTimeout(3_000L) { t3Started.await() }
        job1.join()
        job2.join()
        job3.join()

        assertFalse(t2Executed)
        assertEquals(SubagentTaskState.COMPLETED, limiter.stateOf("t1"))
        assertEquals(SubagentTaskState.CANCELLED, limiter.stateOf("t2"))
        assertEquals(SubagentTaskState.COMPLETED, limiter.stateOf("t3"))
        assertTrue(limiter.snapshot().runningIds.isEmpty())
        assertTrue(limiter.snapshot().queuedIds.isEmpty())
    }

    @Test
    fun `SubagentConcurrencyLimiter cancels running task and promotes queued waiter`() = runBlocking {
        val limiter = SubagentConcurrencyLimiter(maxConcurrent = 1, maxTotalDispatches = 2)
        val started = CompletableDeferred<Unit>()
        val neverFinishes = CompletableDeferred<Unit>()

        val runningJob = launch(Dispatchers.Default) {
            val result = limiter.submit("run-1") {
                started.complete(Unit)
                neverFinishes.await()
                "never"
            }
            assertEquals(SubagentExecutionResult.Cancelled("run-1"), result)
        }
        withTimeout(3_000L) { started.await() }

        val waiterJob = launch(Dispatchers.Default) {
            val result = limiter.submit("run-2") { "recovered" }
            assertEquals(SubagentExecutionResult.Completed("run-2", "recovered"), result)
        }
        withTimeout(3_000L) {
            while (limiter.stateOf("run-2") != SubagentTaskState.QUEUED) {
                kotlinx.coroutines.delay(10)
            }
        }

        assertTrue(limiter.cancel("run-1"))
        runningJob.join()
        waiterJob.join()

        assertEquals(SubagentTaskState.CANCELLED, limiter.stateOf("run-1"))
        assertEquals(SubagentTaskState.COMPLETED, limiter.stateOf("run-2"))

        val rejected = limiter.submit("run-3") { "overflow" }
        assertTrue(rejected is SubagentExecutionResult.RejectedLimitExceeded)
    }

    @Test
    fun `TeamBatchResumePlanner reuses verified read-only steps and reruns only changed or downstream steps`() {
        val budget = TeamStepBudget(maxTokens = 4_000, timeoutMs = 30_000L)
        val specs = listOf(
            TeamStepSpec("s1", "analyst", "digest-1", "repo:docs", budget, ToolCallAccessMode.READ_ONLY, "docs/a.md"),
            TeamStepSpec("s2", "coder", "digest-2-updated", "repo:src", budget, ToolCallAccessMode.READ_ONLY, "src/a.kt", dependsOn = listOf("s1")),
            TeamStepSpec("s3", "writer", "digest-3", "repo:src", budget, ToolCallAccessMode.WRITE, "src/out/b.kt", dependsOn = listOf("s2")),
            TeamStepSpec("s4", "auditor", "digest-4", "repo:tests", budget, ToolCallAccessMode.READ_ONLY, "test/a.kt"),
        )
        val journal = TeamBatchJournal(
            batchId = "batch-42",
            records = mapOf(
                "s1" to TeamStepJournalRecord("s1", "digest-1", "repo:docs", budget, listOf("art://s1"), verifiedByReviewer = true, status = TeamStepStatus.COMPLETED),
                "s2" to TeamStepJournalRecord("s2", "digest-2-old", "repo:src", budget, listOf("art://s2"), verifiedByReviewer = true, status = TeamStepStatus.COMPLETED),
                "s3" to TeamStepJournalRecord("s3", "digest-3", "repo:src", budget, listOf("art://s3"), verifiedByReviewer = true, status = TeamStepStatus.COMPLETED, receiptId = "rcpt-3"),
                "s4" to TeamStepJournalRecord("s4", "digest-4", "repo:tests", budget, listOf("art://s4"), verifiedByReviewer = true, status = TeamStepStatus.COMPLETED),
            ),
        )

        val plan = TeamBatchResumePlanner.planResume("batch-42", specs, journal) as? TeamBatchResumePlan.Ready
            ?: error("Expected Ready resume plan")

        assertEquals(listOf("s1", "s4"), plan.stepsToReuse)
        assertEquals(listOf("s2", "s3"), plan.stepsToRerun)
        val byId = plan.decisions.associateBy { it.stepId }
        assertEquals(StepResumeReason.VERIFIED_READ_ONLY_REUSE, byId["s1"]?.reason)
        assertEquals(listOf("art://s1"), byId["s1"]?.reusedArtifactRefs)
        assertEquals(StepResumeReason.INPUT_DIGEST_CHANGED, byId["s2"]?.reason)
        assertEquals(StepResumeReason.UPSTREAM_RERUN, byId["s3"]?.reason)
        assertEquals(StepResumeReason.VERIFIED_READ_ONLY_REUSE, byId["s4"]?.reason)
        assertEquals(listOf(listOf("s2"), listOf("s3")), plan.executionWaves)
    }

    @Test
    fun `TeamBatchResumePlanner enforces reviewer verification write receipts and reports corrupted journals`() {
        val budget = TeamStepBudget(maxTokens = 2_000, timeoutMs = 15_000L)
        val specs = listOf(
            TeamStepSpec("unverified", "m1", "d1", "scope", budget, ToolCallAccessMode.READ_ONLY, "a.md"),
            TeamStepSpec("write-no-receipt", "m2", "d2", "scope", budget, ToolCallAccessMode.WRITE, "out/x.kt"),
            TeamStepSpec("write-with-receipt", "m3", "d3", "scope", budget, ToolCallAccessMode.WRITE, "out/y.kt"),
        )
        val journal = TeamBatchJournal(
            batchId = "batch-verify",
            records = mapOf(
                "unverified" to TeamStepJournalRecord("unverified", "d1", "scope", budget, listOf("art://1"), verifiedByReviewer = false, status = TeamStepStatus.COMPLETED),
                "write-no-receipt" to TeamStepJournalRecord("write-no-receipt", "d2", "scope", budget, listOf("art://2"), verifiedByReviewer = true, status = TeamStepStatus.COMPLETED, receiptId = null),
                "write-with-receipt" to TeamStepJournalRecord("write-with-receipt", "d3", "scope", budget, listOf("art://3"), verifiedByReviewer = true, status = TeamStepStatus.COMPLETED, receiptId = "rcpt-ok"),
            ),
        )

        val plan = TeamBatchResumePlanner.planResume("batch-verify", specs, journal) as? TeamBatchResumePlan.Ready
            ?: error("Expected Ready resume plan")
        assertEquals(listOf("write-with-receipt"), plan.stepsToReuse)
        assertEquals(listOf("unverified", "write-no-receipt"), plan.stepsToRerun)
        val byId = plan.decisions.associateBy { it.stepId }
        assertEquals(StepResumeReason.UNVERIFIED_BY_REVIEWER, byId["unverified"]?.reason)
        assertEquals(StepResumeReason.MISSING_WRITE_RECEIPT, byId["write-no-receipt"]?.reason)
        assertEquals(StepResumeReason.VERIFIED_RECEIPT_REUSE, byId["write-with-receipt"]?.reason)

        val corrupted = TeamBatchResumePlanner.planResume(
            batchId = "batch-bad",
            specs = specs,
            journal = TeamBatchJournal("batch-bad", emptyMap(), corruptedReason = "truncated JSON checksum mismatch"),
        )
        val corruptedPlan = corrupted as? TeamBatchResumePlan.CorruptedJournal
            ?: error("Expected CorruptedJournal plan")
        assertTrue(corruptedPlan.actionableHint.contains("truncated JSON checksum mismatch"))
    }

    @Test
    fun `TeamInternalChannelGuard blocks removed members from internal messages while isolating bridge permissions`() {
        val guard = TeamInternalChannelGuard(teamId = "team-alpha")
        guard.addMember("alice", joinedAtSequence = 1L)
        guard.addMember("bob", joinedAtSequence = 1L)
        guard.setExternalBridgePermission("bob", granted = true)

        val earlyMsg = TeamInternalMessage("m1", "team-alpha", sequence = 2L, senderId = "alice", body = "plan")
        assertEquals(TeamChannelAccessDecision.Allowed, guard.canAccessInternalMessage("bob", earlyMsg))
        assertEquals(TeamChannelAccessDecision.Allowed, guard.canUseExternalBridge("bob"))

        guard.removeMember("bob", removedAtSequence = 3L)

        val laterMsg = TeamInternalMessage("m2", "team-alpha", sequence = 4L, senderId = "alice", body = "secret update")
        val readDecision = guard.canAccessInternalMessage("bob", laterMsg) as? TeamChannelAccessDecision.Denied
            ?: error("Expected Denied read decision")
        assertEquals(TeamChannelDenyReason.MEMBER_REMOVED, readDecision.reason)

        val postDecision = guard.canPostInternalMessage("bob") as? TeamChannelAccessDecision.Denied
            ?: error("Expected Denied post decision")
        assertEquals(TeamChannelDenyReason.MEMBER_REMOVED, postDecision.reason)

        // External bridge grant remains tracked independently from internal team membership.
        assertEquals(TeamChannelAccessDecision.Allowed, guard.canUseExternalBridge("bob"))
        guard.setExternalBridgePermission("bob", granted = false)
        assertNotNull(guard.removedAtSequence("bob"))
        assertTrue(guard.canUseExternalBridge("bob") is TeamChannelAccessDecision.Denied)
        assertEquals(TeamChannelAccessDecision.Allowed, guard.canAccessInternalMessage("alice", laterMsg))
    }
}
