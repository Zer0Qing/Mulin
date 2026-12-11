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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.AgentBotRepository
import io.zer0.muse.data.agentbot.AgentBotResultPublisher
import io.zer0.muse.data.agentbot.AgentBotPrompt
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.AgentConversationFacade
import io.zer0.muse.data.agentbot.AgentStreamCoordinator
import io.zer0.muse.data.agentbot.AgentStreamCoordinatorDependencies
import io.zer0.muse.data.agentbot.AgentSuggestion
import io.zer0.muse.data.agentbot.AgentSuggestionKind
import io.zer0.muse.data.agentbot.ApprovalService
import io.zer0.muse.data.agentbot.BotInboxProcessor
import io.zer0.muse.data.agentbot.BotEventEntity
import io.zer0.muse.data.agentbot.BotEventKind
import io.zer0.muse.data.agentbot.BotResourceGovernor
import io.zer0.muse.data.agentbot.BotResultApplier
import io.zer0.muse.data.agentbot.BotReviewWorker
import io.zer0.muse.data.agentbot.BotTaskEntity
import io.zer0.muse.data.agentbot.BotTaskScheduler
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.ConversationToolAllowanceStore
import io.zer0.muse.data.agentbot.ForegroundCoordinator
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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File

@RunWith(AndroidJUnit4::class)
class BotConversationDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun suggestionsExposeExpandedAndCollapsedState() {
        val suggestion = AgentSuggestion(
            id = "morning",
            kind = AgentSuggestionKind.MORNING_BRIEF,
            titleRes = R.string.agent_welcome_prompt_morning_brief,
            promptRes = R.string.agent_welcome_prompt_morning_brief,
        )
        compose.setContent {
            MuseTheme { AgentSuggestionStrip(listOf(suggestion), onSendSuggestion = {}, onDismissSuggestion = {}) }
        }
        val strip = compose.onNodeWithText(label(R.string.agent_suggestion_strip_title))
        strip.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        strip.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, label(R.string.bot_details_collapsed)))
        strip.performClick()
        strip.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, label(R.string.bot_details_expanded)))
        compose.onNodeWithText(label(suggestion.titleRes)).assertIsDisplayed()
        strip.performClick()
        strip.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, label(R.string.bot_details_collapsed)))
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
                BotConversationTaskAction(row, { opened += it }, onContinue = {}, onRetry = {}, onCancel = {})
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
            sessions.appendMessage(session, UIMessage(
                role = MessageRole.ASSISTANT, content = "上次的资料已整理。", reasoning = "private legacy fixture",
                citationUrls = listOf("https://example.org/field-notes"),
            ))
            database.botTaskDao().upsert(BotTaskEntity(
                taskId = "legacy-task", botId = "default", originSessionId = session,
                requestMessageId = message.id.toString(), goal = "整理资料", status = BotTaskStatus.SUCCEEDED,
            ))
            database.taskRunDao().upsert(TaskRunEntity(runId = "legacy-run", taskId = "legacy-task"))
            database.taskStepDao().upsert(TaskStepEntity(
                stepId = "legacy-step", runId = "legacy-run", toolName = "workspace_read",
                status = StepExecutionStatus.SUCCEEDED, summary = "private old step payload",
            ))
            val stagedId = staging.stage(StagedArtifactStore.Candidate(
                targetRef = "notes.txt", content = "已整理的资料", baseHash = "", taskRevision = 1,
                sourceRunId = "legacy-run",
            ))
            database.botEventDao().upsert(BotEventEntity(
                eventId = "legacy-file", botId = "default", originSessionId = session, taskId = "legacy-task",
                runId = "legacy-run", kind = BotEventKind.TASK_RESULT_READY, payloadRef = "[staged=$stagedId]",
                dedupeKey = "legacy-file", consumedAt = 1L,
            ))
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
        val coordinator = AgentStreamCoordinator(
            streamingClient = { messages, _, _, model, _ ->
                flow {
                    when (messages.last { it.role == MessageRole.USER }.content) {
                        "初次发送" -> {
                            firstModel.complete(model?.id)
                            emit(ChatStreamEvent.ContentDelta("首条消息已收到。"))
                            emit(ChatStreamEvent.Done("stop"))
                        }
                        "检查失败" -> emit(ChatStreamEvent.Error("429 rate_limit"))
                        "停止这次回复" -> awaitCancellation()
                        else -> if (messages.last().role != MessageRole.TOOL) {
                            emit(ChatStreamEvent.ReasoningDelta("private current fixture"))
                            allowToolCalls.await()
                            emit(ChatStreamEvent.ToolCallDelta(
                                index = 0, id = "status-check", name = AgentStreamCoordinator.TOOL_MISSION_STATUS,
                                argumentsDelta = """{"task_id":"legacy-task"}""",
                            ))
                            emit(ChatStreamEvent.ToolCallDelta(
                                index = 1, id = "count-check", name = "calculator",
                                argumentsDelta = """{"expression":"261 + 487"}""",
                            ))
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
            waitFor(label(R.string.bot_model_setup_needed))
            compose.onNodeWithText(label(R.string.agent_route_credentials_missing)).assertIsDisplayed()
            compose.runOnIdle { viewModel.onComposerTextChange("初次发送") }
            compose.onNodeWithText(label(R.string.agent_screen_provider_settings)).performClick()
            compose.runOnIdle { assertEquals(1, settingsOpened.size) }
            runBlocking { settings.upsertProvider(customProvider.copy(allowMissingApiKey = true)) }
            waitFor(context.getString(R.string.assistant_intro, "Muse"))
            compose.onNodeWithText(label(R.string.preset_siliconflow_free)).assertDoesNotExist()
            assertEquals("初次发送", viewModel.composer.value.text)
            compose.onNodeWithContentDescription(label(R.string.action_send)).performClick()
            waitFor("首条消息已收到。")
            assertEquals("fixture-chat-model", runBlocking { firstModel.await() })
            compose.waitUntil(10_000) { !viewModel.streaming.value.active }
            compose.runOnIdle { viewModel.bind("default", sessionId) }
            waitFor("上次的资料已整理。")
            waitFor("example.org")
            waitFor("notes.txt")
            compose.onNodeWithText("private legacy fixture", useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithText("workspace_read", substring = true, useUnmergedTree = true).assertDoesNotExist()
            compose.runOnIdle { viewModel.sendQuickPrompt("复核这些资料") }
            waitFor(label(R.string.bot_working))
            allowToolCalls.complete(Unit)
            compose.waitUntil(10_000) { completedToolMessages.isCompleted }
            val toolMessages = runBlocking { completedToolMessages.await() }
            assertEquals(listOf("status-check", "count-check"), toolMessages.map { it.toolCallId })
            assertTrue(toolMessages[0].content.contains("legacy-task"))
            assertEquals("261 + 487 = 748.0", toolMessages[1].content)
            assertEquals(
                listOf(
                    BotExecutionStep(AgentStreamCoordinator.TOOL_MISSION_STATUS, StepExecutionStatus.SUCCEEDED),
                    BotExecutionStep("calculator", StepExecutionStatus.SUCCEEDED),
                ),
                viewModel.foregroundPresentation.value.values.single().steps,
            )
            listOf(AgentStreamCoordinator.TOOL_MISSION_STATUS, "calculator", label(R.string.bot_execution_details)).forEach { text ->
                compose.onNodeWithText(text, substring = true, useUnmergedTree = true).assertDoesNotExist()
            }
            allowFinalText.complete(Unit)
            waitFor("复核完成，资料已经归档。")
            compose.onNodeWithText(label(R.string.bot_working)).assertDoesNotExist()
            allowCompletion.complete(Unit)
            compose.waitUntil(10_000) { !viewModel.streaming.value.active }
            compose.waitUntil(10_000) {
                compose.onAllNodesWithContentDescription(label(R.string.agent_bot_stop_reply)).fetchSemanticsNodes().isEmpty()
            }
            waitFor("复核完成，资料已经归档。")
            val request = viewModel.transcript.value.single { it.text == "复核这些资料" }
            runBlocking {
                val archive = fixtureDirectory.resolve("archive.txt").apply { writeText("Verified archive fixture") }
                val manifest = fixtureDirectory.resolve("manifest.md").apply { writeText("# Verified manifest fixture") }
                database.botTaskDao().upsert(BotTaskEntity(
                    taskId = "archive-task", botId = "default", originSessionId = sessionId,
                    requestMessageId = request.messageId, goal = "归档", status = BotTaskStatus.SUCCEEDED,
                ))
                database.botEventDao().upsert(BotEventEntity(
                    eventId = "archive-delivery", botId = "default", originSessionId = sessionId, taskId = "archive-task",
                    kind = BotEventKind.TASK_PUBLICATION_READY, dedupeKey = "archive-delivery", consumedAt = 1L,
                    payloadRef = ReviewDecision(
                        disposition = ReviewDisposition.ACCEPT, publicationAllowed = true, finalState = BotTaskStatus.SUCCEEDED,
                        userVisibleSummary = "资料已归档", candidateRefs = listOf(archive.path, manifest.path, archive.path),
                    ).encode(),
                ))
            }
            waitFor("archive.txt")
            waitFor("manifest.md")
            assertEquals(1, compose.onAllNodesWithText("archive.txt").fetchSemanticsNodes().size)
            assertEquals(1, compose.onAllNodesWithText("manifest.md").fetchSemanticsNodes().size)
            screenshot("bot-default.png")

            runBlocking { settings.saveShowBotExecutionDetails(true) }
            waitFor(label(R.string.bot_execution_details))
            compose.onAllNodesWithText(label(R.string.bot_execution_details)).let { nodes ->
                nodes[nodes.fetchSemanticsNodes().lastIndex].performClick()
            }
            listOf(AgentStreamCoordinator.TOOL_MISSION_STATUS, "calculator").forEach { name ->
                compose.onNodeWithText(context.getString(R.string.bot_execution_step, name, label(R.string.common_done)))
                    .assertIsDisplayed()
            }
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
                compose.onAllNodesWithText(label(R.string.bot_execution_details)).fetchSemanticsNodes().isEmpty()
            }
            compose.runOnIdle { viewModel.sendQuickPrompt("停止这次回复") }
            waitFor(label(R.string.bot_working))
            compose.onNodeWithContentDescription(label(R.string.agent_bot_stop_reply)).performClick()
            waitFor(label(R.string.bot_reply_stopped))
            compose.onNodeWithText(label(R.string.bot_working)).assertDoesNotExist()

            compose.runOnIdle { viewModel.sendQuickPrompt("检查失败") }
            waitFor(label(R.string.err_chat_rate_limited))
            compose.onAllNodesWithText(label(R.string.common_retry)).let { nodes ->
                nodes[nodes.fetchSemanticsNodes().lastIndex].assertIsDisplayed()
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
