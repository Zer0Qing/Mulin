package io.zer0.muse.ui.agentbot

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.AgentBotRepository
import io.zer0.muse.data.agentbot.AgentBotResultPublisher
import io.zer0.muse.data.agentbot.AgentConversationFacade
import io.zer0.muse.data.agentbot.AgentStreamCoordinator
import io.zer0.muse.data.agentbot.AgentStreamCoordinatorDependencies
import io.zer0.muse.data.agentbot.ApprovalService
import io.zer0.muse.data.agentbot.BotInboxProcessor
import io.zer0.muse.data.agentbot.BotResourceGovernor
import io.zer0.muse.data.agentbot.BotResultApplier
import io.zer0.muse.data.agentbot.BotReviewWorker
import io.zer0.muse.data.agentbot.BotTaskScheduler
import io.zer0.muse.data.agentbot.ConversationToolAllowanceStore
import io.zer0.muse.data.agentbot.ForegroundCoordinator
import io.zer0.muse.data.agentbot.PublicationService
import io.zer0.muse.data.agentbot.StagedArtifactStore
import io.zer0.muse.data.agentbot.TranscriptRestorer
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
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.speech.TtsManager
import io.zer0.muse.ui.speech.VoicePlaybackController
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.util.RuntimeLocaleProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.koin.compose.KoinIsolatedContext
import org.koin.core.context.GlobalContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import java.io.Closeable
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

