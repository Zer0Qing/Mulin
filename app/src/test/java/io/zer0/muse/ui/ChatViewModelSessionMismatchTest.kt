package io.zer0.muse.ui

import android.content.Context
import io.zer0.muse.ui.agentbot.HandoffPhase
import io.zer0.muse.ui.agentbot.MessageHandoffEntry
import io.zer0.muse.ui.agentbot.PendingMessageHandoffBus
import io.zer0.muse.ui.agentbot.PendingMessageHandoffRequest
import io.zer0.muse.data.agentbot.handoffVersion
import io.zer0.muse.tools.DelegationPermission
import androidx.room.Room
import io.zer0.muse.data.agentbot.AgentBotRepository
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.AgentConversationFacade
import io.zer0.muse.data.agentbot.PublicationService
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionDao
import io.zer0.muse.ui.agentbot.AgentBotViewModel
import io.zer0.muse.ui.agentbot.HandoffSession
import io.zer0.muse.ui.chat.ChatInputDraft
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.async
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.UIMessage
import io.zer0.ai.image.ImageService
import io.zer0.ai.video.VideoGenerationService
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.memory.ticker.MemoryTicker
import io.zer0.muse.data.MultiAgentConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.artifact.ArtifactRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.audit.AuditLogger
import io.zer0.muse.data.lorebook.LorebookRepository
import io.zer0.muse.data.promptinjection.PromptInjectionRepository
import io.zer0.muse.data.quickmsg.QuickMessageRepository
import io.zer0.muse.data.session.FolderRepository
import io.zer0.muse.data.routing.UtilityModelBinding
import io.zer0.muse.data.session.MessageHistoryPage
import io.zer0.muse.data.session.MessageMarkers
import io.zer0.muse.data.session.MessageOutboxEntity
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.data.skill.SkillRepository
import io.zer0.muse.data.subagent.SubagentThreadStore
import io.zer0.muse.doc.DocumentParser
import io.zer0.muse.doc.OcrManager
import io.zer0.muse.network.NetworkMonitor
import io.zer0.muse.notification.MuseNotificationManager
import io.zer0.muse.rag.RagService
import io.zer0.muse.schedule.ChatGenerationManager
import io.zer0.muse.schedule.UserActivityProfile
import io.zer0.muse.session.ConversationSessionManager
import io.zer0.muse.session.SessionRuntime
import io.zer0.muse.tools.AgentRouter
import io.zer0.muse.tools.DeferredResultStore
import io.zer0.muse.tools.DelegationChainTracker
import io.zer0.muse.tools.DelegationPauseManager
import io.zer0.muse.tools.SessionPermissionMode
import io.zer0.muse.tools.SessionPermissionStore
import io.zer0.muse.tools.SkillExecutor
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.transformer.SystemPromptAssembler
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.speech.TtsManager
import io.zer0.muse.vision.VisionBridge
import io.zer0.muse.vision.VisionProgress
import io.zer0.muse.web.WebSearchService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import kotlin.uuid.Uuid

