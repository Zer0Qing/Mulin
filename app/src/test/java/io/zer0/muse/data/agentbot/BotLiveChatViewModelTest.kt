package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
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
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BotLiveChatViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var graph: AgentBotFlowTestGraph
    private lateinit var repository: AgentBotRepository
    private lateinit var scheduler: BotTaskScheduler
    private lateinit var viewModel: AgentBotViewModel
    private val botId = "synthetic-native-bot"
    private val flags = MutableStateFlow(BotLiveFeatureFlags(enabled = true, enabledEpoch = 1))
    private val wakeups = Channel<TaskWake>(Channel.UNLIMITED)
    private val ledger get() = checkNotNull(repository.liveLedger)

    private data class TaskWake(val task: BotTaskEntity, val transcript: List<UIMessage>)

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        graph = AgentBotFlowTestGraph(context)
        val db = graph.db
        repository = AgentBotRepository(
            taskDao = db.botTaskDao(), runDao = db.taskRunDao(), stepDao = db.taskStepDao(),
            eventDao = db.botEventDao(), approvalDao = db.approvalRequestDao(), publicationDao = db.publicationOutboxDao(),
            bindingDao = db.botBindingDao(), database = db,
        )
        val publication = PublicationService(db, repository, graph.sessions)
        val allowances = mockk<ConversationToolAllowanceStore>()
        every { allowances.allowancesFlow } returns flowOf(emptyMap())
        mockkObject(BotLiveFeatures)
        every { BotLiveFeatures.observe(botId) } returns flags
        every { BotLiveFeatures.enabled(botId) } answers { flags.value.enabled }
        scheduler = mockk(relaxed = true)
        coEvery { scheduler.wakeLiveTask(any()) } coAnswers {
            val task = checkNotNull(repository.getTask(firstArg<String>()))
            wakeups.send(TaskWake(task, graph.sessions.getRecentMessages(task.originSessionId, 12)))
        }
        viewModel = AgentBotViewModel(
            repository = repository,
            facade = AgentConversationFacade(repository),
            inbox = BotInboxProcessor(repository),
            scheduler = scheduler,
            publication = publication,
            approvals = ApprovalService(repository),
            allowances = allowances,
            coordinator = ForegroundCoordinator(
                ForegroundCoordinator.ModelCaller { error("Native controls and dispatch do not require a foreground model") },
                publication,
                BotResourceGovernor(),
            ),
            sessions = graph.sessions,
            resultApplier = BotResultApplier(repository, graph.staging, BotReviewWorker()),
            restorer = TranscriptRestorer(graph.sessions),
            results = AgentBotResultPublisher(context, publication),
            appContext = context,
        )
    }

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        wakeups.cancel()
        MuseToast.clear()
        graph.close()
        unmockkObject(BotLiveFeatures)
        Dispatchers.resetMain()
    }

    @Test
    fun `rapid native requests save in order and status offers both tasks without redispatch`() =
        runTest(dispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val probe = FeedbackProbe(context)
            val expectedFeedback = "task_inquiry_choose"
            MuseToast.clear()
            val session = bindNativeChat()
            val baselineFeedback = probe.label(MuseToast.message.value?.text)
            val baseline = snapshot(session)

            typeAndSend("Find the local example index")
            typeAndSend("Compare the example reports")
            typeAndSend("进度怎么样？")
            val immediateFeedback = observeFeedback(probe)
            val immediate = snapshot(session)

            val persistedTasks = awaitTasks(2)
            val firstWake = awaitBounded { wakeups.receive() }
            val wakes = listOfNotNull(firstWake, firstWake?.let { awaitBounded { wakeups.receive() } })
            val beforeSecondInquiry = snapshot(session)

            MuseToast.clear()
            typeAndSend("进度怎么样？")
            val persistedFeedback = observeFeedback(probe)
            runCurrent()
            val afterSecondInquiry = snapshot(session)
            val extraWakes = drainWakes()

            println(
                "QA_INQUIRY test=BotLive stage=baseline feedback=$baselineFeedback " +
                    "tasks=${baseline.tasks.size} messages=${baseline.messages.size}",
            )
            println(
                "QA_INQUIRY test=BotLive stage=immediate feedback=$immediateFeedback " +
                    "tasks=${immediate.tasks.size} messages=${immediate.messages.size}",
            )
            println(
                "QA_INQUIRY test=BotLive stage=persisted feedback=$persistedFeedback " +
                    "tasks=${afterSecondInquiry.tasks.size} messages=${afterSecondInquiry.messages.size}",
            )

            assertEquals(0, baseline.tasks.size)
            assertEquals(0, baseline.messages.size)
            assertEquals(2, immediate.tasks.size)
            assertEquals(4, immediate.messages.size)
            assertEquals(2, persistedTasks.size)
            val messages = afterSecondInquiry.messages
            val tasks = afterSecondInquiry.tasks
            val userMessages = messages.filter { it.role == MessageRole.USER }
            assertEquals(
                listOf(MessageRole.USER, MessageRole.ASSISTANT, MessageRole.USER, MessageRole.ASSISTANT),
                messages.map { it.role },
            )
            assertEquals(
                listOf("Find the local example index", "Compare the example reports"),
                userMessages.map { it.content },
            )
            assertFalse(userMessages.any { it.content == "进度怎么样？" })
            assertEquals(2, tasks.size)
            assertTrue(tasks.all { it.nativeLive && it.originSessionId == session && it.requestMessageId.isNotBlank() })
            tasks.forEach { task ->
                val source = messages.indexOfFirst { it.id.toString() == task.requestMessageId }
                assertTrue("Native admission must save its source message", source >= 0)
                val sourceMessage = messages[source]
                assertEquals(task.goal, sourceMessage.content)
                val acknowledgement = checkNotNull(messages.getOrNull(source + 1))
                assertEquals(MessageRole.ASSISTANT, acknowledgement.role)
                assertTrue(acknowledgement.content.isNotBlank())
                assertFalse(acknowledgement.content.contains(task.goal))
                val receipt = checkNotNull(graph.db.messageDao().getById(session, acknowledgement.id.toString()))
                assertEquals(sourceMessage.id.toString(), receipt.parentMessageId)
                assertEquals(acknowledgement.content, receipt.content)
                val binding = checkNotNull(ledger.get(task.taskId)).binding
                assertEquals(task.taskId, binding.taskId)
                assertEquals(botId, binding.botId)
                assertEquals(session, binding.originSessionId)
                assertEquals(sourceMessage.id.toString(), binding.requestMessageId)
                assertEquals(task.revision, binding.revision)
                assertEquals("default", binding.spaceId)
                assertEquals(ProcessWriteGate.generation, binding.generation)
            }
            assertTrue(tasks.all { checkNotNull(ledger.get(it.taskId)).controlSequence == 0L })
            assertEquals(beforeSecondInquiry.tasks, afterSecondInquiry.tasks)
            assertEquals(beforeSecondInquiry.messages, afterSecondInquiry.messages)
            val missions = checkNotNull(
                repository.inquiryMissions(
                    botId,
                    session,
                    "default",
                    ProcessWriteGate.generation,
                    null,
                    null,
                    null,
                ),
            )
            assertEquals(tasks.map { it.taskId }.toSet(), missions.map { it.task.taskId }.toSet())
            assertEquals(2, missions.size)
            assertEquals(beforeSecondInquiry.tasks, repository.listTasks(botId))
            assertEquals(2, wakes.size)
            assertEquals(userMessages.take(2).map { it.id.toString() }.toSet(), wakes.map { it.task.requestMessageId }.toSet())
            wakes.forEach { wake ->
                val source = wake.transcript.indexOfFirst { it.id.toString() == wake.task.requestMessageId }
                assertTrue("Wake must see the committed source message", source >= 0)
                assertEquals(
                    "Wake must see the committed acknowledgement",
                    MessageRole.ASSISTANT,
                    wake.transcript.getOrNull(source + 1)?.role,
                )
            }
            runCurrent()
            coVerify(exactly = 2) { scheduler.wakeLiveTask(any()) }
            assertTrue("Unexpected scheduler wakes: ${extraWakes.size}", extraWakes.isEmpty())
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
    fun `queued status inquiry is dropped after task selection changes`() = runTest(dispatcher) {
        val session = bindNativeChat()
        typeAndSend("Find the local example index")
        typeAndSend("Compare the example reports")
        val rows = awaitSignal("both native tasks before status") {
            viewModel.liveConversation.tasks.first { it.size == 2 }
        }
        val selected = rows.first().task.taskId

        MuseToast.clear()
        typeAndSend("进度怎么样？")
        viewModel.liveConversation.select(selected)
        val firstWake = awaitBounded { wakeups.receive() }
        val wakes = listOfNotNull(firstWake, firstWake?.let { awaitBounded { wakeups.receive() } })
        runCurrent()

        assertNull(MuseToast.message.value)
        assertEquals("进度怎么样？", viewModel.composer.value.text)
        assertEquals(selected, viewModel.liveConversation.selected.value)
        assertEquals(2, repository.listTasks(botId).size)
        assertFalse(graph.sessions.getRecentMessages(session, 12).any { it.content == "进度怎么样？" })
        assertEquals(2, wakes.size)
        coVerify(exactly = 2) { scheduler.wakeLiveTask(any()) }
        assertNull(wakeups.tryReceive().getOrNull())
    }

    @Test
    fun `ambiguous pause freezes both and picker writes control from the original message`() = runTest(dispatcher) {
        val session = bindNativeChat()
        typeAndSend("Find the local example index")
        typeAndSend("Compare the example reports")
        typeAndSend("Please pause the task")

        val candidates = awaitTwoCandidates()
        val picked = candidates.first()
        val other = candidates.last()
        val source = graph.sessions.getRecentMessages(session, 8).last().id.toString()
        assertTrue(candidates.all { checkNotNull(ledger.get(it)).hasPendingControl })

        viewModel.liveConversation.choose(picked)
        awaitSignal("clarification closes after the selected command") {
            viewModel.liveConversation.clarification.first { it.isEmpty() }
        }
        assertEquals(2L, checkNotNull(ledger.get(picked)).controlSequence)
        assertEquals(1L, checkNotNull(ledger.get(other)).controlSequence)
        val command = graph.db.botLiveLedgerDao().command(picked, 2L)
        assertEquals(BotLiveCommandKind.PAUSE, command?.kind)
        assertEquals(source, command?.sourceMessageId)
        assertEquals(3, graph.sessions.getRecentMessages(session, 10).count { it.role == MessageRole.USER })
    }

    @Test
    fun `voice transcription and suggestion text cannot settle pending work`() = runTest(dispatcher) {
        val session = bindNativeChat()
        typeAndSend("Find the local example index")
        val row = awaitSignal("native task appears") { viewModel.liveConversation.tasks.first { it.size == 1 }.single() }
        val recipient = viewModel.composerRecipient()
        assertTrue(viewModel.sendComposerSpeech(recipient, "Please cancel the task"))
        assertEquals("Please cancel the task", viewModel.composer.value.text)
        assertEquals(0L, checkNotNull(ledger.get(row.task.taskId)).controlSequence)

        viewModel.sendQuickText("Approve")
        val messages = awaitSignal("suggestion is saved as chat input") {
            graph.sessions.observeMessages(session).first { list -> list.any { it.content == "Approve" } }
        }
        val suggestion = messages.first { it.content == "Approve" }
        assertNull(graph.db.botLiveLedgerDao().input(suggestion.id.toString()))
        assertEquals(0L, checkNotNull(ledger.get(row.task.taskId)).controlSequence)

        viewModel.send()
        val pending = awaitSignal("sending the voice draft records a cancellation") {
            viewModel.liveConversation.tasks.first { it.singleOrNull()?.state?.hasPendingControl == true }.single()
        }
        val command = graph.db.botLiveLedgerDao().command(row.task.taskId, pending.state.controlSequence)
        assertEquals(BotLiveCommandKind.CANCEL, command?.kind)
        assertNotNull(command?.sourceMessageId)
        assertFalse(ProcessWriteGate.restoring)
        assertEquals(ProcessWriteGate.generation, pending.state.binding.generation)
    }

    @Test
    fun `changing sessions drops the displayed selection without releasing or applying frozen work`() = runTest(dispatcher) {
        val original = bindNativeChat()
        typeAndSend("Find the local example index")
        typeAndSend("Compare the example reports")
        typeAndSend("Please cancel the task")
        val candidates = awaitTwoCandidates()
        val source = checkNotNull(viewModel.liveConversation.clarificationMessageId.value)
        val other = graph.sessions.createAgentSession(botId)
        viewModel.bind(botId, other, preserveBinding = true)
        awaitSignal("second conversation binds") { viewModel.boundSessionId.first { it == other } }

        viewModel.liveConversation.choose(candidates.first(), source)
        runCurrent()

        assertTrue(viewModel.liveConversation.clarification.value.isEmpty())
        assertNull(viewModel.liveConversation.selected.value)
        assertTrue(candidates.all { checkNotNull(ledger.get(it)).controlSequence == 1L })
        assertEquals(3, graph.sessions.getRecentMessages(original, 10).count { it.role == MessageRole.USER })
        assertTrue(graph.sessions.getRecentMessages(other, 10).isEmpty())
    }

    @Test
    fun `revocation prevents a stale clarification from controlling a task after reenabling`() = runTest(dispatcher) {
        bindNativeChat()
        typeAndSend("Find the local example index")
        typeAndSend("Compare the example reports")
        typeAndSend("Please pause the task")
        val candidates = awaitTwoCandidates()
        val source = checkNotNull(viewModel.liveConversation.clarificationMessageId.value)
        flags.value = flags.value.copy(enabled = false, enabledEpoch = flags.value.enabledEpoch + 1)
        flags.value = flags.value.copy(enabled = true, enabledEpoch = flags.value.enabledEpoch + 1)

        viewModel.liveConversation.choose(candidates.first(), source)
        awaitSignal("stale clarification closes without committing a command") {
            viewModel.liveConversation.clarification.first { it.isEmpty() }
        }

        assertNull(viewModel.liveConversation.selected.value)
        candidates.forEach { taskId ->
            assertEquals(1L, checkNotNull(ledger.get(taskId)).controlSequence)
            assertNull(graph.db.botLiveLedgerDao().commandBySource(taskId, "message:$source"))
        }
    }

    private suspend fun awaitTwoCandidates(): List<String> = awaitSignal("both native clarification candidates") {
        viewModel.liveConversation.clarification.first { it.size == 2 }
    }

    private suspend fun snapshot(session: String) = InquirySnapshot(
        tasks = repository.listTasks(botId),
        messages = graph.sessions.getRecentMessages(session, 12),
    )

    private suspend fun awaitTasks(expected: Int): List<BotTaskEntity> =
        awaitBounded {
            var tasks = repository.listTasks(botId)
            while (tasks.size < expected) {
                delay(10)
                tasks = repository.listTasks(botId)
            }
            tasks
        } ?: repository.listTasks(botId)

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

    private fun drainWakes(): List<TaskWake> = buildList {
        while (true) {
            val wake = wakeups.tryReceive().getOrNull() ?: break
            add(wake)
        }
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
        return "QA_INQUIRY test=BotLive stage=$stage $detail expected=$expected " +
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

    // Room and publication can complete on real executors while the test controls Main's clock.
    private suspend fun <T> awaitSignal(description: String, action: suspend () -> T): T = withContext(Dispatchers.Default) {
        withTimeoutOrNull(5_000L) { action() } ?: throw AssertionError("Timed out waiting for $description")
    }

    private suspend fun bindNativeChat(): String {
        graph.db.assistantDao().upsert(AssistantEntity(id = botId, name = "Synthetic BOT"))
        val session = graph.sessions.createAgentSession(botId)
        viewModel.bind(botId, session)
        awaitSignal("initial conversation binds") { viewModel.boundSessionId.first { it == session } }
        viewModel.setBotActionScreenActive(true)
        return session
    }

    private fun typeAndSend(text: String) {
        viewModel.onComposerTextChange(text)
        viewModel.send()
    }

    private companion object {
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
