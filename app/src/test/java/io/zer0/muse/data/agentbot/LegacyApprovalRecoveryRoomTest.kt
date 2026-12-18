package io.zer0.muse.data.agentbot

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MessageFtsDdl
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.tools.SubagentRunner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, manifest = Config.NONE)
class LegacyApprovalRecoveryRoomTest {
    @get:Rule
    val databaseFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var db: MuseDb
    private lateinit var repository: AgentBotRepository
    private val runner = mockk<SubagentRunner>()
    private var clock = 1_000L
    private var space = SPACE

    @Before
    fun openFixture() {
        context = object : ContextWrapper(ApplicationProvider.getApplicationContext()) {
            override fun getDatabasePath(name: String): File = File(databaseFolder.root, name)
        }
        openDatabase()
    }

    @After
    fun closeFixture() {
        db.close()
    }

    @Test
    fun committedApprovalBeforeWakeSurvivesTwoRestartsWithoutDispatch() = runTest {
        val fixture = waitingTask()
        val interrupted = ApprovalService(repository, now = { clock }, onSettled = { _, _, _, _ ->
            throw CancellationException("after approval CAS and before wake")
        })
        try {
            interrupted.approve(fixture.approval.approvalId, HASH, VERSION)
            error("The wake callback should have been interrupted")
        } catch (interruptedWake: CancellationException) {
            assertEquals("after approval CAS and before wake", interruptedWake.message)
        }
        assertEquals(ApprovalStatus.APPROVED, repository.getApproval(fixture.approval.approvalId)?.status)
        assertEquals(BotTaskStatus.WAITING_APPROVAL, repository.getTask(fixture.task.taskId)?.status)
        assertNull(resolution(fixture))

        repeat(2) {
            reopen()
            val scheduler = scheduler(backgroundScope)
            scheduler.reconcileAfterRestart()
            scheduler.tick()
            assertRecovered(fixture, ApprovalStatus.APPROVED)
        }
        coVerify(exactly = 0) { runner.run(any(), any()) }
    }

    @Test
    fun interruptedWaiterRecoversDenialTimeoutRevocationAndInvalidation() = runTest {
        val denied = waitingTask()
        val revoked = waitingTask()
        val invalidated = waitingTask()
        val expired = waitingTask()
        val service = ApprovalService(repository, now = { clock })
        service.deny(denied.approval.approvalId, "synthetic denial")
        service.cancel(revoked.approval.approvalId, "permission revoked")
        service.approve(invalidated.approval.approvalId, "changed-hash", VERSION)
        clock = expired.approval.expiresAt
        assertEquals(1, service.sweepExpired())
        for (fixture in listOf(denied, revoked, invalidated, expired)) {
            repository.closeRun(fixture.run.runId, TaskRunStatus.WAITING_APPROVAL)
        }

        reopen()
        scheduler(backgroundScope).reconcileAfterRestart()
        assertRecovered(denied, ApprovalStatus.DENIED)
        assertRecovered(revoked, ApprovalStatus.CANCELLED)
        assertRecovered(invalidated, ApprovalStatus.INVALIDATED)
        assertRecovered(expired, ApprovalStatus.EXPIRED)
        coVerify(exactly = 0) { runner.run(any(), any()) }
    }

    @Test
    fun expiredConsumedOrPotentiallyReplayedGrantsStopForVerification() = runTest {
        val expired = waitingTask()
        clock++
        val consumed = waitingTask()
        val earlierEffect = waitingTask(earlierEffect = true)
        for (fixture in listOf(expired, consumed, earlierEffect)) approve(fixture)
        val consumedRow = requireNotNull(repository.getApproval(consumed.approval.approvalId))
        db.approvalRequestDao().upsert(consumedRow.copy(decisionReason = "consumed_for_resume"))
        clock = expired.approval.expiresAt
        reopen()
        scheduler(backgroundScope).reconcileAfterRestart()
        for (fixture in listOf(expired, consumed, earlierEffect)) {
            assertEquals(BotTaskStatus.UNKNOWN, repository.getTask(fixture.task.taskId)?.status)
            assertEquals(TaskRunStatus.UNKNOWN, repository.listRuns(fixture.task.taskId).single().status)
        }
        coVerify(exactly = 0) { runner.run(any(), any()) }
    }