/** Hold storage or generation at explicit suspension points while exercising the ViewModel send entry. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ChatViewModelSessionMismatchTest {

    private val testDispatcher = StandardTestDispatcher()

    // ── 全部依赖 mock(relaxed = true 让未 stub 的方法返回默认值) ──
    private val chatService: ChatService = mockk(relaxed = true)
    private val settings: SettingsRepository = mockk(relaxed = true)
    private val memoryTicker: MemoryTicker = mockk(relaxed = true)
    private val sessionRepository: SessionRepository = mockk(relaxed = true)
    private val translationA: SessionRepository.TranslationSource = mockk()
    private val translationB: SessionRepository.TranslationSource = mockk()
    private val checkpointReader: io.zer0.memory.summary.ContextCheckpointReader = mockk(relaxed = true)
    private val imageService: ImageService = mockk(relaxed = true)
    private val videoGenerationService: VideoGenerationService = mockk(relaxed = true)
    private val documentParser: DocumentParser = mockk(relaxed = true)
    private val toolRegistry: ToolRegistry = mockk(relaxed = true)
    private val assistantRepository: AssistantRepository = mockk(relaxed = true)
    private val webSearchService: WebSearchService = mockk(relaxed = true)
    private val lorebookRepository: LorebookRepository = mockk(relaxed = true)
    private val quickMessageRepository: QuickMessageRepository = mockk(relaxed = true)
    private val promptInjectionRepository: PromptInjectionRepository = mockk(relaxed = true)
    private val ocrManager: OcrManager = mockk(relaxed = true)
    private val ttsManager: TtsManager = mockk(relaxed = true)
    private val skillRepository: SkillRepository = mockk(relaxed = true)
    private val skillExecutor: SkillExecutor = mockk(relaxed = true)
    private val delegationPauseManager: DelegationPauseManager = mockk(relaxed = true)
    private val delegationChainTracker: DelegationChainTracker = mockk(relaxed = true)
    private val agentRouter: AgentRouter = mockk(relaxed = true)
    private val folderRepository: FolderRepository = mockk(relaxed = true)
    private val notificationManager: MuseNotificationManager = mockk(relaxed = true)
    private val systemPromptAssembler: SystemPromptAssembler = mockk(relaxed = true)
    private val chatGenerationManager: ChatGenerationManager = mockk(relaxed = true)
    private val artifactRepository: ArtifactRepository = mockk(relaxed = true)
    private val ragService: RagService = mockk(relaxed = true)
    private val visionBridge: VisionBridge = mockk(relaxed = true)
    private val auditLogger: AuditLogger = mockk(relaxed = true)
    private val sessionPermissionStore: SessionPermissionStore = mockk(relaxed = true)
    private val networkMonitor: NetworkMonitor = mockk(relaxed = true)
    private val deferredResultStore: DeferredResultStore = mockk(relaxed = true)
    private val subagentThreadStore: SubagentThreadStore = mockk(relaxed = true)
    private val sessionManager: ConversationSessionManager = mockk(relaxed = true)
    private val activityProfile: UserActivityProfile = mockk(relaxed = true)
    private lateinit var appContext: Context

    private lateinit var viewModel: ChatViewModel
    private val pendingOutbox = ConcurrentHashMap<String, MessageOutboxEntity>()
    private val persistedUsers = ConcurrentHashMap<String, UIMessage>()
    private val writeStarted = Channel<MessageOutboxEntity>(Channel.UNLIMITED)
    private val outboxChecked = Channel<String>(Channel.UNLIMITED)
    private val stoppedOutbox = Channel<MessageOutboxEntity>(Channel.UNLIMITED)
    private var releaseOutbox: CompletableDeferred<Unit>? = null
    private var releaseSettlement: CompletableDeferred<Unit>? = null

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        appContext = ApplicationProvider.getApplicationContext()

        // stub 关键 Flow 返回 emptyFlow,避免 init 中的 collect 触发副作用
        // (observeSessions 返回空流 → 不会自动创建/切换会话)
        every { sessionRepository.observeSessions() } returns emptyFlow()
        every { settings.providerConfigFlow } returns emptyFlow()
        val model = Model(id = "fixture-chat", providerId = "p1")
        val providers = listOf(ProviderConfig(id = "p1", displayName = "Test provider", apiKey = "fixture", models = listOf(model)))
        every { settings.providersFlow } returns flowOf(providers)
        every { settings.providerManagementFlow } returns flowOf(providers to false)
        every { settings.defaultChatBindingFlow } returns flowOf(UtilityModelBinding("p1", model.id))
        every { settings.sessionProviderOverridesFlow } returns flowOf(emptyMap())
        every { settings.sessionModelOverridesFlow } returns flowOf(emptyMap())
        every { settings.currentSpaceIdFlow } returns flowOf("fixture-space")
        every { settings.multiAgentConfigCache } returns MultiAgentConfig(autoRoutingEnabled = false)
        every { settings.activeProviderIdFlow } returns flowOf("p1")
        every { settings.selectedModelIdFlow } returns flowOf(model.id)
        every { settings.recommendTaskRoute(any(), any(), any()) } returns null
        every { settings.toolModelIdFlow } returns emptyFlow()
        every { settings.mediaConfigFlow } returns emptyFlow()
        every { settings.multiAgentConfigFlow } returns emptyFlow()
        every { delegationChainTracker.chains } returns MutableStateFlow<Map<String, DelegationChainTracker.ChainNode>>(emptyMap())
        every { delegationPauseManager.activePauses } returns MutableStateFlow<Map<String, DelegationPauseManager.PauseRequest>>(emptyMap())
        every { chatGenerationManager.activeGeneration } returns MutableStateFlow<ChatGenerationManager.ActiveGeneration?>(null)
        // fcc18f6: ChatViewModel 改为观察 activeGenerations(多会话并发生成),
        // 测试 stub 须同步提供复数版本, 否则 relaxed mockk 收集时抛 KotlinNothingValueException
        every { chatGenerationManager.activeGenerations } returns MutableStateFlow(emptyMap())
        every { visionBridge.progressFlow } returns MutableStateFlow(VisionProgress(idle = true, index = 0, total = 0))
        every { deferredResultStore.completedTasks } returns MutableStateFlow(emptyMap())
        every { deferredResultStore.tasks } returns MutableStateFlow(emptyMap())
        coEvery { subagentThreadStore.listActiveThreads() } returns emptyList()

        every { sessionManager.runtime(any()) } returns null
        coEvery { sessionRepository.readComposerDraft(any()) } returns ""
        coEvery { sessionRepository.acceptOutbox(any(), any(), "", false, emptyList()) } coAnswers {
            val row = firstArg<MessageOutboxEntity>()
            assertEquals(ProcessWriteGate.generation, secondArg())
            writeStarted.send(row)
            releaseOutbox?.await()
            check(pendingOutbox.putIfAbsent(row.id, row) == null)
        }
        coEvery { sessionRepository.applyOutboxUserMessage(any(), any(), any(), any()) } coAnswers {
            val message = thirdArg<UIMessage>()
            val row = requireOutbox(firstArg(), secondArg(), message, arg(3))
            persistedUsers[row.userMessageId] = message
            message
        }
        coEvery { sessionRepository.settleStoppedOutbox(any(), any(), any(), any()) } coAnswers {
            val message = thirdArg<UIMessage>()
            val row = requireOutbox(firstArg(), secondArg(), message, arg(3))
            stoppedOutbox.send(row)
            releaseSettlement?.await()
            persistedUsers[row.userMessageId] = message
            pendingOutbox.remove(row.id)
        }
        coEvery { sessionRepository.outboxExists(any()) } coAnswers {
            val id = firstArg<String>()
            outboxChecked.send(id)
            pendingOutbox.containsKey(id)
        }
        coEvery { sessionRepository.getPendingOutbox(any()) } coAnswers {
            pendingOutbox.values.filter { it.sessionId == firstArg<String>() }
        }
        coEvery { sessionRepository.getMessageAsUiMessage(any()) } coAnswers { persistedUsers[firstArg<String>()] }
        coEvery { sessionRepository.appendMessage(any(), any()) } returns "unexpected-legacy-id"

        coEvery { sessionRepository.resolveTranslationSource("session-A", any(), any()) } returns translationA
        coEvery { sessionRepository.resolveTranslationSource("session-B", any(), any()) } returns translationB
        coEvery { sessionRepository.saveMessageTranslation(any(), any(), any()) } returns true
        viewModel = createViewModel()
    }

    @After
    fun tearDown() {
        releaseOutbox?.complete(Unit)
        releaseSettlement?.complete(Unit)
        try {
            if (::viewModel.isInitialized) {
                viewModel.viewModelScope.cancel()
                testDispatcher.scheduler.runCurrent()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    /** 构造 ChatViewModel,注入全部 mock 依赖。 */
    private fun createViewModel(): ChatViewModel = ChatViewModel(
        chatService = chatService,
        settings = settings,
        memoryTicker = memoryTicker,
        checkpointReader = checkpointReader,
        sessionRepository = sessionRepository,
        imageService = imageService,
        videoGenerationService = videoGenerationService,
        documentParser = documentParser,
        toolRegistry = toolRegistry,
        assistantRepository = assistantRepository,
        webSearchService = webSearchService,
        lorebookRepository = lorebookRepository,
        quickMessageRepository = quickMessageRepository,
        promptInjectionRepository = promptInjectionRepository,
        ocrManager = ocrManager,
        ttsManager = ttsManager,
        skillRepository = skillRepository,
        skillExecutor = skillExecutor,
        delegationPauseManager = delegationPauseManager,
        delegationChainTracker = delegationChainTracker,
        agentRouter = agentRouter,
        folderRepository = folderRepository,
        notificationManager = notificationManager,
        systemPromptAssembler = systemPromptAssembler,
        chatGenerationManager = chatGenerationManager,
        artifactRepository = artifactRepository,
        appContext = appContext,
        ragService = ragService,
        visionBridge = visionBridge,
        auditLogger = auditLogger,
        sessionPermissionStore = sessionPermissionStore,
        networkMonitor = networkMonitor,
        activityProfile = activityProfile,
        deferredResultStore = deferredResultStore,
        subagentThreadStore = subagentThreadStore,
        sessionManager = sessionManager,
        toolOrchestrator = mockk(relaxed = true),
        toolApprovalRouter = io.zer0.muse.tools.ToolApprovalRouter(),
    )

    // 同一份持久状态才能暴露两个编辑器之间的旧值回写。
    private suspend fun withEditors(
        block: suspend (AgentBotViewModel, SessionRepository, MuseDb, HandoffSession, AtomicBoolean) -> Unit,
    ) {
        runInitCoroutines()
        val db = Room.inMemoryDatabaseBuilder(appContext, MuseDb::class.java).allowMainThreadQueries().build()
        val fail = AtomicBoolean(false)
        val dao = db.sessionDao()
        val guarded = object : SessionDao by dao {
            override suspend fun updateInputDraft(id: String, draft: String) {
                dao.updateInputDraft(id, draft)
                if (fail.get()) throw java.io.IOException("synthetic draft failure")
            }
        }
        val storage = SessionRepository(guarded, db.messageDao(), db, appContext, MessageImageStore(images.newFolder()))
        val repo = AgentBotRepository(
            taskDao = db.botTaskDao(), runDao = db.taskRunDao(), stepDao = db.taskStepDao(),
            eventDao = db.botEventDao(), approvalDao = db.approvalRequestDao(),
            publicationDao = db.publicationOutboxDao(), bindingDao = db.botBindingDao(), database = db,
        )
        val assistant = AssistantEntity("B", "test")
        val session = SessionEntity("B1", "test", 1, 1, assistantId = "B", isAgentSession = true, inputDraft = "X")
        db.assistantDao().upsert(assistant)
        dao.insert(session)
        dao.insert(SessionEntity("T", "other", 2, 2, assistantId = "B", inputDraft = "T"))
        repo.ensureBinding("B", "B1")
        coEvery { assistantRepository.getById("B") } returns assistant
        coEvery { sessionRepository.getSearchConversation(any(), any()) } coAnswers {
            storage.getSearchConversation(firstArg(), secondArg())
        }
        coEvery { sessionRepository.getAssistantId(any()) } returns "B"
        coEvery { sessionRepository.readChatHistoryPage(any(), any(), any(), any()) } returns MessageHistoryPage(emptyList(), null)
        coEvery { sessionRepository.readComposerDraft(any()) } coAnswers { storage.readComposerDraft(firstArg()) }
        coEvery { sessionRepository.readDraftImages(any()) } coAnswers { storage.readDraftImages(firstArg()) }
        coEvery { sessionRepository.getComposerQueue(any()) } returns emptyList()
        coEvery { sessionRepository.saveInputDraft(any(), any()) } coAnswers { storage.saveInputDraft(firstArg(), secondArg()) }
        every { settings.defaultSessionPermissionModeFlow } returns flowOf(SessionPermissionMode.ASK)
        coEvery { sessionPermissionStore.getMode(any(), any()) } returns SessionPermissionMode.ASK
        viewModel.update {
            it.copy(currentSessionId = "S", isAgentMode = true, agentSessionId = "B1", currentAssistant = assistant,
                assistants = listOf(assistant), input = "X", hasDraft = true)
        }
        val target = checkNotNull(viewModel.handoffSession())
        val bot = AgentBotViewModel(
            repo, AgentConversationFacade(repo), mockk(relaxed = true), mockk(relaxed = true),
            PublicationService(db, repo, storage), mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), storage, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            assistantRepository = assistantRepository, appContext = appContext,
        )
        try {
            viewModel.markHandoffMirror(target, "entry", bot::awaitHandoffDraft)
            bot.bind("B", "B1", preserveBinding = true)
            pumpUntil { bot.boundSessionId.value == "B1" && bot.composer.value.text == "X" }
            block(bot, storage, db, target, fail)
        } finally {
            bot.viewModelScope.cancel()
            testDispatcher.scheduler.runCurrent()
            db.close()
        }
    }

    @get:org.junit.Rule val images = org.junit.rules.TemporaryFolder()

    private suspend fun pumpUntil(done: () -> Boolean) = withTimeout(10_000L) {
        while (!done()) {
            testDispatcher.scheduler.runCurrent()
            delay(5)
        }
    }

    private suspend fun <T> pump(block: suspend () -> T): T = kotlinx.coroutines.coroutineScope {
        val result = async(testDispatcher) { block() }
        pumpUntil { result.isCompleted }
        result.await()
    }

    @Test fun editorsSearchSameConversationReloadsLatest() = runBlocking {
        withEditors { bot, storage, _, _, _ ->
            bot.onComposerTextChange("Y")
            assertTrue(pump { bot.awaitHandoffDraft() })
            assertEquals("Y", ChatInputDraft.decode(storage.readComposerDraft("B1")).text)
            assertTrue(pump { viewModel.openSearchResult("B1") })
            assertEquals("Y", viewModel.state.value.input)
            viewModel.updateInput("Y2")
            assertTrue(pump { viewModel.openSearchResult("T") })
            assertEquals("Y2", ChatInputDraft.decode(storage.readComposerDraft("B1")).text)
            assertEquals("T", viewModel.state.value.input)
        }
    }

    @Test fun editorsReplacementCannotFlushOldMirror() = runBlocking {
        withEditors { _, storage, db, _, _ ->
            check(ProcessWriteGate.begin())
            try {
                val row = checkNotNull(db.sessionDao().getById("B1"))
                db.sessionDao().deleteSessionRow("B1")
                db.sessionDao().insert(row.copy(inputDraft = "replacement"))
            } finally {
                ProcessWriteGate.end()
            }
            assertTrue(pump { viewModel.openSearchResult("T") })
            assertEquals("replacement", storage.readComposerDraft("B1"))
        }
    }

    @Test fun editorsSameSessionReadFailureLeavesMirrorProtected() = runBlocking {
        withEditors { bot, storage, _, _, _ ->
            bot.onComposerTextChange("Y")
            assertTrue(pump { bot.awaitHandoffDraft() })
            coEvery { sessionRepository.readComposerDraft("B1") } throws java.io.IOException("synthetic read failure")
            assertFalse(pump { viewModel.openSearchResult("B1") })
            viewModel.updateInput("stale")
            assertEquals("X", viewModel.state.value.input)
            assertTrue(pump { viewModel.openSearchResult("T") })
            assertEquals("Y", ChatInputDraft.decode(storage.readComposerDraft("B1")).text)
        }
    }

    @Test fun editorsRetryQuoteAndImageAfterStorageFailure() = runBlocking {
        withEditors { bot, storage, db, target, fail ->
            val id = Uuid.random().toString()
            val row = MessageEntity(id, "B1", "USER", "quote", createdAt = 11, seq = 1, commitSeq = 1)
            db.messageDao().upsert(row)
            val quote = AgentBotUiState.PublishedMessage(id, AgentBotUiState.Role.USER, "quote", 11)
            val ui = checkNotNull(bot.javaClass.getDeclaredField("ui").apply { isAccessible = true }.get(bot) as? AgentBotUiState)
            val image = java.util.Base64.getEncoder().encodeToString(ByteArray(1500) { 7 })
            ui.addPendingImage(image)
            fail.set(true)
            bot.onComposerTextChange("Y")
            assertFalse(pump { bot.awaitHandoffDraft() })
            ui.replacePublished(listOf(quote))
            bot.setQuotedMessage(quote)
            assertFalse(pump { bot.awaitHandoffDraft() })
            assertEquals("Y", bot.failedHandoffComposer(target)?.text)
            assertFalse(pump { bot.retryHandoffDraft(target.copy(id = "T"), "cross-session") })
            assertFalse(pump { bot.retryHandoffDraft(target.copy(assistant = "wrong"), "cross-owner") })
            assertEquals(id, bot.failedHandoffComposer(target)?.quotedMessage?.messageId)
            assertEquals(listOf(image), bot.failedHandoffComposer(target)?.pendingImages)
            assertTrue(pump { viewModel.openSearchResult("T") })
            fail.set(false)
            assertTrue(pump { bot.retryHandoffDraft(target, "Y2") })
            val saved = ChatInputDraft.decode(storage.readComposerDraft("B1"))
            assertEquals("Y2", saved.text)
            assertEquals(id, saved.reply?.sourceId.toString())
            assertEquals(listOf(image), storage.readDraftImages(saved.imageRefs))
            assertEquals("T", storage.readComposerDraft("T"))
            bot.setQuotedMessage(null)
            assertTrue(pump { bot.awaitHandoffDraft() })
            assertEquals(null, ChatInputDraft.decode(storage.readComposerDraft("B1")).reply)
        }
    }


    private suspend fun entry(bot: AgentBotViewModel): MessageHandoffEntry {
        every { settings.currentSpaceIdFlow } returns flowOf("default")
        PendingMessageHandoffBus.clear()
        check(PendingMessageHandoffBus.publish("B", "B1", "missing", version = "synthetic", sourceAssistantId = "B"))
        val route = MessageHandoffEntry(viewModel, bot, "B", restoredEntry = false)
        route.start()
        pumpUntil { route.phase != HandoffPhase.BINDING }
        assertEquals(HandoffPhase.READY, route.phase)
        assertEquals(null, PendingMessageHandoffBus.pending.value)
        return route
    }

    @Test fun editorsFirstExitAfterReplacementRequiresConfirmation() = runBlocking {
        withEditors { bot, storage, db, _, fail ->
            val route = entry(bot)
            try {
                fail.set(true)
                bot.onComposerTextChange("Y")
                assertFalse(pump { bot.awaitHandoffDraft() })
                check(ProcessWriteGate.begin())
                try {
                    db.sessionDao().updateInputDraft("B1", "replacement")
                } finally {
                    ProcessWriteGate.end()
                }
                route.leave()
                pumpUntil { route.phase != HandoffPhase.RETURNING }
                assertEquals(HandoffPhase.UNSAVED, route.phase)
                assertEquals(null, route.unsavedText)
                route.leave()
                assertTrue(route.discardOpen)
                route.cancelDiscard()
                route.confirmDiscard()
                assertEquals(HandoffPhase.UNSAVED, route.phase)
                route.exitHome()
                route.confirmDiscard()
                pumpUntil { route.phase == HandoffPhase.HOME }
                assertEquals("replacement", storage.readComposerDraft("B1"))
            } finally {
                route.viewModelScope.cancel()
            }
        }
    }

    @Test fun editorsOldConfirmationCannotDiscardNewFailure() = runBlocking {
        withEditors { bot, _, _, _, fail ->
            val route = entry(bot)
            try {
                fail.set(true)
                bot.onComposerTextChange("Y")
                assertFalse(pump { bot.awaitHandoffDraft() })
                route.leave()
                pumpUntil { route.phase == HandoffPhase.UNSAVED }
                route.leave()
                bot.onComposerTextChange("newer")
                assertFalse(pump { bot.awaitHandoffDraft() })
                route.confirmDiscard()
                assertEquals(HandoffPhase.UNSAVED, route.phase)
                assertFalse(route.discardOpen)
                assertEquals("newer", route.unsavedText)
            } finally {
                route.viewModelScope.cancel()
            }
        }
    }

    @Test fun editorsSpaceArrivalAndChangeDuringPreview() = runBlocking {
        withEditors { bot, _, db, _, _ ->
            val space = checkNotNull(
                bot.javaClass.getDeclaredField("inputSpace").apply { isAccessible = true }.get(bot) as? MutableStateFlow<*>,
            )
            val setSpace = MutableStateFlow::class.java.getMethod("setValue", java.lang.Object::class.java)
            setSpace.invoke(space, null)
            val wait = async(testDispatcher) { bot.awaitHandoffSpace() }
            testDispatcher.scheduler.runCurrent()
            assertFalse(wait.isCompleted)
            setSpace.invoke(space, "default")
            pumpUntil { wait.isCompleted }
            assertEquals("default", wait.await())
            val reached = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            coEvery { assistantRepository.getById("B") } coAnswers {
                reached.complete(Unit)
                release.await()
                AssistantEntity("B", "test")
            }
            preview(db, bot)
            pumpUntil { reached.isCompleted }
            setSpace.invoke(space, "other")
            release.complete(Unit)
            pumpUntil { previewJob(bot).isCompleted }
            assertEquals(null, bot.messageHandoff.value)
        }
    }

    private suspend fun preview(db: MuseDb, bot: AgentBotViewModel) {
        val source = MessageEntity("source", "T", "USER", "private", createdAt = 12, seq = 1, commitSeq = 1)
        db.messageDao().upsert(source)
        bot.openMessageHandoff(
            PendingMessageHandoffRequest(
                requestId = "pending", targetAssistantId = "B", sourceSessionId = "T",
                sourceMessageId = source.id, sourceAssistantId = "B", version = source.handoffVersion(),
            ),
        )
    }

    @Test fun editorsPreviewRevokedDuringReadCannotAppear() = runBlocking {
        withEditors { bot, _, db, _, _ ->
            val reached = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            coEvery { assistantRepository.getById("B") } coAnswers {
                reached.complete(Unit)
                release.await()
                AssistantEntity("B", "test")
            }
            preview(db, bot)
            pumpUntil { reached.isCompleted }
            DelegationPermission.invalidate("B")
            release.complete(Unit)
            pumpUntil { previewJob(bot).isCompleted }
            assertEquals(null, bot.messageHandoff.value)
        }
    }

    private fun previewJob(bot: AgentBotViewModel) = checkNotNull(
        bot.javaClass.getDeclaredField("previewJob").apply { isAccessible = true }.get(bot) as? Job,
    )

    @Test fun editorsPreviewRevokedAfterPublicationDisappears() = runBlocking {
        withEditors { bot, _, db, _, _ ->
            preview(db, bot)
            pumpUntil { bot.messageHandoff.value != null }
            val draft = checkNotNull(bot.messageHandoff.value)
            assertTrue(bot.visibleHandoff(draft))
            DelegationPermission.invalidate("B")
            assertFalse(bot.visibleHandoff(draft))
            pumpUntil { bot.messageHandoff.value == null }
            bot.confirmMessageHandoff(draft)
            testDispatcher.scheduler.runCurrent()
            assertEquals(null, db.messageDao().getById("B1", draft.key))
        }
    }

    @Test fun editorsPreviewDismissCannotReopenOnDatabaseChange() = runBlocking {
        withEditors { bot, _, db, _, _ ->
            preview(db, bot)
            pumpUntil { bot.messageHandoff.value != null }
            val job = previewJob(bot)
            bot.dismissMessageHandoff()
            db.sessionDao().updateInputDraft("B1", "after")
            pumpUntil { job.isCompleted }
            assertEquals(null, bot.messageHandoff.value)
        }
    }

    @Test fun editorsStaleFailureStillNeedsDiscardAndNeverWritesReplacement() = runBlocking {
        withEditors { bot, storage, db, target, fail ->
            fail.set(true)
            bot.onComposerTextChange("Y")
            assertFalse(pump { bot.awaitHandoffDraft() })
            check(ProcessWriteGate.begin())
            try {
                db.sessionDao().updateInputDraft("B1", "new-library")
            } finally {
                ProcessWriteGate.end()
            }
            fail.set(false)
            assertTrue(bot.hasUnsettledHandoffDraft(target))
            assertEquals(null, bot.failedHandoffComposer(target))
            assertFalse(pump { bot.retryHandoffDraft(target, "old") })
            assertEquals("new-library", storage.readComposerDraft("B1"))
        }
    }

    @Test fun `cold init with synchronous space emission initializes handoff flow before clear`() = runBlocking {
        runInitCoroutines()
        val db = Room.inMemoryDatabaseBuilder(appContext, MuseDb::class.java).allowMainThreadQueries().build()
        val storage = SessionRepository(db.sessionDao(), db.messageDao(), db, appContext, MessageImageStore(images.newFolder()))
        val repo = AgentBotRepository(
            taskDao = db.botTaskDao(), runDao = db.taskRunDao(), stepDao = db.taskStepDao(),
            eventDao = db.botEventDao(), approvalDao = db.approvalRequestDao(),
            publicationDao = db.publicationOutboxDao(), bindingDao = db.botBindingDao(), database = db,
        )
        val liveSettings = mockk<SettingsRepository>(relaxed = true)
        every { liveSettings.currentSpaceIdFlow } returns flowOf("default")
        every { liveSettings.asrConfigFlow } returns flowOf(io.zer0.muse.asr.AsrConfig())
        every { liveSettings.providersFlow } returns flowOf(emptyList())
        Dispatchers.setMain(kotlinx.coroutines.test.UnconfinedTestDispatcher())
        val bot = AgentBotViewModel(
            repo, AgentConversationFacade(repo), mockk(relaxed = true), mockk(relaxed = true),
            PublicationService(db, repo, storage), mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), storage, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            assistantRepository = assistantRepository, settingsRepository = liveSettings, appContext = appContext,
        )
        try {
            assertEquals(null, bot.messageHandoff.value)
        } finally {
            bot.viewModelScope.cancel()
            Dispatchers.setMain(testDispatcher)
            testDispatcher.scheduler.runCurrent()
            db.close()
        }
    }

    @Test fun editorsMirrorCannotBeEditedDuringSwitch() = runBlocking {
        withEditors { bot, storage, _, _, _ ->
            bot.onComposerTextChange("Y")
            assertTrue(pump { bot.awaitHandoffDraft() })
            val reached = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            coEvery { sessionRepository.readComposerDraft("B1") } coAnswers {
                reached.complete(Unit)
                release.await()
                storage.readComposerDraft("B1")
            }
            val opening = async(testDispatcher) { viewModel.openSearchResult("B1") }
            pumpUntil { reached.isCompleted }
            assertTrue(viewModel.state.value.isSwitchingSession)
            viewModel.updateInput("forbidden")
            assertEquals("X", viewModel.state.value.input)
            release.complete(Unit)
            pumpUntil { opening.isCompleted }
            assertTrue(opening.await())
            assertEquals("Y", viewModel.state.value.input)
            assertEquals("Y", ChatInputDraft.decode(storage.readComposerDraft("B1")).text)
        }
    }


    /**
     * 让 init 中 launch 的协程跑完(emptyFlow 的 collect 立即完成,
     * channel 消费者 suspend 在空 channel 上等待)。
     */
    private fun runInitCoroutines() {
        testDispatcher.scheduler.advanceUntilIdle()
    }

    private fun requireOutbox(id: String, sessionId: String, message: UIMessage, generation: Long): MessageOutboxEntity {
        val row = checkNotNull(pendingOutbox[id])
        assertEquals(ProcessWriteGate.generation, generation)
        assertEquals(sessionId, row.sessionId)
        assertEquals(message.id.toString(), row.userMessageId)
        assertEquals(message.content, row.text)
        return row
    }

    // Storage runs on real IO while Main advances on the test scheduler.
    private suspend fun <T> awaitBehavior(block: suspend () -> T): T =
        withContext(Dispatchers.Default) { withTimeout(5_000) { block() } }

    @Test
    fun sameSessionNotificationAndFailedSwitchKeepNewerPending() = runTest(testDispatcher) {
        runInitCoroutines()
        val assistant = io.zer0.muse.data.assistant.AssistantEntity("agent", "Synthetic")
        val session = SessionEntity(id = "target", title = "Synthetic", createdAt = 1L, updatedAt = 2L, assistantId = assistant.id)
        val db = androidx.room.Room.inMemoryDatabaseBuilder(appContext, io.zer0.muse.data.session.MuseDb::class.java)
            .allowMainThreadQueries().build()
        try {
            db.assistantDao().upsert(assistant)
            db.sessionDao().insert(session)
            for ((index, id) in listOf("A", "B").withIndex()) {
                val sentAt = 100L + index
                db.messageDao().upsert(
                    io.zer0.muse.data.session.MessageEntity(
                        id = id, sessionId = session.id, role = MessageRole.ASSISTANT.name, content = id, createdAt = sentAt,
                    ),
                )
                db.proactiveOutcomeDao().upsert(
                    io.zer0.muse.data.proactive.ProactiveOutcomeEntity(
                        id = id, sessionId = session.id, assistantId = assistant.id, sentAt = sentAt, messageId = id,
                    ),
                )
            }
            val sources = io.zer0.muse.proactive.ProactiveNotificationSources(db)
            every { sessionRepository.proactiveNotificationSources } returns sources
            val generation = ProcessWriteGate.generation
            viewModel.update { it.copy(currentSessionId = "other", currentAssistant = assistant) }
            coEvery { sessionRepository.getSearchConversation(session.id) } returns null
            assertEquals(
                ChatViewModel.NotificationDestination.MISSING,
                viewModel.openSessionFromNotification(session.id, "A", proactiveGeneration = generation),
            )
            coVerify { sessionRepository.getSearchConversation(session.id) }
            assertEquals("PENDING", db.proactiveOutcomeDao().getById("A")?.state)
            assertEquals("PENDING", db.proactiveOutcomeDao().getById("B")?.state)

            viewModel.update { it.copy(currentSessionId = session.id, currentAssistant = assistant) }
            coEvery { sessionRepository.getSearchConversation(session.id) } returns session
            assertEquals(
                ChatViewModel.NotificationDestination.CHAT,
                viewModel.openSessionFromNotification(session.id, "A", proactiveGeneration = generation),
            )
            assertEquals("OPENED", db.proactiveOutcomeDao().getById("A")?.state)
            assertEquals("PENDING", db.proactiveOutcomeDao().getById("B")?.state)
        } finally {
            db.close()
        }
    }

    private fun holdOutbox(): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { releaseOutbox = it }

    private fun draft(text: String) = viewModel.update { it.copy(currentSessionId = "session-A", input = text) }

    @Test
    fun ordinaryContinuationReachesTheGenerationManagerWithTheReplyBehindAReferenceTail() = runTest(testDispatcher) {
        runInitCoroutines()
        draft("")
        val question = UIMessage(role = MessageRole.USER, content = "Question")
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = "Partial" + MessageMarkers.truncatedSuffix)
        val reference = UIMessage(role = MessageRole.ASSISTANT, content = "", citationUrls = listOf("https://example.invalid/source"))
        every { chatGenerationManager.launchGeneration("session-A", any(), any(), any(), any()) } returns
            backgroundScope.coroutineContext.job

        viewModel.updateMessages { listOf(question, reply, reference.copy(content = "Newer complete reply")) }
        viewModel.continueGeneration("session-A", reply.id)
        viewModel.updateMessages { listOf(question, reply, reference) }
        viewModel.continueGeneration("another-session", reply.id)
        viewModel.continueGeneration("session-A", reference.id)
        verify(exactly = 0) { chatGenerationManager.launchGeneration(any(), any(), any(), any(), any()) }

        viewModel.continueGeneration("session-A", reply.id)
        verify(exactly = 1) {
            chatGenerationManager.launchGeneration("session-A", reply.id.toString(), any(), any(), any())
        }
        assertTrue(viewModel.snapshot.isStreaming)
    }

    @Test
    fun ordinaryInterruptionContinuationRechecksTheGenerationAfterWaitingForToolState() = runTest(testDispatcher) {
        runInitCoroutines()
        draft("")
        val question = UIMessage(role = MessageRole.USER, content = "Question")
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = MessageMarkers.INTERRUPTED)
        val reference = UIMessage(role = MessageRole.ASSISTANT, content = "", favorite = true)
        val checking = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        mockkObject(PendingToolCallStore)
        try {
            coEvery { PendingToolCallStore.getForChat("session-A") } coAnswers {
                checking.complete(Unit)
                release.await()
                emptyList()
            }
            viewModel.updateMessages { listOf(question, reply, reference) }
            viewModel.continueGeneration("session-A", reply.id)
            runCurrent()
            assertTrue(checking.isCompleted)
            assertTrue(ProcessWriteGate.begin())
            ProcessWriteGate.end()
            release.complete(Unit)
            runCurrent()
            verify(exactly = 0) { chatGenerationManager.launchGeneration(any(), any(), any(), any(), any()) }
            assertTrue(viewModel.snapshot.errors.isEmpty())
        } finally {
            release.complete(Unit)
            runCurrent()
            unmockkObject(PendingToolCallStore)
        }
    }

    private suspend fun awaitStarted(text: String, sessionId: String = "session-A"): MessageOutboxEntity {
        val accepted = awaitBehavior { writeStarted.receive() }
        assertEquals(sessionId, accepted.sessionId)
        assertEquals(text, accepted.text)
        return accepted
    }

    private suspend fun awaitChecked(outbox: MessageOutboxEntity) {
        assertEquals(outbox.id, awaitBehavior { outboxChecked.receive() })
    }

    private fun assertNoHistoryOrGeneration() {
        coVerify(exactly = 0) { sessionRepository.appendMessage(any(), any()) }
        coVerify(exactly = 0) { sessionRepository.applyOutboxUserMessage(any(), any(), any(), any()) }
        verify(exactly = 0) { chatGenerationManager.launchGeneration(any(), any(), any(), any(), any()) }
    }

    private suspend fun verifyMismatch(
        switch: () -> Unit,
        shown: List<UIMessage> = emptyList(),
        sessionId: String = "session-A",
        atEnqueue: (List<UIMessage>) -> Unit = {},
    ) {
        val release = holdOutbox()
        viewModel.send()
        try {
            val optimistic = viewModel.messages.value
            atEnqueue(optimistic)
            val accepted = awaitStarted("hello", sessionId)
            assertEquals(optimistic[0].id.toString(), accepted.userMessageId)
            assertEquals(optimistic[1].id.toString(), accepted.assistantMessageId)
            assertTrue(pendingOutbox.isEmpty())
            switch()
            release.complete(Unit)
            awaitChecked(accepted)

            assertEquals(shown, viewModel.messages.value)
            assertFalse(viewModel.snapshot.isStreaming)
            assertFalse(viewModel.snapshot.isWaitingFirstToken)
            assertEquals(mapOf(accepted.id to accepted), pendingOutbox.toMap())
            assertTrue(persistedUsers.isEmpty())
            assertNoHistoryOrGeneration()
        } finally {
            release.complete(Unit)
        }
    }

    @Test
    fun `发送消息时切换会话,乐观消息被移除`() = runTest(testDispatcher) {
        runInitCoroutines()
        draft("hello")
        verifyMismatch(
            switch = { viewModel.update { it.copy(currentSessionId = "session-B") } },
            atEnqueue = { optimistic ->
                assertEquals(listOf(MessageRole.USER, MessageRole.ASSISTANT), optimistic.map { it.role })
            },
        )
    }

    @Test
    fun `session mismatch 后 isStreaming 和 isWaitingFirstToken 被重置`() = runTest(testDispatcher) {
        runInitCoroutines()
        draft("hello")
        verifyMismatch(
            switch = { viewModel.update { it.copy(currentSessionId = "session-B") } },
            atEnqueue = {
                assertTrue(viewModel.snapshot.isStreaming)
                assertTrue(viewModel.snapshot.isWaitingFirstToken)
            },
        )
    }

    @Test
    fun `session mismatch 后不会向错误会话调用 appendMessage`() = runTest(testDispatcher) {
        runInitCoroutines()
        draft("hello")
        verifyMismatch(switch = { viewModel.update { it.copy(currentSessionId = "session-B") } })
    }

    @Test
    fun `session mismatch 后不会启动 launchStream`() = runTest(testDispatcher) {
        runInitCoroutines()
        draft("hello")
        val destination = UIMessage(role = MessageRole.USER, content = "existing question in B")
        verifyMismatch(
            switch = {
                viewModel.update { it.copy(currentSessionId = "session-B") }
                viewModel.updateMessages { listOf(destination) }
            },
            shown = listOf(destination),
        )
    }

    @Test
    fun `session 匹配时正常调用 appendMessage 并启动流式`() = runTest(testDispatcher) {
        val generationStarted = CompletableDeferred<Pair<String, String>>()
        val generation = Job(viewModel.viewModelScope.coroutineContext.job)
        every { chatGenerationManager.launchGeneration(any(), any(), any(), any(), any()) } answers {
            generationStarted.complete(firstArg<String>() to secondArg<String>())
            generation
        }
        val release = holdOutbox()
        runInitCoroutines()
        draft("hello")
        viewModel.send()
        try {
            val accepted = awaitStarted("hello")
            assertNoHistoryOrGeneration()
            release.complete(Unit)
            assertEquals("session-A" to accepted.assistantMessageId, awaitBehavior { generationStarted.await() })

            assertEquals("hello", persistedUsers[accepted.userMessageId]?.content)
            coVerify(exactly = 1) {
                sessionRepository.applyOutboxUserMessage(
                    accepted.id, "session-A", match { it.id.toString() == accepted.userMessageId },
                    ProcessWriteGate.generation,
                )
            }
            coVerify(exactly = 0) { sessionRepository.appendMessage(any(), any()) }
            verify(exactly = 1) { chatGenerationManager.launchGeneration(any(), any(), any(), any(), any()) }
        } finally {
            release.complete(Unit)
            generation.cancel()
        }
    }

    @Test
    fun `发送空文本且无图片时不触发乐观更新`() = runTest(testDispatcher) {
        runInitCoroutines()
        draft("   ")
        viewModel.send()
        runCurrent()

        assertTrue(viewModel.messages.value.isEmpty())
        assertFalse(viewModel.snapshot.isStreaming)
        coVerify(exactly = 0) { sessionRepository.acceptOutbox(any(), any(), any(), any(), any()) }
        assertNoHistoryOrGeneration()
    }

    @Test
    fun `isStreaming 为 true 时再次 send 不会重复入队`() = runTest(testDispatcher) {
        val release = holdOutbox()
        runInitCoroutines()
        draft("hello")
        viewModel.send()
        try {
            val accepted = awaitStarted("hello")
            assertTrue(viewModel.snapshot.isStreaming)
            val first = viewModel.messages.value

            viewModel.update { it.copy(input = "second message") }
            viewModel.send()
            runCurrent()

            assertEquals(first, viewModel.messages.value)
            assertEquals("second message", viewModel.snapshot.input)
            coVerify(exactly = 1) { sessionRepository.acceptOutbox(any(), any(), any(), any(), any()) }
            viewModel.stop()
            release.complete(Unit)
            assertEquals(accepted, awaitBehavior { stoppedOutbox.receive() })
            awaitChecked(accepted)
            assertNoHistoryOrGeneration()
        } finally {
            release.complete(Unit)
        }
    }

    @Test
    fun `Agent 模式下 mismatch 使用 agentSessionId 判断`() = runTest(testDispatcher) {
        runInitCoroutines()
        viewModel.update {
            it.copy(isAgentMode = true, currentSessionId = "task-session", agentSessionId = "agent-session-A", input = "hello")
        }
        verifyMismatch(
            sessionId = "agent-session-A",
            switch = { viewModel.update { it.copy(agentSessionId = "agent-session-B") } },
        )
        assertEquals("task-session", viewModel.snapshot.currentSessionId)
        assertEquals("agent-session-B", viewModel.snapshot.agentSessionId)
    }

    @Test
    fun stopWhileTheOutboxIsWritingNeverStartsGeneration() = runTest(testDispatcher) {
        val release = holdOutbox()
        runInitCoroutines()
        draft("keep my message")
        viewModel.send()
        try {
            val accepted = awaitStarted("keep my message")
            viewModel.stop()
            runCurrent()
            assertEquals(listOf("keep my message"), viewModel.messages.value.map { it.content })
            coVerify(exactly = 0) { sessionRepository.settleStoppedOutbox(any(), any(), any(), any()) }
            release.complete(Unit)
            assertEquals(accepted, awaitBehavior { stoppedOutbox.receive() })
            awaitChecked(accepted)

            assertFalse(viewModel.snapshot.isStreaming)
            assertFalse(viewModel.snapshot.isWaitingFirstToken)
            assertEquals(listOf("keep my message"), viewModel.messages.value.map { it.content })
            assertEquals("keep my message", persistedUsers[accepted.userMessageId]?.content)
            assertTrue(pendingOutbox.isEmpty())
            coVerify(exactly = 1) {
                sessionRepository.settleStoppedOutbox(accepted.id, "session-A", match { it.id.toString() == accepted.userMessageId },
                    ProcessWriteGate.generation)
            }
            verify(exactly = 1) { chatGenerationManager.stop("session-A") }
            assertNoHistoryOrGeneration()
        } finally {
            release.complete(Unit)
        }
    }

    @Test
    fun deletingAnAcceptedQuestionWaitsForItsOutboxWriteAndNeverStartsGeneration() = runTest(testDispatcher) {
        val release = holdOutbox()
        runInitCoroutines()
        draft("Delete this message")
        viewModel.send()
        try {
            val accepted = awaitStarted("Delete this message")
            val user = viewModel.messages.value.single { it.role == MessageRole.USER }
            val requested = setOf(user.id.toString())
            assertEquals(accepted.userMessageId, user.id.toString())
            val assistant = Uuid.parse(accepted.assistantMessageId)
            coEvery {
                sessionRepository.deleteChatMessages(
                    "session-A", requested, false, any(), ProcessWriteGate.generation, accepted.id, accepted.assistantMessageId, false,
                )
            } coAnswers {
                assertEquals(accepted, pendingOutbox.remove(accepted.id))
                setOf(user.id, assistant)
            }

            viewModel.deleteMessage(user.id, sessionId = "session-old")
            runCurrent()
            verify(exactly = 0) { chatGenerationManager.stop(any()) }
            viewModel.deleteMessage(user.id, sessionId = "session-A")
            runCurrent()
            coVerify(exactly = 0) {
                sessionRepository.deleteChatMessages(any(), any(), any(), any(), any(), any(), any(), any())
            }
            release.complete(Unit)
            awaitBehavior { viewModel.messages.first { it.isEmpty() } }

            coVerify(exactly = 1) {
                sessionRepository.deleteChatMessages(
                    "session-A", requested, false, any(), ProcessWriteGate.generation, accepted.id, accepted.assistantMessageId, false,
                )
            }
            coVerify(exactly = 0) { sessionRepository.settleStoppedOutbox(any(), any(), any(), any()) }
            assertTrue(pendingOutbox.isEmpty())
            assertTrue(persistedUsers.isEmpty())
            assertTrue(viewModel.messages.value.isEmpty())
            verify(exactly = 1) { chatGenerationManager.stop("session-A") }
            assertNoHistoryOrGeneration()
        } finally {
            release.complete(Unit)
        }
    }

    @Test
    fun interjectionCannotBecomeAnImageWhileTheOldRequestSettles() = runTest(testDispatcher) {
        val old = Job(viewModel.viewModelScope.coroutineContext.job)
        val runtime = SessionRuntime("session-A").apply { generationJob = old }
        val launched = CompletableDeferred<Unit>()
        val settlement = CompletableDeferred<Unit>()
        releaseSettlement = settlement
        every { sessionManager.runtime("session-A") } returns runtime
        every { chatGenerationManager.launchGeneration("session-A", any(), any(), any(), any()) } answers {
            launched.complete(Unit)
            old
        }
        runInitCoroutines()
        draft("old")
        try {
            viewModel.send()
            val first = awaitStarted("old")
            awaitBehavior { launched.await() }
            viewModel.update { it.copy(input = "keep this draft") }
            viewModel.interject()
            old.cancel()
            assertEquals(first, awaitBehavior { stoppedOutbox.receive() })
            assertTrue(viewModel.isInterjectionSettling())
            viewModel.toggleDrawMode()
            assertTrue(viewModel.snapshot.isDrawMode)
            viewModel.send()
            settlement.complete(Unit)
            awaitBehavior { viewModel.interjectionRecipient.first { it == null } }
            runCurrent()
            assertEquals("keep this draft", viewModel.snapshot.input)
            assertTrue(viewModel.snapshot.isDrawMode)
            assertFalse(viewModel.snapshot.isGeneratingImage)
            assertEquals(setOf(first.userMessageId), persistedUsers.keys)
            coVerify(exactly = 0) { imageService.generate(any(), any(), any()) }
            coVerify(exactly = 1) { sessionRepository.acceptOutbox(any(), any(), any(), any(), any()) }
            verify(exactly = 1) { chatGenerationManager.launchGeneration(any(), any(), any(), any(), any()) }
        } finally {
            settlement.complete(Unit)
            old.cancel()
        }
    }

    @Test
    fun rejectedInterjectionKeepsTheDraftAndDoesNotDispatchASecondGeneration() = runTest(testDispatcher) {
        val previous = Job(viewModel.viewModelScope.coroutineContext.job)
        val runtime = SessionRuntime("session-A").apply { generationJob = previous }
        val launched = CompletableDeferred<Unit>()
        every { sessionManager.runtime("session-A") } returns runtime
        every { chatGenerationManager.launchGeneration("session-A", any(), any(), any(), any()) } answers {
            launched.complete(Unit)
            previous
        }
        runInitCoroutines()
        draft("first")
        try {
            viewModel.send()
            val first = awaitStarted("first")
            awaitBehavior { launched.await() }
            coEvery { sessionRepository.acceptOutbox(match { it.text == "follow up" }, any(), any(), any(), any()) } throws
                java.io.IOException("synthetic outbox failure")
            val priorErrors = viewModel.snapshot.errors.map { it.id }
            viewModel.update { it.copy(input = "follow up") }
            viewModel.interject()
            previous.cancel()
            assertEquals(first, awaitBehavior { stoppedOutbox.receive() })
            awaitBehavior { viewModel.state.first { state -> state.errors.any { it.id !in priorErrors } } }
            assertEquals("follow up", viewModel.snapshot.input)
            assertTrue(viewModel.snapshot.errors.any { it.id !in priorErrors && it.message.isNotBlank() })
            assertFalse(viewModel.snapshot.isStreaming)
            assertEquals(setOf(first.userMessageId), persistedUsers.keys)
            assertTrue(pendingOutbox.isEmpty())
            verify(exactly = 1) { chatGenerationManager.launchGeneration(any(), any(), any(), any(), any()) }
        } finally {
            previous.cancel()
        }
    }

    @Test
    fun interjectWaitsForThePreviousSendToSettle() = runTest(testDispatcher) {
        val parent = viewModel.viewModelScope.coroutineContext.job
        val oldGeneration = Job(parent)
        val newGeneration = Job(parent)
        val launches = Channel<Pair<String, String>>(Channel.UNLIMITED)
        val settlement = CompletableDeferred<Unit>()
        releaseSettlement = settlement
        val runtime = SessionRuntime("session-A").apply { generationJob = oldGeneration }
        every { sessionManager.runtime("session-A") } returns runtime
        var generationCount = 0
        every { chatGenerationManager.launchGeneration("session-A", any(), any(), any(), any()) } answers {
            launches.trySend(firstArg<String>() to secondArg<String>()).getOrThrow()
            if (++generationCount == 1) oldGeneration else newGeneration
        }
        runInitCoroutines()
        draft("old")
        try {
            viewModel.send()
            val first = awaitStarted("old")
            assertEquals("session-A" to first.assistantMessageId, awaitBehavior { launches.receive() })
            viewModel.update { it.copy(input = "follow up") }
            viewModel.interject()
            runCurrent()

            verify(exactly = 1) { chatGenerationManager.stop("session-A") }
            coVerify(exactly = 0) { sessionRepository.settleStoppedOutbox(any(), any(), any(), any()) }
            coVerify(exactly = 1) { sessionRepository.acceptOutbox(any(), any(), any(), any(), any()) }
            verify(exactly = 1) { chatGenerationManager.launchGeneration(any(), any(), any(), any(), any()) }
            assertEquals("follow up", viewModel.snapshot.input)

            // The generation job finishes only after the caller's cancellation cleanup.
            oldGeneration.cancel()
            assertEquals(first, awaitBehavior { stoppedOutbox.receive() })
            runCurrent()
            coVerify(exactly = 1) { sessionRepository.acceptOutbox(any(), any(), any(), any(), any()) }
            verify(exactly = 1) { chatGenerationManager.launchGeneration(any(), any(), any(), any(), any()) }
            assertEquals("follow up", viewModel.snapshot.input)

            settlement.complete(Unit)
            val second = awaitStarted("follow up")
            assertEquals("session-A" to second.assistantMessageId, awaitBehavior { launches.receive() })
            assertEquals("", viewModel.snapshot.input)
            assertEquals(setOf(first.userMessageId, second.userMessageId), persistedUsers.keys)
            assertFalse(pendingOutbox.containsKey(first.id))
            coVerify(exactly = 1) {
                sessionRepository.applyOutboxUserMessage(second.id, "session-A", match { it.content == "follow up" }, any())
            }
            verify(exactly = 2) { chatGenerationManager.launchGeneration(any(), any(), any(), any(), any()) }
        } finally {
            settlement.complete(Unit)
            oldGeneration.cancel()
            newGeneration.cancel()
        }
    }

    @Test
    fun `interrupted streamed translation keeps partial text but does not persist as complete`() = runBlocking {
        runInitCoroutines()
        val source = UIMessage(role = MessageRole.USER, content = "source text")
        viewModel.update { it.copy(currentSessionId = "session-A", errors = emptyList()) }
        viewModel.updateMessages { listOf(source) }
        stubTranslation(flowOf(
            ChatStreamEvent.ContentDelta("partial translation"),
            ChatStreamEvent.StreamInterrupted("network interrupted", java.io.IOException("socket closed")),
        ))

        viewModel.translateMessage(source.id)

        awaitTranslation { !viewModel.snapshot.isTranslating && viewModel.snapshot.translatingMessageId == null }
        val completedState = viewModel.snapshot

        assertTrue("an interrupted SSE translation must surface a failure", completedState.errors.isNotEmpty())
        // v2.4.6: 译文挂在源消息的 translations 上(不再另开助手消息)
        val partialSource = viewModel.messages.value.first { it.id == source.id }
        assertTrue(partialSource.translations.values.firstOrNull()?.endsWith("partial translation") == true)
        coVerify(exactly = 0) { sessionRepository.appendMessage("session-A", any()) }
        coVerify(exactly = 0) { sessionRepository.upsertMessage(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { sessionRepository.saveMessageTranslation(any(), any(), any()) }
    }

    @Test
    fun `stopping streamed translation keeps deltas already shown in the chat`() = runBlocking {
        runInitCoroutines()
        val source = UIMessage(role = MessageRole.USER, content = "source text")
        val streamCancelled = CompletableDeferred<Unit>()
        viewModel.update { it.copy(currentSessionId = "session-A", errors = emptyList()) }
        viewModel.updateMessages { listOf(source) }
        stubTranslation(flow {
            try {
                emit(ChatStreamEvent.ContentDelta("partial translation"))
                emit(ChatStreamEvent.Done())
                awaitCancellation()
            } finally {
                streamCancelled.complete(Unit)
            }
        })

        viewModel.translateMessage(source.id)
        awaitTranslation { viewModel.messages.value.single().translations["中文"] == "partial translation" }

        viewModel.stop()
        awaitTranslation { streamCancelled.isCompleted }

        assertFalse(viewModel.snapshot.isTranslating)
        assertEquals(null, viewModel.snapshot.translatingMessageId)
        assertTrue(viewModel.snapshot.errors.isEmpty())
        // v2.4.6: 译文挂在源消息的 translations 上(不再另开助手消息)
        val partialSource = viewModel.messages.value.first { it.id == source.id }
        assertTrue(partialSource.translations.values.firstOrNull()?.endsWith("partial translation") == true)
        coVerify(exactly = 0) { sessionRepository.appendMessage("session-A", any()) }
        coVerify(exactly = 0) { sessionRepository.upsertMessage(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { sessionRepository.saveMessageTranslation(any(), any(), any()) }
    }

    @Test
    fun stoppingWhileTheTranslationWriteIsSuspendedCancelsIt() = runBlocking {
        runInitCoroutines()
        val source = UIMessage(role = MessageRole.USER, content = "source text")
        val writing = CompletableDeferred<Unit>()
        val releaseWrite = CompletableDeferred<Unit>()
        val committed = CompletableDeferred<Unit>()
        val writeExited = CompletableDeferred<Unit>()
        viewModel.update { it.copy(currentSessionId = "session-A", errors = emptyList()) }
        viewModel.updateMessages { listOf(source) }
        stubTranslation(flowOf(ChatStreamEvent.ContentDelta("visible translation"), ChatStreamEvent.Done()))
        coEvery { sessionRepository.saveMessageTranslation(translationA, "中文", "visible translation") } coAnswers {
            writing.complete(Unit)
            try {
                releaseWrite.await()
                committed.complete(Unit)
                true
            } finally {
                writeExited.complete(Unit)
            }
        }

        try {
            viewModel.translateMessage(source.id)
            awaitTranslation { writing.isCompleted }
            assertTrue(viewModel.snapshot.isTranslating)
            viewModel.stop()
            awaitTranslation { writeExited.isCompleted }
            assertFalse(committed.isCompleted)
            assertFalse(viewModel.snapshot.isTranslating)
            assertEquals(null, viewModel.snapshot.translatingMessageId)
            assertEquals("visible translation", viewModel.messages.value.single().translations["中文"])
        } finally {
            releaseWrite.complete(Unit)
        }
    }

    @Test
    fun switchingConversationsCancelsTheOldTranslationWithoutChangingTheNewOne() = runBlocking {
        runInitCoroutines()
        val oldSource = UIMessage(role = MessageRole.USER, content = "old question")
        val newSource = oldSource.copy(content = "new question")
        val oldCancelling = CompletableDeferred<Unit>()
        val releaseOld = CompletableDeferred<Unit>()
        val releaseNew = CompletableDeferred<Unit>()
        val session = SessionEntity(id = "session-B", title = "New conversation", createdAt = 0, updatedAt = 0)
        coEvery { sessionRepository.getSessionById(session.id) } returns session
        coEvery { sessionRepository.getAssistantId(session.id) } returns session.assistantId
        coEvery { sessionRepository.readChatHistoryPage(session.id, null, any(), any()) } returns
            MessageHistoryPage(listOf(newSource), null)
        every { settings.defaultSessionPermissionModeFlow } returns flowOf(SessionPermissionMode.ASK)
        coEvery { sessionPermissionStore.getMode(session.id, SessionPermissionMode.ASK) } returns SessionPermissionMode.ASK
        viewModel.update { it.copy(currentSessionId = "session-A", errors = emptyList()) }
        viewModel.updateMessages { listOf(oldSource) }
        stubTranslation(
            flow {
                try {
                    emit(ChatStreamEvent.ContentDelta("old partial"))
                    emit(ChatStreamEvent.Done())
                    awaitCancellation()
                } finally {
                    oldCancelling.complete(Unit)
                    withContext(NonCancellable) { releaseOld.await() }
                }
            },
            flow {
                emit(ChatStreamEvent.ContentDelta("new translation"))
                releaseNew.await()
                emit(ChatStreamEvent.Done())
            },
        )

        try {
            val scopeJob = viewModel.viewModelScope.coroutineContext.job
            val running = scopeJob.children.toSet()
            viewModel.translateMessage(oldSource.id)
            val oldTranslation = scopeJob.children.single { it !in running }
            awaitTranslation { viewModel.messages.value.single().translations["中文"] == "old partial" }
            viewModel.switchSession(session.id)
            awaitTranslation {
                oldCancelling.isCompleted && viewModel.snapshot.currentSessionId == session.id &&
                    !viewModel.snapshot.isSwitchingSession
            }
            assertEquals(listOf(newSource), viewModel.messages.value)
            assertFalse(viewModel.snapshot.isTranslating)

            viewModel.translateMessage(newSource.id)
            awaitTranslation { viewModel.messages.value.single().translations["中文"] == "new translation" }
            releaseOld.complete(Unit)
            awaitTranslation { oldTranslation.isCompleted }
            assertTrue(viewModel.snapshot.isTranslating)
            assertEquals(newSource.id, viewModel.snapshot.translatingMessageId)
            assertTrue(viewModel.snapshot.errors.isEmpty())

            releaseNew.complete(Unit)
            awaitTranslation { !viewModel.snapshot.isTranslating }
            assertEquals(listOf(newSource.copy(translations = mapOf("中文" to "new translation"))), viewModel.messages.value)
            coVerify(exactly = 1) {
                sessionRepository.resolveTranslationSource(session.id, eq(newSource), any())
            }
            coVerify(exactly = 1) {
                sessionRepository.saveMessageTranslation(translationB, "中文", "new translation")
            }
            coVerify(exactly = 1) { sessionRepository.saveMessageTranslation(any(), any(), any()) }
            coVerify(exactly = 0) { sessionRepository.upsertMessage(any(), any(), any(), any(), any(), any()) }
        } finally {
            releaseOld.complete(Unit)
            releaseNew.complete(Unit)
        }
    }

    private suspend fun awaitTranslation(condition: () -> Boolean) = withTimeout(5_000) {
        while (true) {
            testDispatcher.scheduler.runCurrent()
            if (condition()) return@withTimeout
            delay(1)
        }
    }

    private fun stubTranslation(vararg responses: Flow<ChatStreamEvent>) {
        coEvery {
            chatService.streamChat(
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
                resumeFromText = any(),
                topP = any(),
                utilityPurpose = io.zer0.ai.core.UtilityPurpose.TRANSLATE,
            )
        } returnsMany responses.toList()
    }
}
