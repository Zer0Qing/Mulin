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
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.ui.agentbot.AgentBotViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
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
        graph.close()
        unmockkObject(BotLiveFeatures)
        Dispatchers.resetMain()
    }

    @Test
    fun `rapid native requests save in order and status reads both tasks without redispatch`() = runTest(dispatcher) {
        val session = bindNativeChat()
        typeAndSend("Find the local example index")
        typeAndSend("Compare the example reports")
        typeAndSend("进度怎么样？")

        val messages = awaitSignal("status reply for both accepted native tasks") {
            graph.sessions.observeMessages(session).first { list ->
                list.any {
                    it.role == MessageRole.ASSISTANT && "Find the local example index" in it.content &&
                        "Compare the example reports" in it.content
                }
            }
        }
        val tasks = repository.listTasks(botId)
        val userMessages = messages.filter { it.role == MessageRole.USER }
        assertEquals(
            listOf("Find the local example index", "Compare the example reports", "进度怎么样？"),
            userMessages.map { it.content },
        )
        assertEquals(2, tasks.size)
        assertTrue(tasks.all { it.nativeLive && it.originSessionId == session && it.requestMessageId.isNotBlank() })
        assertTrue(tasks.all { it.goal in messages.last { message -> message.role == MessageRole.ASSISTANT }.content })
        assertTrue(tasks.all { checkNotNull(ledger.get(it.taskId)).controlSequence == 0L })
        val wakes = awaitSignal("a scheduler wake for each native admission") {
            listOf(wakeups.receive(), wakeups.receive())
        }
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
}
