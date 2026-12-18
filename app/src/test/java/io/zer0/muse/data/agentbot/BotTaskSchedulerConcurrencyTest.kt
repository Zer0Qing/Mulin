package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.zer0.ai.ProviderConfigStore
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.tools.SubagentRunner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BotTaskSchedulerConcurrencyTest {

    private lateinit var db: MuseDb
    private lateinit var repository: AgentBotRepository
    private var schedulerScope: CoroutineScope? = null
    private var clock = 9_000_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .allowMainThreadQueries()
            .build()
        repository = AgentBotRepository(
            taskDao = db.botTaskDao(),
            runDao = db.taskRunDao(),
            stepDao = db.taskStepDao(),
            eventDao = db.botEventDao(),
            approvalDao = db.approvalRequestDao(),
            publicationDao = db.publicationOutboxDao(),
            bindingDao = db.botBindingDao(),
            database = db,
            now = { clock },
        )
    }

    @After
    fun tearDown() {
        schedulerScope?.cancel()
        db.close()
    }

    @Test
    fun receiptIsRecordedOnceWhenTheRunTakesTheEditedInstruction() = runTest {
        val bus = LiveMissionProgressBus()
        val scheduler = BotTaskScheduler(
            repository,
            mockk<SubagentRunner>(),
            this,
            BotTaskSchedulerDependencies(integrations = BotTaskSchedulerDependencies.Integrations(progressBus = bus)),
        )
        val (task, run) = openAttempt("steering-receipt")
        val target = TaskSteeringTarget.from(task)
        val generation = ProcessWriteGate.generation
        assertTrue(scheduler.steerTask(target, "Withdraw me", generation))
        assertTrue(scheduler.steerTask(target, "Original", generation))
        val (withdrawn, original) = requireNotNull(bus.currentSteering(target, generation)).instructions
        assertTrue(bus.updateSteer(target, generation, withdrawn, null))
        assertTrue(bus.updateSteer(target, generation, original, "Edited"))
        assertTrue(db.botEventDao().listHistoryEvents(task.taskId, task.botId, task.originSessionId).isEmpty())

        assertEquals(listOf("Edited"), scheduler.pollTaskSteering(target, generation, run.runId))
        assertTrue(scheduler.pollTaskSteering(target, generation, run.runId).isEmpty())
        repository.observeTaskHistory(task.taskId).first { history ->
            history?.entries?.any { it.event == TaskHistoryEvent.InstructionsReceived } == true
        }
        val receipt = db.botEventDao().listHistoryEvents(task.taskId, task.botId, task.originSessionId).single()
        assertEquals(BotEventKind.TASK_STEERING_RECEIVED, receipt.kind)
        assertEquals(run.runId, receipt.runId)
        assertEquals("", receipt.payloadRef)
        assertTrue(receipt.consumedAt > 0L)
    }

    @Test
    fun stopReportsWhetherTheRequestWasAcceptedAndRetainsPossibleSideEffects() = runTest {
        val scheduler = BotTaskScheduler(repository, mockk<SubagentRunner>(), this)
        val (task, run) = openAttempt("stop-effects")
        db.taskStepDao().upsert(
            TaskStepEntity(
                stepId = "possible-write",
                runId = run.runId,
                toolName = "send",
                sideEffect = StepSideEffect.NO_BLIND_REPLAY,
                status = StepExecutionStatus.SUCCEEDED,
            ),
        )
        val generation = ProcessWriteGate.generation
        assertFalse(scheduler.cancel(task, generation - 1))
        assertTrue(scheduler.cancel(task, generation))
        assertEquals(BotTaskStatus.PARTIAL, repository.getTask(task.taskId)?.status)
        assertFalse(scheduler.cancel(task, generation))
    }

    @Test
    fun concurrentTicksNeverExceedCapacityOrCreateDuplicateRuns() = runTest {
        repeat(3) { index ->
            repository.createTask(
                botId = "bot-a",
                originSessionId = "session-$index",
                requestMessageId = "message-$index",
                goal = "task-$index",
                acceptanceCriteria = "complete",
            )
        }
        val runner = mockk<SubagentRunner>()
        coEvery { runner.run(any(), any()) } coAnswers { awaitCancellation() }
        schedulerScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val scheduler = BotTaskScheduler(
            repository = repository,
            runner = runner,
            scope = requireNotNull(schedulerScope),
            dependencies = BotTaskSchedulerDependencies(
                execution = BotTaskSchedulerDependencies.Execution(maxConcurrentRuns = 2),
            ),
        )

        coroutineScope {
            listOf(async { scheduler.tick() }, async { scheduler.tick() }).awaitAll()
        }
        testScheduler.runCurrent()

        val tasks = repository.listTasks("bot-a")
        val running = tasks.filter { it.status == BotTaskStatus.RUNNING }
        var persistedRunCount = 0
        for (task in running) persistedRunCount += repository.listRuns(task.taskId).size
        assertEquals(2, running.size)
        assertEquals(2, repository.runningRuns().size)
        assertEquals(2, persistedRunCount)
        assertEquals(1, tasks.count { it.status == BotTaskStatus.WAITING_RESOURCE })
        scheduler.reconcileAfterRestart()
        assertEquals(running.map { it.taskId }.toSet(), repository.runningTasks().map { it.taskId }.toSet())
        schedulerScope?.cancel()
        testScheduler.runCurrent()
    }

    @Test
    fun restartKeepsCheckpointAndCompletedResultButDoesNotRepeatAnUncertainAttempt() = runTest {
        val runner = mockk<SubagentRunner>()
        val scheduler = BotTaskScheduler(
            repository,
            runner,
            this,
            BotTaskSchedulerDependencies(
                artifacts = BotTaskSchedulerDependencies.Artifacts(
                    applier = BotResultApplier(repository, staging = null, reviewer = BotReviewWorker()),
                ),
            ),
        )
        val (uncertain, unknownRun) = openAttempt("uncertain")
        val (checkpoint, checkpointRun) = openAttempt("checkpoint")
        val (completed, completedRun) = openAttempt("completed")
        val (missingReceipt, missingReceiptRun) = openAttempt("missing-receipt")
        val generation = ProcessWriteGate.generation
        assertTrue(repository.bindDeviceWorkflow(checkpointRun, "workflow-checkpoint", generation))
        assertTrue(repository.finishExecution(completed.taskId, completedRun.runId, completed.revision, "Verified result"))
        repository.transition(missingReceipt.taskId, BotTaskStatusMachine.Event.EXECUTE_DONE)
        repository.closeRun(missingReceiptRun.runId, TaskRunStatus.COMPLETED)

        scheduler.reconcileAfterRestart()
        scheduler.reconcileAfterRestart()

        assertEquals(BotTaskStatus.UNKNOWN, repository.getTask(uncertain.taskId)?.status)
        assertEquals(TaskRunStatus.UNKNOWN, repository.listRuns(uncertain.taskId).single().status)
        assertEquals(unknownRun.runId, repository.listRuns(uncertain.taskId).single().runId)
        assertEquals(BotTaskStatus.NEEDS_USER, repository.getTask(checkpoint.taskId)?.status)
        val parked = repository.listRuns(checkpoint.taskId).single()
        assertEquals(TaskRunStatus.WAITING_USER, parked.status)
        assertEquals("workflow-checkpoint", parked.deviceWorkflowId)
        assertEquals(BotTaskStatus.SUCCEEDED, repository.getTask(completed.taskId)?.status)
        assertEquals(completedRun.runId, repository.listRuns(completed.taskId).single().runId)
        assertEquals(BotTaskStatus.UNKNOWN, repository.getTask(missingReceipt.taskId)?.status)
        assertEquals(TaskRunStatus.COMPLETED, repository.listRuns(missingReceipt.taskId).single().status)
        coVerify(exactly = 0) { runner.run(any(), any()) }
    }

    @Test
    fun restartSettlesInterruptedCancellationAndRejectsLateToolStarts() = runTest {
        val scheduler = BotTaskScheduler(repository, mockk(), this)
        val (untouched, untouchedRun) = openAttempt("untouched")
        val (withEffect, effectRun) = openAttempt("with-effect")
        val generation = ProcessWriteGate.generation
        repository.recordStep(
            effectRun.runId, 0, "device_notify", "args", "", "", StepSideEffect.NO_BLIND_REPLAY,
            expectedRun = effectRun, generation = generation,
        )
        assertTrue(repository.requestTaskCancellation(untouched, generation))
        assertTrue(repository.requestTaskCancellation(withEffect, generation))
        val lateStep = runCatching {
            repository.recordStep(
                untouchedRun.runId, 0, "device_notify", "late-args", "", "", StepSideEffect.NO_BLIND_REPLAY,
                expectedRun = untouchedRun, generation = generation,
            )
        }
        assertTrue(lateStep.exceptionOrNull() is IllegalStateException)
        assertTrue(repository.listSteps(untouchedRun.runId).isEmpty())

        scheduler.reconcileAfterRestart()
        scheduler.reconcileAfterRestart()

        assertEquals(BotTaskStatus.CANCELLED, repository.getTask(untouched.taskId)?.status)
        assertEquals(BotTaskStatus.PARTIAL, repository.getTask(withEffect.taskId)?.status)
        assertEquals(TaskRunStatus.CANCELLED, repository.listRuns(untouched.taskId).single().status)
        assertEquals(TaskRunStatus.CANCELLED, repository.listRuns(withEffect.taskId).single().status)
        assertEquals(2, repository.pendingEvents("bot-a").count { it.kind == BotEventKind.TASK_CANCELLED })
    }

    @Test
    fun aStaleAttemptCannotChangeACompletedTaskOrCrossRestoreGeneration() = runTest {
        val (task, staleRun) = openAttempt("stale-attempt")
        val currentRun = requireNotNull(repository.openRun(task.taskId))
        val generation = ProcessWriteGate.generation
        assertTrue(repository.finishExecution(task.taskId, currentRun.runId, task.revision, "Newer result"))
        repository.transition(task.taskId, BotTaskStatusMachine.Event.REVIEW_ACCEPT)
        assertFalse(repository.reconcileInterruptedRun(staleRun, generation - 1, "stale_lease"))
        assertTrue(repository.reconcileInterruptedRun(staleRun, generation, "stale_lease"))

        assertEquals(BotTaskStatus.SUCCEEDED, repository.getTask(task.taskId)?.status)
        assertEquals(
            listOf(TaskRunStatus.COMPLETED, TaskRunStatus.UNKNOWN),
            repository.listRuns(task.taskId).map { it.status },
        )
    }

    @Test
    fun lastHourlySlotIsSharedAcrossBotsAndSurvivesARecreatedScheduler() = runTest {
        val first = queued("a", "first", priority = 10)
        val second = queued("b", "second")
        val runner = mockk<SubagentRunner>()
        coEvery { runner.run(any(), any()) } coAnswers { awaitCancellation() }
        val process = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        schedulerScope = process
        fun newScheduler() = BotTaskScheduler(
            repository,
            runner,
            process,
            BotTaskSchedulerDependencies(
                execution = BotTaskSchedulerDependencies.Execution(
                    governor = BotResourceGovernor(maxTasksPerHour = 1, now = { clock }),
                ),
            ),
        )
        val scheduler = newScheduler()
        coroutineScope {
            listOf(async { scheduler.tick() }, async { scheduler.tick() }).awaitAll()
        }
        testScheduler.runCurrent()
        assertEquals(BotTaskStatus.RUNNING, repository.getTask(first.taskId)?.status)
        assertEquals(BotTaskStatus.WAITING_RESOURCE, repository.getTask(second.taskId)?.status)
        assertTrue(repository.listRuns(second.taskId).isEmpty())
        scheduler.cancel(first.taskId)

        val restarted = newScheduler()
        restarted.reconcileAfterRestart()
        restarted.tick()
        assertTrue(repository.listRuns(second.taskId).isEmpty())
        clock += 3_600_001L
        restarted.tick()
        testScheduler.runCurrent()
        assertEquals(BotTaskStatus.RUNNING, repository.getTask(second.taskId)?.status)
        assertEquals("b", repository.listRuns(second.taskId).single().leaseOwner)
    }

    @Test
    fun leastServedBotGetsTheSecondSlotWithItsOwnModelAndScope() = runTest {
        val first = queued("a", "first", priority = 30)
        val pending = queued("a", "pending", priority = 20)
        val second = queued("b", "second", priority = 1)
        val params = mutableListOf<SubagentRunner.Params>()
        val routedBoth = CompletableDeferred<Unit>()
        val runner = mockk<SubagentRunner>()
        coEvery { runner.run(any(), any()) } coAnswers {
            params += firstArg<SubagentRunner.Params>()
            if (params.size == 2) routedBoth.complete(Unit)
            awaitCancellation()
        }
        val assistants = mockk<AssistantRepository>()
        coEvery { assistants.getById(any()) } answers {
            val bot = firstArg<String>()
            AssistantEntity(bot, bot, providerId = "provider-$bot", modelId = "model-$bot")
        }
        val config = mockk<ProviderConfigStore>()
        coEvery { config.getAllProviders() } returns listOf("a", "b").map { bot ->
            ProviderConfig(
                "provider-$bot", "Fixture $bot", type = ProviderType.OPENAI,
                apiKey = "fixture-$bot", models = listOf(Model("model-$bot", providerId = "provider-$bot")),
            )
        }
        val process = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        schedulerScope = process
        val scheduler = BotTaskScheduler(
            repository,
            runner,
            process,
            BotTaskSchedulerDependencies(
                execution = BotTaskSchedulerDependencies.Execution(governor = BotResourceGovernor(now = { clock })),
                models = BotTaskSchedulerDependencies.Models(configStore = config, assistantRepository = assistants),
            ),
        )
        scheduler.tick()
        routedBoth.await()
        assertEquals(setOf(first.taskId, second.taskId), repository.runningRuns().map { it.taskId }.toSet())
        assertTrue(repository.listRuns(pending.taskId).isEmpty())
        assertEquals(2, params.size)
        for (bot in listOf("a", "b")) {
            val routed = params.single { it.toolExecutionContext?.assistantId == bot }
            assertEquals("model-$bot", routed.modelOverride?.second?.id)
            assertEquals("provider-$bot", routed.modelOverride?.first?.id)
            assertEquals("space-$bot", routed.toolExecutionContext?.spaceId)
            assertEquals("session-$bot", routed.toolExecutionContext?.sessionId)
        }
    }

    @Test
    fun foregroundStartDeniedAndTimeoutHaveSeparateDurableReceipts() = runTest {
        val denied = queued("a", "denied")
        val runner = mockk<SubagentRunner>()
        coEvery { runner.run(any(), any()) } coAnswers { awaitCancellation() }
        val process = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        schedulerScope = process
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rejected = BotTaskScheduler(
            repository,
            runner,
            process,
            BotTaskSchedulerDependencies(
                execution = BotTaskSchedulerDependencies.Execution(
                    context = context,
                    keepAlive = { throw IllegalStateException("synthetic denial") },
                ),
            ),
        )
        rejected.tick()
        assertEquals(BotTaskStatus.FAILED, repository.getTask(denied.taskId)?.status)
        assertEquals("foreground_start_failed", repository.listRuns(denied.taskId).single().errorCode)
        coVerify(exactly = 0) { runner.run(any(), any()) }

        val timed = queued("b", "timed")
        val scheduler = BotTaskScheduler(repository, runner, process)
        scheduler.tick()
        testScheduler.runCurrent()
        scheduler.onKeepAliveLost("foreground_timeout", timedOut = true)
        repository.observeTask(timed.taskId).first { it?.status == BotTaskStatus.UNKNOWN }
        val receipt = repository.listRuns(timed.taskId).single()
        assertEquals(TaskRunStatus.TIMED_OUT, receipt.status)
        assertEquals("foreground_timeout", receipt.errorCode)
        assertEquals("foreground_timeout", repository.pendingEvents("b").single { it.kind == BotEventKind.TASK_FAILED }.payloadRef)
        assertFalse(repository.pendingEvents("a").any { it.runId == receipt.runId })
        scheduler.reconcileAfterRestart()
        assertEquals(TaskRunStatus.TIMED_OUT, repository.listRuns(timed.taskId).single().status)
    }

    @Test
    fun fakeClockDeadlineSettlesTheRunOnceAndRestartKeepsTheReceipt() = runTest {
        val task = queued("a", "clock")
        val runner = mockk<SubagentRunner>()
        coEvery { runner.run(any(), any()) } coAnswers { awaitCancellation() }
        val process = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        schedulerScope = process
        val scheduler = BotTaskScheduler(
            repository,
            runner,
            process,
            BotTaskSchedulerDependencies(
                execution = BotTaskSchedulerDependencies.Execution(
                    governor = BotResourceGovernor(maxTaskDurationMs = 1_000L, now = { clock }),
                ),
            ),
        )
        scheduler.tick()
        assertEquals(0, scheduler.sweepOverdue())
        clock += 1_001L
        assertEquals(1, scheduler.sweepOverdue())
        assertEquals(0, scheduler.sweepOverdue())
        scheduler.reconcileAfterRestart()
        assertEquals(BotTaskStatus.UNKNOWN, repository.getTask(task.taskId)?.status)
        val run = repository.listRuns(task.taskId).single()
        assertEquals(TaskRunStatus.TIMED_OUT, run.status)
        assertEquals("task_timeout", run.errorCode)
        assertEquals(1, repository.pendingEvents("a").count { it.kind == BotEventKind.TASK_FAILED })
    }

    private suspend fun queued(bot: String, label: String, priority: Int = 0): BotTaskEntity = repository.createTask(
        botId = bot,
        originSessionId = "session-$bot",
        requestMessageId = label,
        goal = "Synthetic $label",
        acceptanceCriteria = "complete",
        priority = priority,
        scopedSkillSpaceId = storedTaskSpace("space-$bot"),
    )

    private suspend fun openAttempt(label: String): Pair<BotTaskEntity, TaskRunEntity> {
        val task = repository.createTask(
            botId = "bot-a",
            originSessionId = "session-$label",
            requestMessageId = "message-$label",
            goal = label,
            acceptanceCriteria = "",
        )
        return requireNotNull(repository.claimAndOpenRun(task.taskId))
    }
}