    @Test
    fun newerPendingRequestKeepsTheOlderDecisionFromUnblockingIt() = runTest {
        val older = waitingTask()
        approve(older)
        repository.transition(older.task.taskId, BotTaskStatusMachine.Event.RESUME_IN_PLACE)
        val previous = requireNotNull(db.taskStepDao().getById(older.approval.stepId))
        db.taskStepDao().upsert(
            previous.copy(
                sideEffect = StepSideEffect.READ_ONLY,
                status = StepExecutionStatus.SUCCEEDED,
                finishedAt = clock,
            ),
        )
        clock++
        val newer = older.copy(approval = request(older.task, older.run, 1))
        repository.closeRun(older.run.runId, TaskRunStatus.WAITING_APPROVAL)

        reopen()
        val scheduler = scheduler(backgroundScope)
        scheduler.reconcileAfterRestart()
        assertEquals(BotTaskStatus.WAITING_APPROVAL, repository.getTask(older.task.taskId)?.status)
        assertNull(resolution(older))
        ApprovalService(repository, now = { clock }).deny(newer.approval.approvalId)
        scheduler.tick()
        assertRecovered(newer, ApprovalStatus.DENIED)
        assertNull(resolution(older))
        coVerify(exactly = 0) { runner.run(any(), any()) }
    }

    @Test
    fun revisionMissingStepDeletedSourceAndDisabledBindingDoNotApplyOldDecisions() = runTest {
        val stale = waitingTask()
        val wrongStep = waitingTask()
        val deleted = waitingTask()
        val disabled = waitingTask()
        val removed = waitingTask()
        val newerRun = waitingTask()
        for (fixture in listOf(stale, wrongStep, deleted, disabled, removed, newerRun)) approve(fixture)
        repository.bumpRevision(stale.task.taskId)
        val step = requireNotNull(db.taskStepDao().getById(wrongStep.approval.stepId))
        db.taskStepDao().upsert(step.copy(baseHash = "changed-resource"))
        db.sessionDao().softDelete(deleted.task.originSessionId, clock)
        val binding = requireNotNull(repository.getBinding(disabled.task.botId))
        repository.upsertBinding(binding.copy(enabled = false))
        db.botTaskDao().deleteById(removed.task.taskId)
        db.taskRunDao().upsert(newerRun.run.copy(runId = "new-attempt", attempt = newerRun.run.attempt + 1))

        reopen()
        scheduler(backgroundScope).reconcileAfterRestart()
        for (fixture in listOf(stale, wrongStep, deleted, disabled, newerRun)) {
            assertEquals(BotTaskStatus.UNKNOWN, repository.getTask(fixture.task.taskId)?.status)
            assertNull(resolution(fixture))
        }
        assertNull(repository.getTask(removed.task.taskId))
        assertNull(resolution(removed))
        coVerify(exactly = 0) { runner.run(any(), any()) }
    }

    @Test
    fun recoveryWaitsForItsSpaceAndAnObsoleteGenerationCannotWrite() = runTest {
        val fixture = waitingTask()
        approve(fixture)
        space = "different-fixture-space"
        val scheduler = scheduler(backgroundScope)
        scheduler.reconcileAfterRestart()
        assertEquals(BotTaskStatus.WAITING_APPROVAL, repository.getTask(fixture.task.taskId)?.status)
        assertNull(resolution(fixture))

        space = SPACE
        val obsoleteGeneration = ProcessWriteGate.generation
        assertTrue(ProcessWriteGate.begin())
        try {
            scheduler.reconcileAfterRestart()
        } finally {
            ProcessWriteGate.end()
        }
        repository.recoverLegacyApproval(fixture.task.taskId, obsoleteGeneration)
        assertEquals(BotTaskStatus.WAITING_APPROVAL, repository.getTask(fixture.task.taskId)?.status)
        assertNull(resolution(fixture))
        scheduler.tick()
        assertRecovered(fixture, ApprovalStatus.APPROVED)
        coVerify(exactly = 0) { runner.run(any(), any()) }
    }

