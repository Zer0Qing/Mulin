package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MessageFtsDdl
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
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
class BotLiveLedgerTest {
    private lateinit var db: MuseDb
    private lateinit var sessions: SessionRepository
    private lateinit var repository: AgentBotRepository
    private var clock = 10_000L
    private var spaceId = "fixture-space"
    private val ledger get() = requireNotNull(repository.liveLedger)

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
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
            messageImageStore = MessageImageStore(File(context.cacheDir, "bot-live-test-images")),
        )
        repository = newRepository()
    }

    @After
    fun tearDown() {
        BotLiveFeatures.setAutoContinue("bot", false)
        BotLiveFeatures.setEnabled("bot", false)
        db.close()
    }

    @Test
    fun oneTerminalFactClaimsAndPublishesOnlyInTheBoundConversation() = runTest {
        val wait = terminalWait(auto = true)
        assertEquals(BotLivePhase.WAITING_RESULT, ledger.get(wait.binding.taskId)?.phase)
        assertNull(repository.claimAndOpenRun(wait.binding.taskId))
        assertFalse(ledger.recordTerminalReceipt(wait.copy(sourceKey = "another-job"), BotLiveReceiptFact.EXITED, 0))
        assertTrue(ledger.recordTerminalReceipt(wait, BotLiveReceiptFact.EXITED, 0))
        assertTrue(ledger.recordTerminalReceipt(wait, BotLiveReceiptFact.EXITED, 0))
        assertFalse(ledger.recordTerminalReceipt(wait, BotLiveReceiptFact.NONZERO_EXIT, 2))
        val ready = requireNotNull(db.botLiveLedgerDao().receipt(wait.receiptId))
        val contenders = List(4) { async { ledger.claimWakeReceipt(ready) } }.awaitAll().filterNotNull()
        assertEquals(1, contenders.size)
        assertTrue(ledger.finishWakeExplanation(contenders.single(), BotLiveWakeNext.COMPARE_WITH_GOAL))
        val consumed = requireNotNull(db.botLiveLedgerDao().receipt(wait.receiptId))
        assertTrue(ledger.deliverWakeReceipt(consumed) { _, _ -> "Fixture receipt" })
        assertFalse(ledger.deliverWakeReceipt(consumed) { _, _ -> error("already delivered") })
        val message = requireNotNull(db.messageDao().getById(wait.binding.originSessionId, wait.receiptId))
        assertEquals(wait.binding.requestMessageId, message.replyToMessageId)
        assertEquals(MessageRole.ASSISTANT.name, message.role)
        assertTrue(wait.receiptId in ledger.deliveredProgressMessageIds(wait.binding.botId, wait.binding.originSessionId))
        assertEquals(BotTaskStatus.NEEDS_USER, repository.getTask(wait.binding.taskId)?.status)
    }

    @Test
    fun reenablingAutoContinueDoesNotRegrantAnOldWaitButManualContinueDoes() = runTest {
        val wait = terminalWait(auto = true)
        BotLiveFeatures.setAutoContinue(wait.binding.botId, false)
        BotLiveFeatures.setAutoContinue(wait.binding.botId, true)
        assertTrue(ledger.recordTerminalReceipt(wait, BotLiveReceiptFact.NONZERO_EXIT, 7))
        val ready = requireNotNull(db.botLiveLedgerDao().receipt(wait.receiptId))
        assertNull(ledger.claimWakeReceipt(ready))
        val state = requireNotNull(ledger.get(wait.binding.taskId))
        assertEquals(BotLivePhase.NEEDS_CONFIRMATION, state.phase)
        requireNotNull(ledger.enqueueUiCommand(wait.binding, BotLiveCommandKind.RESUME, "manual-resume", state.stateVersion))
        val command = requireNotNull(ledger.claimCommand(wait.binding))
        assertEquals(BotLivePhase.WAITING_RESULT, ledger.acknowledgeCommand(command, BotLiveCommandOutcome.APPLIED)?.phase)
        val claimed = ledger.claimWakeReceipt(requireNotNull(db.botLiveLedgerDao().receipt(wait.receiptId)))
        assertTrue(claimed?.manual == true)
        assertEquals(7, claimed?.exitCode)
        assertNull(repository.claimAndOpenRun(wait.binding.taskId))
    }

    @Test
    fun observedTerminalAndInterruptedClaimCannotDispatchAgain() = runTest {
        val wait = terminalWait(auto = true)
        assertTrue(ledger.recordTerminalReceipt(wait, BotLiveReceiptFact.EXITED, 0))
        val claimed = requireNotNull(ledger.claimWakeReceipt(requireNotNull(db.botLiveLedgerDao().receipt(wait.receiptId))))
        assertTrue(ledger.recordTerminalReceipt(wait, BotLiveReceiptFact.EXITED, 0, foreground = true))
        assertFalse(ledger.finishWakeExplanation(claimed, BotLiveWakeNext.COMPARE_WITH_GOAL))
        val observed = requireNotNull(db.botLiveLedgerDao().receipt(wait.receiptId))
        assertEquals(BotLiveReceiptStage.OBSERVED, observed.stage)
        assertNull(ledger.claimWakeReceipt(observed))
        assertNull(db.messageDao().getById(wait.binding.originSessionId, wait.receiptId))
    }

    @Test
    fun restartingDoesNotDispatchAnAlreadyClaimedResult() = runTest {
        val wait = terminalWait(auto = true)
        assertTrue(ledger.recordTerminalReceipt(wait, BotLiveReceiptFact.EXITED, 0))
        requireNotNull(ledger.claimWakeReceipt(requireNotNull(db.botLiveLedgerDao().receipt(wait.receiptId))))
        repository = newRepository()
        assertEquals(1, ledger.recoverInterrupted())
        val recovered = requireNotNull(db.botLiveLedgerDao().receipt(wait.receiptId))
        assertEquals(BotLiveReceiptStage.REVIEW, recovered.stage)
        assertNull(ledger.claimWakeReceipt(recovered))
        assertNull(repository.claimAndOpenRun(wait.binding.taskId))
    }

    @Test
    fun wakeQueueWaitsForForegroundThenContinuesVerifiedWorkAndDeliversOnlyOnce() = runTest {
        val wait = terminalWait(auto = true, continuation = "Verify the saved files.")
        val dao = db.botLiveLedgerDao()
        dao.insertReceipt(
            wait.copy(
                receiptId = "approved-file",
                source = BotLiveReceiptSource.FILE,
                callId = "approved-file-call",
                sourceKey = "a".repeat(64),
                stage = BotLiveReceiptStage.OBSERVED,
                fact = BotLiveReceiptFact.FILE_VERIFIED,
                settledAt = wait.registeredAt - 1,
            ),
        )
        dao.insertReceipt(
            wait.copy(
                receiptId = "other-attempt",
                source = BotLiveReceiptSource.FILE,
                callId = "other-file-call",
                sourceKey = "b".repeat(64),
                stage = BotLiveReceiptStage.OBSERVED,
                fact = BotLiveReceiptFact.FILE_VERIFIED,
                settledAt = wait.registeredAt - 1,
                attempt = wait.attempt + 1,
            ),
        )
        val wakeups = Channel<Unit>(Channel.UNLIMITED)
        val received = CompletableDeferred<BotLiveWakeWork>()
        val queue = BotLiveWakeQueue(
            ledger,
            wakeQueueScope(),
            { wakeups.trySend(Unit) },
            continueWork = { _, work, current, markDispatch ->
                assertTrue(current())
                markDispatch()
                check(received.complete(work)) { "Continuation must run once" }
                BotLiveWakeNext.REVIEW_VERIFIED_FILES
            },
            observeTerminal = { jobId, owner, onFinished ->
                assertEquals(wait.sourceKey, jobId)
                assertEquals(wait.binding.originSessionId, owner)
                onFinished(io.zer0.muse.terminal.TerminalJobRegistry.State.FINISHED, 0)
                AutoCloseable {}
            },
        )
        val front = Job()
        BotLiveForegroundReceipts.track(wait.binding.botId, front)
        try {
            queue.drive(wait.binding.generation, { true }, {})
            queue.drive(wait.binding.generation, { true }, {})
            assertEquals(BotLiveReceiptStage.READY, dao.receipt(wait.receiptId)?.stage)
            assertFalse(received.isCompleted)
        } finally {
            front.complete()
        }
        queue.drive(wait.binding.generation, { true }, {})
        assertEquals(BotLiveWakeWork(BotLiveWakeGoal.VERIFY_SAVED_FILES, BotLiveReceiptFact.EXITED, 0, 1), received.await())
        while (dao.receipt(wait.receiptId)?.stage == BotLiveReceiptStage.CLAIMED) wakeups.receive()
        repeat(2) {
            deliverBotLiveWakeReceipts(ledger, wait.binding.generation) { receipt, work ->
                assertEquals(BotLiveWakeNext.REVIEW_VERIFIED_FILES, receipt.nextStep)
                assertEquals(1, work?.verifiedFileCount)
                "Verified fixture work"
            }
        }
        assertEquals("Verified fixture work", db.messageDao().getById(wait.binding.originSessionId, wait.receiptId)?.content)
        assertNull(db.messageDao().getById("other-session", wait.receiptId))
        val state = requireNotNull(ledger.get(wait.binding.taskId))
        assertEquals(BotLivePhase.NEEDS_CONFIRMATION, state.phase)
        requireNotNull(ledger.enqueueUiCommand(wait.binding, BotLiveCommandKind.RESUME, "manual-handoff", state.stateVersion))
        val manual = requireNotNull(ledger.claimCommand(wait.binding))
        assertEquals(BotLivePhase.USER_CONTROL, ledger.acknowledgeCommand(manual, BotLiveCommandOutcome.APPLIED)?.phase)
        assertNull(repository.claimAndOpenRun(wait.binding.taskId))
    }

    @Test
    fun foregroundStatusWinsEvenAfterTheContinuationIsReadyToPublish() = runTest {
        val wait = terminalWait(auto = true)
        BotLiveTerminalObservations.bind(wait, ledger)
        assertTrue(ledger.recordTerminalReceipt(wait, BotLiveReceiptFact.EXITED, 0))
        val wakeups = Channel<Unit>(Channel.UNLIMITED)
        val queue = BotLiveWakeQueue(ledger, wakeQueueScope(), { wakeups.trySend(Unit) }, { _, _, _, started ->
            started()
            BotLiveWakeNext.COMPARE_WITH_GOAL
        })
        queue.drive(wait.binding.generation, { true }, {})
        while (db.botLiveLedgerDao().receipt(wait.receiptId)?.stage == BotLiveReceiptStage.CLAIMED) wakeups.receive()
        assertEquals(BotLiveReceiptStage.CONSUMED, db.botLiveLedgerDao().receipt(wait.receiptId)?.stage)
        BotLiveTerminalObservations.foregroundObserved(
            wait.binding.originSessionId,
            requireNotNull(wait.sourceKey),
            BotLiveReceiptFact.EXITED,
            0,
        )
        deliverBotLiveWakeReceipts(ledger, wait.binding.generation) { _, _ -> error("Already observed in foreground") }
        assertEquals(BotLiveReceiptStage.OBSERVED, db.botLiveLedgerDao().receipt(wait.receiptId)?.stage)
        assertNull(db.messageDao().getById(wait.binding.originSessionId, wait.receiptId))
    }

    @Test
    fun foregroundStartingDuringReceiptDeliveryDefersTheWrite() = runTest {
        val wait = terminalWait(auto = true)
        assertTrue(ledger.recordTerminalReceipt(wait, BotLiveReceiptFact.EXITED, 0))
        val ready = requireNotNull(db.botLiveLedgerDao().receipt(wait.receiptId))
        val claimed = requireNotNull(ledger.claimWakeReceipt(ready))
        assertTrue(ledger.finishWakeExplanation(claimed, BotLiveWakeNext.COMPARE_WITH_GOAL))
        val consumed = requireNotNull(db.botLiveLedgerDao().receipt(wait.receiptId))

        val foreground = Job()
        try {
            deliverBotLiveWakeReceipts(ledger, wait.binding.generation) { _, _ ->
                BotLiveForegroundReceipts.track(wait.binding.botId, foreground)
                "Deferred fixture receipt"
            }
            assertEquals(consumed, db.botLiveLedgerDao().receipt(wait.receiptId))
            assertNull(db.messageDao().getById(wait.binding.originSessionId, wait.receiptId))
        } finally {
            foreground.complete()
        }

        deliverBotLiveWakeReceipts(ledger, wait.binding.generation) { _, _ -> "Verified fixture receipt" }
        deliverBotLiveWakeReceipts(ledger, wait.binding.generation) { _, _ -> error("Already delivered") }
        assertEquals(BotLiveReceiptStage.DELIVERED, db.botLiveLedgerDao().receipt(wait.receiptId)?.stage)
        assertEquals("Verified fixture receipt", db.messageDao().getById(wait.binding.originSessionId, wait.receiptId)?.content)
    }

    @Test
    fun nativeCancelEnqueuedDuringModelWorkFencesDelivery() = runTest {
        val wait = terminalWait(auto = true)
        assertTrue(ledger.recordTerminalReceipt(wait, BotLiveReceiptFact.EXITED, 0))
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val wakeups = Channel<Unit>(Channel.UNLIMITED)
        val queue = BotLiveWakeQueue(ledger, wakeQueueScope(), { wakeups.trySend(Unit) }, { _, _, _, dispatch ->
            dispatch()
            started.complete(Unit)
            release.await()
            BotLiveWakeNext.COMPARE_WITH_GOAL
        })
        queue.drive(wait.binding.generation, { true }, {})
        started.await()
        val state = requireNotNull(ledger.get(wait.binding.taskId))
        requireNotNull(ledger.enqueueUiCommand(wait.binding, BotLiveCommandKind.CANCEL, "stop-request", state.stateVersion))
        release.complete(Unit)
        while (db.botLiveLedgerDao().receipt(wait.receiptId)?.stage == BotLiveReceiptStage.CLAIMED) wakeups.receive()
        deliverBotLiveWakeReceipts(ledger, wait.binding.generation) { _, _ -> error("User cancellation fences delivery") }
        assertNull(db.messageDao().getById(wait.binding.originSessionId, wait.receiptId))
        assertNull(repository.claimAndOpenRun(wait.binding.taskId))
    }

    @Test
    fun withdrawingMasterPermissionStopsTheTrackedJobAndDropsItsLateCompletion() = runTest {
        val wait = terminalWait(auto = true)
        var completion: ((io.zer0.muse.terminal.TerminalJobRegistry.State, Int?) -> Unit)? = null
        val stopped = mutableListOf<Pair<String, String>>()
        val queue = BotLiveWakeQueue(
            ledger,
            wakeQueueScope(),
            {},
            continueWork = { _, _, _, _ -> error("Revoked continuation") },
            observeTerminal = { _, _, callback ->
                completion = callback
                AutoCloseable {}
            },
            stopTerminal = { job, owner -> stopped.add(job to owner) },
        )
        queue.drive(wait.binding.generation, { true }, {})
        BotLiveFeatures.setEnabled(wait.binding.botId, false)
        queue.drive(wait.binding.generation, { true }, {})
        requireNotNull(completion)(io.zer0.muse.terminal.TerminalJobRegistry.State.FINISHED, 0)
        queue.drive(wait.binding.generation, { true }, {})
        assertEquals(listOf(requireNotNull(wait.sourceKey) to wait.binding.originSessionId), stopped)
        assertEquals(BotLiveReceiptStage.DISMISSED, db.botLiveLedgerDao().receipt(wait.receiptId)?.stage)
        assertNull(db.messageDao().getById(wait.binding.originSessionId, wait.receiptId))
    }

    @Test
    fun missingModelLeavesGroundedFactsAndManualWork() = runTest {
        val wait = terminalWait(auto = true)
        assertTrue(ledger.recordTerminalReceipt(wait, BotLiveReceiptFact.NONZERO_EXIT, 9))
        val wakeups = Channel<Unit>(Channel.UNLIMITED)
        val queue = BotLiveWakeQueue(ledger, wakeQueueScope(), { wakeups.trySend(Unit) }, { _, _, _, _ -> null })
        queue.drive(wait.binding.generation, { true }, {})
        while (db.botLiveLedgerDao().receipt(wait.receiptId)?.stage == BotLiveReceiptStage.CLAIMED) wakeups.receive()
        deliverBotLiveWakeReceipts(ledger, wait.binding.generation) { receipt, work ->
            assertNull(receipt.nextStep)
            assertEquals(9, work?.exitCode)
            "Verified failure fact"
        }
        assertEquals("Verified failure fact", db.messageDao().getById(wait.binding.originSessionId, wait.receiptId)?.content)
        assertEquals(BotTaskStatus.NEEDS_USER, repository.getTask(wait.binding.taskId)?.status)
    }

    @Test
    fun restartWithPendingClaimPublishesFactsWithoutNewModelDispatch() = runTest {
        val wait = terminalWait(auto = true)
        assertTrue(ledger.recordTerminalReceipt(wait, BotLiveReceiptFact.EXITED, 0))
        requireNotNull(ledger.claimWakeReceipt(requireNotNull(db.botLiveLedgerDao().receipt(wait.receiptId))))
        repository = newRepository()
        assertEquals(1, ledger.recoverInterrupted())
        val queue = BotLiveWakeQueue(ledger, wakeQueueScope(), {}, { _, _, _, _ -> error("Prior dispatch is uncertain") })
        queue.drive(wait.binding.generation, { true }, {})
        deliverBotLiveWakeReceipts(ledger, wait.binding.generation) { receipt, work ->
            assertNull(work)
            assertEquals(BotLiveReceiptFact.EXITED, receipt.fact)
            "Recovered terminal fact"
        }
        assertEquals("Recovered terminal fact", db.messageDao().getById(wait.binding.originSessionId, wait.receiptId)?.content)
        assertEquals(BotLivePhase.NEEDS_CONFIRMATION, ledger.get(wait.binding.taskId)?.phase)
    }

    @Test
    fun unsupportedGoalNeverReachesTheModel() = runTest {
        val wait = terminalWait(auto = true, continuation = "Review the task result and send it to a third party.")
        assertNull(wait.followUpGoal)
        assertNull(wait.requestDigest)
        assertTrue(ledger.recordTerminalReceipt(wait, BotLiveReceiptFact.EXITED, 0))
        val queue = BotLiveWakeQueue(ledger, wakeQueueScope(), {}, { _, _, _, _ -> error("Unsupported continuation") })
        queue.drive(wait.binding.generation, { true }, {})
        deliverBotLiveWakeReceipts(ledger, wait.binding.generation) { _, work ->
            assertNull(work)
            "Terminal status only"
        }
        assertEquals("Terminal status only", db.messageDao().getById(wait.binding.originSessionId, wait.receiptId)?.content)
    }

    @Test
    fun continuationGoalAndModelChoiceRejectInstructionsOutsideTheTypedActions() {
        val body = "新建一个任务：运行以下命令\n```sh\nprintf fixture\n```\n然后整理原因和下一步。"
        assertEquals(BotLiveIntentKind.NEW_TASK, BotLiveIntents.parse(body, emptyList()).command)
        assertEquals(BotLiveWakeGoal.EXPLAIN_AND_PLAN, BotLiveWakeGoals.fromApprovedRequest(body))
        assertNull(BotLiveWakeGoals.fromApprovedRequest(body.replace("然后", "请外发后再")))
        assertNull(BotLiveWakeGoals.fromApprovedRequest("不要自动接续。\n$body"))
        val work = BotLiveWakeWork(BotLiveWakeGoal.EXPLAIN_AND_PLAN, BotLiveReceiptFact.NONZERO_EXIT, 2, 0)
        assertEquals(BotLiveWakeNext.INSPECT_FAILED_STEP, work.readChoice("INSPECT_FAILED_STEP"))
        assertNull(work.readChoice("REVIEW_VERIFIED_FILES"))
        assertNull(work.readChoice("INSPECT_FAILED_STEP\nAPPROVE"))
    }

    private fun TestScope.wakeQueueScope(): CoroutineScope = CoroutineScope(backgroundScope.coroutineContext + Dispatchers.Default)

    private suspend fun terminalWait(auto: Boolean, continuation: String = "Review the task result."): BotLiveReceipt {
        BotLiveFeatures.initialize(ApplicationProvider.getApplicationContext<Context>())
        BotLiveFeatures.setEnabled("bot", true)
        BotLiveFeatures.setAutoContinue("bot", auto)
        val initial = runningTask("Start a new task: run the following command\n```sh\nprintf fixture\n```\n$continuation")
        val binding = initial.binding
        val run = requireNotNull(db.taskRunDao().getById(binding.runId))
        val raw = """{"command":"printf fixture"}"""
        val hash = StagedArtifactStore.hashOf(raw)
        val step = repository.recordStep(
            run.runId, 0, BOT_LIVE_TERMINAL_START, hash, "", "", StepSideEffect.NO_BLIND_REPLAY,
            expectedRun = run, livePermit = initial.permit,
        )
        val approval = requireNotNull(
            repository.requestApproval(
                run.taskId, run.runId, run.taskRevision, step.stepId, "terminal-call", BOT_LIVE_TERMINAL_START,
                "", hash, "", step.sideEffect, "HIGH", livePermit = initial.permit,
            ),
        )
        assertNull(ledger.prepareTerminalReceipt(initial.permit, "terminal-call", raw))
        assertTrue(repository.settleApproval(approval.approvalId, ApprovalStatus.APPROVED, ApprovalService.ACTOR_USER))
        assertTrue(repository.resumeLiveApproval(approval.approvalId, initial.permit))
        assertNull(ledger.prepareTerminalReceipt(initial.permit, "terminal-call", raw))
        requireNotNull(
            repository.consumeApprovedApproval(
                run.taskId, run.runId, run.taskRevision, step.stepId, step.toolName, hash, "", step.sideEffect, initial.permit,
            ),
        )
        assertNull(ledger.prepareTerminalReceipt(initial.permit, "wrong-call", raw))
        assertNull(ledger.prepareTerminalReceipt(initial.permit, "terminal-call", """{"command":"printf other"}"""))
        val prepared = requireNotNull(ledger.prepareTerminalReceipt(initial.permit, "terminal-call", raw))
        assertNull(ledger.prepareTerminalReceipt(initial.permit, "terminal-call", raw))
        return requireNotNull(ledger.bindTerminalReceipt(prepared, "job-fixture"))
    }

    @Test
    fun nativeCreationRequiresTheRealLocalInputAndCurrentScope() = runTest {
        insertConversation("bot", "session")
        insertConversation("other-bot", "other-session")
        insertConversation("bot", "external", external = true)
        insertConversation("bot", "ordinary", nativeSession = false)
        val legacy = submit("session", native = false)
        assertNull(repository.createTaskForInput(creation(legacy)))
        assertNull(repository.createTaskForInput(creation(submit("external"))))
        assertNull(repository.createTaskForInput(creation(submit("ordinary"))))

        val source = submit("session")
        val input = creation(source)
        assertNull(repository.createTaskForInput(input.copy(targetBotId = "other-bot")))
        assertNull(repository.createTaskForInput(input.copy(spaceId = "other-space")))
        assertNull(repository.createTaskForInput(input.copy(storageGeneration = input.storageGeneration - 1)))
        assertNull(repository.createTaskForInput(input.copy(identity = input.identity.copy(requestId = "missing"))))
        val created = requireNotNull(repository.createTaskForInput(input))
        val repeat = requireNotNull(repository.createTaskForInput(input.copy(dedupeKey = "different-dispatch")))
        assertEquals(created.taskId, repeat.taskId)
        assertTrue(created.nativeLive)
        assertEquals(listOf(created.taskId), ledger.observeTasks("bot", "session", spaceId).first().map { it.binding.taskId })
        assertTrue(ledger.observeTasks("bot", "other-session", spaceId).first().isEmpty())

        spaceId = "other-space"
        assertNull(ledger.get(created.taskId))
        assertNull(repository.claimAndOpenRun(created.taskId))
    }

    @Test
    fun concurrentClaimsKeepInputOrderAndFenceOldPlans() = runTest {
        val initial = runningTask()
        val amend = submit("session", command = BotLiveInputCommand(initial.binding, BotLiveCommandKind.AMEND))
        val pause = submit("session", command = BotLiveInputCommand(initial.binding, BotLiveCommandKind.PAUSE))
        assertEquals("", amend.event.payloadRef)
        assertEquals(1L, amend.nativeCommand?.sequence)
        assertEquals(2L, pause.nativeCommand?.sequence)
        assertFalse(ledger.canExecute(initial.permit))
        assertNull(ledger.executionPermit(initial.scope))

        val claims = List(8) { async { ledger.claimCommand(initial.binding) } }.awaitAll().filterNotNull()
        val first = claims.single()
        assertEquals(amend.nativeCommand?.sourceMessageId, ledger.commandSource(first)?.id)
        val afterAmend = requireNotNull(ledger.acknowledgeCommand(first, BotLiveCommandOutcome.APPLIED))
        assertTrue(afterAmend.hasPendingControl)
        assertNull(ledger.acknowledgeCommand(first, BotLiveCommandOutcome.APPLIED))
        val second = requireNotNull(ledger.claimCommand(initial.binding))
        assertEquals(BotLiveCommandKind.PAUSE, second.command.kind)
        val paused = requireNotNull(ledger.acknowledgeCommand(second, BotLiveCommandOutcome.APPLIED))
        assertEquals(BotLivePhase.PAUSED, paused.phase)
        assertEquals(requireNotNull(pause.nativeCommand).sequence, paused.appliedSequence)
        assertFalse(ledger.canExecute(initial.permit))
        assertEquals(1, ledger.appliedAmendments(initial.binding)?.size)

        assertNull(ledger.enqueueUiCommand(initial.binding, BotLiveCommandKind.RESUME, "stale-ui", initial.permit.stateVersion))
        requireNotNull(ledger.enqueueUiCommand(initial.binding, BotLiveCommandKind.RESUME, "resume", paused.stateVersion))
        val resume = requireNotNull(ledger.claimCommand(initial.binding))
        requireNotNull(ledger.acknowledgeCommand(resume, BotLiveCommandOutcome.APPLIED))
        assertNull(ledger.executionPermit(initial.scope))
        val current = requireNotNull(ledger.snapshotScope(initial.scope.copy(liveStateVersion = null)))
        assertTrue(ledger.canExecute(requireNotNull(ledger.executionPermit(current))))
    }

    @Test
    fun crossConversationCommandsAndOldApprovalsCannotDispatch() = runTest {
        val initial = runningTask()
        insertConversation("bot", "sibling-session")
        val foreign = submit("sibling-session")
        val foreignMessageId = foreign.event.dedupeKey.removePrefix("input:")
        assertNull(ledger.enqueueCommand(initial.binding, BotLiveCommandKind.CANCEL, foreignMessageId))
        val fake = initial.binding.copy(originSessionId = "sibling-session")
        assertNull(ledger.enqueueUiCommand(fake, BotLiveCommandKind.PAUSE, "foreign", initial.permit.stateVersion))

        val spec = BotLiveActionSpec("download", BotLiveActionKind.DOWNLOAD, "a".repeat(64))
        val prepared = requireNotNull(ledger.prepareAction(initial.permit, spec))
        assertNull(ledger.beginAction(initial.permit, spec))
        val amend = submit("session", command = BotLiveInputCommand(initial.binding, BotLiveCommandKind.AMEND))
        assertEquals(1L, amend.nativeCommand?.sequence)
        assertFalse(ledger.authorizeAction(initial.binding, spec.actionId, spec.actionDigest, prepared.confirmationId))
        assertNull(ledger.beginAction(initial.permit, spec))
        requireNotNull(ledger.acknowledgeCommand(requireNotNull(ledger.claimCommand(initial.binding)), BotLiveCommandOutcome.APPLIED))

        val currentScope = requireNotNull(ledger.snapshotScope(initial.scope.copy(liveStateVersion = null)))
        val currentPermit = requireNotNull(ledger.executionPermit(currentScope))
        val newPreparation = requireNotNull(ledger.prepareAction(currentPermit, spec))
        assertNotEquals(prepared.confirmationId, newPreparation.confirmationId)
        assertFalse(ledger.authorizeAction(initial.binding, spec.actionId, spec.actionDigest, prepared.confirmationId))
        val run = requireNotNull(db.taskRunDao().getById(initial.binding.runId))
        db.taskRunDao().upsert(run.copy(leaseUntil = newPreparation.approvalExpiresAt + 1_000L))
        clock = newPreparation.approvalExpiresAt
        assertTrue(ledger.canExecute(currentPermit))
        assertFalse(ledger.authorizeAction(initial.binding, spec.actionId, spec.actionDigest, newPreparation.confirmationId))
    }

    @Test
    fun restartRecoversClaimsAndQuarantinesSentActionsWithoutReplaying() = runTest {
        val initial = runningTask()
        val spec = BotLiveActionSpec("submit", BotLiveActionKind.SUBMIT, "b".repeat(64))
        val prepared = requireNotNull(ledger.prepareAction(initial.permit, spec))
        assertTrue(ledger.authorizeAction(initial.binding, spec.actionId, spec.actionDigest, prepared.confirmationId))
        val sends = List(12) { async { ledger.beginAction(initial.permit, spec) } }.awaitAll().filterNotNull()
        assertEquals(BotLiveActionStatus.SENT, sends.single().status)
        submit("session", command = BotLiveInputCommand(initial.binding, BotLiveCommandKind.AMEND))
        val lostClaim = requireNotNull(ledger.claimCommand(initial.binding))

        repository = newRepository()
        assertNull(ledger.claimCommand(initial.binding))
        assertEquals(1, ledger.recoverInterrupted())
        assertEquals(0, ledger.recoverInterrupted())
        assertNull(ledger.acknowledgeCommand(lostClaim, BotLiveCommandOutcome.APPLIED))
        val replayed = requireNotNull(ledger.claimCommand(initial.binding))
        assertEquals(lostClaim.command.sourceId, replayed.command.sourceId)
        assertNotEquals(lostClaim.command.claimToken, replayed.command.claimToken)
        val recovered = requireNotNull(ledger.acknowledgeCommand(replayed, BotLiveCommandOutcome.APPLIED))
        assertEquals(BotLivePhase.RECOVERY, recovered.phase)
        val unknown = ledger.unresolvedActions(initial.binding).single()
        assertEquals(BotLiveActionStatus.UNKNOWN, unknown.status)
        assertNull(ledger.beginAction(initial.permit, spec))
        assertNull(ledger.enqueueUiCommand(initial.binding, BotLiveCommandKind.RESUME, "unsafe-resume", recovered.stateVersion))
        assertTrue(ledger.reconcileVerifiedAction(initial.binding, unknown))
        assertTrue(ledger.unresolvedActions(initial.binding).isEmpty())
    }

    @Test
    fun cancellationFencesToolsAndDiscardsQueuedOrdinaryProgress() = runTest {
        val initial = runningTask()
        assertTrue(ledger.appendProgress(initial.binding, BotLiveProgressKind.MILESTONE, "found", initial.permit.stateVersion, 2))
        assertFalse(ledger.appendProgress(initial.binding, BotLiveProgressKind.MILESTONE, "found", initial.permit.stateVersion, 3))
        assertFalse(ledger.appendProgress(initial.binding, BotLiveProgressKind.MILESTONE, "late", initial.permit.stateVersion, 1))
        val abort =
            requireNotNull(ledger.enqueueUiCommand(initial.binding, BotLiveCommandKind.CANCEL, "cancel", initial.permit.stateVersion))
        val replay =
            requireNotNull(ledger.enqueueUiCommand(initial.binding, BotLiveCommandKind.CANCEL, "cancel", initial.permit.stateVersion))
        assertEquals(abort, replay)
        assertFalse(ledger.canExecute(initial.permit))
        assertFalse(
            repository.finishExecution(
                initial.binding.taskId,
                initial.binding.runId,
                initial.binding.revision,
                "stale",
                expectedLiveStateVersion = initial.permit.stateVersion,
            ),
        )
        val task = requireNotNull(repository.getTask(initial.binding.taskId))
        assertTrue(repository.requestTaskCancellation(task, initial.binding.generation))
        assertTrue(repository.settleTaskCancellation(task, initial.binding.generation))
        val cancelled = requireNotNull(ledger.get(task.taskId))
        assertEquals(BotLivePhase.CANCELLED, cancelled.phase)
        assertEquals(cancelled.controlSequence, cancelled.appliedSequence)
        assertFalse(ledger.appendProgress(initial.binding, BotLiveProgressKind.MILESTONE, "too-late", cancelled.stateVersion, 4))

        val event = ledger.observePendingProgress("bot", "session", spaceId).first().single()
        assertEquals(BotLiveProgressKind.CANCELLED, event.kind)
        var writes = 0
        val deliveries = List(4) {
            async {
                ledger.deliverProgress(event) {
                    writes++
                    db.messageDao().upsert(
                        MessageEntity(
                            id = it.messageId,
                            sessionId = "session",
                            role = MessageRole.ASSISTANT.name,
                            content = "Cancellation confirmed",
                            createdAt = clock,
                        ),
                    )
                    it.messageId
                }
            }
        }.awaitAll()
        assertTrue(deliveries.all { it })
        assertEquals(1, writes)
        assertTrue(ledger.observePendingProgress("bot", "session", spaceId).first().isEmpty())
    }

    @Test
    fun restoreFencePreventsOldControlAndDelivery() = runTest {
        val initial = runningTask()
        assertTrue(ledger.canExecute(initial.permit))
        assertTrue(ProcessWriteGate.begin())
        try {
            assertFalse(ledger.canExecute(initial.permit))
        } finally {
            ProcessWriteGate.end()
        }
        assertFalse(ledger.canExecute(initial.permit))
        assertNull(ledger.get(initial.binding.taskId))
        assertTrue(ledger.observePendingProgress("bot", "session", spaceId).first().isEmpty())
    }

    @Test
    fun deletedAmendmentRequiresAUserDecision() = runTest {
        val initial = runningTask()
        val amend = submit("session", command = BotLiveInputCommand(initial.binding, BotLiveCommandKind.AMEND))
        val source = requireNotNull(amend.nativeCommand?.sourceMessageId)
        val claimed = requireNotNull(ledger.claimCommand(initial.binding))
        val row = requireNotNull(db.messageDao().getById("session", source))
        db.messageDao().upsert(row.copy(deletedAt = clock))
        assertNull(ledger.commandSource(claimed))
        val blocked = requireNotNull(ledger.acknowledgeCommand(claimed, BotLiveCommandOutcome.APPLIED))
        assertEquals(BotLivePhase.NEEDS_CONFIRMATION, blocked.phase)
        assertFalse(ledger.canExecute(initial.permit))
    }

    @Test
    fun quarantinedSnapshotCannotBeAdoptedByANewProcess() = runTest {
        val initial = runningTask()
        repository = newRepository()
        ledger.quarantineRestoredLiveTasks()
        assertEquals(0, ledger.recoverInterrupted())
        assertNull(ledger.get(initial.binding.taskId))
        assertTrue(ledger.observePendingProgress("bot", "session", spaceId).first().isEmpty())
        assertTrue(requireNotNull(repository.getTask(initial.binding.taskId)).nativeLive)
        assertFalse(ledger.canExecute(initial.permit))
    }

    @Test
    fun parkedApprovalAttemptRequeuesOnlyAfterLastAmendment() = runTest {
        val initial = runningTask()
        val run = requireNotNull(db.taskRunDao().getById(initial.binding.runId))
        val (step, approval) = requestApproval(initial, run)
        assertEquals(BotTaskStatus.WAITING_APPROVAL, repository.getTask(run.taskId)?.status)
        assertFalse(repository.settleApproval(approval.approvalId, ApprovalStatus.APPROVED, "model"))
        submit("session", command = BotLiveInputCommand(initial.binding, BotLiveCommandKind.AMEND))
        submit("session", command = BotLiveInputCommand(initial.binding, BotLiveCommandKind.AMEND))
        assertEquals(listOf(run.taskId), ledger.pendingControlTaskIds(initial.binding.generation))
        assertFalse(repository.settleApproval(approval.approvalId, ApprovalStatus.APPROVED, ApprovalService.ACTOR_USER))
        assertFalse(repository.resumeLiveApproval(approval.approvalId, initial.permit))
        assertEquals(StepExecutionStatus.RUNNING, repository.finishStep(step, livePermit = initial.permit).status)

        assertFalse(repository.parkStoppedLiveRun(run, initial.binding.generation - 1, "stale"))
        assertTrue(repository.parkStoppedLiveRun(run, initial.binding.generation, "control_pending"))
        assertTrue(repository.parkStoppedLiveRun(run, initial.binding.generation, "control_pending"))
        assertEquals(TaskRunStatus.UNKNOWN, db.taskRunDao().getById(run.runId)?.status)
        assertEquals(ApprovalStatus.INVALIDATED, repository.getApproval(approval.approvalId)?.status)
        assertEquals(BotLivePhase.RUNNING, ledger.get(run.taskId)?.phase)
        val late = repository.finishStep(step, livePermit = initial.permit)
        assertEquals(StepExecutionStatus.CANCELLED, late.status)

        val first = requireNotNull(ledger.claimCommand(initial.binding))
        assertTrue(requireNotNull(ledger.acknowledgeCommand(first, BotLiveCommandOutcome.APPLIED)).hasPendingControl)
        assertEquals(BotTaskStatus.NEEDS_USER, repository.getTask(run.taskId)?.status)
        val last = requireNotNull(ledger.claimCommand(initial.binding))
        assertEquals(BotLivePhase.QUEUED, ledger.acknowledgeCommand(last, BotLiveCommandOutcome.APPLIED)?.phase)
        assertEquals(BotTaskStatus.QUEUED, repository.getTask(run.taskId)?.status)
        val restarted = requireNotNull(repository.claimAndOpenRun(run.taskId)).second
        assertNotEquals(run.runId, restarted.runId)
        assertFalse(repository.parkStoppedLiveRun(run, initial.binding.generation, "late_stop"))
    }

    @Test
    fun nativeApprovalCanSettleAndResumeTheSameCurrentAttemptOnly() = runTest {
        val initial = runningTask()
        val run = requireNotNull(db.taskRunDao().getById(initial.binding.runId))
        val (step, approval) = requestApproval(initial, run)
        assertEquals(initial.permit.stateVersion, approval.nativeLiveStateVersion)
        assertFalse(ledger.canExecute(initial.permit))
        assertFalse(repository.resumeLiveApproval(approval.approvalId, initial.permit))
        clock += AgentBotRepository.LEASE_MS + 1
        assertTrue(repository.settleApproval(approval.approvalId, ApprovalStatus.APPROVED, ApprovalService.ACTOR_USER))
        assertNull(repository.transition(run.taskId, BotTaskStatusMachine.Event.RESUME_IN_PLACE))
        assertTrue(repository.resumeLiveApproval(approval.approvalId, initial.permit))
        assertTrue(ledger.canExecute(initial.permit))
        assertNull(
            repository.consumeApprovedApproval(
                run.taskId, run.runId, run.taskRevision, step.stepId,
                step.toolName, step.argumentsHash, "wrong-resource", step.sideEffect, initial.permit,
            ),
        )
        requireNotNull(
            repository.consumeApprovedApproval(
                run.taskId, run.runId, run.taskRevision, step.stepId,
                step.toolName, step.argumentsHash, approval.resourceVersion, step.sideEffect, initial.permit,
            ),
        )
        assertNull(
            repository.consumeApprovedApproval(
                run.taskId, run.runId, run.taskRevision, step.stepId,
                step.toolName, step.argumentsHash, approval.resourceVersion, step.sideEffect, initial.permit,
            ),
        )
        assertEquals(StepExecutionStatus.SUCCEEDED, repository.finishStep(step, livePermit = initial.permit).status)
        assertEquals(1, ledger.get(run.taskId)?.confirmedSteps)
    }

    @Test
    fun restartAfterApprovalCommitRequiresExplicitRecoveryAndCannotReuseApproval() = runTest {
        val initial = runningTask()
        val run = requireNotNull(db.taskRunDao().getById(initial.binding.runId))
        val (step, approval) = requestApproval(initial, run)
        assertTrue(repository.settleApproval(approval.approvalId, ApprovalStatus.APPROVED, ApprovalService.ACTOR_USER))
        assertEquals(BotTaskStatus.WAITING_APPROVAL, repository.getTask(run.taskId)?.status)

        repository = newRepository()
        assertFalse(repository.resumeLiveApproval(approval.approvalId, initial.permit))
        assertEquals(1, ledger.recoverInterrupted())
        assertEquals(0, ledger.recoverInterrupted())
        assertEquals(BotTaskStatus.NEEDS_USER, repository.getTask(run.taskId)?.status)
        assertEquals(BotLivePhase.RECOVERY, ledger.get(run.taskId)?.phase)
        assertEquals(ApprovalStatus.INVALIDATED, repository.getApproval(approval.approvalId)?.status)
        assertFalse(repository.resumeLiveApproval(approval.approvalId, initial.permit))
        assertNull(repository.claimAndOpenRun(run.taskId))
        assertNull(
            repository.consumeApprovedApproval(
                run.taskId, run.runId, run.taskRevision, step.stepId,
                step.toolName, step.argumentsHash, approval.resourceVersion, step.sideEffect, initial.permit,
            ),
        )
    }

    @Test
    fun clarificationUsesOriginalMessageOnceAndLeavesOtherCandidatesFrozen() = runTest {
        val initial = runningTask()
        val queued = requireNotNull(repository.createTaskForInput(creation(submit("session"))))
        val other = ledger.listTasks("bot", "session", spaceId).single { it.binding.taskId == queued.taskId }
        val freeze = submit("session", freezeBindings = listOf(initial.binding, other.binding, other.binding))
        val sourceId = freeze.event.dedupeKey.removePrefix("input:")
        assertEquals(setOf(initial.binding.taskId, queued.taskId), freeze.nativeFrozenTaskIds.toSet())
        assertEquals(setOf(initial.binding.taskId, queued.taskId), ledger.pendingControlTaskIds(initial.binding.generation).toSet())
        assertNull(repository.createTaskForInput(creation(freeze)))
        assertNull(repository.claimAndOpenRun(queued.taskId))
        assertFalse(ledger.canExecute(initial.permit))
        val run = requireNotNull(db.taskRunDao().getById(initial.binding.runId))
        assertTrue(repository.parkStoppedLiveRun(run, initial.binding.generation, "control_pending"))
        val selection = requireNotNull(ledger.resolveClarification(initial.binding, BotLiveCommandKind.AMEND, sourceId))
        assertEquals(selection, ledger.resolveClarification(initial.binding, BotLiveCommandKind.AMEND, sourceId))
        assertNull(ledger.resolveClarification(other.binding, BotLiveCommandKind.AMEND, sourceId))

        val pendingFreeze = requireNotNull(ledger.claimCommand(initial.binding))
        assertEquals(BotLiveCommandKind.FREEZE, pendingFreeze.command.kind)
        requireNotNull(ledger.acknowledgeCommand(pendingFreeze, BotLiveCommandOutcome.APPLIED))
        val resolved = requireNotNull(ledger.claimCommand(initial.binding))
        assertEquals(sourceId, ledger.commandSource(resolved)?.id)
        assertEquals(BotLivePhase.QUEUED, ledger.acknowledgeCommand(resolved, BotLiveCommandOutcome.APPLIED)?.phase)
        val otherClaim = requireNotNull(ledger.claimCommand(other.binding))
        assertEquals(BotLivePhase.NEEDS_CONFIRMATION, ledger.acknowledgeCommand(otherClaim, BotLiveCommandOutcome.APPLIED)?.phase)
        assertNull(repository.claimAndOpenRun(queued.taskId))
    }

    @Test
    fun aLaterControlSupersedesTheClarificationButton() = runTest {
        val initial = runningTask()
        val freeze = submit("session", freezeBindings = listOf(initial.binding))
        val oldSource = freeze.event.dedupeKey.removePrefix("input:")
        val later = submit("session", command = BotLiveInputCommand(initial.binding, BotLiveCommandKind.PAUSE))
        assertEquals(2L, later.nativeCommand?.sequence)
        assertNull(ledger.resolveClarification(initial.binding, BotLiveCommandKind.AMEND, oldSource))
        assertEquals(listOf(initial.binding.taskId), ledger.pendingControlTaskIds(initial.binding.generation))
    }

    @Test
    fun parkWithNoControlQuarantinesDispatchedOperation() = runTest {
        val initial = runningTask()
        val run = requireNotNull(db.taskRunDao().getById(initial.binding.runId))
        val action = BotLiveActionSpec("submit", BotLiveActionKind.SUBMIT, "b".repeat(64))
        val prepared = requireNotNull(ledger.prepareAction(initial.permit, action))
        assertTrue(ledger.authorizeAction(initial.binding, action.actionId, action.actionDigest, prepared.confirmationId))
        requireNotNull(ledger.beginAction(initial.permit, action))
        assertTrue(repository.parkStoppedLiveRun(run, initial.binding.generation, "interrupted"))
        assertEquals(BotLivePhase.RECOVERY, ledger.get(run.taskId)?.phase)
        assertEquals(BotLiveActionStatus.UNKNOWN, ledger.unresolvedActions(initial.binding).single().status)
        assertNull(repository.claimAndOpenRun(run.taskId))
    }

    private suspend fun requestApproval(initial: RunningTask, run: TaskRunEntity): Pair<TaskStepEntity, ApprovalRequestEntity> {
        val step = repository.recordStep(
            run.runId, 0, "fixture-step", "arguments", "", "", StepSideEffect.NO_BLIND_REPLAY,
            expectedRun = run, livePermit = initial.permit,
        )
        val approval = requireNotNull(
            repository.requestApproval(
                run.taskId, run.runId, run.taskRevision, step.stepId,
                "fixture-call", step.toolName, "Synthetic private arguments", step.argumentsHash, "resource", step.sideEffect, "NORMAL",
                livePermit = initial.permit,
            ),
        )
        assertEquals("", approval.argumentsRef)
        return step to approval
    }

    private suspend fun runningTask(body: String = "Synthetic task input"): RunningTask {
        insertConversation("bot", "session")
        val task = requireNotNull(repository.createTaskForInput(creation(submit("session", body = body))))
        val (running, run) = requireNotNull(repository.claimAndOpenRun(task.taskId))
        val scope = requireNotNull(
            ledger.snapshotScope(
                ExecutionScope(
                    botId = running.botId,
                    assistantId = running.botId,
                    originAgentSessionId = running.originSessionId,
                    taskId = running.taskId,
                    runId = run.runId,
                    taskRevision = run.taskRevision,
                    requestMessageId = running.requestMessageId,
                    generationId = run.fenceToken,
                    spaceId = running.executionSpaceId(),
                ),
            ),
        )
        val permit = requireNotNull(ledger.executionPermit(scope))
        return RunningTask(scope, permit)
    }

    private data class RunningTask(val scope: ExecutionScope, val permit: BotLivePermit) {
        val binding get() = permit.binding
    }

    private suspend fun insertConversation(botId: String, sessionId: String, external: Boolean = false, nativeSession: Boolean = true) {
        db.assistantDao().upsert(AssistantEntity(id = botId, name = "Fixture BOT"))
        db.sessionDao().insert(
            SessionEntity(
                id = sessionId,
                title = "Fixture",
                createdAt = clock,
                updatedAt = clock,
                assistantId = botId,
                isAgentSession = nativeSession,
                externalA2aSession = external,
            ),
        )
        repository.ensureBinding(botId, sessionId)
    }

    private suspend fun submit(
        sessionId: String,
        native: Boolean = true,
        command: BotLiveInputCommand? = null,
        freezeBindings: List<BotLiveBinding> = emptyList(),
        body: String = "Synthetic task input",
    ): AgentBotRepository.CommittedUserInput = requireNotNull(
        repository.commitUserInput(
            sessions = sessions,
            botId = "bot",
            sessionId = sessionId,
            message = UIMessage(id = Uuid.random(), role = MessageRole.USER, content = body),
            replacedMessageId = null,
            payloadRef = body,
            nativeLiveSpaceId = spaceId.takeIf { native },
            nativeLiveCommand = command,
            nativeLiveFreezeBindings = freezeBindings,
        ),
    )

    private fun creation(input: AgentBotRepository.CommittedUserInput) = TaskCreationInput(
        identity = AgentTurnIdentity(
            input.event.botId,
            input.event.originSessionId,
            input.event.dedupeKey.removePrefix("input:"),
            input.event.sequence,
        ),
        goal = "Find the fixture report",
        acceptanceCriteria = "Use the local fixture",
        resourceScope = "",
        spaceId = spaceId,
        nativeLive = true,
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
        AgentBotRepositoryRuntime(database = db, now = { clock }, currentSpaceId = { spaceId }),
    )
}
