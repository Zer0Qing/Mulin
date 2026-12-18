package io.zer0.muse.ui.agentbot

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import io.zer0.ai.ChatService
import io.zer0.ai.ProviderConfigStore
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelAbility
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.AgentBotRepository
import io.zer0.muse.data.agentbot.AgentBotRepositoryDaos
import io.zer0.muse.data.agentbot.AgentBotRepositoryRuntime
import io.zer0.muse.data.agentbot.AgentBotResultPublisher
import io.zer0.muse.data.agentbot.AgentConversationFacade
import io.zer0.muse.data.agentbot.AgentStreamCoordinator
import io.zer0.muse.data.agentbot.AgentStreamCoordinatorDependencies
import io.zer0.muse.data.agentbot.AgentTurnIdentity
import io.zer0.muse.data.agentbot.AnnotationKind
import io.zer0.muse.data.agentbot.ApprovalService
import io.zer0.muse.data.agentbot.BotAnnotationEntity
import io.zer0.muse.data.agentbot.BotAnnotationService
import io.zer0.muse.data.agentbot.BotBindingEntity
import io.zer0.muse.data.agentbot.BotGoalPlanRun
import io.zer0.muse.data.agentbot.BotInboxProcessor
import io.zer0.muse.data.agentbot.BotLiveFeatures
import io.zer0.muse.data.agentbot.BotResourceGovernor
import io.zer0.muse.data.agentbot.BotResultApplier
import io.zer0.muse.data.agentbot.BotReviewWorker
import io.zer0.muse.data.agentbot.BotTaskScheduler
import io.zer0.muse.data.agentbot.BotTaskSchedulerDependencies
import io.zer0.muse.data.agentbot.ConversationToolAllowanceStore
import io.zer0.muse.data.agentbot.ExecutionScope
import io.zer0.muse.data.agentbot.ForegroundCoordinator
import io.zer0.muse.data.agentbot.PublicationService
import io.zer0.muse.data.agentbot.StagedArtifactStore
import io.zer0.muse.data.agentbot.TaskCreationInput
import io.zer0.muse.data.agentbot.TranscriptRestorer
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.audit.AuditLogger
import io.zer0.muse.data.session.MessageFtsDdl
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.data.subagent.SubagentSessionStore
import io.zer0.muse.data.subagent.SubagentThreadStore
import io.zer0.muse.tools.AgentConcurrencyLimiter
import io.zer0.muse.tools.SubagentRunner
import io.zer0.muse.tools.ToolApprovalRouter
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRiskLevel
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.speech.TtsManager
import io.zer0.muse.ui.speech.VoicePlaybackController
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.util.RuntimeLocaleProvider
import io.zer0.muse.workspace.WorkspaceManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.koin.compose.KoinIsolatedContext
import org.koin.core.context.GlobalContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import java.io.Closeable
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal class BotLiveConversationDeviceFixture(
    private val context: Context,
    private val timingDatabase: BotLiveTimingDatabase? = null,
    private val foregroundResponse: ((String) -> Flow<ChatStreamEvent>?)? = null,
    beforeLoopbackResponse: (String) -> Boolean = { true },
    loopbackResponse: (String) -> String? = { null },
    holdNewRuns: Boolean = false,
) : Closeable {
    val botId = "live86-${UUID.randomUUID()}"
    private val directory = Files.createTempDirectory(context.cacheDir.toPath(), "live86-fixture-").toFile()
    private val preferencesNames = ConcurrentHashMap.newKeySet<String>()
    private val isolatedContext = object : ContextWrapper(context) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir() = directory
        override fun getNoBackupFilesDir() = directory
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val isolatedName = "$botId-$name"
            preferencesNames.add(isolatedName)
            return super.getSharedPreferences(isolatedName, mode)
        }
    }
    private val database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
        .apply { timingDatabase?.let { openHelperFactory(it) } }
        .addCallback(object : RoomDatabase.Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL(MessageFtsDdl.createSql(useFts5 = false))
            }
        })
        .build()
    private val memory = Room.inMemoryDatabaseBuilder(context, io.zer0.memory.fact.FactDb::class.java).build()
    private val settings = SettingsRepository(isolatedContext, AuditLogger(database.auditLogDao()))
    private val services = koinApplication {
        modules(
            module {
                single { settings }
                single { database }
                single { AssistantRepository(database.assistantDao(), isolatedContext, settings) }
                single { repository }
                single { sessions }
                single { WorkspaceManager(isolatedContext) }
                single { io.zer0.muse.tools.DelegationPauseManager() }
                single { io.zer0.muse.tools.DelegationChainTracker() }
                single { GlobalContext.get().get<TtsManager>() }
                single { VoicePlaybackController() }
            },
        )
    }
    private val schedulerJob = SupervisorJob()
    private val repository = AgentBotRepository(
        AgentBotRepositoryDaos(
            task = database.botTaskDao(),
            run = database.taskRunDao(),
            step = database.taskStepDao(),
            event = database.botEventDao(),
            approval = database.approvalRequestDao(),
            publication = database.publicationOutboxDao(),
            binding = database.botBindingDao(),
            annotation = database.botAnnotationDao(),
            card = database.botMessageCardDao(),
            routine = database.botRoutineDao(),
        ),
        AgentBotRepositoryRuntime(database = database, currentSpaceId = { settings.currentSpaceIdFlow.first() }),
    )
    private val sessions = SessionRepository(
        sessionDao = database.sessionDao(),
        messageDao = database.messageDao(),
        database = database,
        context = isolatedContext,
        messageImageStore = MessageImageStore(directory.resolve("images")),
    )
    private val progressDelivery = io.zer0.muse.data.agentbot.BotLiveProgressDelivery(
        isolatedContext,
        database,
        checkNotNull(repository.liveLedger),
        settings,
        progressEnabled = { assistant -> assistant == botId && BotLiveFeatures.enabled(assistant) },
    )
    private val backgroundModel = LoopbackModel(beforeLoopbackResponse, loopbackResponse)
    val foregroundInputs = CopyOnWriteArrayList<String>()
    val backgroundRequests: List<String> get() = backgroundModel.requests.toList()
    val toolStarts = CopyOnWriteArrayList<String>()
    val toolStops = CopyOnWriteArrayList<String>()
    val waitingForFirstToken = CompletableDeferred<Unit>()
    val waitingDuringStream = CompletableDeferred<Unit>()
    private val model = Model(
        id = "live86-model",
        providerId = botId,
        abilities = setOf(ModelAbility.TOOL),
        inputModalities = setOf("text", "image"),
    )
    private val provider = ProviderConfig(
        id = botId,
        displayName = "合成模型",
        baseUrl = backgroundModel.baseUrl,
        models = listOf(model),
        allowMissingApiKey = true,
    )
    private val backgroundConfig = object : ProviderConfigStore {
        override suspend fun get() = provider
        override suspend fun getAllProviders() = listOf(provider)
        override suspend fun getPreferredModel() = model
    }
    private val backgroundChat = ChatService(backgroundConfig)
    private val stream = AgentStreamCoordinator.StreamingClient { messages, _, config, selectedModel, _ ->
        flow {
            check(config?.id == provider.id && selectedModel?.id == model.id)
            val text = messages.last { it.role == MessageRole.USER }.content
            foregroundInputs += text
            val response = foregroundResponse?.invoke(text)
            if (response != null) {
                emitAll(response)
                return@flow
            }
            when (text) {
                BEFORE_FIRST_TOKEN -> {
                    waitingForFirstToken.complete(Unit)
                    awaitCancellation()
                }
                DURING_STREAM -> {
                    emit(ChatStreamEvent.ContentDelta(STREAM_PREFIX))
                    waitingDuringStream.complete(Unit)
                    awaitCancellation()
                }
            }
            emit(ChatStreamEvent.ContentDelta(ORDINARY_REPLY))
            emit(ChatStreamEvent.Done("stop"))
        }
    }
    private val publication = PublicationService(database, repository, sessions)
    private val governor = BotResourceGovernor()
    private val registry = ToolRegistry(isolatedContext).apply {
        register(
            ToolRegistry.ToolDef(
                name = "calculator",
                description = "Calculate a synthetic total",
                parameters = mapOf("expression" to "Synthetic arithmetic expression"),
                required = setOf("expression"),
                riskLevel = ToolRiskLevel.SAFE,
            ),
        ) { arguments ->
            val expression = arguments.getValue("expression")
            toolStarts += expression
            if (expression == FIRST_EXPRESSION) {
                try {
                    awaitCancellation()
                } finally {
                    toolStops += expression
                }
            }
            "43"
        }
    }
    private val toolConfiguration = ToolConfigStore(isolatedContext)
    private val staging = StagedArtifactStore(directory.resolve("artifacts"))
    private val runner = SubagentRunner(
        chatService = backgroundChat,
        toolRegistry = registry,
        threadStore = SubagentThreadStore(database.subagentThreadDao(), SubagentSessionStore(directory.resolve("threads"))),
        concurrencyLimiter = AgentConcurrencyLimiter(),
        toolConfigStore = toolConfiguration,
        toolApprovalRouter = ToolApprovalRouter(),
    )
    private val steering = io.zer0.muse.data.agentbot.LiveMissionProgressBus()
    val scheduler = BotTaskScheduler(
        repository,
        runner,
        CoroutineScope(schedulerJob + Dispatchers.Default),
        BotTaskSchedulerDependencies(
            execution = BotTaskSchedulerDependencies.Execution(governor = governor).let {
                if (holdNewRuns) it.copy(maxConcurrentRuns = 0) else it
            },
            integrations = BotTaskSchedulerDependencies.Integrations(toolRegistry = registry, progressBus = steering),
        ),
    )
    val sessionId: String = runBlocking {
        BotLiveFeatures.initialize(context)
        settings.awaitStartupWork()
        settings.saveMemoryEnabled(false)
        settings.saveNotificationPolicy("never")
        settings.saveLanguage("zh")
        memory.memorySpaceDao().upsert(
            io.zer0.memory.space.MemorySpaceEntity(id = SPACE, name = "合成资料", createdAt = "2026-12-12T00:00:00"),
        )
        settings.saveCurrentSpaceId(SPACE)
        settings.upsertProvider(provider)
        settings.setActiveProvider(provider.id)
        settings.saveSelectedModel(model.id)
        database.assistantDao().upsert(AssistantEntity(id = botId, name = BOT_NAME, memoryEnabled = false))
        sessions.createAgentSession(botId).also { session ->
            database.botBindingDao().upsert(BotBindingEntity(botId, botId, session))
        }
    }
    var viewModel = newViewModel()
        private set

    private fun newViewModel() = AgentBotViewModel(
        repository = repository,
        facade = AgentConversationFacade(repository, onUserAccepted = { _, messageId ->
            timingDatabase?.observeFollowUp(messageId) { settings.currentSpaceIdFlow.first() }
        }),
        inbox = BotInboxProcessor(repository),
        scheduler = scheduler,
        publication = publication,
        approvals = ApprovalService(repository),
        allowances = ConversationToolAllowanceStore(isolatedContext),
        coordinator = ForegroundCoordinator(
            modelCaller = ForegroundCoordinator.ModelCaller { error("Expected the synthetic foreground stream") },
            publication = publication,
            governor = governor,
        ),
        sessions = sessions,
        resultApplier = BotResultApplier(repository, staging, BotReviewWorker()),
        restorer = TranscriptRestorer(sessions),
        results = AgentBotResultPublisher(isolatedContext, publication, settings, progressDelivery),
        streamCoordinator = AgentStreamCoordinator(
            streamingClient = object : AgentStreamCoordinator.StreamingClient by stream {
                override suspend fun streamAnswerOnce(
                    messages: List<UIMessage>,
                    providerConfig: ProviderConfig,
                    model: Model,
                    sessionId: String,
                    reasoningLevel: ReasoningLevel,
                ) = stream.stream(messages, emptyList(), providerConfig, model, sessionId)
            },
            publication = publication,
            governor = governor,
            dependencies = AgentStreamCoordinatorDependencies(
                agentBotRepository = repository,
                checkpointRepository = sessions,
                toolRegistry = registry,
                settings = settings,
            ),
        ),
        annotationService = BotAnnotationService(database.botAnnotationDao()),
        configStore = settings,
        settingsRepository = settings,
        appContext = isolatedContext,
        assistantRepository = services.koin.get(),
        liveChatService = backgroundChat,
    )

    val ledger get() = checkNotNull(repository.liveLedger)
    fun setAgentThinkingVisible(visible: Boolean) = runBlocking {
        settings.updateChatPreferences { it.withAgentThinkingVisibility(visible) }
    }

    fun states() = runBlocking { ledger.listTasks(botId, sessionId, SPACE) }
    fun taskIds() = runBlocking { repository.listTasks(botId).filter { it.originSessionId == sessionId }.map { it.taskId }.toSet() }

    fun goalRuns() = runBlocking {
        repository.observeGoalPlans(
            io.zer0.muse.data.agentbot.BotGoalScope(botId, sessionId, SPACE, io.zer0.common.ProcessWriteGate.generation),
        ).first()
    }

    fun queuedInstructions(taskId: String) = runBlocking {
        val task = checkNotNull(repository.getTask(taskId))
        val target = io.zer0.muse.data.agentbot.TaskSteeringTarget.from(task)
        steering.currentSteering(target, io.zer0.common.ProcessWriteGate.generation)?.instructions.orEmpty()
    }
    fun runs(taskId: String) = runBlocking { repository.listRuns(taskId) }
    fun messages(session: String = sessionId): List<UIMessage> = runBlocking { sessions.getRecentMessages(session, 100) }
    fun seedComposerDraft(text: String, images: List<String> = emptyList(), fromPrediction: Boolean = false) = runBlocking {
        sessions.saveComposerDraft(sessionId, images) { refs ->
            io.zer0.muse.ui.chat.ChatInputDraft(text = text, imageRefs = refs, fromAgentPrediction = fromPrediction).encode()
        }
    }

    fun anotherAgentSession(): String = runBlocking { sessions.createAgentSession(botId) }
    fun seedOlderTranscript(labels: List<String>) = runBlocking {
        labels.forEach { label ->
            sessions.appendMessage(sessionId, UIMessage(role = MessageRole.USER, content = label))
        }
    }

    fun deliverFixtureProgress(taskId: String, milestone: String, onVerified: () -> Unit = {}) = runBlocking {
        val state = checkNotNull(ledger.get(taskId))
        check(
            ledger.appendProgress(
                state.binding,
                io.zer0.muse.data.agentbot.BotLiveProgressKind.NEEDS_USER,
                milestone,
                state.stateVersion,
                state.lastProgressSequence + 1,
            ),
        )
        onVerified()
        progressDelivery.drain()
    }
    fun reactions(messageId: String) = runBlocking {
        database.botAnnotationDao().activeForMessage(messageId).filter { annotation ->
            annotation.kind == AnnotationKind.REACTION && annotation.actorType == BotAnnotationEntity.ACTOR_BOT
        }
    }

    fun nativeSource(messageId: String) = runBlocking { database.botLiveLedgerDao().input(messageId) }
    fun command(taskId: String, messageId: String) = runBlocking {
        database.botLiveLedgerDao().commandBySource(taskId, "message:$messageId")
    }

    fun taskStatus(taskId: String) = runBlocking { checkNotNull(repository.getTask(taskId)).status }

    fun goalPermitCheck(active: BotGoalPlanRun): () -> Boolean {
        val run = runs(active.task.taskId).single { it.runId == active.runId }
        val generation = io.zer0.common.ProcessWriteGate.generation
        return { runBlocking { repository.mayExecuteGoalPlan(active.task, run, generation) } }
    }

    fun currentPermit(taskId: String) = runBlocking {
        val binding = checkNotNull(ledger.get(taskId)).binding
        val run = repository.listRuns(taskId).single { it.runId == binding.runId }
        val scope = checkNotNull(
            ledger.snapshotScope(
                ExecutionScope(
                    botId = botId,
                    assistantId = botId,
                    originAgentSessionId = sessionId,
                    taskId = taskId,
                    runId = binding.runId,
                    taskRevision = binding.revision,
                    requestMessageId = binding.requestMessageId,
                    generationId = run.fenceToken,
                    spaceId = SPACE,
                    storageGeneration = binding.generation,
                ),
            ),
        )
        checkNotNull(ledger.executionPermit(scope))
    }

    fun ordinaryInput(text: String) = runBlocking {
        val ordinarySession = sessions.createSession(botId)
        val message = UIMessage(role = MessageRole.USER, content = text)
        val receipt = checkNotNull(
            repository.commitUserInput(
                sessions = sessions,
                botId = botId,
                sessionId = ordinarySession,
                message = message,
                replacedMessageId = null,
                payloadRef = "",
                nativeLiveSpaceId = SPACE,
            ),
        )
        val task = repository.createTaskForInput(
            TaskCreationInput(
                identity = AgentTurnIdentity(botId, ordinarySession, message.id.toString(), receipt.event.sequence),
                goal = text,
                acceptanceCriteria = "",
                resourceScope = "",
                spaceId = SPACE,
                nativeLive = true,
            ),
        )
        check(task == null) { "An ordinary conversation admitted a native BOT task" }
        ordinarySession to message.id.toString()
    }

    fun reopen() {
        closeViewModel()
        viewModel = newViewModel()
    }

    @Composable
    fun Screen(language: String = "zh", dark: Boolean = false, content: @Composable (@Composable () -> Unit) -> Unit = { it() }) {
        KoinIsolatedContext(services) {
            RuntimeLocaleProvider(language) {
                content {
                    MuseTheme(darkTheme = dark) {
                        val vm = viewModel
                        LaunchedEffect(vm) { vm.bind(botId, sessionId) }
                        AgentBotScreen(
                            viewModel = vm,
                            modifier = Modifier.fillMaxSize(),
                            assistantName = BOT_NAME,
                            leadingIcon = MuseIcons.sliders,
                            leadingLabel = "设置",
                            onLeadingClick = {},
                            onOpenSearch = {},
                            profileOpen = false,
                            onProfileOpenChange = {},
                        )
                    }
                }
            }
        }
    }

    private fun closeViewModel() = runBlocking {
        viewModel.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
    }

    override fun close() {
        try {
            closeViewModel()
            scheduler.stop()
            runBlocking { schedulerJob.cancelAndJoin() }
            backgroundModel.close()
        } finally {
            BotLiveFeatures.setEnabled(botId, false)
            // The fixture only owns preference keys with its generated assistant ID.
            val preferences = context.getSharedPreferences("bot_live_features", Context.MODE_PRIVATE)
            check(
                preferences.edit()
                    .remove("$botId.enabled")
                    .remove("$botId.progress")
                    .remove("$botId.web")
                    .remove("$botId.taskReactions")
                    .commit(),
            )
            services.close()
            settings.shutdown()
            database.close()
            memory.close()
            preferencesNames.forEach { context.deleteSharedPreferences(it) }
            directory.deleteRecursively()
        }
    }

    private class LoopbackModel(
        private val beforeResponse: (String) -> Boolean,
        private val responseOverride: (String) -> String?,
    ) : Closeable {
        private val listener = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        private val executor = Executors.newSingleThreadExecutor()
        val baseUrl = "http://127.0.0.1:${listener.localPort}/v1"
        val requests = CopyOnWriteArrayList<String>()
        private val server = executor.submit {
            while (!listener.isClosed) {
                val socket = try {
                    listener.accept()
                } catch (failure: SocketException) {
                    if (listener.isClosed) break
                    throw failure
                }
                socket.use { connection ->
                    connection.soTimeout = 5_000
                    val request = readRequest(DataInputStream(connection.getInputStream().buffered()))
                    requests += request
                    if (!beforeResponse(request)) return@use
                    val body = responseOverride(request) ?:
                        if (request.contains("\"name\":\"calculator\"")) TOOL_COMPLETION else TEXT_COMPLETION
                    val bytes = body.encodeToByteArray()
                    connection.getOutputStream().apply {
                        write(
                            (
                                "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                                    "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                                ).encodeToByteArray(),
                        )
                        write(bytes)
                        flush()
                    }
                }
            }
        }

        @Suppress("DEPRECATION")
        private fun readRequest(input: DataInputStream): String {
            check(input.readLine()?.startsWith("POST /v1/chat/completions ") == true)
            val size = generateSequence(input::readLine).takeWhile(String::isNotEmpty)
                .single { it.substringBefore(':').equals("Content-Length", ignoreCase = true) }
                .substringAfter(':').trim().toInt()
            return ByteArray(size).also(input::readFully).decodeToString()
        }

        override fun close() {
            listener.close()
            executor.shutdown()
            server.get(10, TimeUnit.SECONDS)
        }
    }

    companion object {
        const val BOT_NAME = "纸鸢"
        const val BEFORE_FIRST_TOKEN = "请说一句问候。"
        const val DURING_STREAM = "请讲一句故事。"
        const val STREAM_PREFIX = "纸鸢刚飞过窗前。"
        const val ORDINARY_REPLY = "这条消息已收到。"
        const val FIRST_EXPRESSION = "41+1"
        private const val SPACE = "live86-synthetic-space"
        private const val TEXT_COMPLETION =
            """{"choices":[{"index":0,"message":{"role":"assistant","content":"已核对合成资料。"},"finish_reason":"stop"}]}"""
        private const val TOOL_COMPLETION = """
            {"choices":[{"index":0,"message":{"role":"assistant","tool_calls":[
                {"id":"live86-first","type":"function","function":{"name":"calculator","arguments":"{\"expression\":\"41+1\"}"}},
                {"id":"live86-next","type":"function","function":{"name":"calculator","arguments":"{\"expression\":\"42+1\"}"}}
            ]},"finish_reason":"tool_calls"}]}
        """
    }
}
