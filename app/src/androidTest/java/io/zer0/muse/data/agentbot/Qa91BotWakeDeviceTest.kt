package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.ChatService
import io.zer0.ai.ProviderConfigStore
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.MessageFtsDdl
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.terminal.TerminalJobRegistry
import io.zer0.muse.ui.chat.ChatReplyTestServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class Qa91BotWakeDeviceTest {
    @Test fun terminalExitRequestsOneToolFreeExplanationAndPublishesOneReply() = verify(cancel = false)

    @Test fun cancellingTheTaskBeforeTerminalExitSuppressesTheModelAndReply() = verify(cancel = true)

    private fun verify(cancel: Boolean) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val token = UUID.randomUUID().toString()
        val database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(MessageFtsDdl.createSql(useFts5 = false))
                }
            }).build()
        val fixture = Fixture(context, database, token)
        val wakeups = Channel<Unit>(Channel.UNLIMITED)
        val queueJob = SupervisorJob(coroutineContext[Job])
        val queueScope = CoroutineScope(coroutineContext + queueJob)
        try {
            ChatReplyTestServer(listOf(BotLiveWakeNext.COMPARE_WITH_GOAL.name)).use { server ->
                val model = Model(id = "qa91-receipts", providerId = token)
                val provider = ProviderConfig(
                    id = token,
                    displayName = "Synthetic receipt provider",
                    type = ProviderType.OPENAI,
                    baseUrl = server.baseUrl,
                    models = listOf(model),
                    allowMissingApiKey = true,
                )
                val chat = ChatService(object : ProviderConfigStore {
                    override suspend fun get() = provider
                    override suspend fun getAllProviders() = listOf(provider)
                    override suspend fun getPreferredModel() = model
                })
                val queue = BotLiveWakeQueue(
                    fixture.ledger,
                    queueScope,
                    { wakeups.trySend(Unit) },
                    continueWork = { _, work, current, markDispatch ->
                        continueBotLiveWork(chat, provider, model, work, current, markDispatch)
                    },
                )
                val waiting = fixture.register()
                val generation = waiting.binding.generation
                var starts = 0
                suspend fun drive() = queue.drive(generation, mayStart = { true }, onStarted = { starts++ })
                assertEquals(BotLivePhase.WAITING_RESULT, fixture.ledger.get(waiting.binding.taskId)?.phase)
                drive()
                if (cancel) {
                    fixture.cancel(waiting)
                    assertEquals(BotLivePhase.CANCELLED, fixture.ledger.get(waiting.binding.taskId)?.phase)
                }
                fixture.release()
                withTimeout(15_000) { wakeups.receive() }
                drive()
                if (!cancel) {
                    if (starts == 0) {
                        assertEquals(BotLiveReceiptStage.READY, database.botLiveLedgerDao().receipt(waiting.receiptId)?.stage)
                        drive()
                    }
                    withTimeout(25_000) {
                        while (database.botLiveLedgerDao().receipt(waiting.receiptId)?.stage != BotLiveReceiptStage.CONSUMED) {
                            wakeups.receive()
                        }
                    }
                }
                repeat(3) {
                    fixture.driver.tick()
                    drive()
                }
                assertEquals(if (cancel) 0 else 1, starts)

                val posted = database.messageDao().getById(waiting.binding.originSessionId, waiting.receiptId)
                if (cancel) {
                    assertEquals(BotLivePhase.CANCELLED, fixture.ledger.get(waiting.binding.taskId)?.phase)
                    assertTrue(server.requests.isEmpty())
                    assertNull(posted)
                } else {
                    server.awaitResponses()
                    val request = Json.parseToJsonElement(server.requests.single()).jsonObject
                    assertTrue(request["tools"]?.jsonArray.orEmpty().isEmpty())
                    val messages = request.getValue("messages").jsonArray.map { it.jsonObject }
                    assertTrue(messages.none { it["role"]?.jsonPrimitive?.content == "user" })
                    assertTrue(server.requests.single().contains("terminal=EXITED"))
                    assertFalse(server.requests.single().contains(COMMAND))
                    assertEquals(waiting.binding.requestMessageId, checkNotNull(posted).replyToMessageId)
                    val expectedChoice = context.getString(R.string.ux91_wake_compare_goal)
                    assertTrue(posted.content.contains(expectedChoice))
                    val delivered = database.botLiveLedgerDao().receipt(waiting.receiptId)
                    assertEquals(BotLiveReceiptStage.DELIVERED, delivered?.stage)
                    assertEquals(BotLiveWakeNext.COMPARE_WITH_GOAL, delivered?.nextStep)
                    val rows = fixture.sessions.getRecentMessages(waiting.binding.originSessionId, 20)
                    assertEquals(1, rows.count { it.role == MessageRole.ASSISTANT && it.content.contains(expectedChoice) })
                }
            }
        } finally {
            queueJob.cancelAndJoin()
            fixture.close()
            wakeups.close()
            database.close()
        }
    }

    private class Fixture(private val context: Context, private val database: MuseDb, private val botId: String) : AutoCloseable {
        val sessions = SessionRepository(
            sessionDao = database.sessionDao(),
            messageDao = database.messageDao(),
            database = database,
            context = context,
            messageImageStore = MessageImageStore(context.cacheDir.resolve("qa91-wake-$botId")),
        )
        private val repository = AgentBotRepository(
            AgentBotRepositoryDaos(
                database.botTaskDao(),
                database.taskRunDao(),
                database.taskStepDao(),
                database.botEventDao(),
                database.approvalRequestDao(),
                database.publicationOutboxDao(),
                database.botBindingDao(),
            ),
            AgentBotRepositoryRuntime(database = database, currentSpaceId = { SPACE }),
        )
        val ledger = checkNotNull(repository.liveLedger)
        val driver = AgentBotBackgroundDriver(
            context,
            repository,
            BotInboxProcessor(repository),
            AgentBotResultPublisher(context, PublicationService(database, repository, sessions)),
            GlobalContext.get().get<SettingsRepository>(),
        )
        private val owner = UUID.randomUUID().toString()
        private val released = CountDownLatch(1)
        private var receipt: BotLiveReceipt? = null
        private var jobId: String? = null

        suspend fun register(): BotLiveReceipt {
            BotLiveFeatures.initialize(context)
            BotLiveFeatures.setEnabled(botId, true)
            BotLiveFeatures.setAutoContinue(botId, true)
            database.assistantDao().upsert(AssistantEntity(id = botId, name = "Synthetic receipt BOT", memoryEnabled = false))
            val now = System.currentTimeMillis()
            database.sessionDao().insert(
                SessionEntity(owner, "Synthetic receipt conversation", now, now, assistantId = botId, isAgentSession = true),
            )
            repository.ensureBinding(botId, owner)
            val user = UIMessage(role = MessageRole.USER, content = "Run this command:\n```sh\n$COMMAND\n```\nThen review the task result.")
            val accepted = checkNotNull(repository.commitUserInput(sessions, botId, owner, user, null, "", nativeLiveSpaceId = SPACE))
            val task = checkNotNull(
                repository.createTaskForInput(
                    TaskCreationInput(
                        identity = AgentTurnIdentity(botId, owner, user.id.toString(), accepted.event.sequence),
                        goal = "Check the fixture",
                        acceptanceCriteria = "A captured exit code",
                        resourceScope = "",
                        spaceId = SPACE,
                        nativeLive = true,
                    ),
                ),
            )
            val run = checkNotNull(repository.claimAndOpenRun(task.taskId)).second
            val scope = checkNotNull(
                ledger.snapshotScope(
                    ExecutionScope(
                        botId = botId, assistantId = botId, originAgentSessionId = owner, taskId = task.taskId,
                        runId = run.runId, taskRevision = run.taskRevision, requestMessageId = user.id.toString(),
                        generationId = run.fenceToken, spaceId = SPACE,
                    ),
                ),
            )
            val permit = checkNotNull(ledger.executionPermit(scope))
            val raw = """{"command":"$COMMAND"}"""
            val hash = StagedArtifactStore.hashOf(raw)
            val step = repository.recordStep(
                run.runId, 0, BOT_LIVE_TERMINAL_START, hash, "", "", StepSideEffect.NO_BLIND_REPLAY,
                expectedRun = run, livePermit = permit,
            )
            val approval = checkNotNull(
                repository.requestApproval(
                    task.taskId, run.runId, run.taskRevision, step.stepId, CALL, BOT_LIVE_TERMINAL_START,
                    "", hash, "", step.sideEffect, "HIGH", livePermit = permit,
                ),
            )
            check(repository.settleApproval(approval.approvalId, ApprovalStatus.APPROVED, ApprovalService.ACTOR_USER))
            check(repository.resumeLiveApproval(approval.approvalId, permit))
            checkNotNull(
                repository.consumeApprovedApproval(
                    task.taskId, run.runId, run.taskRevision, step.stepId, step.toolName, hash, "", step.sideEffect, permit,
                ),
            )
            val prepared = checkNotNull(ledger.prepareTerminalReceipt(permit, CALL, raw))
            val job = TerminalJobRegistry.workspaceJobs.submitBound(
                "Synthetic terminal",
                COMMAND,
                { _, _ ->
                    object : TerminalJobRegistry.Handle {
                        override fun waitFor(): Int {
                            check(released.await(30, TimeUnit.SECONDS))
                            return 0
                        }

                        override fun kill() = release()
                    }
                },
                TerminalJobRegistry.Binding(owner, SPACE, botId, task.taskId, user.id.toString(), CALL),
            )
            check(job is TerminalJobRegistry.SubmitResult.Accepted)
            val started = checkNotNull(job.startedJob)
            jobId = started.jobId
            withContext(BotLiveTerminalCall(ledger, prepared)) { recordBotLiveTerminalSubmission(started) }
            return checkNotNull(database.botLiveLedgerDao().receipt(prepared.receiptId)).also { receipt = it }
        }

        suspend fun cancel(wait: BotLiveReceipt) {
            checkNotNull(ledger.enqueueUiCommand(wait.binding, BotLiveCommandKind.CANCEL, "qa91-cancel", wait.stateVersion))
            val task = checkNotNull(repository.getTask(wait.binding.taskId))
            check(repository.requestTaskCancellation(task, wait.binding.generation))
            check(repository.settleTaskCancellation(task, wait.binding.generation))
        }

        fun release() = released.countDown()

        override fun close() {
            jobId?.let { TerminalJobRegistry.workspaceJobs.kill(it, owner) }
            release()
            receipt?.let(BotLiveTerminalObservations::remove)
            BotLiveFeatures.setAutoContinue(botId, false)
            BotLiveFeatures.setEnabled(botId, false)
        }
    }

    private companion object {
        const val SPACE = "qa91-wake-space"
        const val CALL = "qa91-wake-call"
        const val COMMAND = "printf qa91_fixture"
    }
}
