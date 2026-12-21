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
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.ui.agentbot.AgentBotViewModel
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.util.withAppLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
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
        MuseToast.clear()
        unmockkObject(BotLiveFeatures)
        Dispatchers.resetMain()
    }

    @Test
    fun `research request and immediate status inquiry keep one durable receipt before wake`() =
        runTest(dispatcher) {
            val session = bindChat()
            val context = ApplicationProvider.getApplicationContext<Context>().withAppLanguage("en")
            val probe = FeedbackProbe(context)
            val expectedFeedback = "agent_bot_status_queued"
            MuseToast.clear()
            val baselineFeedback = probe.label(MuseToast.message.value?.text)
            val baseline = snapshot(session)

            send(research)
            send("进度怎么样？")
            val immediateFeedback = observeFeedback(probe)
            val immediate = snapshot(session)

            val persistedTasks = awaitTasks(1)
            val wake = awaitBounded { wakeups.receive() }
            val beforeSecondInquiry = snapshot(session)

            MuseToast.clear()
            send("进度怎么样？")
            val persistedFeedback = observeFeedback(probe)
            runCurrent()
            val afterSecondInquiry = snapshot(session)
            val extraWake = wakeups.tryReceive().getOrNull()

            println(
                "QA_INQUIRY test=Bot98 stage=baseline feedback=$baselineFeedback " +
                    "tasks=${baseline.tasks.size} messages=${baseline.messages.size}",
            )
            println(
                "QA_INQUIRY test=Bot98 stage=immediate feedback=$immediateFeedback " +
                    "tasks=${immediate.tasks.size} messages=${immediate.messages.size}",
            )
            println(
                "QA_INQUIRY test=Bot98 stage=persisted feedback=$persistedFeedback " +
                    "tasks=${afterSecondInquiry.tasks.size} messages=${afterSecondInquiry.messages.size}",
            )

            assertEquals(0, baseline.tasks.size)
            assertEquals(0, baseline.messages.size)
            assertEquals(1, immediate.tasks.size)
            assertEquals(2, immediate.messages.size)
            assertNotNull(
                "Research task was not persisted; tasks=${afterSecondInquiry.tasks.size} " +
                    "messages=${afterSecondInquiry.messages.size}",
                persistedTasks.singleOrNull(),
            )
            val task = persistedTasks.single()
            val taskId = task.taskId
            assertNotNull(
                "No wake received after persistence; tasks=${afterSecondInquiry.tasks.size} " +
                    "messages=${afterSecondInquiry.messages.size}",
                wake,
            )
            assertEquals(taskId, wake)
            val ledger = checkNotNull(repository.liveLedger)
            val state = checkNotNull(ledger.get(taskId))
            assertEquals(1, beforeSecondInquiry.tasks.size)
            assertEquals(2, beforeSecondInquiry.messages.size)
            assertEquals(1, afterSecondInquiry.tasks.size)
            assertEquals(2, afterSecondInquiry.messages.size)
            assertEquals(listOf(taskId), afterSecondInquiry.tasks.map { it.taskId })
            assertEquals(research, afterSecondInquiry.tasks.single().goal)
            val missions = repository.inquiryMissions(
                bot,
                session,
                "default",
                ProcessWriteGate.generation,
                null,
                null,
                null,
            )
            assertEquals(listOf(taskId), missions?.map { it.task.taskId })
            val messages = afterSecondInquiry.messages
            assertEquals(listOf(MessageRole.USER, MessageRole.ASSISTANT), messages.map { it.role })
            assertEquals(state.binding.requestMessageId, messages.first().id.toString())
            assertEquals(research, messages.first().content)
            assertFalse(messages.any { it.content == "进度怎么样？" })
            val receipt = graph.db.messageDao().getById(session, messages[1].id.toString())
            assertEquals(messages.first().id.toString(), receipt?.parentMessageId)
            assertEquals(0, modelCalls)
            assertNull(extraWake)
            assertEquals(
                feedbackFailure("immediate", immediateFeedback, expectedFeedback, immediate),
                expectedFeedback,
                immediateFeedback,
            )
            assertEquals(
                feedbackFailure("persisted", persistedFeedback, expectedFeedback, afterSecondInquiry),
                expectedFeedback,
                persistedFeedback,
            )
            MuseToast.clear()
        }

    @Test
    fun `queued status inquiry does not consume a later draft or resend`() = runTest(dispatcher) {
        val session = bindChat()
        MuseToast.clear()
        send(research)
        send("进度怎么样？")
        viewModel.onComposerTextChange("保留这份后来的草稿")

        val tasks = awaitTasks(1)
        awaitBounded { wakeups.receive() }
        runCurrent()

        assertNull(MuseToast.message.value)
        assertEquals("保留这份后来的草稿", viewModel.composer.value.text)
        assertEquals(1, tasks.size)
        assertEquals(research, tasks.single().goal)
        assertFalse(graph.sessions.getRecentMessages(session, 10).any { it.content == "进度怎么样？" })
        assertEquals(0, modelCalls)
    }

    @Test
    fun `queued status inquiry is dropped after a session switch`() = runTest(dispatcher) {
        bindChat()
        MuseToast.clear()
        send(research)
        send("进度怎么样？")

        val other = graph.sessions.createAgentSession(bot)
        viewModel.bind(bot, other, preserveBinding = true)
        viewModel.boundSessionId.first { it == other }
        viewModel.onComposerTextChange("新会话草稿")
        runCurrent()

        assertNull(MuseToast.message.value)
        assertEquals("新会话草稿", viewModel.composer.value.text)
        assertTrue(repository.listTasks(bot).isEmpty())
        assertTrue(graph.sessions.getRecentMessages(other, 10).isEmpty())
        assertEquals(0, modelCalls)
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

    private suspend fun snapshot(session: String) = InquirySnapshot(
        tasks = repository.listTasks(bot),
        messages = graph.sessions.getRecentMessages(session, 10),
    )

    private suspend fun awaitTasks(expected: Int): List<BotTaskEntity> =
        awaitBounded {
            var tasks = repository.listTasks(bot)
            while (tasks.size < expected) {
                delay(10)
                tasks = repository.listTasks(bot)
            }
            tasks
        } ?: repository.listTasks(bot)

    private suspend fun observeFeedback(probe: FeedbackProbe): String {
        val text = awaitBounded {
            MuseToast.message.first { it != null }?.text
        }
        return probe.label(text)
    }

    private suspend fun <T> awaitBounded(action: suspend () -> T): T? =
        withContext(Dispatchers.Default) {
            withTimeoutOrNull(FEEDBACK_WINDOW_MS) { action() }
        }

    private fun feedbackFailure(
        stage: String,
        actual: String,
        expected: String,
        snapshot: InquirySnapshot,
    ): String {
        val detail = when (actual) {
            NO_FEEDBACK -> "received no feedback"
            UNMAPPED_FEEDBACK -> "received feedback that matches no known resource"
            else -> "received resource=$actual"
        }
        return "QA_INQUIRY test=Bot98 stage=$stage $detail expected=$expected " +
            "tasks=${snapshot.tasks.size} messages=${snapshot.messages.size}"
    }

    private data class InquirySnapshot(
        val tasks: List<BotTaskEntity>,
        val messages: List<UIMessage>,
    )

    private class FeedbackProbe(context: Context) {
        private val candidates = listOf(
            context,
            context.withAppLanguage("en"),
            context.withAppLanguage("zh"),
        ).flatMap { localized ->
            resources.map { (resource, label) -> localized.getString(resource) to label }
        }.distinct()

        fun label(text: String?): String {
            if (text == null) return NO_FEEDBACK
            return candidates.firstOrNull { (value, _) ->
                text == value || text.startsWith("$value · ")
            }?.second ?: UNMAPPED_FEEDBACK
        }
    }

    private companion object {
        const val research = "帮我研究一下目前主流 Android AI 客户端的特点，整理成一份详细的 Markdown 报告，保存到工作区。"
        const val FEEDBACK_WINDOW_MS = 5_000L
        const val NO_FEEDBACK = "NO_FEEDBACK"
        const val UNMAPPED_FEEDBACK = "UNMAPPED_FEEDBACK"
        val resources = listOf(
            R.string.task_inquiry_unknown to "task_inquiry_unknown",
            R.string.task_inquiry_running to "task_inquiry_running",
            R.string.task_inquiry_choose to "task_inquiry_choose",
            R.string.task_inquiry_waiting to "task_inquiry_waiting",
            R.string.task_inquiry_site to "task_inquiry_site",
            R.string.task_inquiry_interrupted to "task_inquiry_interrupted",
            R.string.task_inquiry_timeout to "task_inquiry_timeout",
            R.string.task_inquiry_confirmed to "task_inquiry_confirmed",
            R.string.task_inquiry_ended to "task_inquiry_ended",
            R.string.task_inquiry_notification to "task_inquiry_notification",
            R.string.agent_bot_status_queued to "agent_bot_status_queued",
            R.string.agent_bot_status_running to "agent_bot_status_running",
            R.string.agent_bot_status_waiting_resource to "agent_bot_status_waiting_resource",
            R.string.agent_bot_status_waiting_approval to "agent_bot_status_waiting_approval",
            R.string.agent_bot_status_reviewing to "agent_bot_status_reviewing",
            R.string.agent_bot_status_needs_user to "agent_bot_status_needs_user",
            R.string.agent_bot_status_failed to "agent_bot_status_failed",
            R.string.agent_bot_status_partial to "agent_bot_status_partial",
            R.string.agent_bot_status_cancelled to "agent_bot_status_cancelled",
            R.string.agent_bot_status_cancelling to "agent_bot_status_cancelling",
            R.string.bot98_goalstore_completed to "bot98_goalstore_completed",
            R.string.bot98_ack_status_queued to "bot98_ack_status_queued",
            R.string.bot98_ack_status_running to "bot98_ack_status_running",
        )
    }
}