internal class BotUserActionDeviceFixture(
    context: Context,
    arguments: String,
    private val repeatRequest: Boolean = false,
) : Closeable {
    private val directory = Files.createTempDirectory(context.cacheDir.toPath(), "action85-bot-").toFile()
    private val isolatedContext = object : ContextWrapper(context) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir() = directory
        override fun getNoBackupFilesDir() = directory
    }
    private val database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
        .addCallback(object : RoomDatabase.Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL(MessageFtsDdl.createSql(useFts5 = false))
            }
        })
        .build()
    private val settings = SettingsRepository(isolatedContext, AuditLogger(database.auditLogDao()))
    private val services = koinApplication {
        modules(
            module {
                single { settings }
                single { io.zer0.muse.tools.DelegationPauseManager() }
                single { io.zer0.muse.tools.DelegationChainTracker() }
                single { GlobalContext.get().get<TtsManager>() }
                single { VoicePlaybackController() }
            },
        )
    }
    private val schedulerJob = SupervisorJob()
    private val repository = AgentBotRepository(
        taskDao = database.botTaskDao(),
        runDao = database.taskRunDao(),
        stepDao = database.taskStepDao(),
        eventDao = database.botEventDao(),
        approvalDao = database.approvalRequestDao(),
        publicationDao = database.publicationOutboxDao(),
        bindingDao = database.botBindingDao(),
        database = database,
    )
    private val sessions = SessionRepository(
        sessionDao = database.sessionDao(),
        messageDao = database.messageDao(),
        database = database,
        context = isolatedContext,
        messageImageStore = MessageImageStore(directory.resolve("images")),
    )

    val rounds = CopyOnWriteArrayList<List<UIMessage>>()
    val receipts: List<UIMessage>
        get() = rounds.firstOrNull { round -> round.any { it.role == MessageRole.TOOL } }
            .orEmpty().filter { it.role == MessageRole.TOOL }

    private val model = Model(id = "action85-model", providerId = "action85-provider")
    private val provider = ProviderConfig(
        id = "action85-provider",
        displayName = "Action 85 fixture",
        baseUrl = "http://127.0.0.1:1",
        models = listOf(model),
        allowMissingApiKey = true,
    )
    private val stream = AgentStreamCoordinator.StreamingClient { messages, tools, config, selectedModel, _ ->
        flow {
            check(config?.id == provider.id && selectedModel?.id == model.id)
            val receiptCount = messages.count { it.role == MessageRole.TOOL && it.toolCallId == ACTION_CALL }
            if (receiptCount == 0) {
                check(tools.any { it.name == USER_ACTION }) { "The foreground model must receive the action tool" }
            }
            rounds.add(messages)
            if (receiptCount == 0 || (repeatRequest && receiptCount == 1 && rounds.size == 2)) {
                emit(
                    ChatStreamEvent.ToolCallDelta(
                        index = 0,
                        id = ACTION_CALL,
                        name = USER_ACTION,
                        argumentsDelta = arguments,
                    ),
                )
                emit(ChatStreamEvent.Done("tool_calls"))
            } else {
                emit(ChatStreamEvent.ContentDelta("已收到测试操作的状态。"))
                emit(ChatStreamEvent.Done("stop"))
            }
        }
    }

    private val publication = PublicationService(database, repository, sessions)
    private val governor = BotResourceGovernor()
    private val registry = ToolRegistry(isolatedContext)
    private val toolConfiguration = ToolConfigStore(isolatedContext)
    private val staging = StagedArtifactStore(directory.resolve("artifacts"))
    private val runner = SubagentRunner(
        chatService = ChatService(settings),
        toolRegistry = registry,
        threadStore = SubagentThreadStore(database.subagentThreadDao(), SubagentSessionStore(directory.resolve("threads"))),
        concurrencyLimiter = AgentConcurrencyLimiter(),
        toolConfigStore = toolConfiguration,
        toolApprovalRouter = ToolApprovalRouter(),
    )
    val viewModel = AgentBotViewModel(
        repository = repository,
        facade = AgentConversationFacade(repository),
        inbox = BotInboxProcessor(repository),
        scheduler = BotTaskScheduler(repository, runner, CoroutineScope(schedulerJob + Dispatchers.Default)),
        publication = publication,
        approvals = ApprovalService(repository),
        allowances = ConversationToolAllowanceStore(isolatedContext),
        coordinator = ForegroundCoordinator(
            modelCaller = ForegroundCoordinator.ModelCaller { error("The fixture only runs foreground streaming") },
            publication = publication,
            governor = governor,
        ),
        sessions = sessions,
        resultApplier = BotResultApplier(repository, staging, BotReviewWorker()),
        restorer = TranscriptRestorer(sessions),
        results = AgentBotResultPublisher(isolatedContext, publication),
        streamCoordinator = AgentStreamCoordinator(
            streamingClient = object : AgentStreamCoordinator.StreamingClient by stream {
                override suspend fun streamAnswerOnce(
                    messages: List<UIMessage>,
                    providerConfig: ProviderConfig,
                    model: Model,
                    sessionId: String,
                    reasoningLevel: io.zer0.ai.core.ReasoningLevel,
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
        configStore = settings,
        settingsRepository = settings,
    )
    val sessionId: String = runBlocking {
        settings.awaitStartupWork()
        settings.saveMemoryEnabled(false)
        settings.upsertProvider(provider)
        settings.setActiveProvider(provider.id)
        settings.saveSelectedModel(model.id)
        sessions.createAgentSession(BOT_ID)
    }

    fun createSession(): String = runBlocking { sessions.createAgentSession(BOT_ID) }

    fun messages(session: String = sessionId): List<UIMessage> = runBlocking { sessions.getRecentMessages(session, 30) }

    @Composable
    fun Screen() {
        KoinIsolatedContext(services) {
            RuntimeLocaleProvider("zh") {
                MuseTheme(darkTheme = false) {
                    LaunchedEffect(Unit) { viewModel.bind(BOT_ID, sessionId) }
                    AgentBotScreen(
                        viewModel = viewModel,
                        modifier = Modifier.statusBarsPadding(),
                        assistantName = "测试助手",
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

    override fun close() {
        runBlocking {
            viewModel.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            schedulerJob.cancelAndJoin()
        }
        services.close()
        settings.shutdown()
        database.close()
        directory.deleteRecursively()
    }

    companion object {
        const val BOT_ID = "action85-foreground-bot"
        const val ACTION_CALL = "action85-call"
        private const val USER_ACTION = "request_user_action"
    }
}