    @Test
    fun lateWakeAndRestartRaceWithoutDuplicatingAResolution() = runTest {
        val fixture = waitingTask()
        val scheduler = scheduler(backgroundScope)
        val committed = CompletableDeferred<Unit>()
        val wake = CompletableDeferred<Unit>()
        val service = ApprovalService(repository, now = { clock }, onSettled = { _, _, _, _ ->
            committed.complete(Unit)
            wake.await()
            scheduler.requestImmediateTick()
        })
        val decision = async { service.approve(fixture.approval.approvalId, HASH, VERSION) }
        committed.await()
        scheduler.reconcileAfterRestart()
        wake.complete(Unit)
        decision.await()
        scheduler.tick()
        assertRecovered(fixture, ApprovalStatus.APPROVED)
        assertFalse(repository.settleApproval(fixture.approval.approvalId, ApprovalStatus.DENIED, ApprovalService.ACTOR_USER))
        coVerify(exactly = 0) { runner.run(any(), any()) }
    }

    @Test
    fun activeWaiterKeepsItsRunAndConsumesTheCommittedApprovalOnce() = runTest {
        clock = System.currentTimeMillis()
        val task = createTask()
        val requested = CompletableDeferred<Unit>()
        val result = CompletableDeferred<SubagentRunner.ApprovalRequestResult>()
        coEvery { runner.run(any(), any()) } coAnswers {
            val params = firstArg<SubagentRunner.Params>()
            val stepId = requireNotNull(params.onToolStarted).invoke("fixture_tool", "{}")
            requested.complete(Unit)
            result.complete(
                requireNotNull(params.onApprovalRequired).invoke(
                    "fixture_tool", "call-active", "{}", stepId, clock + 60_000,
                ),
            )
            awaitCancellation()
        }
        val service = ApprovalService(repository, now = { clock })
        val scheduler = BotTaskScheduler(
            repository,
            runner,
            backgroundScope,
            BotTaskSchedulerDependencies(integrations = BotTaskSchedulerDependencies.Integrations(approvalService = service)),
        )
        scheduler.tick()
        requested.await()
        val approval = awaitApproval(task.taskId)
        val original = repository.listRuns(task.taskId).single()
        service.approve(approval.approvalId, approval.argumentsHash, approval.resourceVersion)
        scheduler.reconcileAfterRestart()

        assertEquals(SubagentRunner.ApprovalRequestResult.Approved(approval.approvalId), result.await())
        assertEquals(BotTaskStatus.RUNNING, repository.getTask(task.taskId)?.status)
        assertEquals(original.runId, repository.listRuns(task.taskId).single().runId)
        assertEquals("consumed_for_resume", repository.getApproval(approval.approvalId)?.decisionReason)
        assertEquals(1, repository.pendingEvents(task.botId).count { it.kind == BotEventKind.APPROVAL_RESOLVED })
        coVerify(exactly = 1) { runner.run(any(), any()) }
    }

    @Test
    fun explicitContinuationUsesTheRecoveredGrantOnlyWithinItsLifetime() = runTest {
        val valid = waitingTask()
        val expired = waitingTask()
        approve(valid)
        approve(expired)
        scheduler(backgroundScope).reconcileAfterRestart()
        val validRun = continueTask(valid)
        assertEquals(valid.approval.approvalId, consume(valid, validRun)?.approvalId)
        assertNull(consume(valid, validRun))
        clock = expired.approval.expiresAt
        val expiredRun = continueTask(expired)
        assertNull(consume(expired, expiredRun))
        coVerify(exactly = 0) { runner.run(any(), any()) }
    }

