package io.zer0.muse.ui.agentbot

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.AgentBotPrompt
import io.zer0.muse.data.agentbot.AgentBotRepository
import io.zer0.muse.data.agentbot.AgentBotResultPublisher
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.AgentConversationFacade
import io.zer0.muse.data.agentbot.AgentStreamCoordinator
import io.zer0.muse.data.agentbot.AgentStreamCoordinatorDependencies
import io.zer0.muse.data.agentbot.ApprovalService
import io.zer0.muse.data.agentbot.BotEventEntity
import io.zer0.muse.data.agentbot.BotEventKind
import io.zer0.muse.data.agentbot.BotInboxProcessor
import io.zer0.muse.data.agentbot.BotResourceGovernor
import io.zer0.muse.data.agentbot.BotResultApplier
import io.zer0.muse.data.agentbot.BotReviewWorker
import io.zer0.muse.data.agentbot.BotTaskEntity
import io.zer0.muse.data.agentbot.BotTaskScheduler
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.ConversationToolAllowanceStore
import io.zer0.muse.data.agentbot.ForegroundCoordinator
import io.zer0.muse.data.agentbot.ForegroundToolReceipt
import io.zer0.muse.data.agentbot.PublicationService
import io.zer0.muse.data.agentbot.ReviewDecision
import io.zer0.muse.data.agentbot.ReviewDisposition
import io.zer0.muse.data.agentbot.StagedArtifactStore
import io.zer0.muse.data.agentbot.StepExecutionStatus
import io.zer0.muse.data.agentbot.TaskRunEntity
import io.zer0.muse.data.agentbot.TaskStepEntity
import io.zer0.muse.data.agentbot.TranscriptRestorer
import io.zer0.muse.data.audit.AuditLogger
import io.zer0.muse.data.session.MessageFtsDdl
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.tools.CoreToolsRegistrar
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.ui.chat.captureFeedback77
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class BotConversationDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun predictionStaysOutOfTheRealDraftUntilAccepted() {
        val candidate = "Also compare offline access"
        var prediction by mutableStateOf<String?>(candidate)
        var draft by mutableStateOf(AgentBotUiState.Composer(botId = "default"))
        var streaming by mutableStateOf(false)
        val sent = mutableListOf<AgentBotUiState.Composer>()
        compose.setContent {
            MuseTheme {
                AgentFloatingComposer(
                    composer = draft,
                    busy = AgentBotUiState.Busy(),
                    isStreaming = streaming,
                    errorText = null,
                    onTextChange = { draft = draft.copy(text = it) },
                    onSend = { sent.add(draft) },
                    onPickImages = {},
                    onCapturePhoto = {},
                    onRemoveImage = {},
                    onOpenWorkbench = {},
                    onStartTeach = {},
                    onOpenModel = null,
                    onOpenProviderSettings = null,
                    onOpenRuntimeInstall = null,
                    showMic = false,
                    enterToSend = true,
                    prediction = prediction,
                    onAcceptPrediction = {
                        draft = draft.copy(text = candidate)
                        prediction = null
                        true
                    },
                )
            }
        }
        val input = compose.onNode(hasSetTextAction())
        val send = compose.onNodeWithContentDescription(label(R.string.action_send))
        val accept = compose.onNodeWithText(label(R.string.bot98_composebox_accept))
        compose.onNodeWithText(candidate, useUnmergedTree = true).assertIsDisplayed()
        input.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        send.assertIsNotEnabled()
        accept.assertDoesNotExist()
        input.performClick()
        accept.assertIsDisplayed()
        input.performImeAction()
        input.performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle {
            assertTrue(draft.text.isEmpty())
            assertTrue(sent.isEmpty())
        }
        accept.performClick()
        input.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(candidate)))
        assertTrue(sent.isEmpty())

        compose.runOnIdle { streaming = true }
        input.performTextReplacement("First line\nSecond line")
        send.assertIsEnabled().performClick()
        input.performTextReplacement("  ")
        send.assertIsNotEnabled()
        accept.assertDoesNotExist()
        compose.onNodeWithContentDescription(label(R.string.agent_bot_stop_reply)).assertDoesNotExist()

        val image = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
        compose.runOnIdle {
            assertEquals(listOf("First line\nSecond line"), sent.map { it.text })
            streaming = false
            draft = draft.copy(text = "", pendingImages = listOf(image))
            prediction = candidate
        }
        compose.onNodeWithText(candidate, useUnmergedTree = true).assertDoesNotExist()
        accept.assertDoesNotExist()
        send.assertIsEnabled().performClick()
        input.performClick()
        input.performImeAction()
        input.performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle {
            assertEquals(4, sent.size)
            assertTrue(sent.drop(1).all { it.text.isEmpty() && it.pendingImages == listOf(image) })
            draft = draft.copy(pendingImages = emptyList())
            prediction = null
        }
        send.assertIsNotEnabled()
        input.performImeAction()
        input.performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle { assertEquals(4, sent.size) }
    }

    @Test
    fun welcomeOnlyShowsTheCurrentAssistantName() {
        var assistantName by mutableStateOf("小聆")
        compose.setContent {
            MuseTheme { AgentWelcomeCanvas(assistantName) }
        }
        compose.onNodeWithText(context.getString(R.string.assistant_intro, "小聆")).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.agent_screen_provider_settings)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.preset_siliconflow_free)).assertDoesNotExist()
        compose.runOnIdle { assistantName = "小墨" }
        compose.onNodeWithText(context.getString(R.string.assistant_intro, "小聆")).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.assistant_intro, "小墨")).assertIsDisplayed()
    }

    @Test
    fun actionRequiredAndUncertainTasksKeepTheirRoutes() {
        val task = AgentBotUiState.TaskRow(
            taskId = "ongoing",
            goal = "Check the archive",
            status = BotTaskStatus.NEEDS_USER,
            needsUser = AgentBotPrompt.NEEDS_DECISION,
        )
        var row by mutableStateOf(task)
        val opened = mutableListOf<String>()
        compose.setContent {
            MuseTheme {
                BotConversationTaskAction(row, { opened += it }, onContinue = {}, onRetry = {})
            }
        }
        compose.onNodeWithText(label(R.string.agent_task_decision_action)).performClick()
        compose.runOnIdle { assertEquals(listOf(task.taskId), opened) }
        compose.runOnIdle {
            row = task.copy(
                status = BotTaskStatus.UNKNOWN,
                needsUser = AgentBotPrompt.VERIFY_RESULT,
                actions = setOf(AgentBotUiState.TaskAction.VERIFY),
            )
        }
        compose.onNodeWithText(label(R.string.agent_screen_verify_result)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.agent_screen_retry_task)).assertDoesNotExist()
        compose.runOnIdle {
            row = task.copy(status = BotTaskStatus.FAILED, needsUser = null, actions = setOf(AgentBotUiState.TaskAction.RETRY))
        }
        compose.onNodeWithText(label(R.string.agent_screen_retry_task)).assertIsDisplayed()
    }

    @Test
    fun realBotScreenKeepsOneConversationAcrossBothModes() {
        val fixtureDirectory = context.cacheDir.resolve("bot-conversation-fixture-${System.nanoTime()}").apply { mkdirs() }
        val isolatedContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = fixtureDirectory
        }
        val database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .addCallback(object : androidx.room.RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(MessageFtsDdl.createSql(useFts5 = false))
                }
            })
            .build()
        val settings = SettingsRepository(isolatedContext, AuditLogger(database.auditLogDao()))
        val schedulerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val repository = AgentBotRepository(
            taskDao = database.botTaskDao(),
            runDao = database.taskRunDao(),
            stepDao = database.taskStepDao(),
            eventDao = database.botEventDao(),
            approvalDao = database.approvalRequestDao(),
            publicationDao = database.publicationOutboxDao(),
            bindingDao = database.botBindingDao(),
            database = database,
        )
        val sessions = SessionRepository(
            sessionDao = database.sessionDao(),
            messageDao = database.messageDao(),
            database = database,
            context = context,
            messageImageStore = MessageImageStore(fixtureDirectory.resolve("images")),
        )
        val staging = StagedArtifactStore(fixtureDirectory.resolve("artifacts"))
        val settingsOpened = mutableListOf<Unit>()
        val customProvider = ProviderConfig(
            id = "fixture-chat-provider",
            displayName = "Fixture",
            models = listOf(Model(id = "fixture-chat-model", name = "Fixture chat", providerId = "fixture-chat-provider")),
        )
        val firstSessionId = runBlocking {
            settings.awaitStartupWork()
            settings.upsertProvider(customProvider)
            settings.setActiveProvider(customProvider.id)
            sessions.createAgentSession()
        }
        val sessionId = runBlocking {
            assertFalse(settings.showBotExecutionDetailsFlow.first())
            settings.updateChatPreferences { it.copy(agentShowThinking = true, agentShowPlanCards = true) }
            val session = sessions.createAgentSession()
            val message = UIMessage(role = MessageRole.USER, content = "上次的资料整理好了吗？")
            sessions.appendMessage(session, message)
            sessions.appendMessage(
                session,
                UIMessage(
                    role = MessageRole.ASSISTANT,
                    content = "上次的资料已整理。",
                    reasoning = "private legacy fixture",
                    citationUrls = listOf("https://example.org/field-notes"),
                ),
            )
            database.botTaskDao().upsert(
                BotTaskEntity(
                    taskId = "legacy-task",
                    botId = "default",
                    originSessionId = session,
                    requestMessageId = message.id.toString(),
                    goal = "整理资料",
                    status = BotTaskStatus.SUCCEEDED,
                ),
            )
            database.taskRunDao().upsert(TaskRunEntity(runId = "legacy-run", taskId = "legacy-task"))
            database.taskStepDao().upsert(
                TaskStepEntity(
                    stepId = "legacy-step",
                    runId = "legacy-run",
                    toolName = "workspace_read",
                    status = StepExecutionStatus.SUCCEEDED,
                    summary = "private old step payload",
                ),
            )
            val stagedId = staging.stage(
                StagedArtifactStore.Candidate(
                    targetRef = "notes.txt",
                    content = "已整理的资料",
                    baseHash = "",
                    taskRevision = 1,
                    sourceRunId = "legacy-run",
                ),
            )
            database.botEventDao().upsert(
                BotEventEntity(
                    eventId = "legacy-file", botId = "default", originSessionId = session, taskId = "legacy-task",
                    runId = "legacy-run", kind = BotEventKind.TASK_RESULT_READY, payloadRef = "[staged=$stagedId]",
                    dedupeKey = "legacy-file", consumedAt = 1L,
                ),
            )
            session
        }
        val allowToolCalls = CompletableDeferred<Unit>()
        val allowFinalText = CompletableDeferred<Unit>()
        val allowCompletion = CompletableDeferred<Unit>()
        val completedToolMessages = CompletableDeferred<List<UIMessage>>()
        val firstModel = CompletableDeferred<String?>()
        val publication = PublicationService(database, repository, sessions)
        val governor = BotResourceGovernor()
        val toolRegistry = ToolRegistry(isolatedContext)
        CoreToolsRegistrar(isolatedContext, toolRegistry)
        val savedRequests = CopyOnWriteArrayList<String>()
        val firstSaved = "明早出发。"
        val editedSaved = "明早八点出发。"
        val secondSaved = "记得带水。"
        val combinedSaved = "$editedSaved\n\n$secondSaved"
        val replyRecoveryAttempts = java.util.concurrent.atomic.AtomicInteger()
        val failedInitialRequests = java.util.concurrent.atomic.AtomicInteger()
        val regularStream = AgentStreamCoordinator.StreamingClient { messages, _, _, model, _ ->
            flow {
                when (messages.last { it.role == MessageRole.USER }.content) {
                    "初次发送" -> {
                        firstModel.complete(model?.id)
                        emit(ChatStreamEvent.ContentDelta("首条消息已收到。"))
                        emit(ChatStreamEvent.Done("stop"))
                    }
                    "检查失败" -> {
                        failedInitialRequests.incrementAndGet()
                        emit(ChatStreamEvent.Error("429 rate_limit"))
                    }
                    "停止这次回复" -> awaitCancellation()
                    combinedSaved -> {
                        savedRequests += combinedSaved
                        emit(ChatStreamEvent.ContentDelta("Saved notes received."))
                        emit(ChatStreamEvent.Done("stop"))
                    }
                    else -> if (messages.last().role != MessageRole.TOOL) {
                        emit(ChatStreamEvent.ReasoningDelta("private current fixture"))
                        emit(ChatStreamEvent.ReasoningDelta("Reviewing sources", isPublicSummary = true))
                        allowToolCalls.await()
                        emit(
                            ChatStreamEvent.ToolCallDelta(
                                index = 0,
                                id = "status-check",
                                name = AgentStreamCoordinator.TOOL_MISSION_STATUS,
                                argumentsDelta = """{"task_id":"legacy-task"}""",
                            ),
                        )
                        emit(
                            ChatStreamEvent.ToolCallDelta(
                                index = 1,
                                id = "count-check",
                                name = "calculator",
                                argumentsDelta = """{"expression":"261 + 487"}""",
                            ),
                        )
                        emit(ChatStreamEvent.Done("tool_calls"))
                    } else {
                        completedToolMessages.complete(messages.takeLastWhile { it.role == MessageRole.TOOL })
                        allowFinalText.await()
                        emit(ChatStreamEvent.ContentDelta("复核完成，资料已经归档。"))
                        allowCompletion.await()
                        emit(ChatStreamEvent.Done("stop"))
                    }
                }
            }
        }
        val coordinator = AgentStreamCoordinator(
            streamingClient = object : AgentStreamCoordinator.StreamingClient by regularStream {
                override suspend fun streamAnswerOnce(
                    messages: List<UIMessage>,
                    providerConfig: ProviderConfig,
                    model: Model,
                    sessionId: String,
                    reasoningLevel: ReasoningLevel,
                ): kotlinx.coroutines.flow.Flow<ChatStreamEvent> {
                    replyRecoveryAttempts.incrementAndGet()
                    assertEquals(customProvider.id, providerConfig.id)
                    assertEquals("fixture-chat-model", model.id)
                    assertTrue(messages.none { it.reasoning != null || it.toolCalls != null || it.role == MessageRole.TOOL })
                    return flowOf(ChatStreamEvent.ContentDelta("已收到这条检查请求。"), ChatStreamEvent.Done("stop"))
                }
            },
            publication = publication,
            governor = governor,
            dependencies = AgentStreamCoordinatorDependencies(
                agentBotRepository = repository,
                checkpointRepository = sessions,
                toolRegistry = toolRegistry,
                toolConfigStore = GlobalContext.get().get(),
                settings = settings,
            ),
        )
        val viewModel = AgentBotViewModel(
            repository = repository,
            facade = AgentConversationFacade(repository),
            inbox = BotInboxProcessor(repository),
            scheduler = BotTaskScheduler(repository, GlobalContext.get().get(), schedulerScope),
            publication = publication,
            approvals = ApprovalService(repository),
            allowances = ConversationToolAllowanceStore(isolatedContext),
            coordinator = ForegroundCoordinator(
                modelCaller = ForegroundCoordinator.ModelCaller { error("Expected the streaming coordinator") },
                publication = publication,
                governor = governor,
            ),
            sessions = sessions,
            resultApplier = BotResultApplier(repository, staging, BotReviewWorker()),
            restorer = TranscriptRestorer(sessions),
            results = AgentBotResultPublisher(context, publication),
            streamCoordinator = coordinator,
            configStore = settings,
            settingsRepository = settings,
        )
        var profileOpen by mutableStateOf(false)
        try {
            compose.setContent {
                MuseTheme {
                    LaunchedEffect(Unit) { viewModel.bind("default", firstSessionId) }
                    AgentBotScreen(
                        onOpenSearch = {},
                        viewModel = viewModel,
                        assistantName = "Muse",
                        modifier = Modifier.statusBarsPadding(),
                        onOpenProviderSettings = { settingsOpened += Unit },
                        leadingIcon = MuseIcons.sliders,
                        leadingLabel = label(R.string.home_settings_cd),
                        onLeadingClick = {},
                        profileOpen = profileOpen,
                        onProfileOpenChange = { profileOpen = it },
                    )
                }
            }
            val welcome = context.getString(R.string.assistant_intro, "Muse")
            waitFor(welcome)
            compose.onNodeWithTag(AGENT_HEADER_AVATAR_TAG, useUnmergedTree = true).performTouchInput { click() }
            waitFor(label(R.string.agent_profile_model_setup))
            compose.onNodeWithText(label(R.string.agent_route_credentials_missing)).assertIsDisplayed()
            compose.onNodeWithContentDescription(label(R.string.action_back)).performClick()
            waitFor(welcome)
            compose.runOnIdle { viewModel.onComposerTextChange("初次发送") }
            compose.onNodeWithContentDescription(label(R.string.agent_hub_plus_cd)).performClick()
            compose.onNodeWithText(label(R.string.agent_screen_provider_settings)).performScrollTo().performClick()
            compose.runOnIdle { assertEquals(1, settingsOpened.size) }
            runBlocking { settings.upsertProvider(customProvider.copy(allowMissingApiKey = true)) }
            compose.onNodeWithTag(AGENT_HEADER_AVATAR_TAG, useUnmergedTree = true).performTouchInput { click() }
            waitFor(label(R.string.agent_profile_model_ready))
            compose.onNodeWithContentDescription(label(R.string.action_back)).performClick()
            waitFor(welcome)
            compose.onNodeWithText(label(R.string.preset_siliconflow_free)).assertDoesNotExist()
            assertEquals("初次发送", viewModel.composer.value.text)
            compose.onNodeWithContentDescription(label(R.string.action_send)).performClick()
            waitFor("首条消息已收到。")
            assertEquals("fixture-chat-model", runBlocking { firstModel.await() })
            compose.waitUntil(10_000) { !viewModel.streaming.value.active }
            fun storeNote(text: String) {
                compose.runOnIdle { viewModel.onComposerTextChange(text) }
                compose.onNodeWithContentDescription(label(R.string.chat_draft_actions)).performClick()
                compose.onNodeWithText(label(R.string.chat_draft_store)).performClick()
                waitFor(text)
                compose.waitUntil(10_000) { viewModel.composer.value.text.isEmpty() }
            }
            storeNote(firstSaved)
            storeNote(secondSaved)
            val discarded = "下午再出门。"
            storeNote(discarded)
            val actions = label(R.string.chat_draft_item_actions)
            compose.onAllNodesWithContentDescription(actions)[0].performClick()
            compose.onNodeWithText(label(R.string.common_edit)).performClick()
            compose.onNode(hasSetTextAction() and hasText(firstSaved)).performTextReplacement(editedSaved)
            compose.onNodeWithText(label(R.string.common_save)).performClick()
            waitFor(editedSaved)
            compose.onAllNodesWithContentDescription(actions)[2].performClick()
            compose.onNodeWithText(label(R.string.common_delete)).performClick()
            compose.onNodeWithText(label(R.string.chat_draft_delete_title)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.common_delete)).performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText(discarded).fetchSemanticsNodes().isEmpty() }
            val retained = "还有一件事，等会儿再说。"
            compose.runOnIdle { viewModel.onComposerTextChange(retained) }
            assertEquals(emptyList<String>(), savedRequests.toList())
            captureFeedback77("agent-unsent") { compose.onRoot().captureToImage().asAndroidBitmap() }
            compose.onNodeWithText(label(R.string.chat_draft_send_together)).performClick()
            waitFor("Saved notes received.")
            compose.waitUntil(10_000) { !viewModel.streaming.value.active }
            assertEquals(listOf(combinedSaved), savedRequests.toList())
            assertEquals(retained, viewModel.composer.value.text)
            waitFor(editedSaved)
            waitFor(secondSaved)
            assertEquals(
                listOf(combinedSaved),
                runBlocking {
                    sessions.getRecentMessages(firstSessionId, 20).filter { it.role == MessageRole.USER && it.content == combinedSaved }
                        .map { it.content }
                },
            )
            compose.runOnIdle { viewModel.bind("default", sessionId) }
            waitFor("上次的资料已整理。")
            waitFor("example.org")
            waitFor("notes.txt")
            compose.onNodeWithText("private legacy fixture", useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithText("workspace_read", substring = true, useUnmergedTree = true).assertDoesNotExist()
            compose.runOnIdle {
                viewModel.onComposerTextChange("复核这些资料")
                viewModel.send()
            }
            waitForThinking()
            compose.onNodeWithTag(AGENT_HEADER_AVATAR_TAG, useUnmergedTree = true).performTouchInput { click() }
            waitFor(label(R.string.agent_profile_model_ready))
            compose.onNodeWithContentDescription(label(R.string.action_back)).performTouchInput { click() }
            waitForThinking()
            compose.onNode(topStatus(R.string.chat_status_thinking)).performTouchInput { click() }
            waitFor(label(R.string.ui106_botstatus_current))
            compose.onNodeWithTag("ui106-botstatus-close").performTouchInput { click() }
            allowToolCalls.complete(Unit)
            compose.waitUntil(10_000) { completedToolMessages.isCompleted }
            val toolMessages = runBlocking { completedToolMessages.await() }
            assertEquals(listOf("status-check", "count-check"), toolMessages.map { it.toolCallId })
            assertTrue(toolMessages[0].content.contains("legacy-task"))
            assertEquals("261 + 487 = 748.0", toolMessages[1].content)
            val step = viewModel.foregroundPresentation.value.values.single().steps.single()
            assertTrue(step.callId.endsWith(":count-check"))
            assertEquals("calculator", step.name)
            assertEquals(ForegroundToolReceipt.RETURNED, step.status)
            assertTrue(step.durationMs != null)
            listOf(AgentStreamCoordinator.TOOL_MISSION_STATUS, "calculator", label(R.string.ux91_botfront_operations)).forEach { text ->
                compose.onNodeWithText(text, substring = true, useUnmergedTree = true).assertDoesNotExist()
            }
            allowFinalText.complete(Unit)
            waitFor("复核完成，资料已经归档。")
            assertNoTopThinkingStatus()
            compose.onNode(thinkingDisclosure(R.string.ux91_traceui_thinking)).assertExists()
            compose.onNode(topStatus(R.string.agent_status_replying)).assertIsDisplayed()
            allowCompletion.complete(Unit)
            compose.waitUntil(10_000) { !viewModel.streaming.value.active }
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText(label(R.string.bot98_think_stop_reply)).fetchSemanticsNodes().isEmpty()
            }
            waitFor("复核完成，资料已经归档。")
            val request = viewModel.transcript.value.single { it.text == "复核这些资料" }
            runBlocking {
                val archive = fixtureDirectory.resolve("archive.txt").apply { writeText("Verified archive fixture") }
                val manifest = fixtureDirectory.resolve("manifest.md").apply { writeText("# Verified manifest fixture") }
                database.botTaskDao().upsert(
                    BotTaskEntity(
                        taskId = "archive-task",
                        botId = "default",
                        originSessionId = sessionId,
                        requestMessageId = request.messageId,
                        goal = "归档",
                        status = BotTaskStatus.SUCCEEDED,
                    ),
                )
                database.botEventDao().upsert(
                    BotEventEntity(
                        eventId = "archive-delivery",
                        botId = "default",
                        originSessionId = sessionId,
                        taskId = "archive-task",
                        kind = BotEventKind.TASK_PUBLICATION_READY,
                        dedupeKey = "archive-delivery",
                        consumedAt = 1L,
                        payloadRef = ReviewDecision(
                            disposition = ReviewDisposition.ACCEPT,
                            publicationAllowed = true,
                            finalState = BotTaskStatus.SUCCEEDED,
                            userVisibleSummary = "资料已归档",
                            candidateRefs = listOf(archive.path, manifest.path, archive.path),
                        ).encode(),
                    ),
                )
            }
            waitFor("archive.txt")
            waitFor("manifest.md")
            assertEquals(1, compose.onAllNodesWithText("archive.txt").fetchSemanticsNodes().size)
            assertEquals(1, compose.onAllNodesWithText("manifest.md").fetchSemanticsNodes().size)
            screenshot("bot-default.png")

            runBlocking { settings.saveShowBotExecutionDetails(true) }
            val operations = label(R.string.ux91_botfront_operations)
            waitFor(operations)
            compose.onNodeWithText(operations).performClick()
            val calculation = label(R.string.ux91_botfront_calculate)
            val returned = label(R.string.ux91_botfront_returned)
            compose.onNodeWithText("$calculation · $returned", substring = true, useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithText(AgentStreamCoordinator.TOOL_MISSION_STATUS, substring = true, useUnmergedTree = true)
                .assertDoesNotExist()
            compose.onNodeWithText("261 + 487", substring = true, useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithText("private current fixture", useUnmergedTree = true).assertDoesNotExist()
            screenshot("bot-developer.png")

            val settingsReopened = SettingsRepository(isolatedContext, AuditLogger(database.auditLogDao()))
            try {
                runBlocking { assertTrue(settingsReopened.showBotExecutionDetailsFlow.first()) }
            } finally {
                settingsReopened.shutdown()
            }
            runBlocking { settings.saveShowBotExecutionDetails(false) }
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText(operations).fetchSemanticsNodes().isEmpty()
            }
            compose.runOnIdle {
                viewModel.onComposerTextChange("停止这次回复")
                viewModel.send()
            }
            compose.waitUntil(15_000) { viewModel.streaming.value.active }
            val waiting = label(R.string.reply_waiting_response)
            compose.onNodeWithText(waiting, useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithContentDescription(label(R.string.action_more)).performClick()
            compose.onNodeWithText(label(R.string.bot98_think_stop_reply)).performClick()
            waitFor(label(R.string.bot_reply_stopped))
            compose.waitUntil(10_000) { !viewModel.streaming.value.active }
            assertNoTopThinkingStatus()
            compose.onNode(thinkingDisclosure(R.string.chat_thinking_active)).assertDoesNotExist()
            compose.onNodeWithText(waiting, useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.agent_status_replying)).assertDoesNotExist()
            compose.onNodeWithTag(AGENT_STATUS_CURRENT_TAG).assertDoesNotExist()

            compose.runOnIdle {
                viewModel.onComposerTextChange("检查失败")
                viewModel.send()
            }
            waitFor(label(R.string.err_chat_rate_limited))
            assertEquals(0, replyRecoveryAttempts.get())
            val retry = label(R.string.agent_reply_retry)
            waitFor(retry)
            compose.onNodeWithText(retry).performClick()
            waitFor("已收到这条检查请求。")
            compose.onNodeWithText(retry).assertDoesNotExist()
            assertEquals(1, failedInitialRequests.get())
            assertEquals(1, replyRecoveryAttempts.get())
            runBlocking {
                val transcript = sessions.getRecentMessages(sessionId, 30)
                val source = transcript.single { it.role == MessageRole.USER && it.content == "检查失败" }
                val reply = transcript.single { it.role == MessageRole.ASSISTANT && it.content == "已收到这条检查请求。" }
                assertEquals(source.id.toString(), reply.parentMessageId)
            }

            assertWorkbenchMode(developer = false)
            runBlocking { settings.saveShowBotExecutionDetails(true) }
            assertWorkbenchMode(developer = true)
        } finally {
            compose.runOnIdle { viewModel.viewModelScope.cancel() }
            schedulerScope.cancel()
            settings.shutdown()
            database.close()
        }
    }

    private fun label(id: Int) = context.getString(id)

    private fun assertWorkbenchMode(developer: Boolean) {
        compose.onNodeWithContentDescription(label(R.string.agent_hub_plus_cd)).performClick()
        compose.onNodeWithText(label(R.string.agent_hub_quick_workbench)).performClick()
        val routingTitle = label(R.string.agent_hub_model_routing_title)
        if (developer) waitFor(routingTitle) else compose.onNodeWithText(routingTitle).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.agent_bot_candidates_title)).assertExists()
        compose.onNodeWithText(label(R.string.agent_hub_tab_squad)).performClick()
        val computeNodes = compose.onNodeWithText(label(R.string.compute_node_section_title))
        val a2a = compose.onNodeWithText(label(R.string.a2a_outbound_title))
        if (developer) {
            computeNodes.assertExists()
            a2a.assertExists()
        } else {
            computeNodes.assertDoesNotExist()
            a2a.assertDoesNotExist()
        }
        compose.onNodeWithContentDescription(label(R.string.common_close)).performClick()
    }

    private fun clickLabeled(id: Int): SemanticsMatcher {
        val actionLabel = label(id)
        return SemanticsMatcher("click action labeled $actionLabel") {
            it.config.getOrNull(SemanticsActions.OnClick)?.label == actionLabel
        }
    }

    private fun topStatus(title: Int): SemanticsMatcher = hasTestTag(AGENT_STATUS_CURRENT_TAG) and hasText(label(title))

    private fun assertNoTopThinkingStatus() {
        compose.onNode(topStatus(R.string.chat_status_thinking)).assertDoesNotExist()
    }

    private fun thinkingDisclosure(title: Int): SemanticsMatcher =
        hasText(label(title)) and (clickLabeled(R.string.ux91_traceui_expand) or clickLabeled(R.string.ux91_traceui_collapse))

    private fun waitForThinking() {
        val disclosure = thinkingDisclosure(R.string.chat_thinking_active)
        compose.waitUntil(15_000) { compose.onAllNodes(disclosure).fetchSemanticsNodes().size == 1 }
        compose.onNode(topStatus(R.string.chat_status_thinking)).assertIsDisplayed()
        compose.onNode(disclosure).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.bot98_think_stop_reply)).assertDoesNotExist()
    }

    private fun waitFor(text: String) {
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun screenshot(name: String) {
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        context.cacheDir.resolve(name).outputStream().use { stream ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
        }
    }
}
