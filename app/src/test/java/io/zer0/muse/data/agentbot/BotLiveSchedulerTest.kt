package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.MessageFtsDdl
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.tools.BotLiveRunControl
import io.zer0.muse.tools.BotLiveYield
import io.zer0.muse.tools.SubagentRunner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.uuid.Uuid

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BotLiveSchedulerTest {
    private lateinit var db: MuseDb
    private lateinit var repository: AgentBotRepository
    private lateinit var sessions: SessionRepository
    private val ledger get() = requireNotNull(repository.liveLedger)
    private val runner = mockk<SubagentRunner>()
    private var activeSpace = SPACE

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        BotLiveFeatures.initialize(context)
        BotLiveFeatures.setEnabled(BOT, true)
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .allowMainThreadQueries()
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(MessageFtsDdl.createSql(useFts5 = false))
                }
            })
            .build()
        sessions = SessionRepository(
            sessionDao = db.sessionDao(),
            messageDao = db.messageDao(),
            database = db,
            context = context,
            messageImageStore = MessageImageStore(File(context.cacheDir, "live-scheduler-fixtures")),
        )
        repository = newRepository()
    }

    @After
    fun tearDown() {
        BotLiveFeatures.setEnabled(BOT, false)
        db.close()
    }

    @Test
    fun queuedPauseAndResumeCanBeDrivenWithoutAChatWake() = runTest {
        val task = createTask()
        val entered = CompletableDeferred<Unit>()
        coEvery { runner.run(any(), any()) } coAnswers {
            entered.complete(Unit)
            awaitCancellation()
        }
        val scheduler = scheduler(backgroundScope)
        control(task, BotLiveCommandKind.PAUSE)
        scheduler.tick()

        assertEquals(BotLivePhase.PAUSED, ledger.get(task)?.phase)
        assertTrue(repository.listRuns(task).isEmpty())
        coVerify(exactly = 0) { runner.run(any(), any()) }

        control(task, BotLiveCommandKind.RESUME)
        scheduler.wakeLiveTask(task)
        scheduler.wakeLiveTask(task)
        scheduler.tick()
        entered.await()
        scheduler.tick()

        assertEquals(BotLivePhase.RUNNING, ledger.get(task)?.phase)
        assertEquals(1, repository.listRuns(task).size)
    }

    @Test
    fun pauseWaitsForExecutorCleanupThenOrderedAmendmentsReachTheNextPlan() = runTest {
        val task = createTask()
        val first = CompletableDeferred<BotLiveRunControl>()
        val stopping = CompletableDeferred<Unit>()
        val allowStop = CompletableDeferred<Unit>()
        val nextInstructions = CompletableDeferred<List<String>>()
        coEvery { runner.run(any(), any()) } coAnswers {
            val live = requireNotNull(firstArg<SubagentRunner.Params>().liveControl)
            if (first.complete(live)) {
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        stopping.complete(Unit)
                        allowStop.await()
                    }
                }
            } else {
                nextInstructions.complete(live.beforeModel())
                awaitCancellation()
            }
        }
        val scheduler = scheduler(backgroundScope)
        scheduler.tick()
        val oldPlan = first.await()
        val firstRun = requireNotNull(ledger.get(task)).binding.runId
        try {
            control(task, BotLiveCommandKind.PAUSE)
            amend(task, "Only the East region")
            amend(task, "Use the prior month")
            assertFalse(oldPlan.current())
            expectYield { oldPlan.afterModel() }
            scheduler.tick()
            stopping.await()
            scheduler.tick()

            assertEquals(BotLivePhase.RUNNING, ledger.get(task)?.phase)
            assertEquals(0L, ledger.get(task)?.appliedSequence)
            assertEquals(1, repository.listRuns(task).size)
        } finally {
            allowStop.complete(Unit)
        }
        testScheduler.runCurrent()
        repeat(3) { scheduler.tick() }

        assertEquals(BotLivePhase.PAUSED, ledger.get(task)?.phase)
        assertEquals(3L, ledger.get(task)?.appliedSequence)
        expectYield { oldPlan.beforeTool("browser_download", "tool-old", "{}") }
        control(task, BotLiveCommandKind.RESUME)
        scheduler.tick()

        assertEquals(listOf("Only the East region", "Use the prior month"), nextInstructions.await())
        assertNotEquals(firstRun, ledger.get(task)?.binding?.runId)
        assertEquals(2, repository.listRuns(task).size)
    }

    @Test
    fun takeoverWithoutABrowserReceiptKeepsTheTaskStopped() = runTest {
        val task = createTask()
        val entered = CompletableDeferred<BotLiveRunControl>()
        coEvery { runner.run(any(), any()) } coAnswers {
            entered.complete(requireNotNull(firstArg<SubagentRunner.Params>().liveControl))
            awaitCancellation()
        }
        val scheduler = scheduler(backgroundScope)
        scheduler.tick()
        val old = entered.await()
        val prior = requireNotNull(ledger.get(task)).binding
        control(task, BotLiveCommandKind.TAKEOVER)
        assertFalse(ledger.canOperateAsUser(prior))
        scheduler.tick()
        testScheduler.runCurrent()
        scheduler.tick()
        assertFalse(ledger.canOperateAsUser(prior))
        assertEquals(BotLivePhase.NEEDS_CONFIRMATION, ledger.get(task)?.phase)
        assertFalse(old.current())
        assertEquals(prior.runId, ledger.get(task)?.binding?.runId)
    }

    @Test
    fun amendingWhileAnApprovalIsOpenDiscardsTheOldApprovalAndReplans() = runTest {
        val task = createTask()
        val opened = CompletableDeferred<String>()
        val oldApprovalReturned = CompletableDeferred<SubagentRunner.ApprovalRequestResult>()
        val replacement = CompletableDeferred<List<String>>()
        coEvery { runner.run(any(), any()) } coAnswers {
            val params = firstArg<SubagentRunner.Params>()
            val live = requireNotNull(params.liveControl)
            val instructions = live.beforeModel()
            if (instructions.isEmpty()) {
                requireNotNull(params.onThreadReady).invoke("fixture-old-thread")
                val tool = "browser_download"
                val arguments = """{"range":"all"}"""
                val step = requireNotNull(params.onToolStarted).invoke(tool, arguments)
                opened.complete(step)
                oldApprovalReturned.complete(
                    requireNotNull(params.onApprovalRequired).invoke(
                        tool, "old-call", arguments, step, System.currentTimeMillis() + 20_000L,
                    ),
                )
            } else {
                requireNotNull(params.onThreadReady).invoke("fixture-new-thread")
                replacement.complete(instructions)
            }
            awaitCancellation()
        }
        val scheduler = BotTaskScheduler(
            repository,
            runner,
            backgroundScope,
            BotTaskSchedulerDependencies(
                integrations = BotTaskSchedulerDependencies.Integrations(
                    approvalService = mockk(relaxed = true),
                    pauseLiveNode = { _, _ -> true },
                ),
            ),
        )

        scheduler.tick()
        val step = opened.await()
        repository.observeTask(task).first { it?.status == BotTaskStatus.WAITING_APPROVAL }
        val old = repository.listApprovals(task).single()
        assertEquals(step, old.stepId)
        amend(task, "Only the East region")
        repository.settleApproval(old.approvalId, ApprovalStatus.APPROVED, "fixture-user")
        scheduler.tick()
        testScheduler.runCurrent()
        scheduler.tick()

        assertEquals(listOf("Only the East region"), replacement.await())
        assertFalse(oldApprovalReturned.isCompleted)
        assertNotEquals(old.runId, ledger.get(task)?.binding?.runId)
        assertEquals(setOf("fixture-old-thread", "fixture-new-thread"), repository.listRuns(task).map { it.threadId }.toSet())
    }

    @Test
    fun changingSpaceFencesTheAttemptAndRestoringTheViewDoesNotRestartIt() = runTest {
        val task = createTask()
        val entered = CompletableDeferred<BotLiveRunControl>()
        coEvery { runner.run(any(), any()) } coAnswers {
            entered.complete(requireNotNull(firstArg<SubagentRunner.Params>().liveControl))
            awaitCancellation()
        }
        val scheduler = scheduler(backgroundScope)
        scheduler.tick()
        val oldPlan = entered.await()

        activeSpace = "different-space"
        assertNull(ledger.get(task))
        expectYield { oldPlan.afterModel() }
        scheduler.tick()
        testScheduler.runCurrent()
        scheduler.tick()
        activeSpace = SPACE
        scheduler.tick()

        assertFalse(oldPlan.current())
        assertEquals(1, repository.listRuns(task).size)
        control(task, BotLiveCommandKind.CANCEL)
        scheduler.tick()
        assertEquals(BotLivePhase.CANCELLED, ledger.get(task)?.phase)
    }

    @Test
    fun restartPollsACommandThatWasPersistedBeforeShutdown() = runTest {
        val task = createTask()
        val original = requireNotNull(repository.claimAndOpenRun(task)).second
        control(task, BotLiveCommandKind.CANCEL)

        repository = newRepository()
        val scheduler = scheduler(backgroundScope)
        scheduler.reconcileAfterRestart()
        scheduler.tick()

        assertEquals(BotLivePhase.CANCELLED, ledger.get(task)?.phase)
        assertEquals(original.runId, repository.listRuns(task).single().runId)
        coVerify(exactly = 0) { runner.run(any(), any()) }
    }

    @Test
    fun remoteStopMustAcknowledgeBeforeAnAmendmentCanInvalidateAndRequeue() = runTest {
        val task = createTask()
        val run = requireNotNull(repository.claimAndOpenRun(task)).second
        val waitingReply = CompletableDeferred<Boolean>()
        var requests = 0
        val invalidated = mutableListOf<String>()
        val queue = BotLiveSchedulerQueue(
            repository,
            ledger,
            backgroundScope,
            wake = {},
            pauseNode = { taskId, cancel ->
                assertEquals(task, taskId)
                assertFalse(cancel)
                requests++
                if (requests == 1) waitingReply.await() else true
            },
            invalidateWeb = { invalidated.add(it) },
        )
        amend(task, "Only the East region")

        queue.drive(ProcessWriteGate.generation)
        queue.drive(ProcessWriteGate.generation)
        assertEquals(1, requests)
        assertEquals(BotTaskStatus.RUNNING, repository.getTask(task)?.status)
        assertEquals(0L, ledger.get(task)?.appliedSequence)
        assertTrue(invalidated.isEmpty())
        waitingReply.complete(false)
        testScheduler.runCurrent()
        queue.drive(ProcessWriteGate.generation)

        assertEquals(1, requests)
        assertEquals(0L, ledger.get(task)?.appliedSequence)
        assertTrue(invalidated.isEmpty())
        queue.drive(ProcessWriteGate.generation)

        assertEquals(2, requests)
        assertEquals(BotTaskStatus.QUEUED, repository.getTask(task)?.status)
        assertEquals(run.runId, repository.listRuns(task).single().runId)
        assertEquals(1L, ledger.get(task)?.appliedSequence)
        assertEquals(listOf(task), invalidated)
    }

    @Test
    fun dedicatedBrowserSchemasStayHiddenWhenTheBotWebFlagIsOff() = runTest {
        val task = createTask()
        val entered = CompletableDeferred<SubagentRunner.Params>()
        BotLiveFeatures.setWeb(BOT, false)
        coEvery { runner.run(any(), any()) } coAnswers {
            entered.complete(firstArg<SubagentRunner.Params>())
            awaitCancellation()
        }
        scheduler(backgroundScope).tick()

        val context = requireNotNull(entered.await().toolExecutionContext)
        assertTrue(context.liveBrowserToolDefinitions.isEmpty())
        assertEquals(repository.getTask(task)?.requestMessageId, context.requestUserMessageId)
    }

    private fun scheduler(scope: CoroutineScope) = BotTaskScheduler(
        repository,
        runner,
        scope,
        BotTaskSchedulerDependencies(
            integrations = BotTaskSchedulerDependencies.Integrations(pauseLiveNode = { _, _ -> true }),
        ),
    )

    private suspend fun createTask(): String {
        db.assistantDao().upsert(AssistantEntity(id = BOT, name = "Fixture"))
        db.sessionDao().insert(
            SessionEntity(
                id = CHAT,
                title = "Fixture",
                assistantId = BOT,
                isAgentSession = true,
                createdAt = 1L,
                updatedAt = 1L,
            ),
        )
        repository.ensureBinding(BOT, CHAT)
        val anchor = submit("Find the report")
        return requireNotNull(
            repository.createTaskForInput(
                TaskCreationInput(
                    identity = AgentTurnIdentity(BOT, CHAT, anchor.event.dedupeKey.removePrefix("input:"), anchor.event.sequence),
                    goal = "Find the fixture report",
                    acceptanceCriteria = "Use the fixture",
                    resourceScope = "",
                    spaceId = SPACE,
                    nativeLive = true,
                ),
            ),
        ).taskId
    }

    private suspend fun control(taskId: String, kind: BotLiveCommandKind) {
        val state = requireNotNull(ledger.get(taskId))
        requireNotNull(ledger.enqueueUiCommand(state.binding, kind, Uuid.random().toString(), state.stateVersion))
    }

    private suspend fun amend(taskId: String, text: String) {
        val state = requireNotNull(ledger.get(taskId))
        requireNotNull(submit(text, BotLiveInputCommand(state.binding, BotLiveCommandKind.AMEND)).nativeCommand)
    }

    private suspend fun submit(text: String, command: BotLiveInputCommand? = null): AgentBotRepository.CommittedUserInput = requireNotNull(
        repository.commitUserInput(
            sessions = sessions,
            botId = BOT,
            sessionId = CHAT,
            message = UIMessage(id = Uuid.random(), role = MessageRole.USER, content = text),
            replacedMessageId = null,
            payloadRef = text,
            nativeLiveSpaceId = SPACE,
            nativeLiveCommand = command,
        ),
    )

    private fun newRepository() = AgentBotRepository(
        AgentBotRepositoryDaos(
            db.botTaskDao(),
            db.taskRunDao(),
            db.taskStepDao(),
            db.botEventDao(),
            db.approvalRequestDao(),
            db.publicationOutboxDao(),
            db.botBindingDao(),
        ),
        AgentBotRepositoryRuntime(database = db, currentSpaceId = { activeSpace }),
    )

    private suspend fun expectYield(block: suspend () -> Unit) {
        val yielded = try {
            block()
            false
        } catch (_: BotLiveYield) {
            true
        }
        assertTrue(yielded)
    }

    private companion object {
        const val BOT = "fixture-bot"
        const val CHAT = "fixture-chat"
        const val SPACE = "fixture-space"
    }
}