    private fun openDatabase() {
        db = Room.databaseBuilder(context, MuseDb::class.java, "approval.db")
            .allowMainThreadQueries()
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(MessageFtsDdl.createSql(useFts5 = false))
                }
            })
            .build()
        repository = AgentBotRepository(
            AgentBotRepositoryDaos(
                db.botTaskDao(), db.taskRunDao(), db.taskStepDao(), db.botEventDao(),
                db.approvalRequestDao(), db.publicationOutboxDao(), db.botBindingDao(),
            ),
            AgentBotRepositoryRuntime(database = db, now = { clock }, currentSpaceId = { space }),
        )
    }

    private fun reopen() {
        db.close()
        openDatabase()
    }

    private fun scheduler(scope: CoroutineScope) = BotTaskScheduler(repository, runner, scope)

    private suspend fun waitingTask(earlierEffect: Boolean = false): Fixture {
        val task = createTask()
        val run = requireNotNull(repository.claimAndOpenRun(task.taskId)).second
        if (earlierEffect) {
            val previous = repository.recordStep(
                run.runId,
                0,
                "fixture_write",
                HASH,
                VERSION,
                "",
                StepSideEffect.NO_BLIND_REPLAY,
            )
            repository.finishStep(previous, StepExecutionStatus.SUCCEEDED)
        }
        return Fixture(task, run, request(task, run, if (earlierEffect) 1 else 0))
    }

    private suspend fun createTask(): BotTaskEntity {
        val suffix = UUID.randomUUID().toString()
        val bot = "bot-$suffix"
        val session = "chat-$suffix"
        val message = "message-$suffix"
        db.assistantDao().upsert(AssistantEntity(id = bot, name = "Fixture"))
        db.sessionDao().insert(
            SessionEntity(
                id = session,
                title = "Fixture",
                assistantId = bot,
                isAgentSession = true,
                createdAt = clock,
                updatedAt = clock,
            ),
        )
        db.messageDao().upsert(
            MessageEntity(
                id = message,
                sessionId = session,
                role = "USER",
                content = "Synthetic approval",
                seq = 1L,
                createdAt = clock,
            ),
        )
        repository.ensureBinding(bot, session)
        return repository.createTask(bot, session, message, "Synthetic task", "Observe the approval")
    }

    private suspend fun request(task: BotTaskEntity, run: TaskRunEntity, index: Int): ApprovalRequestEntity {
        val step = repository.recordStep(
            run.runId,
            index,
            "fixture_tool",
            HASH,
            VERSION,
            "",
            StepSideEffect.NO_BLIND_REPLAY,
        )
        return requireNotNull(
            repository.requestApproval(
                task.taskId, run.runId, task.revision, step.stepId, "call-$index",
                step.toolName, "{}", HASH, VERSION, StepSideEffect.NO_BLIND_REPLAY, "NORMAL",
            ),
        )
    }

    private suspend fun approve(fixture: Fixture) {
        assertEquals(
            ApprovalService.Outcome.Settled(ApprovalStatus.APPROVED),
            ApprovalService(repository, now = { clock }).approve(fixture.approval.approvalId, HASH, VERSION),
        )
    }

    private suspend fun awaitApproval(taskId: String): ApprovalRequestEntity {
        while (true) {
            repository.listApprovals(taskId).singleOrNull()?.let { return it }
            kotlinx.coroutines.delay(10L)
        }
    }

    private suspend fun continueTask(fixture: Fixture): Pair<TaskRunEntity, TaskStepEntity> {
        val task = fixture.task
        assertTrue(repository.continueWithDecision(task.taskId, task.originSessionId, fixture.run.runId, task.revision, "Continue"))
        val run = requireNotNull(repository.claimAndOpenRun(task.taskId)).second
        val step = repository.recordStep(
            run.runId,
            0,
            fixture.approval.toolName,
            HASH,
            VERSION,
            "",
            StepSideEffect.NO_BLIND_REPLAY,
        )
        return run to step
    }

    private suspend fun consume(fixture: Fixture, attempt: Pair<TaskRunEntity, TaskStepEntity>): ApprovalRequestEntity? =
        repository.consumeApprovedApproval(
            fixture.task.taskId,
            attempt.first.runId,
            fixture.task.revision,
            attempt.second.stepId,
            fixture.approval.toolName,
            HASH,
            VERSION,
            StepSideEffect.NO_BLIND_REPLAY,
        )

    private suspend fun resolution(fixture: Fixture) = db.botEventDao().findByDedupeKey("approval-settled:${fixture.approval.approvalId}")

    private suspend fun assertRecovered(fixture: Fixture, status: String) {
        assertEquals(BotTaskStatus.NEEDS_USER, repository.getTask(fixture.task.taskId)?.status)
        val run = repository.listRuns(fixture.task.taskId).single()
        assertEquals(fixture.run.runId, run.runId)
        assertEquals(TaskRunStatus.WAITING_USER, run.status)
        assertEquals(status.lowercase(), resolution(fixture)?.payloadRef)
        assertEquals(1, repository.pendingEvents(fixture.task.botId).count { it.kind == BotEventKind.APPROVAL_RESOLVED })
    }

    private data class Fixture(val task: BotTaskEntity, val run: TaskRunEntity, val approval: ApprovalRequestEntity)

    private companion object {
        const val SPACE = "approval-fixture-space"
        const val HASH = "synthetic-argument-hash"
        const val VERSION = "synthetic-resource-version"
    }
}
