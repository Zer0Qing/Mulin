package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolDefinition
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.computenode.BotLiveNodeControl
import io.zer0.muse.computenode.MuseNodeClient
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.audit.AuditLogger
import io.zer0.muse.data.session.MessageFtsDdl
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.data.subagent.SubagentSessionStore
import io.zer0.muse.data.subagent.SubagentThreadStore
import io.zer0.muse.tools.AgentConcurrencyLimiter
import io.zer0.muse.tools.SubagentRunner
import io.zer0.muse.tools.ToolApprovalRouter
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolExecutionContext
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRiskLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import java.io.File
import kotlin.uuid.Uuid

internal const val RACE_READ = "calculator"
internal const val RACE_DOWNLOAD = "browser_download"

internal data class RaceConversation(val botId: String, val sessionId: String)

internal data class RaceExecution(val run: TaskRunEntity, val permit: BotLivePermit) {
    val binding get() = permit.binding
    val taskId get() = binding.taskId
}

internal data class RaceModelRequest(
    val messages: List<UIMessage>,
    val tools: List<ToolDefinition>?,
)

internal class RaceScheduler(repository: AgentBotRepository, private val ledger: BotLiveLedger, scope: CoroutineScope) {
    private val wakeups = Channel<Unit>(Channel.CONFLATED)
    val queue = BotLiveSchedulerQueue(repository, ledger, scope, wake = { wakeups.trySend(Unit) })

    suspend fun drive(generation: Long) = queue.drive(generation)

    suspend fun settle(generation: Long) {
        drive(generation)
        while (ledger.pendingControlTaskIds(generation).isNotEmpty()) {
            wakeups.receive()
            drive(generation)
        }
    }
}

