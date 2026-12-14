package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.ui.agentbot.AgentBotViewModel
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.util.withAppLanguage
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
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
import kotlin.uuid.Uuid

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class Bot98AcknowledgementTest {
    private val dispatcher = StandardTestDispatcher()
    private val bot = "ack-fixture"
    private val flags = MutableStateFlow(BotLiveFeatureFlags(enabled = true))
    private lateinit var graph: AgentBotFlowTestGraph
    private lateinit var repository: AgentBotRepository
    private lateinit var facade: AgentConversationFacade
    private lateinit var publication: PublicationService
    private lateinit var viewModel: AgentBotViewModel
    private val wakeups = Channel<String>(Channel.UNLIMITED)
    private var modelCalls = 0

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>().withAppLanguage("en")
        graph = AgentBotFlowTestGraph(context)
        val db = graph.db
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
        facade = AgentConversationFacade(repository)
        publication = PublicationService(db, repository, graph.sessions)
        val scheduler = mockk<BotTaskScheduler>(relaxed = true)
        coEvery { scheduler.wakeLiveTask(any()) } coAnswers {
            val taskId = firstArg<String>()
            val task = checkNotNull(repository.getTask(taskId))
            val messages = graph.sessions.getRecentMessages(task.originSessionId, 12)
            val sourceIndex = messages.indexOfFirst { it.id.toString() == task.requestMessageId }
            assertTrue(sourceIndex >= 0)
            assertEquals(MessageRole.ASSISTANT, messages[sourceIndex + 1].role)
            if (flags.value.taskReactions) {
                assertEquals("👌", db.botAnnotationDao().activeForMessage(task.requestMessageId).single().assetRef)
            } else {
                assertTrue(db.botAnnotationDao().activeForMessage(task.requestMessageId).isEmpty())
            }
            wakeups.send(taskId)
        }
        val allowances = mockk<ConversationToolAllowanceStore>()
        every { allowances.allowancesFlow } returns flowOf(emptyMap())
        mockkObject(BotLiveFeatures)
        every { BotLiveFeatures.enabled(bot) } answers { flags.value.enabled }
        every { BotLiveFeatures.observe(bot) } returns flags
        viewModel = AgentBotViewModel(
            repository = repository,
            facade = facade,
            inbox = BotInboxProcessor(repository),
            scheduler = scheduler,
            publication = publication,
            approvals = ApprovalService(repository),
            allowances = allowances,
            coordinator = ForegroundCoordinator(
                modelCaller = ForegroundCoordinator.ModelCaller {
                    modelCalls++
                    error("This request is handled without a foreground model")
                },
                publication = publication,
                governor = BotResourceGovernor(),
            ),
            sessions = graph.sessions,
            resultApplier = BotResultApplier(repository, graph.staging, BotReviewWorker()),
            restorer = TranscriptRestorer(graph.sessions),
            results = AgentBotResultPublisher(context, publication),
            annotationService = BotAnnotationService(db.botAnnotationDao()),
            appContext = context,
        )
    }

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        graph.close()
        unmockkObject(BotLiveFeatures)
        Dispatchers.resetMain()
    }

    @Test
    fun `research request and immediate status turn have one durable receipt before wake`() = runTest(dispatcher) {
        val session = bindChat()
        send(research)
        send("进度怎么样？")
        val taskId = wakeups.receive()
        val context = ApplicationProvider.getApplicationContext<Context>().withAppLanguage("en")
        val queued = context.getString(R.string.bot98_ack_status_queued)
        val ledger = checkNotNull(repository.liveLedger)
        val state = checkNotNull(ledger.get(taskId))
        val confirmedAt = ledger.latestProgress(state.binding)?.createdAt ?: state.updatedAt
        val time = MuseDateFormats.dateTimeShort(context.resources.configuration.locales[0]).format(Date(confirmedAt))
        val expectedStatus = "$queued ${context.getString(R.string.bot98_ack_status_time, time)}"
        val messages = graph.sessions.observeMessages(session).first { rows ->
            rows.any { it.role == MessageRole.ASSISTANT && it.content == expectedStatus }
        }
        assertEquals(expectedStatus, messages.last().content)
        assertFalse(research in messages.last().content)
        assertEquals(state.binding.requestMessageId, messages.first().id.toString())
        val tasks = repository.listTasks(bot)
        assertEquals(listOf(taskId), tasks.map { it.taskId })
        assertEquals(research, tasks.single().goal)
        assertEquals(0, modelCalls)
        assertEquals(listOf(MessageRole.USER, MessageRole.ASSISTANT, MessageRole.USER, MessageRole.ASSISTANT), messages.map { it.role })
        val receipt = graph.db.messageDao().getById(session, messages[1].id.toString())
        assertEquals(messages.first().id.toString(), receipt?.parentMessageId)
    }

    @Test
    fun `disabling reactions still publishes the receipt and disabling background prevents native acceptance`() = runTest(dispatcher) {
        val session = bindChat()
        flags.value = flags.value.copy(taskReactions = false)
        send(research)
        val taskId = wakeups.receive()
        flags.value = flags.value.copy(enabled = false)
        send(research)
        val messages = graph.sessions.observeMessages(session).first { rows -> rows.size == 4 }
        assertEquals(listOf(taskId), repository.listTasks(bot).map { it.taskId })
        assertTrue(graph.db.botAnnotationDao().activeForMessage(messages[2].id.toString()).isEmpty())
        assertEquals(0, modelCalls)
    }

    @Test
    fun `receipt failure rolls back user input and task and same id can be retried`() = runTest(dispatcher) {
        val session = bindChat()
        val source = Uuid.random().toString()
        val error = runCatching {
            facade.acceptUserInput(
                botId = bot,
                originSessionId = session,
                text = research,
                messageId = source,
                sessions = graph.sessions,
                nativeLiveSpaceId = "default",
                nativeTaskRequest = BotLiveTaskRequest(research) { error("synthetic receipt failure") },
            )
        }.exceptionOrNull()
        assertEquals("synthetic receipt failure", error?.message)
        assertFalse(repository.hasAcceptedUserInput(bot, session, source))
        assertTrue(repository.listTasks(bot).isEmpty())
        assertTrue(graph.sessions.getRecentMessages(session, 10).isEmpty())

        var receipts = 0
        val accepted = checkNotNull(
            facade.acceptUserInput(
                botId = bot,
                originSessionId = session,
                text = research,
                messageId = source,
                sessions = graph.sessions,
                nativeLiveSpaceId = "default",
                nativeTaskRequest = BotLiveTaskRequest(research) { identity ->
                    receipts++
                    val result = publication.publish(
                        bot, session, identity.requestId, identity.requestRevision, 1,
                        listOf(PublicationService.Item(PublicationKind.TEXT, "I’ll prepare the report.")),
                        agentRestoreGeneration = ProcessWriteGate.generation,
                        requireSourceAnchor = true,
                    )
                    BotLiveTaskReceipt(result.messageIds.single(), "I’ll prepare the report.")
                },
            ),
        )
        val committed = checkNotNull(accepted.nativeTask)
        val replay = repository.acceptNativeLiveTask(
            TaskCreationInput(
                AgentTurnIdentity(bot, session, source, accepted.requestRevision), research, "", "",
                spaceId = "default", nativeLive = true,
            ),
        ) { error("A replay cannot create another receipt") }
        assertEquals(committed.task.taskId, replay?.task?.taskId)
        assertNull(replay?.receipt)
        assertEquals(1, receipts)
        assertEquals(2, graph.sessions.getRecentMessages(session, 10).size)
        val taskId = committed.task.taskId
        val ledgerDao = graph.db.botLiveLedgerDao()
        val acceptance = checkNotNull(ledgerDao.latestProgress(taskId))
        assertEquals(BotLiveProgressKind.ACCEPTED, acceptance.kind)
        assertNotNull(acceptance.deliveredAt)
        assertNull(ledgerDao.nextProgress(taskId))
        assertNull(graph.db.messageDao().getById(session, acceptance.messageId))
    }

    @Test
    fun nativeAdmissionWithoutAReceiptStillQueuesTheLegacyAcceptance() = runTest(dispatcher) {
        val session = bindChat()
        val source = checkNotNull(facade.acceptUserInput(
            botId = bot,
            originSessionId = session,
            text = research,
            sessions = graph.sessions,
            nativeLiveSpaceId = "default",
        ))
        val task = checkNotNull(repository.createTaskForInput(
            TaskCreationInput(
                AgentTurnIdentity(bot, session, source.messageId, source.requestRevision),
                research,
                "",
                "",
                spaceId = "default",
                nativeLive = true,
            ),
        ))

        val acceptance = checkNotNull(graph.db.botLiveLedgerDao().nextProgress(task.taskId))
        assertEquals(BotLiveProgressKind.ACCEPTED, acceptance.kind)
        assertEquals(io.zer0.muse.R.string.bot_live_progress_accepted, BotLiveProgressPolicy.message(acceptance))
        assertNull(acceptance.deliveredAt)
        assertEquals(listOf(MessageRole.USER), graph.sessions.getRecentMessages(session, 10).map { it.role })
    }

    @Test
    fun `a streamed mission is a proposal and publishes neither promise nor fallback reaction`() = runTest(dispatcher) {
        val session = bindChat()
        val accepted = checkNotNull(facade.acceptUserInput(bot, session, "Prepare a comparison", sessions = graph.sessions))
        val identity = AgentTurnIdentity(bot, session, accepted.messageId, accepted.requestRevision)
        var streamCalls = 0
        val engine = AgentStreamCoordinator(
            streamingClient = { _, _, _, _, _ ->
                streamCalls++
                flowOf(
                    ChatStreamEvent.ContentDelta("I’ll get started."),
                    ChatStreamEvent.ToolCallDelta(
                        0, "proposal", AgentStreamCoordinator.TOOL_LAUNCH_MISSION, """{"goal":"Prepare a comparison"}""",
                    ),
                    ChatStreamEvent.Done("tool_calls"),
                )
            },
            publication = publication,
            governor = BotResourceGovernor(),
        )
        val outcome = engine.runStreamingTurn(
            identity = identity,
            systemPrompt = "",
            history = emptyList(),
            userText = "Prepare a comparison",
            currentRequestRevision = { identity.requestRevision },
            deferDispatchReply = true,
        )
        assertTrue(outcome.dispatchReplyDeferred)
        assertEquals("Prepare a comparison", outcome.dispatches.single().goal)
        assertTrue(outcome.publishedMessageId.isBlank())
        assertTrue(outcome.reactions.isEmpty())
        assertEquals(1, streamCalls)
        assertEquals(1, graph.sessions.getRecentMessages(session, 10).size)
    }

    @Test
    fun `planning and research questions stay read only while scoped followups amend existing work`() {
        val direct = BotLiveIntents.parse(research, emptyList())
        assertEquals(BotLiveIntentKind.NEW_TASK, direct.command)
        assertTrue(direct.researchReport)
        assertEquals(research, direct.taskRequest)
        val task = BotTaskEntity(taskId = "research", goal = research)
        val plan = BotLiveIntents.parse("先别做，只给我计划", listOf(task))
        assertTrue(plan.planOnly && plan.readOnly)
        assertEquals(BotLiveIntentKind.ASK, plan.command)
        assertTrue(BotLiveIntents.parse("你觉得该怎么研究？", listOf(task)).readOnly)
        assertTrue(BotLiveIntents.parse("$research 先别执行", listOf(task)).readOnly)
        val amendment = BotLiveIntents.parse("也比一下离线能力", listOf(task))
        assertEquals(BotLiveIntentKind.AMEND, amendment.command)
        assertEquals(task.taskId, amendment.targetTaskId)
        assertNotNull(amendment.scopeChanges.singleOrNull())
        assertEquals(BotLiveIntentKind.AMEND, BotLiveIntents.parse("改成只比离线能力", listOf(task)).command)
        assertFalse(BotLiveIntents.parse("也比一下离线能力并发送邮件", listOf(task)).holdWrites)
        assertTrue(BotLiveIntents.parse("也比一下离线能力", listOf(task, task.copy(taskId = "other"))).needsClarification)
        assertEquals(BotLiveIntentKind.CANCEL, BotLiveIntents.parse("不用了", listOf(task)).command)
        val casual = BotLiveIntents.parse("晚饭吃什么？", listOf(task))
        assertEquals(BotLiveIntentKind.ASK, casual.command)
        assertFalse(casual.holdWrites)
    }

    private suspend fun bindChat(): String {
        graph.db.assistantDao().upsert(AssistantEntity(id = bot, name = "Synthetic assistant"))
        val session = graph.sessions.createAgentSession(bot)
        viewModel.bind(bot, session)
        viewModel.boundSessionId.first { it == session }
        viewModel.setBotActionScreenActive(true)
        return session
    }

    private fun send(text: String) {
        viewModel.onComposerTextChange(text)
        viewModel.send()
    }

    private companion object {
        const val research = "帮我研究一下目前主流 Android AI 客户端的特点，整理成一份详细的 Markdown 报告，保存到工作区。"
    }
}
