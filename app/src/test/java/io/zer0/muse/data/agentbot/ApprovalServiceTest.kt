package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.data.session.MuseDb
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 审批结算的语义边界。
 *
 * 三条最容易被写错、后果最严重的：
 *  - 双击批准跑两遍；
 *  - 过期被记成用户拒绝；
 *  - 参数变了还照旧批准。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ApprovalServiceTest {

    private lateinit var db: MuseDb
    private lateinit var repo: AgentBotRepository
    private lateinit var service: ApprovalService
    private var clock = 1_000L

    @Before
    fun setUp() {
        ApprovalAnswerDevice.clear()
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .allowMainThreadQueries()
            .build()
        repo = AgentBotRepository(
            taskDao = db.botTaskDao(),
            runDao = db.taskRunDao(),
            stepDao = db.taskStepDao(),
            eventDao = db.botEventDao(),
            approvalDao = db.approvalRequestDao(),
            publicationDao = db.publicationOutboxDao(),
            bindingDao = db.botBindingDao(),
            now = { clock },
        )
        service = ApprovalService(repo, now = { clock })
    }

    @After
    fun tearDown() {
        ApprovalAnswerDevice.clear()
        db.close()
    }

    /**
     * @param stepId 每个测试要传不同的值：同一步的第二次 createApproval 会复用第一张卡
     *   （V24 幂等），并行场景下会互相干扰。
     */
    private suspend fun newApproval(
        argumentsHash: String = "hash-1",
        resourceVersion: String = "v1",
        ttlMs: Long = 60_000L,
        stepId: String = "s-" + java.util.UUID.randomUUID().toString().take(8),
    ) = repo.createApproval(
        botId = "bot-1",
        originSessionId = "session-1",
        taskId = "t1",
        runId = "r1",
        stepId = stepId,
        taskRevision = 1,
        toolCallId = "c1",
        toolName = "workspace_write",
        argumentsRef = "artifact://args",
        argumentsHash = argumentsHash,
        resourceVersion = resourceVersion,
        risk = "NORMAL",
        ttlMs = ttlMs,
    )

    @Test
    fun `active approval expires at the remaining executor budget`() = runTest {
        val task = repo.createTask("deadline-bot", "session-1", "m1", "Update a file", "One edit")
        repo.transition(task.taskId, BotTaskStatusMachine.Event.START)
        val run = checkNotNull(repo.openRun(task.taskId))
        val step = repo.recordStep(run.runId, 0, "workspace_write", "hash", "base", "", "NO_BLIND_REPLAY")

        val deadline = clock + 2_000L
        val approval = checkNotNull(
            repo.requestApproval(
                task.taskId, run.runId, run.taskRevision, step.stepId, "c1", "workspace_write",
                "{}", "hash", "base", "NO_BLIND_REPLAY", "NORMAL", executionDeadlineAt = deadline,
            ),
        )

        assertEquals(deadline, approval.expiresAt)
        clock = deadline
        assertTrue(service.approve(approval.approvalId, "hash", "base") is ApprovalService.Outcome.Expired)
    }

    @Test
    fun `interrupted runs invalidate pending approvals before the original deadline`() = runTest {
        val approval = repo.createApproval(
            botId = "bot-interrupted",
            originSessionId = "session-1",
            taskId = "interrupt",
            runId = "run-interrupt",
            stepId = "step-interrupt",
            taskRevision = 1,
            toolCallId = "c1",
            toolName = "workspace_write",
            argumentsRef = "{}",
            argumentsHash = "h",
            resourceVersion = "v",
            risk = "NORMAL",
        )
        val run = TaskRunEntity(
            runId = approval.runId,
            taskId = approval.taskId,
            taskRevision = approval.taskRevision,
            status = TaskRunStatus.RUNNING,
        )
        db.taskRunDao().upsert(run)
        assertTrue(repo.reconcileInterruptedRun(run, io.zer0.common.ProcessWriteGate.generation, "interrupted"))
        assertEquals(ApprovalStatus.CANCELLED, repo.getApproval(approval.approvalId)?.status)
    }

    @Test
    fun `approving settles once`() = runTest {
        val approval = newApproval()
        val first = service.approve(approval.approvalId, "hash-1", "v1")
        assertTrue(first is ApprovalService.Outcome.Settled)
        assertEquals(ApprovalStatus.APPROVED, (first as ApprovalService.Outcome.Settled).status)

        val second = service.approve(approval.approvalId, "hash-1", "v1")
        assertTrue(
            "第二次点击不能再结算一次",
            second is ApprovalService.Outcome.AlreadySettled,
        )
    }

    @Test
    fun `duplicate approval receipt remains readable after the current scope changes`() = runTest {
        val approval = newApproval()
        assertTrue(service.approve(approval.approvalId, "hash-1", "v1") is ApprovalService.Outcome.Settled)

        val duplicate = service.approve(
            approval.approvalId,
            "later-hash",
            "later-version",
            canDecide = { false },
        )

        assertEquals(ApprovalService.Outcome.AlreadySettled(ApprovalStatus.APPROVED), duplicate)
        assertEquals(ApprovalStatus.APPROVED, repo.getApproval(approval.approvalId)?.status)
    }

    @Test
    fun `changing arguments invalidates the approval instead of executing`() = runTest {
        val approval = newApproval(argumentsHash = "hash-1")
        val outcome = service.approve(approval.approvalId, "hash-2", "v1")

        assertTrue("参数变了旧批准必须失效", outcome is ApprovalService.Outcome.Stale)
        assertEquals(
            ApprovalStatus.INVALIDATED,
            repo.getApproval(approval.approvalId)!!.status,
        )
    }

    @Test
    fun `changing resource version invalidates the approval`() = runTest {
        val approval = newApproval(resourceVersion = "v1")
        val outcome = service.approve(approval.approvalId, "hash-1", "v2")

        assertTrue(outcome is ApprovalService.Outcome.Stale)
        assertEquals(
            ApprovalStatus.INVALIDATED,
            repo.getApproval(approval.approvalId)!!.status,
        )
    }

    @Test
    fun `missing current resource version invalidates a resource-bound approval`() = runTest {
        val approval = newApproval(resourceVersion = "v1")

        val outcome = service.approve(approval.approvalId, "hash-1", "")

        assertTrue(outcome is ApprovalService.Outcome.Stale)
        assertEquals(ApprovalStatus.INVALIDATED, repo.getApproval(approval.approvalId)?.status)
    }

    @Test
    fun `approving after expiry is expired not approved`() = runTest {
        val approval = newApproval(ttlMs = 100L)
        clock = 10_000L

        val outcome = service.approve(approval.approvalId, "hash-1", "v1")
        assertTrue("过期不视为授权", outcome is ApprovalService.Outcome.Expired)
        assertEquals(
            ApprovalStatus.EXPIRED,
            repo.getApproval(approval.approvalId)!!.status,
        )
        assertEquals(
            "过期不能记成用户拒绝",
            "system",
            repo.getApproval(approval.approvalId)!!.decisionActor,
        )
    }

    @Test
    fun `denial does not need to match arguments`() = runTest {
        val approval = newApproval(argumentsHash = "hash-1")
        val outcome = service.deny(approval.approvalId, "不想让它改这个文件")

        assertTrue(outcome is ApprovalService.Outcome.Settled)
        assertEquals(ApprovalStatus.DENIED, repo.getApproval(approval.approvalId)!!.status)
    }

    @Test
    fun `denying twice reports already settled`() = runTest {
        val approval = newApproval()
        service.deny(approval.approvalId)
        val second = service.deny(approval.approvalId)
        assertTrue(second is ApprovalService.Outcome.AlreadySettled)
    }

    @Test
    fun `both choices expire at the deadline even if a scheduler sweep races them`() = runTest {
        val allow = newApproval(ttlMs = 100L)
        val deny = newApproval(ttlMs = 100L)
        val notifications = mutableListOf<Pair<String, String>>()
        val observed = ApprovalService(repo, now = { clock }, onSettled = { _, id, status, _ -> notifications += id to status })
        clock = allow.expiresAt

        val allowed = async { observed.approve(allow.approvalId, "hash-1", "v1") }
        val denied = async { observed.deny(deny.approvalId) }
        val sweep = async { observed.sweepExpired() }
        assertEquals(
            listOf(ApprovalService.Outcome.Expired(ApprovalStatus.EXPIRED), ApprovalService.Outcome.Expired(ApprovalStatus.EXPIRED)),
            awaitAll(allowed, denied),
        )
        sweep.await()
        assertEquals(2, notifications.size)
        assertEquals(setOf(allow.approvalId, deny.approvalId), notifications.map { it.first }.toSet())
        assertTrue(notifications.all { it.second == ApprovalStatus.EXPIRED })
        assertEquals(ApprovalService.ACTOR_SYSTEM, repo.getApproval(deny.approvalId)?.decisionActor)
    }

    @Test
    fun `decision write cannot cross the deadline after reading a fresh request`() = runTest {
        val approval = newApproval(ttlMs = 100L)
        val straddling = ApprovalService(repo, now = { clock.also { clock = approval.expiresAt } })

        assertEquals(ApprovalService.Outcome.Expired(ApprovalStatus.EXPIRED), straddling.deny(approval.approvalId))
        assertEquals(ApprovalStatus.EXPIRED, repo.getApproval(approval.approvalId)?.status)
    }

    @Test
    fun `overlapping decisions report the winning result and resume once`() = runTest {
        val approval = newApproval()
        val notifications = mutableListOf<String>()
        val observed = ApprovalService(repo, now = { clock }, onSettled = { _, _, status, _ -> notifications += status })
        val attempts = awaitAll(
            async { observed.approve(approval.approvalId, "hash-1", "v1") },
            async { observed.deny(approval.approvalId) },
        )
        val winner = attempts.filterIsInstance<ApprovalService.Outcome.Settled>().single()
        assertEquals(
            ApprovalService.Outcome.AlreadySettled(winner.status),
            attempts.filterIsInstance<ApprovalService.Outcome.AlreadySettled>().single(),
        )
        assertEquals(listOf(winner.status), notifications)
    }

    @Test
    fun `changed scope leaves the approval pending until a valid card decides`() = runTest {
        val approval = newApproval()
        val invalid = service.approve(approval.approvalId, "hash-1", "v1", canDecide = { false })

        assertTrue(invalid is ApprovalService.Outcome.Stale)
        assertEquals(ApprovalStatus.PENDING, repo.getApproval(approval.approvalId)?.status)
        assertEquals(ApprovalService.Outcome.Settled(ApprovalStatus.APPROVED), service.approve(approval.approvalId, "hash-1", "v1"))
    }

    @Test
    fun `a database write failure leaves the request retryable`() = runTest {
        val approval = newApproval()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER block_decision BEFORE UPDATE ON bot_approvals BEGIN SELECT RAISE(ABORT, 'test write failure'); END",
        )
        val failed = runCatching { service.deny(approval.approvalId) }
        assertTrue(failed.isFailure)
        assertEquals(ApprovalStatus.PENDING, repo.getApproval(approval.approvalId)?.status)

        db.openHelper.writableDatabase.execSQL("DROP TRIGGER block_decision")
        assertEquals(ApprovalService.Outcome.Settled(ApprovalStatus.DENIED), service.deny(approval.approvalId))
    }

    @Test
    fun `legacy approval without a deadline can still be decided`() = runTest {
        val approval = newApproval().copy(expiresAt = 0)
        db.approvalRequestDao().upsert(approval)
        clock += 100_000

        assertEquals(0, service.sweepExpired())
        assertEquals(ApprovalService.Outcome.Settled(ApprovalStatus.APPROVED), service.approve(approval.approvalId, "hash-1", "v1"))
    }

    @Test
    fun `approval on a missing record is stale not a crash`() = runTest {
        val outcome = service.approve("does-not-exist", "hash-1", "v1")
        assertTrue(outcome is ApprovalService.Outcome.Stale)
    }

    @Test
    fun `cancelling a pending approval settles it as cancelled`() = runTest {
        val approval = newApproval()
        val outcome = service.cancel(approval.approvalId)
        assertTrue(outcome is ApprovalService.Outcome.Settled)
        assertEquals(ApprovalStatus.CANCELLED, repo.getApproval(approval.approvalId)!!.status)
    }

    @Test
    fun `sweep expires overdue approvals without touching fresh ones`() = runTest {
        val stale = newApproval(ttlMs = 100L)
        val fresh = newApproval(ttlMs = 600_000L)
        clock = 10_000L

        assertEquals(1, service.sweepExpired())
        assertEquals(ApprovalStatus.EXPIRED, repo.getApproval(stale.approvalId)!!.status)
        assertEquals(
            "没过期的不该被扫掉",
            ApprovalStatus.PENDING,
            repo.getApproval(fresh.approvalId)!!.status,
        )
    }

    @Test
    fun `remote answer device is passed through only when the caller provides one`() = runTest {
        val remote = newApproval()
        assertTrue(
            service.approve(
                remote.approvalId,
                "hash-1",
                "v1",
                answerDevice = "子奇的电脑",
            ) is ApprovalService.Outcome.Settled,
        )
        assertEquals("子奇的电脑", ApprovalAnswerDevice.labelFor(remote.approvalId))

        val unnamed = newApproval()
        assertTrue(service.deny(unnamed.approvalId) is ApprovalService.Outcome.Settled)
        assertEquals("未知设备不编造", null, ApprovalAnswerDevice.labelFor(unnamed.approvalId))
    }

    @Test
    fun `two devices approving at once settle once and keep only the winner's device`() = runTest {
        val approval = newApproval()
        val attempts = awaitAll(
            async { service.approve(approval.approvalId, "hash-1", "v1", answerDevice = "手机 A") },
            async { service.approve(approval.approvalId, "hash-1", "v1", answerDevice = "电脑 B") },
        )
        val settled = attempts.filterIsInstance<ApprovalService.Outcome.Settled>().single()
        assertEquals(ApprovalStatus.APPROVED, settled.status)
        assertEquals(1, attempts.count { it is ApprovalService.Outcome.AlreadySettled })
        assertTrue(ApprovalAnswerDevice.labelFor(approval.approvalId) in setOf("手机 A", "电脑 B"))
        assertEquals(ApprovalStatus.APPROVED, repo.getApproval(approval.approvalId)?.status)
    }

    @Test
    fun `double click from the same device also settles once`() = runTest {
        val approval = newApproval()
        val first = service.approve(approval.approvalId, "hash-1", "v1", answerDevice = "手机 A")
        val second = service.approve(approval.approvalId, "hash-1", "v1", answerDevice = "手机 A")
        assertTrue(first is ApprovalService.Outcome.Settled)
        assertTrue(second is ApprovalService.Outcome.AlreadySettled)
        assertEquals("手机 A", ApprovalAnswerDevice.labelFor(approval.approvalId))
    }

    @Test
    fun `reconnecting with another pending action keeps only one local device registration`() = runTest {
        val approval = newApproval()
        assertTrue(service.approve(approval.approvalId, "hash-1", "v1", answerDevice = "手机 A") is ApprovalService.Outcome.Settled)
        // 模拟重连后同一个审批 id 再次被另一台设备尝试：不得覆盖已有设备。
        val late = service.approve(approval.approvalId, "hash-1", "v1", answerDevice = "电脑 B")
        assertTrue(late is ApprovalService.Outcome.AlreadySettled)
        assertEquals("手机 A", ApprovalAnswerDevice.labelFor(approval.approvalId))
    }

    @Test
    fun `invalidated decision does not claim an answer device`() = runTest {
        val approval = newApproval(argumentsHash = "hash-1", resourceVersion = "v1")
        val outcome = service.approve(approval.approvalId, "hash-1", "v2", answerDevice = "手机 A")
        assertTrue(outcome is ApprovalService.Outcome.Stale)
        assertNull(ApprovalAnswerDevice.labelFor(approval.approvalId))
    }

    @Test
    fun `bot can never self approve`() {
        assertFalse(
            "主 Bot 不能代替用户批准自己或子 Agent 的权限申请",
            service.canBotSelfApprove(),
        )
    }

    @Test
    fun `blank argument hash in the record does not block approval`() = runTest {
        // 有些审批（例如纯提示类）不绑参数；此时不该因为 hash 为空就拒绝。
        val approval = repo.createApproval(
            botId = "bot-1",
            originSessionId = "session-1",
            taskId = "t1",
            runId = "r1",
            stepId = "s1",
            taskRevision = 1,
            toolCallId = "c1",
            toolName = "notify",
            argumentsRef = "",
            argumentsHash = "",
            resourceVersion = "",
            risk = "SAFE",
        )
        val outcome = service.approve(approval.approvalId, "any", "")
        assertTrue(outcome is ApprovalService.Outcome.Settled)
    }
}