internal class BotLiveRaceFixture(
    val context: Context,
    private val scratch: File,
    private val diskBacked: Boolean,
) : AutoCloseable {
    var now = 120_000L
    var db = openDatabase()
        private set
    val settings by lazy { SettingsRepository(context, AuditLogger(db.auditLogDao())) }
    private var sessions = openSessions()
    var repository = openRepository()
        private set
    val ledger get() = checkNotNull(repository.liveLedger)
    private var threadStore = openThreads()
    private val limiter = AgentConcurrencyLimiter(maxConcurrent = 4, maxTotal = 1_000)
    private val nodeClient = MuseNodeClient(
        OkHttpClient.Builder().addInterceptor { error("Unexpected network dispatch in the synthetic fixture") }.build(),
        tunnelManager = null,
    )

    init {
        BotLiveNodeControl.initialize(context, db.remoteComputeNodeDao(), nodeClient)
    }

    private fun openDatabase(): MuseDb {
        val builder = if (diskBacked) {
            Room.databaseBuilder(context, MuseDb::class.java, File(scratch, "traffic.db").absolutePath)
        } else {
            Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
        }
        return builder.addCallback(object : RoomDatabase.Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL(MessageFtsDdl.createSql(useFts5 = false))
            }
        }).build()
    }

    private fun openSessions() = SessionRepository(
        sessionDao = db.sessionDao(),
        messageDao = db.messageDao(),
        database = db,
        context = context,
        messageImageStore = MessageImageStore(File(scratch, "images")),
    )

    private fun openRepository() = AgentBotRepository(
        AgentBotRepositoryDaos(
            db.botTaskDao(),
            db.taskRunDao(),
            db.taskStepDao(),
            db.botEventDao(),
            db.approvalRequestDao(),
            db.publicationOutboxDao(),
            db.botBindingDao(),
        ),
        AgentBotRepositoryRuntime(
            database = db,
            now = { now },
            currentSpaceId = { currentSpace() },
        ),
    )

    private fun openThreads() = SubagentThreadStore(
        db.subagentThreadDao(),
        SubagentSessionStore(File(scratch, "threads")),
    )

    fun reopen() {
        check(diskBacked)
        db.close()
        db = openDatabase()
        sessions = openSessions()
        repository = openRepository()
        threadStore = openThreads()
        BotLiveNodeControl.initialize(context, db.remoteComputeNodeDao(), nodeClient)
    }

    override fun close() = db.close()

    suspend fun currentSpace(): String = settings.currentSpaceIdFlow.first()

    suspend fun conversation(botId: String, sessionId: String): RaceConversation {
        db.assistantDao().upsert(AssistantEntity(id = botId, name = "Synthetic BOT"))
        db.sessionDao().insert(
            SessionEntity(
                id = sessionId,
                title = "Synthetic conversation",
                createdAt = now,
                updatedAt = now,
                assistantId = botId,
                isAgentSession = true,
            ),
        )
        repository.ensureBinding(botId, sessionId)
        BotLiveFeatures.setEnabled(botId, true)
        return RaceConversation(botId, sessionId)
    }

    suspend fun submit(
        conversation: RaceConversation,
        text: String,
        command: BotLiveInputCommand? = null,
        freezes: List<BotLiveBinding> = emptyList(),
    ): AgentBotRepository.CommittedUserInput = checkNotNull(
        repository.commitUserInput(
            sessions = sessions,
            botId = conversation.botId,
            sessionId = conversation.sessionId,
            message = UIMessage(id = Uuid.random(), role = MessageRole.USER, content = text),
            replacedMessageId = null,
            payloadRef = "",
            nativeLiveSpaceId = currentSpace(),
            nativeLiveCommand = command,
            nativeLiveFreezeBindings = freezes,
        ),
    )

    suspend fun createTask(conversation: RaceConversation): BotTaskEntity {
        val input = submit(conversation, "Find the synthetic report")
        return checkNotNull(
            repository.createTaskForInput(
                TaskCreationInput(
                    identity = AgentTurnIdentity(
                        conversation.botId,
                        conversation.sessionId,
                        input.event.dedupeKey.removePrefix("input:"),
                        input.event.sequence,
                    ),
                    goal = "Find the synthetic report",
                    acceptanceCriteria = "Use the synthetic result",
                    resourceScope = "",
                    spaceId = currentSpace(),
                    nativeLive = true,
                ),
            ),
        )
    }

    suspend fun claim(taskId: String): RaceExecution {
        val (task, run) = checkNotNull(repository.claimAndOpenRun(taskId))
        val scope = checkNotNull(
            ledger.snapshotScope(
                ExecutionScope(
                    botId = task.botId,
                    assistantId = task.botId,
                    originAgentSessionId = task.originSessionId,
                    taskId = taskId,
                    runId = run.runId,
                    taskRevision = run.taskRevision,
                    requestMessageId = task.requestMessageId,
                    generationId = run.fenceToken,
                    spaceId = task.executionSpaceId(),
                ),
            ),
        )
        return RaceExecution(run, checkNotNull(ledger.executionPermit(scope)))
    }

    suspend fun start(conversation: RaceConversation): RaceExecution = claim(createTask(conversation).taskId)

    fun queue(scope: CoroutineScope) = RaceScheduler(repository, ledger, scope)

    suspend fun deleteInput(conversation: RaceConversation, messageId: String) {
        val deleted = sessions.deleteMessageFromSession(messageId, conversation.sessionId, ProcessWriteGate.generation)
        check(messageId in deleted.orEmpty())
    }

    fun delivery() = BotLiveProgressDelivery(
        context,
        db,
        ledger,
        settings,
        progressEnabled = BotLiveFeatures::progress,
        now = { now },
    )

    fun run(
        scope: CoroutineScope,
        scheduler: RaceScheduler,
        execution: RaceExecution,
        read: suspend () -> String = { error("Unexpected synthetic read") },
        onDispatch: (String) -> Unit = {},
        model: suspend (RaceModelRequest) -> ChatCompletion,
    ): Deferred<SubagentRunner.Result> {
        val actions = BotLiveActions(ledger)
        val permit = execution.permit
        val binding = permit.binding
        val control = BotLiveSchedulerRunControl(
            permit = permit,
            authorized = {
                BotLiveFeatures.enabled(binding.botId) &&
                    scheduler.queue.executorIsActive(binding) && ledger.canExecute(permit)
            },
            verifiedAmendments = {
                ledger.appliedAmendments(binding)?.let { amendments ->
                    amendments.mapNotNull {
                        ledger.amendmentSource(binding, it.sequence)?.content?.takeIf(String::isNotBlank)
                    }.takeIf { it.size == amendments.size }
                }
            },
            actions = { current, name, callId, arguments, local, invoke ->
                onDispatch(name)
                actions.dispatch(current, name, callId, arguments, local, invoke)
            },
        )
        val tools = ToolRegistry(context)
        tools.register(
            ToolRegistry.ToolDef(
                name = RACE_READ,
                description = "Read the synthetic report total",
                parameters = emptyMap(),
                category = "built-in",
                riskLevel = ToolRiskLevel.SAFE,
            ),
        ) { read() }
        val runner = SubagentRunner(
            newModel(model),
            tools,
            threadStore,
            limiter,
            ToolConfigStore(context),
            ToolApprovalRouter(),
        )
        val attempt = scope.async(start = CoroutineStart.LAZY) {
            var nextStep = 0
            runner.run(
                SubagentRunner.Params(
                    task = "Find the synthetic report, calculate its total and download it",
                    access = "full",
                    unrestrictedAgentMode = true,
                    background = true,
                    toolExecutionContext = ToolExecutionContext(
                        scope = "bot-task",
                        spaceId = binding.spaceId,
                        assistantId = binding.botId,
                        sessionId = binding.originSessionId,
                        taskId = binding.taskId,
                        liveBrowserToolDefinitions = listOf(
                            ToolDefinition(RACE_DOWNLOAD, "Download the synthetic report", """{"type":"object"}"""),
                        ),
                    ),
                    parentTaskId = binding.taskId,
                    parentRunId = binding.runId,
                    taskRevision = binding.revision,
                    onToolStarted = { name, _ -> recordStep(execution, ++nextStep, name).stepId },
                    onToolFinished = { stepId, success ->
                        check(ledger.finishLiveStep(permit, stepId, success))
                    },
                    liveControl = control,
                ),
            )
        }
        scheduler.queue.track(execution.run, binding.generation, attempt)
        attempt.start()
        return attempt
    }

    suspend fun recordStep(
        execution: RaceExecution,
        index: Int,
        name: String,
        argumentsHash: String = "fixture-arguments",
    ): TaskStepEntity = repository.recordStep(
        runId = execution.run.runId,
        stepIndex = index,
        toolName = name,
        argumentsHash = argumentsHash,
        baseHash = "fixture-page",
        approvalId = "",
        sideEffect = if (name == RACE_READ) StepSideEffect.READ_ONLY else StepSideEffect.NO_BLIND_REPLAY,
        expectedRun = execution.run,
        generation = execution.binding.generation,
        livePermit = execution.permit,
    )

    private fun newModel(respond: suspend (RaceModelRequest) -> ChatCompletion): ChatService {
        val model = mockk<ChatService>()
        coEvery {
            model.completeText(
                messages = any(),
                model = any(),
                temperature = any(),
                maxTokens = any(),
                tools = any(),
                toolChoice = any(),
                nativeWebSearch = any(),
                reasoningLevel = any(),
                providerConfig = any(),
                mode = any(),
                topP = any(),
                sessionId = any(),
                requireCurrentBinding = any(),
                beforeDispatch = any(),
                privateFacts = any(),
                utilityPurpose = any(),
                utilityTrigger = any(),
                singleAttempt = any(),
            )
        } coAnswers {
            assertTrue("Native model calls must request a single provider attempt", arg<Boolean>(17))
            arg<(suspend () -> Unit)?>(13)?.invoke()
            respond(RaceModelRequest(firstArg(), arg(4)))
        }
        return model
    }
}
