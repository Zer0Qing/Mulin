package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.tools.SubagentRunner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TaskSteeringSchedulingTest {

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
        TaskSteeringOutcomeStore.reset()
    }

    @After
    fun tearDown() {
        schedulerScope?.cancel()
        db.close()
        TaskSteeringOutcomeStore.reset()
    }

    @Test
    fun `a stop request stays stopping until the active run actually ends`() = runTest {
        val runner = mockk<SubagentRunner>()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coEvery { runner.run(any(), any()) } coAnswers {
            started.complete(Unit)
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { release.await() }
            awaitCancellation()
        }
        val process = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        schedulerScope = process
        val scheduler = BotTaskScheduler(repository, runner, process)
        val task = queued("bot-a", "slow-stop")

        scheduler.tick()
        started.await()
        scheduler.cancel(task.taskId)
        testScheduler.runCurrent()

        assertEquals(BotTaskStatus.CANCEL_REQUESTED, repository.getTask(task.taskId)?.status)
        assertEquals(TaskRunStatus.RUNNING, repository.listRuns(task.taskId).single().status)
        assertTrue(repository.pendingEvents("bot-a").none { it.kind == BotEventKind.TASK_CANCELLED })

        release.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertEquals(BotTaskStatus.CANCELLED, awaitStatus(task.taskId, BotTaskStatus.CANCELLED))
        assertEquals(TaskRunStatus.CANCELLED, repository.listRuns(task.taskId).single().status)
        assertEquals(1, repository.pendingEvents("bot-a").count { it.kind == BotEventKind.TASK_CANCELLED })
    }

    @Test
    fun `approval pending neither adopts queued instructions nor allows a new step write`() = runTest {
        val bus = LiveMissionProgressBus()
        val scheduler = BotTaskScheduler(
            repository,
            mockk<SubagentRunner>(),
            this,
            BotTaskSchedulerDependencies(
                integrations = BotTaskSchedulerDependencies.Integrations(progressBus = bus),
            ),
        )
        val task = queued("bot-a", "approval-held")
        val (opened, run) = requireNotNull(repository.claimAndOpenRun(task.taskId))
        assertEquals(
            BotTaskStatus.WAITING_APPROVAL,
            repository.transition(opened.taskId, BotTaskStatusMachine.Event.WAIT_APPROVAL)?.status,
        )
        val target = TaskSteeringTarget.from(opened)
        val generation = ProcessWriteGate.generation

        assertTrue(scheduler.steerTask(target, "Wait until the approval resolves", generation))
        assertTrue(scheduler.pollTaskSteering(target, generation, run.runId).isEmpty())
        assertEquals(1, bus.currentSteering(target, generation)?.instructions?.size)
        assertTrue(
            db.botEventDao().listHistoryEvents(opened.taskId, opened.botId, opened.originSessionId).none {
                it.kind == BotEventKind.TASK_STEERING_RECEIVED
            },
        )
        assertTrue(
            runCatching {
                repository.recordStep(
                    run.runId,
                    0,
                    "write_file",
                    "args",
                    "",
                    "",
                    StepSideEffect.NO_BLIND_REPLAY,
                    expectedRun = run,
                    generation = generation,
                )
            }.isFailure,
        )
        assertTrue(repository.listSteps(run.runId).isEmpty())

        assertEquals(
            BotTaskStatus.RUNNING,
            repository.transition(opened.taskId, BotTaskStatusMachine.Event.RESUME_IN_PLACE)?.status,
        )
        assertEquals(
            listOf("Wait until the approval resolves"),
            scheduler.pollTaskSteering(target, generation, run.runId),
        )
        testScheduler.advanceUntilIdle()
        assertEquals(
            1,
            TaskSteeringOutcomeStore.outcomeFor(target, generation)
                ?.events
                ?.filterIsInstance<TaskSteeringEvent.Received>()
                ?.sumOf { it.count },
        )
        assertTrue(
            db.botEventDao().listHistoryEvents(opened.taskId, opened.botId, opened.originSessionId).any {
                it.kind == BotEventKind.TASK_STEERING_RECEIVED && it.runId == run.runId
            },
        )
    }

    @Test
    fun `cancel records queued instructions as not executed and clears the queue`() = runTest {
        val bus = LiveMissionProgressBus()
        val scheduler = BotTaskScheduler(
            repository,
            mockk<SubagentRunner>(),
            this,
            BotTaskSchedulerDependencies(
                integrations = BotTaskSchedulerDependencies.Integrations(progressBus = bus),
            ),
        )
        val task = queued("bot-a", "cancel-queue")
        val (opened, _) = requireNotNull(repository.claimAndOpenRun(task.taskId))
        val target = TaskSteeringTarget.from(opened)
        val generation = ProcessWriteGate.generation

        assertTrue(scheduler.steerTask(target, "First addition", generation))
        assertTrue(scheduler.steerTask(target, "Second addition", generation))
        assertTrue(scheduler.cancel(opened, generation))

        val notExecuted = TaskSteeringOutcomeStore.outcomeFor(target, generation)
            ?.events
            ?.filterIsInstance<TaskSteeringEvent.NotExecuted>()
            .orEmpty()
        assertEquals(listOf("First addition", "Second addition"), notExecuted.single().texts)
        assertEquals(TaskSteeringNotExecutedReason.CANCELLED, notExecuted.single().reason)
        assertNull(bus.currentSteering(target, generation))
        assertEquals(BotTaskStatus.CANCELLED, repository.getTask(opened.taskId)?.status)
    }

    @Test
    fun `revoked binding blocks new dispatch but still allows stopping the same task`() = runTest {
        val runner = mockk<SubagentRunner>()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var captured: SubagentRunner.Params? = null
        coEvery { runner.run(any(), any()) } coAnswers {
            captured = firstArg<SubagentRunner.Params>()
            started.complete(Unit)
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { release.await() }
            awaitCancellation()
        }
        val process = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        schedulerScope = process
        val scheduler = BotTaskScheduler(repository, runner, process)
        val task = queued("bot-a", "revoked-stop")

        scheduler.tick()
        started.await()
        val params = requireNotNull(captured)
        assertTrue(runCatching { params.beforeModelDispatch?.invoke() }.isSuccess)
        assertEquals(true, params.toolExecutionContext?.mayExecute?.invoke())

        db.botBindingDao().upsert(
            BotBindingEntity(
                botId = "bot-a",
                assistantId = "bot-a",
                canonicalAgentSessionId = "session-bot-a",
                enabled = false,
            ),
        )
        assertTrue(runCatching { params.beforeModelDispatch?.invoke() }.isFailure)
        assertEquals(false, params.toolExecutionContext?.mayExecute?.invoke())

        val generation = ProcessWriteGate.generation
        val current = requireNotNull(repository.getTask(task.taskId))
        assertFalse(scheduler.cancel(current.copy(originSessionId = "session-other"), generation))
        assertFalse(scheduler.cancel(current.copy(botId = "other-bot"), generation))
        assertFalse(scheduler.cancel(current.copy(revision = current.revision + 1), generation))
        assertFalse(scheduler.cancel(current, generation - 1))
        assertEquals(BotTaskStatus.RUNNING, repository.getTask(task.taskId)?.status)

        assertTrue(scheduler.cancel(current, generation))
        testScheduler.runCurrent()
        assertEquals(BotTaskStatus.CANCEL_REQUESTED, repository.getTask(task.taskId)?.status)
        release.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertEquals(BotTaskStatus.CANCELLED, awaitStatus(task.taskId, BotTaskStatus.CANCELLED))
    }

    @Test
    fun `revoking the binding or assistant turns session validity off`() = runTest {
        db.sessionDao().insert(
            SessionEntity(
                id = "session-bot-a",
                title = "Agent",
                createdAt = 1,
                updatedAt = 1,
                assistantId = "bot-a",
                isAgentSession = true,
            ),
        )
        db.assistantDao().upsert(AssistantEntity(id = "bot-a", name = "A", enabled = true))
        db.botBindingDao().upsert(
            BotBindingEntity(
                botId = "bot-a",
                assistantId = "bot-a",
                canonicalAgentSessionId = "session-bot-a",
                enabled = true,
            ),
        )
        val store = BotGoalPlanStore(db)
        assertTrue(store.validSession("bot-a", "session-bot-a"))

        db.botBindingDao().upsert(
            BotBindingEntity(
                botId = "bot-a",
                assistantId = "bot-a",
                canonicalAgentSessionId = "session-bot-a",
                enabled = false,
            ),
        )
        assertFalse(store.validSession("bot-a", "session-bot-a"))

        db.botBindingDao().upsert(
            BotBindingEntity(
                botId = "bot-a",
                assistantId = "bot-a",
                canonicalAgentSessionId = "session-bot-a",
                enabled = true,
            ),
        )
        db.assistantDao().upsert(AssistantEntity(id = "bot-a", name = "A", enabled = false))
        assertFalse(store.validSession("bot-a", "session-bot-a"))
    }

    private suspend fun queued(bot: String, label: String): BotTaskEntity = repository.createTask(
        botId = bot,
        originSessionId = "session-$bot",
        requestMessageId = label,
        goal = "Synthetic $label",
        acceptanceCriteria = "complete",
    )

    /**
     * 停止结算走 Room 的真实事务执行器，不在测试调度器里排队；
     * 只推进虚拟时间会在结算落地前就读状态，因此这里等状态本身。
     */
    private suspend fun awaitStatus(taskId: String, expected: String): String? {
        repeat(200) {
            val status = repository.getTask(taskId)?.status
            if (status == expected) return status
            Thread.sleep(10)
        }
        return repository.getTask(taskId)?.status
    }
}
