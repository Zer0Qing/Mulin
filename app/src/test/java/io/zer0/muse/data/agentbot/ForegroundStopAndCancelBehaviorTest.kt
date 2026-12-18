package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.ProviderConfigStore
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.tools.SubagentRunner
import io.zer0.muse.ui.agentbot.AgentBotViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 停止回复与取消任务的行为回归。
 *
 * 两个动作在界面上各自有入口：停止回复来自 [AgentBotViewModel.foregroundReplyStopAction]，
 * 取消任务来自 [AgentBotViewModel.cancelTask]。这里用真实仓储 + 内存 Room 装配页面，
 * 通过真实入口触发，而不是读源码判断"接没接上"。
 *
 * 断言刻意覆盖三种退化：
 *  - 入口断掉（前台回合进行中却拿不到停止动作）；
 *  - 取消被删（停止后前台 Job 仍在跑、流式状态没清）；
 *  - 串到后台（停止回复改动了后台任务，或取消任务顺手停了前台回复）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ForegroundStopAndCancelBehaviorTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var db: MuseDb
    private lateinit var repository: AgentBotRepository
    private lateinit var sessions: SessionRepository
    private lateinit var scheduler: BotTaskScheduler
    private lateinit var viewModel: AgentBotViewModel
    private lateinit var stopObserved: kotlinx.coroutines.CompletableDeferred<Unit>
    private var scope: CoroutineScope? = null

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .allowMainThreadQueries()
            .addCallback(
                object : androidx.room.RoomDatabase.Callback() {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL(io.zer0.muse.data.session.MessageFtsDdl.createSql(useFts5 = false))
                    }
                },
            )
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
        )
        sessions = SessionRepository(
            sessionDao = db.sessionDao(),
            messageDao = db.messageDao(),
            database = db,
            context = context,
            messageImageStore = MessageImageStore(File(context.cacheDir, "stop-cancel-images-${System.nanoTime()}")),
        )
        val schedulerScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(dispatcher.scheduler))
        scope = schedulerScope
        scheduler = BotTaskScheduler(repository, mockk<SubagentRunner>(), schedulerScope)
        stopObserved = kotlinx.coroutines.CompletableDeferred()
    }

    @After
    fun tearDown() {
        runCatching { viewModel.viewModelScope.cancel() }
        scope?.cancel()
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun stoppingTheForegroundReplyCancelsTheTurnAndLeavesTheBackgroundTaskRunning() = runTest(dispatcher) {
        val session = sessions.createAgentSession(ASSISTANT_ID)
        val background = repository.createTask(
            botId = ASSISTANT_ID,
            originSessionId = session,
            requestMessageId = "background-request",
            goal = "整理会议纪要",
            acceptanceCriteria = "只使用本地合成材料",
            dedupeKey = "background-task",
        )
        repository.claimAndOpenRun(background.taskId)
        viewModel = buildViewModel()
        viewModel.bind(ASSISTANT_ID, session)
        viewModel.awaitScopeSettled()

        // 没有前台回合时，界面上不该出现"停止回复"。
        assertNull(viewModel.foregroundReplyStopAction(ASSISTANT_ID, session))

        viewModel.onComposerTextChange("先说明一下，但不要停止后台任务")
        viewModel.send()
        viewModel.streaming.first { it.active }

        val stop = viewModel.foregroundReplyStopAction(ASSISTANT_ID, session)
        assertNotNull("前台回合进行中必须给出停止动作，否则按钮接不上", stop)
        stop!!.invoke()
        awaitWithScheduler { stopObserved.isCompleted }

        assertFalse("停止后流式气泡必须清掉", viewModel.streaming.value.active)
        assertFalse("停止后不能再显示正在输入", viewModel.busy.value.typing)
        assertNull("停止后不该再提供停止动作", viewModel.foregroundReplyStopAction(ASSISTANT_ID, session))

        val restored = requireNotNull(repository.getTask(background.taskId))
        assertEquals("停止回复不能改动后台任务", BotTaskStatus.RUNNING, restored.status)
        assertEquals(
            TaskRunStatus.RUNNING,
            repository.listRuns(background.taskId).single().status,
        )
        assertTrue(
            "停止回复不得产生取消请求",
            repository.listTasks(ASSISTANT_ID).none { it.status == BotTaskStatus.CANCEL_REQUESTED },
        )
    }

    @Test
    fun cancellingATaskTargetsOnlyThatTaskAndDoesNotStopTheForegroundReply() = runTest(dispatcher) {
        val session = sessions.createAgentSession(ASSISTANT_ID)
        val selected = repository.createTask(
            botId = ASSISTANT_ID,
            originSessionId = session,
            requestMessageId = "selected-request",
            goal = "选中甲",
            acceptanceCriteria = "只处理甲",
            dedupeKey = "selected-task",
        )
        val other = repository.createTask(
            botId = ASSISTANT_ID,
            originSessionId = session,
            requestMessageId = "other-request",
            goal = "乙",
            acceptanceCriteria = "只处理乙",
            dedupeKey = "other-task",
        )
        repository.claimAndOpenRun(selected.taskId)
        viewModel = buildViewModel()
        viewModel.bind(ASSISTANT_ID, session)
        viewModel.awaitScopeSettled()
        viewModel.onComposerTextChange("我先说一句，任务照常进行")
        viewModel.send()
        viewModel.streaming.first { it.active }

        viewModel.cancelTask(selected.taskId)
        advanceUntilSettled()

        assertTrue(
            "取消必须落到所选任务上",
            repository.getTask(selected.taskId)?.status in setOf(
                BotTaskStatus.CANCEL_REQUESTED,
                BotTaskStatus.CANCELLED,
                BotTaskStatus.PARTIAL,
            ),
        )
        assertEquals("取消不能波及别的任务", BotTaskStatus.QUEUED, repository.getTask(other.taskId)?.status)
        assertTrue("取消任务不能停掉前台回复", viewModel.streaming.value.active)
        assertFalse("取消任务不得触发停止回复", stopObserved.isCompleted)
    }

    @Test
    fun stopActionIsScopedToTheBoundAssistantAndSession() = runTest(dispatcher) {
        val session = sessions.createAgentSession(ASSISTANT_ID)
        viewModel = buildViewModel()
        viewModel.bind(ASSISTANT_ID, session)
        viewModel.awaitScopeSettled()
        viewModel.onComposerTextChange("随便说一句")
        viewModel.send()
        viewModel.streaming.first { it.active }

        assertNull(
            "别的助手不能拿到这个会话的停止动作",
            viewModel.foregroundReplyStopAction("another-assistant", session),
        )
        assertNull(
            "别的会话不能拿到这个助手的停止动作",
            viewModel.foregroundReplyStopAction(ASSISTANT_ID, "another-session"),
        )
        assertNotNull(viewModel.foregroundReplyStopAction(ASSISTANT_ID, session))
    }

    private suspend fun advanceUntilSettled() {
        repeat(50) {
            dispatcher.scheduler.runCurrent()
            if (repository.listTasks(ASSISTANT_ID).none { it.status == BotTaskStatus.CANCEL_REQUESTED }) return
            Thread.sleep(10)
        }
        dispatcher.scheduler.runCurrent()
    }

    /**
     * 界面动作是在页面作用域里异步执行的，只推进虚拟时间不会让它的协程先跑起来；
     * 这里反复推进调度器直到条件成立，避免"动作还没执行就断言"。
     */
    private suspend fun awaitWithScheduler(condition: () -> Boolean) {
        repeat(200) {
            dispatcher.scheduler.runCurrent()
            if (condition()) return
            Thread.sleep(10)
        }
        dispatcher.scheduler.runCurrent()
    }

    private fun buildViewModel(): AgentBotViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val publication = PublicationService(db, repository, sessions)
        val staging = StagedArtifactStore(File(context.cacheDir, "stop-cancel-staging-${System.nanoTime()}"))
        val streamCoordinator = AgentStreamCoordinator(
            streamingClient = StreamingClient { _, _, _, _, _ ->
                flow {
                    try {
                        awaitCancellation()
                    } finally {
                        stopObserved.complete(Unit)
                    }
                }
            },
            publication = publication,
            governor = BotResourceGovernor(),
            dependencies = AgentStreamCoordinatorDependencies(agentBotRepository = repository),
        )
        val configStore = object : ProviderConfigStore {
            private val provider = ProviderConfig(
                id = "synthetic-provider",
                displayName = "Synthetic",
                models = listOf(Model(id = "synthetic-model", providerId = "synthetic-provider")),
            )

            override suspend fun get(): ProviderConfig = provider
            override suspend fun getAllProviders(): List<ProviderConfig> = listOf(provider)
            override suspend fun getPreferredModel(): Model = provider.models.single()
        }
        return AgentBotViewModel(
            repository = repository,
            facade = AgentConversationFacade(repository),
            inbox = BotInboxProcessor(repository),
            scheduler = scheduler,
            publication = publication,
            approvals = ApprovalService(repository),
            allowances = mockk<ConversationToolAllowanceStore>(relaxed = true).also { allowances ->
                every { allowances.allowancesFlow } returns kotlinx.coroutines.flow.flowOf(emptyMap())
                coEvery { allowances.allowedTools(any()) } returns emptySet()
            },
            coordinator = ForegroundCoordinator(
                modelCaller = ForegroundCoordinator.ModelCaller { error("流式回合不应走非流式模型调用") },
                publication = publication,
                governor = BotResourceGovernor(),
            ),
            sessions = sessions,
            resultApplier = BotResultApplier(repository, staging, BotReviewWorker()),
            restorer = TranscriptRestorer(sessions),
            results = AgentBotResultPublisher(context, publication),
            streamCoordinator = streamCoordinator,
            configStore = configStore,
        )
    }

    private fun StreamingClient(
        block: suspend (
            List<UIMessage>,
            List<io.zer0.ai.core.ToolDefinition>,
            ProviderConfig?,
            Model?,
            String,
        ) -> Flow<ChatStreamEvent>,
    ): AgentStreamCoordinator.StreamingClient = object : AgentStreamCoordinator.StreamingClient {
        override suspend fun stream(
            messages: List<UIMessage>,
            tools: List<io.zer0.ai.core.ToolDefinition>,
            providerConfig: ProviderConfig?,
            model: Model?,
            sessionId: String,
        ): Flow<ChatStreamEvent> = block(messages, tools, providerConfig, model, sessionId)
    }

    private companion object {
        const val ASSISTANT_ID = "stop-cancel-assistant"
    }
}
