package io.zer0.muse.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.material3.Surface
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.verify
import io.zer0.memory.fact.FactDao
import io.zer0.muse.R
import io.zer0.muse.computenode.ComputeNodeSnapshot
import io.zer0.muse.data.AppearanceSettingsStore
import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.data.HomeLaunchPreferences
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.HomeSummaryRecord
import io.zer0.muse.data.PageDisplaySettings
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.AgentBotScopeState
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.AgentConnectorHealthSnapshot
import io.zer0.muse.data.agentbot.AgentModelRouter
import io.zer0.muse.data.agentbot.AgentTeachRecorder
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantOpeningOwner
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.AssistantRepository.Companion.BUILT_IN_ASSISTANT_ID
import io.zer0.muse.data.assistant.openingOwner
import io.zer0.muse.data.assistant.UserPersonaSelection
import io.zer0.muse.data.assistant.UserPersonaStore
import io.zer0.muse.data.computenode.ComputeNodeStatus
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import io.zer0.muse.data.groupchat.GroupChatListEntry
import io.zer0.muse.data.groupchat.GroupChatListPreview
import io.zer0.muse.data.knowledge.KnowledgeDocDao
import io.zer0.muse.data.session.FolderEntity
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.TaskNotes
import io.zer0.muse.data.todo.SessionTodoRepository
import io.zer0.muse.notification.MuseNotificationManager
import io.zer0.muse.schedule.DailySummaryService
import io.zer0.muse.schedule.GreetingHintGenerator
import io.zer0.muse.ui.agentbot.AGENT_HEADER_AVATAR_TAG
import io.zer0.muse.ui.agentbot.AGENT_HEADER_NAME_TAG
import io.zer0.muse.ui.agentbot.AboutYouProfile
import io.zer0.muse.ui.agentbot.AgentApprovalFeedback
import io.zer0.muse.ui.agentbot.AgentBotViewModel
import io.zer0.muse.ui.agentbot.AgentForegroundAvailability
import io.zer0.muse.ui.agentbot.AgentForegroundStatus
import io.zer0.muse.ui.agentbot.AgentProfileDestination
import io.zer0.muse.ui.agentbot.AgentReconnectFeedback
import io.zer0.muse.ui.agentbot.AgentWatcherFeedback
import io.zer0.muse.ui.agentbot.BotLiveConversation
import io.zer0.muse.ui.agentbot.ComputeNodeSetupUiState
import io.zer0.muse.ui.agentbot.ComputeRemoteFilesUiState
import io.zer0.muse.ui.agentbot.ComputeRemoteTerminalUiState
import io.zer0.muse.ui.chat.ChatAgentState
import io.zer0.muse.ui.chat.ChatSessionState
import io.zer0.muse.ui.chat.ChatUiState
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.chat.ConversationListActions
import io.zer0.muse.ui.groupchat.GroupChatListState
import io.zer0.muse.ui.groupchat.GroupChatUiState
import io.zer0.muse.ui.groupchat.GroupChatViewModel
import io.zer0.muse.feature.FeatureFlags
import io.zer0.muse.miniphone.ui.shell.MiniPhoneShellViewModel
import io.zer0.muse.miniphone.ui.shell.ShellUiState
import io.zer0.muse.ui.navigation.HomeRoute
import io.zer0.muse.ui.navigation.MiniPhoneRoute
import io.zer0.muse.ui.navigation.chatNavGraph
import io.zer0.muse.ui.navigation.assistantNavGraph
import io.zer0.muse.ui.navigation.openDrawerDestination
import io.zer0.muse.ui.screen.CLASSIC_HOME_WORDMARK_TAG
import io.zer0.muse.ui.screen.HomeScreen
import io.zer0.muse.ui.screen.MUSE_CLASSIC_HOME_TABS_TAG
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.core.context.GlobalContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w390dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClassicHomeNavigationTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val summary = "已核对对话列表和最近任务。下次检查窄屏及大字号。"

    private data class Fixture(
        val app: org.koin.core.KoinApplication,
        val chatVm: ChatViewModel,
        val assistantRepository: AssistantRepository,
        val homeLaunch: MutableStateFlow<HomeLaunchPreferences>,
        val briefings: MutableStateFlow<List<DailyBriefingRecord>>,
        val homeSummaries: MutableStateFlow<List<HomeSummaryRecord>>,
    )

    private fun buildFixture(
        layout: HomeLayoutMode = HomeLayoutMode.CLASSIC,
        phaseFour: Boolean = false,
        extraSessionCount: Int = 0,
        builtInAssistantName: String = "小聆",
        homeVisibility: kotlinx.coroutines.flow.Flow<Map<io.zer0.muse.data.assistant.AssistantOpeningOwner, Boolean>> =
            flowOf(emptyMap()),
        assistantUnread: kotlinx.coroutines.flow.Flow<Set<String>> = flowOf(emptySet()),
    ): Fixture {
        val assistants = listOf(
            AssistantEntity(id = BUILT_IN_ASSISTANT_ID, name = builtInAssistantName),
            AssistantEntity(id = "assistant-architect", name = "代码架构师", avatarEmoji = "🧭"),
        )
        val composerFlow = MutableStateFlow(AgentBotUiState.Composer(botId = BUILT_IN_ASSISTANT_ID))
        val homeLaunch = MutableStateFlow(HomeLaunchPreferences(layout = layout, defaultPage = 0))
        val briefings = MutableStateFlow(listOf(DailyBriefingRecord(LocalDate.now().toString(), summary)))
        val homeSummaries = MutableStateFlow(
            listOf(
                HomeSummaryRecord("today-fixture", "default", "Assistant", System.currentTimeMillis(), "Inline daily summary"),
            ),
        )
        val display = mockk<PageDisplaySettings> {
            every { briefingUnreadMarkers } returns flowOf(PageDisplaySettings.DEFAULT_VISIBLE)
            every { drawerTitleModelName } returns flowOf(PageDisplaySettings.Option.DRAWER_TITLE_MODEL_NAME.defaultVisible)
        }
        val appearance = mockk<AppearanceSettingsStore>(relaxed = true) {
            every { homeLaunchPreferencesFlow } returns homeLaunch
            every { pageDisplay } returns display
        }
        val settings = mockk<SettingsRepository>(relaxed = true) {
            every { this@mockk.appearance } returns appearance
            every { proactiveMessageConfigFlow } returns flowOf(io.zer0.muse.data.ProactiveMessageConfig())
            every { currentSpaceIdFlow } returns flowOf("default")
            every { chatPreferencesFlow } returns flowOf(io.zer0.muse.data.ChatPreferences())
            every { chatBackgroundFlow } returns flowOf(null)
            every { chatBackgroundDarkFlow } returns flowOf(null)
            every { assistantChatBackgroundFlow } returns flowOf(emptyMap())
            every { sessionChatBackgroundFlow } returns flowOf(emptyMap())
            every { chatGradientFlow } returns flowOf(null)
            every { homeLayoutModeFlow } returns homeLaunch.map { it.layout }
            every { latestReleaseInfoFlow } returns flowOf(null)
            every { ignoredUpdateVersionFlow } returns flowOf(null)
            every { dailyBriefingsForHomeFlow } returns briefings
            every { homeSummariesFlow } returns homeSummaries
            every { dailySummarySlotsFlow } returns flowOf(emptyList())
            every { scheduleWorkEnabledFlow } returns flowOf(false)
            coEvery { getGreetingHintCache() } returns null
            coEvery { getLastGreetingNotifyDate() } returns null
        }
        val now = Instant.now()
        val sessions = listOf(
            SessionEntity("s1", "周末的徒步计划", 1, now.toEpochMilli(), "已整理路线、补给清单与天气提醒", pinned = true),
            SessionEntity("s2", "读书摘记：设计心理学", 1, now.minus(1, ChronoUnit.DAYS).toEpochMilli(), "整理了 6 条可用性原则与控件案例"),
            SessionEntity("s3", "调整访谈提纲", 1, now.minus(3, ChronoUnit.DAYS).toEpochMilli(), "待确认三个追问方向，点击继续"),
        ) + List(extraSessionCount) { index ->
            SessionEntity(
                id = "extra-$index",
                title = "附加对话 $index",
                createdAt = 1,
                updatedAt = now.minus((index + 4).toLong(), ChronoUnit.DAYS).toEpochMilli(),
            )
        }
        val folders = emptyList<FolderEntity>()
        val uiState = MutableStateFlow(
            ChatUiState(
                isFavoritesLoading = false,
                reasoningSelections = mapOf("s1" to io.zer0.ai.core.ReasoningLevel.HIGH),
                sessionState = ChatSessionState(
                    sessions = sessions,
                    folders = folders,
                    currentSessionId = "s1",
                    isSessionsLoading = false,
                ),
                agentState = ChatAgentState(
                    assistants = assistants,
                    isAssistantsLoading = false,
                    currentAssistant = assistants.first(),
                ),
            ),
        )
        val chatVm = mockk<ChatViewModel>(relaxed = true) {
            every { state } returns uiState
            every { pendingHomeTab } returns MutableStateFlow(null)
            every { pendingAgentTask } returns MutableStateFlow(null)
            coEvery { openDrawerAssistant(any()) } answers {
                val target = assistants.single { it.id == firstArg<String>() }
                uiState.value = uiState.value.copy(isAgentMode = true, currentAssistant = target, agentSessionId = "bound-${target.id}")
                true
            }
            every { conversationListActions } returns ConversationListActions(
                { _, _ -> true },
                { _, _ -> true },
                { _, _, _ -> true },
                { _, _ -> true },
                { true },
            )
        }
        val notes = mockk<TaskNotes> {
            every { observe(any(), any(), "default", true, any()) } returns flowOf(emptyMap())
        }
        val live = mockk<BotLiveConversation> {
            every { tasks } returns MutableStateFlow(emptyList())
        }
        val botVm = mockk<AgentBotViewModel>(relaxed = true) {
            every { taskNoteSpace } returns MutableStateFlow<String?>("default")
            every { taskNotes } returns notes
            every { currentStatusTurn(any(), any()) } returns null
            every { foregroundStopCheck } returns MutableStateFlow<kotlinx.coroutines.Job?>(null)
            every { liveConversation } returns live
            every { observeSessionMemoryEnabled(any()) } returns flowOf(null)
            every { observeGoalPlans() } returns flowOf(emptyList())
            every { botActionGate } returns io.zer0.muse.data.agentbot.BotActionGate()
            every { composer } returns composerFlow
            every { handoffNavigation } returns MutableStateFlow<io.zer0.muse.data.agentbot.HandoffDestination?>(null)
            every { messageHandoff } returns MutableStateFlow<io.zer0.muse.ui.agentbot.HanaMessageHandoff?>(null)
            every { onComposerTextChange(any()) } answers {
                composerFlow.value = composerFlow.value.copy(text = firstArg())
            }
            every { transcript } returns MutableStateFlow(
                if (phaseFour) {
                    List(8) { index ->
                        AgentBotUiState.PublishedMessage(
                            messageId = "profile-preview-$index",
                            role = if (index % 3 == 0) AgentBotUiState.Role.USER else AgentBotUiState.Role.BOT,
                            text = if (index % 3 == 0) "帮我检查资料和电脑状态" else "资料已整理好。电脑在线，随时可以继续处理。",
                            createdAt = now.toEpochMilli() + index,
                        )
                    }
                } else {
                    emptyList()
                },
            )
            every { observeForegroundStatus(any()) } returns flowOf(
                AgentForegroundStatus(AgentForegroundAvailability.Ready(false), "Test assistant model"),
            )
            every { profileMcpConfigured } returns flowOf(false)
            every { showBotExecutionDetailsFlow } returns flowOf(false)
            every { foregroundPresentation } returns MutableStateFlow(emptyMap())
            every { busy } returns MutableStateFlow(AgentBotUiState.Busy())
            every { streaming } returns MutableStateFlow(AgentBotUiState.StreamingBubble())
            every { foregroundMcpApproval } returns MutableStateFlow(null)
            every { approvalFeedback } returns MutableStateFlow(AgentApprovalFeedback())
            every { reconnectFeedback } returns MutableStateFlow(AgentReconnectFeedback())
            every { scopeState } returns MutableStateFlow<AgentBotScopeState>(
                if (phaseFour) AgentBotScopeState.Empty else AgentBotScopeState.Loading,
            )
            every { composerPrediction } returns MutableStateFlow(null)
            every { aboutYouProfile } returns MutableStateFlow(AboutYouProfile())
            every { connectorHealth } returns MutableStateFlow(AgentConnectorHealthSnapshot())
            every { computeNodes } returns MutableStateFlow(
                if (phaseFour) listOf(RemoteComputeNodeEntity("node", name = "工作节点", isDefault = true)) else emptyList(),
            )
            every { computeNodeSnapshots } returns MutableStateFlow(
                if (phaseFour) mapOf("node" to ComputeNodeSnapshot("node", ComputeNodeStatus.ONLINE)) else emptyMap(),
            )
            every { computeNodeSetup } returns MutableStateFlow(ComputeNodeSetupUiState())
            every { computeTerminal } returns MutableStateFlow(ComputeRemoteTerminalUiState())
            every { computeFiles } returns MutableStateFlow(ComputeRemoteFilesUiState())
            every { hasOlderTranscript } returns MutableStateFlow(false)
            every { loadingOlderTranscript } returns MutableStateFlow(false)
            every { taskBoard } returns MutableStateFlow(AgentBotUiState.TaskBoard())
            every { taskDetails } returns MutableStateFlow(null)
            every { candidatePreview } returns MutableStateFlow(null)
            every { sandboxLogs } returns MutableStateFlow(emptyList())
            every { activeVirtualDisplays } returns MutableStateFlow(emptyMap())
            every { boundSessionId } returns MutableStateFlow("")
            every { remoteBrowser } returns MutableStateFlow(null)
            every { modelRoutes } returns MutableStateFlow(AgentModelRouter.Snapshot())
            every { routinesFlow } returns flowOf(emptyList())
            every { watchersFlow } returns flowOf(emptyList())
            every { watcherFeedback } returns MutableStateFlow(AgentWatcherFeedback())
            every { goalsFlow } returns flowOf(emptyList())
            every { spacesFlow } returns flowOf(emptyList())
            every { refreshingSpaceIds } returns MutableStateFlow(emptySet())
            every { teachState } returns MutableStateFlow(AgentTeachRecorder.State())
            every { teachReview } returns MutableStateFlow(null)
            every { preferenceDraft } returns MutableStateFlow(null)
            every { replyPreference } returns MutableStateFlow(null)
            every { replyPreferenceEditor } returns MutableStateFlow(null)
            every { chatSkillDraft } returns MutableStateFlow(null)
            every { selectedChatSkill } returns MutableStateFlow(null)
            every { assistantsFlow } returns flowOf(assistants)
            every { channelsFlow } returns MutableStateFlow(emptyList())
            every { squadIdentityBindings } returns MutableStateFlow(emptyMap())
            every { artifactsFlow } returns flowOf(emptyList())
            every { chatPreferencesFlow } returns flowOf(io.zer0.muse.data.ChatPreferences())
            every { webSearchConfigFlow } returns flowOf(io.zer0.muse.web.WebSearchConfig())
            every { knowledgeDocsFlow } returns flowOf(emptyList())
            every { asrConfig } returns MutableStateFlow(io.zer0.muse.asr.AsrConfig())
            every { asrState } returns MutableStateFlow(io.zer0.muse.asr.ASRState())
            every { inputEchoes } returns MutableStateFlow(emptyList())
            every { agentTextDrafts } returns MutableStateFlow(null)
            every { agentTextDraftSaving } returns MutableStateFlow(false)
            every { taskVoiceDraft } returns MutableStateFlow(null)
            every { taskSteeringSelection } returns MutableStateFlow(null)
        }
        val groupVm = mockk<GroupChatViewModel>(relaxed = true) {
            every { state } returns MutableStateFlow(GroupChatUiState(assistants = assistants))
            every { parseMemberIds(any<GroupChatListEntry>()) } returns assistants.map { it.id }
            every { activeList } returns MutableStateFlow(
                GroupChatListState(
                    loading = false,
                    entries = if (phaseFour) {
                        listOf(
                            GroupChatListEntry(
                                "group", "设计讨论", "[]", true, now.toEpochMilli(),
                                GroupChatListPreview("小聆", "ASSISTANT", "TEXT", "已经核对群聊的界面。", false, false, false),
                            ),
                        )
                    } else {
                        emptyList()
                    },
                ),
            )
        }
        val factDao = mockk<FactDao>(relaxed = true) {
            coEvery { getAll(any()) } returns emptyList()
        }
        val knowledgeDao = mockk<KnowledgeDocDao>(relaxed = true) {
            every { observeUserVisibleCount() } returns flowOf(12)
        }
        val notif = mockk<MuseNotificationManager>(relaxed = true)
        val greeting = mockk<GreetingHintGenerator>(relaxed = true) {
            coEvery { generate(any(), any()) } returns null
        }
        val dailySummary = mockk<DailySummaryService>(relaxed = true)
        val assistantRepository = mockk<AssistantRepository>(relaxed = true) {
            every { observeAll } returns flowOf(assistants)
            coEvery { getAll() } returns assistants
            coEvery { getById(any()) } answers { assistants.firstOrNull { it.id == firstArg<String>() } }
            every { observeHomeVisibility(any()) } returns homeVisibility
        }
        val app = koinApplication {
            modules(
                module {
                    single { settings }
                    single {
                        mockk<io.zer0.muse.update.AppUpdateManager>(relaxed = true) {
                            every { state } returns kotlinx.coroutines.flow.MutableStateFlow<io.zer0.muse.update.AppUpdateDownloadState>(
                                io.zer0.muse.update.AppUpdateDownloadState.Idle,
                            )
                            every { openDialogRequest } returns kotlinx.coroutines.flow.MutableStateFlow<io.zer0.muse.update.UpdateChecker.ReleaseInfo?>(null)
                        }
                    }
                    single { mockk<io.zer0.muse.ui.speech.TtsManager>(relaxed = true) }
                    single { mockk<io.zer0.muse.ui.speech.VoicePlaybackController>(relaxed = true) }
                    single { chatVm }
                    single { botVm }
                    single { groupVm }
                    single { assistantRepository }
                    single {
                        mockk<io.zer0.muse.data.session.SessionRepository>(relaxed = true) {
                            every { observeHomeAssistantUnread() } returns assistantUnread
                        }
                    }
                    single { factDao }
                    single { knowledgeDao }
                    single { notif }
                    single { greeting }
                    single { dailySummary }
                    single {
                        io.zer0.muse.devicecontext.DeviceContextStore(mockk(relaxed = true), mockk(relaxed = true))
                    }
                    single { io.zer0.muse.tools.DelegationPauseManager() }
                    single { io.zer0.muse.tools.DelegationChainTracker() }
                    single { mockk<SessionTodoRepository>(relaxed = true) }
                    single {
                        mockk<UserPersonaStore>(relaxed = true) {
                            every { observeSelection(any()) } returns flowOf(UserPersonaSelection())
                        }
                    }
                },
            )
        }
        return Fixture(app, chatVm, assistantRepository, homeLaunch, briefings, homeSummaries)
    }

    @Test
    fun classicMoreOpensFavoritesFromEveryTab() = verifyFavoritesFromEveryTab(HomeLayoutMode.CLASSIC)

    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    @Test
    fun museClassicMoreScrollsToFavoritesOnSmallScreens() = verifyFavoritesFromEveryTab(HomeLayoutMode.MUSE_CLASSIC)

    private fun verifyFavoritesFromEveryTab(layout: HomeLayoutMode) = mockkObject(GlobalContext) {
        val fixture = buildFixture(layout, phaseFour = true)
        every { GlobalContext.getOrNull() } returns fixture.app.koin
        val museClassic = layout == HomeLayoutMode.MUSE_CLASSIC
        var openedSchedules = 0
        showHomeWithFavorites(fixture, fontSizeScale = if (museClassic) "large" else "medium") { openedSchedules++ }

        val more = compose.onNodeWithContentDescription(label(R.string.action_more))
        fun menuRow(resource: Int) = compose.onNode(hasText(label(resource)) and hasAnyAncestor(isDialog()))

        val conversations = if (museClassic) R.string.home_tab_tasks else R.string.home_drawer_navigation_title
        val agent = if (museClassic) R.string.home_tab_agent else R.string.home_classic_tab_bot
        val schedules = if (museClassic) R.string.chat_list_scheduled_tasks else R.string.home_drawer_hub_schedules
        val favorites = menuRow(R.string.settings_assistant_favorites)

        more.performClick()
        val phone = menuRow(R.string.home_miniphone_cd)
        if (museClassic && FeatureFlags.MINI_PHONE_ENTRY) phone.assertExists() else phone.assertDoesNotExist()
        menuRow(schedules).performScrollTo().performClick()
        assertEquals(1, openedSchedules)

        val draft = "回来后继续写这段草稿"
        val editor = compose.onNode(hasSetTextAction())
        for (page in listOf(conversations, R.string.home_tab_group_chat, agent)) {
            tab(page).performClick()
            tab(page).assertIsSelected()
            if (page == agent) {
                editor.performTextReplacement(draft)
                editor.assert(hasText(draft))
            }
            more.performClick()
            menuRow(R.string.command_palette_commands).performScrollTo().assertIsDisplayed()
            favorites.performScrollTo().assertIsDisplayed()
            val favoriteY = favorites.fetchSemanticsNode().positionInRoot.y
            assertTrue(menuRow(R.string.home_drawer_hub_knowledge).fetchSemanticsNode().positionInRoot.y < favoriteY)
            assertTrue(favoriteY < menuRow(schedules).fetchSemanticsNode().positionInRoot.y)
            favorites.performClick()
            compose.onNodeWithText(compose.activity.getString(R.string.favorites_title, 0)).assertIsDisplayed()
            if (page == agent) back()
            else compose.onNodeWithContentDescription(label(R.string.action_back)).performClick()
            tab(page).assertIsSelected()
            favorites.assertDoesNotExist()
            if (page == agent) editor.assert(hasText(draft))
        }
    }

    @Test
    fun ordinaryDrawerShowsOneAssistantAfterMoreBeforeHistoryEvenWhenChatRosterIsEmpty() = mockkObject(GlobalContext) {
        val fixture = buildFixture(HomeLayoutMode.DRAWER, assistantUnread = flowOf(setOf("assistant-architect")))
        val assistant = fixture.chatVm.state.value.assistants.last()
        showTaskDrawer(fixture, assistant)
        val row = assertTaskDrawerEntry(assistant.name)
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, label(R.string.agent_inbox_unread_state)))
        compose.onNode(hasText(label(R.string.home_drawer_mode_agent)) and inDrawer()).assertDoesNotExist()
        capture("ordinary-visible")
        row.performClick()
        assertOpenedAssistant(fixture, assistant)
        capture("ordinary-visible-open")
    }

    @Test
    fun ordinaryDrawerHidesPersonalDetailsAndUnreadButOpensTheConfiguredAssistantRoom() = mockkObject(GlobalContext) {
        val fixture = buildFixture(HomeLayoutMode.DRAWER, assistantUnread = flowOf(setOf("assistant-architect")))
        val assistant = fixture.chatVm.state.value.assistants.last()
        val hidden = mapOf(assistant.openingOwner to false)
        every { fixture.assistantRepository.observeHomeVisibility(any()) } returns flowOf(hidden)
        showTaskDrawer(fixture, assistant, roster = MutableStateFlow(emptyList()), stored = assistant)
        val row = assertTaskDrawerEntry(label(R.string.home_drawer_mode_agent))
        compose.onNode(hasText(assistant.name) and inDrawer()).assertDoesNotExist()
        val avatar = compose.activity.getString(R.string.common_avatar_cd, assistant.name)
        compose.onNode(hasContentDescription(avatar) and inDrawer()).assertDoesNotExist()
        row.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        capture("ordinary-hidden")
        row.performClick()
        assertOpenedAssistant(fixture, assistant)
        capture("ordinary-hidden-open")
        coVerify(exactly = 0) { fixture.assistantRepository.saveHomeVisibility(any(), any(), any()) }
    }

    @Test
    fun ordinaryDrawerReplacesTheGenericRowOnlyAfterVisibilityResolvesAndRejectsStaleOwners() = mockkObject(GlobalContext) {
        val visibility = kotlinx.coroutines.flow.MutableSharedFlow<Map<AssistantOpeningOwner, Boolean>>(replay = 1)
        val fixture = buildFixture(HomeLayoutMode.DRAWER, homeVisibility = visibility)
        val assistant = fixture.chatVm.state.value.assistants.last()
        val roster = MutableStateFlow(emptyList<AssistantEntity>())
        showTaskDrawer(fixture, assistant, roster)
        val generic = label(R.string.home_drawer_mode_agent)
        assertTaskDrawerEntry(generic).assertIsNotEnabled()
        compose.runOnIdle { roster.value = listOf(assistant, assistant) }
        assertTaskDrawerEntry(generic)
        compose.onNode(hasText(assistant.name) and inDrawer()).assertDoesNotExist()
        compose.runOnIdle { assertTrue(visibility.tryEmit(emptyMap())) }
        val row = assertTaskDrawerEntry(assistant.name)
        compose.onNode(hasText(generic) and inDrawer()).assertDoesNotExist()
        coEvery { fixture.assistantRepository.getById(assistant.id) } returns assistant.copy(createdAt = assistant.createdAt + 1)
        row.performClick()
        compose.onNodeWithContentDescription(label(R.string.home_drawer_close_cd)).assertIsDisplayed()
        coVerify(exactly = 0) { fixture.chatVm.openDrawerAssistant(any()) }
        verify(exactly = 0) { fixture.chatVm.createNewSession() }
        compose.runOnIdle { roster.value = listOf(assistant.copy(enabled = false)) }
        assertTaskDrawerEntry(generic).assertIsNotEnabled()
    }

    private fun showTaskDrawer(
        fixture: Fixture,
        assistant: AssistantEntity,
        roster: MutableStateFlow<List<AssistantEntity>> = MutableStateFlow(listOf(assistant)),
        stored: AssistantEntity? = null,
    ) {
        val graph = fixture.app.koin
        every { GlobalContext.getOrNull() } returns graph
        graph.installDrawerTaskChat(fixture.chatVm)
        val settings = graph.get<SettingsRepository>()
        every { settings.proactiveMessageConfigFlow } returns flowOf(io.zer0.muse.data.ProactiveMessageConfig(agentId = assistant.id))
        every { fixture.assistantRepository.observeAll } returns roster
        coEvery { fixture.assistantRepository.getAll() } answers { roster.value }
        coEvery { fixture.assistantRepository.getById(any()) } answers {
            val id = firstArg<String>()
            roster.value.firstOrNull { it.id == id } ?: stored?.takeIf { it.id == id }
        }
        val ordinary = fixture.chatVm.state.value
        val task = ordinary.sessions.first().copy(pinned = false)
        val current = MutableStateFlow(
            ordinary.copy(sessions = listOf(task), currentAssistant = null, assistants = emptyList(), isAssistantsLoading = true),
        )
        every { fixture.chatVm.state } returns current
        val bot = graph.get<AgentBotViewModel>()
        val composer = MutableStateFlow(bot.composer.value)
        every { bot.composer } returns composer
        every { bot.bind(assistant.id, "bound-${assistant.id}", preserveBinding = true) } answers {
            composer.value = composer.value.copy(botId = assistant.id)
        }
        coEvery { fixture.chatVm.openDrawerAssistant(assistant.id) } answers {
            current.value = current.value.copy(isAgentMode = true, currentAssistant = assistant, agentSessionId = "bound-${assistant.id}")
            true
        }
        fixture.briefings.value = emptyList()
        fixture.homeSummaries.value = emptyList()
        compose.setContent {
            MuseTheme {
                KoinIsolatedContext(fixture.app) {
                    HomeScreen(
                        onOpenSettings = {},
                        onOpenAssistants = { error("Assistant manager opened") },
                        onOpenAgentProfileDestination = { _, _ -> error("Assistant settings opened") },
                    )
                }
            }
        }
        compose.onNodeWithText(task.title).assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.home_drawer_open_cd)).performClick()
    }

    private fun inDrawer() =
        hasAnyAncestor(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, label(R.string.search_section_sessions)))

    private fun assertTaskDrawerEntry(name: String): androidx.compose.ui.test.SemanticsNodeInteraction {
        val pane = inDrawer()
        val entry = hasText(name) and pane
        compose.onNode(hasScrollAction() and pane).performScrollToNode(hasText(label(R.string.search_suggestion_today)))
        compose.onAllNodes(entry).assertCountEquals(1)
        val row = compose.onNode(entry).assertIsDisplayed()
        fun bounds(resource: Int) = compose.onNode(hasText(label(resource)) and pane).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val title = bounds(R.string.drawer_assistants_title)
        val shortcut = row.fetchSemanticsNode().boundsInRoot
        assertTrue(bounds(R.string.action_more).bottom <= title.top)
        assertTrue(title.bottom <= shortcut.top)
        assertTrue(shortcut.bottom <= bounds(R.string.search_suggestion_today).top)
        return row
    }

    private fun assertOpenedAssistant(fixture: Fixture, assistant: AssistantEntity) {
        compose.onNodeWithContentDescription(label(R.string.home_drawer_close_cd)).assertDoesNotExist()
        compose.onNode(
            hasText(assistant.name) and hasAnyAncestor(hasTestTag(AGENT_HEADER_NAME_TAG)),
            useUnmergedTree = true,
        ).assertIsDisplayed()
        assertTrue(fixture.chatVm.state.value.isAgentMode)
        assertEquals("bound-${assistant.id}", fixture.chatVm.state.value.agentSessionId)
        coVerify(exactly = 1) { fixture.chatVm.openDrawerAssistant(assistant.id) }
        verify(exactly = 0) { fixture.chatVm.createNewSession() }
        val bot = fixture.app.koin.get<AgentBotViewModel>()
        verify { bot.bind(assistant.id, "bound-${assistant.id}", preserveBinding = true) }
    }

    @Test
    fun ordinaryDrawerNeverShowsAnIdentityFromAFailedVisibilityReadOrAnotherSpace() = mockkObject(GlobalContext) {
        val fixture = buildFixture(
            HomeLayoutMode.DRAWER,
            homeVisibility = kotlinx.coroutines.flow.flow { throw java.io.IOException("fixture") },
        )
        val assistant = fixture.chatVm.state.value.assistants.last()
        val space = MutableStateFlow("default")
        val settings = fixture.app.koin.get<SettingsRepository>()
        every { settings.currentSpaceIdFlow } returns space
        showTaskDrawer(fixture, assistant)
        val generic = label(R.string.home_drawer_mode_agent)
        assertTaskDrawerEntry(generic)
        compose.onNode(hasText(assistant.name) and inDrawer()).assertDoesNotExist()
        compose.runOnIdle { space.value = "other-space" }
        assertTaskDrawerEntry(generic).assertIsNotEnabled()
        coVerify(exactly = 0) { fixture.chatVm.openDrawerAssistant(any()) }
    }

    @Test
    fun drawerShortcutOpensTheBoundAssistantWithoutCreatingATaskOrOpeningSettings() = mockkObject(GlobalContext) {
        val fixture = buildFixture(HomeLayoutMode.DRAWER, phaseFour = true)
        every { GlobalContext.getOrNull() } returns fixture.app.koin
        var openedSettings = false
        compose.setContent {
            MuseTheme {
                KoinIsolatedContext(fixture.app) {
                    HomeScreen(
                        onOpenSettings = {},
                        onOpenAssistants = { openedSettings = true },
                        onOpenAgentProfileDestination = { _, _ -> openedSettings = true },
                    )
                }
            }
        }
        val open = compose.onNode(
            hasContentDescription(label(R.string.home_drawer_open_cd)) or
                hasContentDescription(label(R.string.daily_briefing_open_drawer_unread)),
        )
        open.performClick()
        val drawer = hasAnyAncestor(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, label(R.string.search_section_sessions)))
        val name = "代码架构师"
        compose.onNode(hasScrollAction() and drawer).performScrollToNode(hasText(name))
        compose.onNode(hasText(name) and drawer).performClick()
        compose.onNodeWithContentDescription(label(R.string.home_drawer_close_cd)).assertDoesNotExist()
        open.performClick()
        compose.onNode(hasScrollAction() and drawer).performScrollToNode(hasText(name))
        compose.onNode(hasText(name) and drawer).assertIsSelected().performClick()
        compose.onNodeWithContentDescription(label(R.string.home_drawer_close_cd)).assertDoesNotExist()
        coVerify(exactly = 2) { fixture.chatVm.openDrawerAssistant("assistant-architect") }
        verify(exactly = 0) { fixture.chatVm.createNewSession() }
        assertTrue(!openedSettings)
    }

    @Test
    fun drawerFavoritesReturnsToTheSameAgentDraft() = mockkObject(GlobalContext) {
        val fixture = buildFixture(HomeLayoutMode.DRAWER, phaseFour = true)
        every { GlobalContext.getOrNull() } returns fixture.app.koin
        showHomeWithFavorites(fixture)

        val editor = compose.onNode(hasSetTextAction())
        val draft = "收藏夹返回后继续写"
        editor.performTextReplacement(draft)
        compose.onNode(
            hasContentDescription(label(R.string.home_drawer_open_cd)) or
                hasContentDescription(label(R.string.daily_briefing_open_drawer_unread)),
        ).performClick()
        val favorites = label(R.string.settings_assistant_favorites)
        val drawerPane = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, label(R.string.search_section_sessions))
        compose.onNode(hasScrollAction() and hasAnyAncestor(drawerPane)).performScrollToNode(hasText(favorites))
        compose.onNodeWithText(favorites).performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.favorites_title, 0)).assertIsDisplayed()
        back()
        compose.onNodeWithText(favorites).assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.home_drawer_close_cd)).performClick()
        editor.assertIsDisplayed().assert(hasText(draft))
    }

    @Test
    fun drawerExitFirstTouchFocusesAgentComposer() = mockkObject(GlobalContext) {
        val fixture = buildFixture(HomeLayoutMode.DRAWER, phaseFour = true)
        every { GlobalContext.getOrNull() } returns fixture.app.koin
        showHomeWithFavorites(fixture)
        val editor = compose.onNode(hasSetTextAction())
        val composerCenter = editor.fetchSemanticsNode().boundsInRoot.center
        val opener = compose.onNode(
            hasContentDescription(label(R.string.home_drawer_open_cd)) or
                hasContentDescription(label(R.string.daily_briefing_open_drawer_unread)),
        ).fetchSemanticsNode().boundsInRoot.center
        val close = compose.onNodeWithContentDescription(label(R.string.home_drawer_close_cd))
        compose.onRoot().performTouchInput { click(opener) }
        close.assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        try {
            close.performTouchInput { click() }
            compose.mainClock.advanceTimeBy(80)
            compose.onRoot().performTouchInput { click(opener) }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.onNodeWithContentDescription(label(R.string.classic_home_search_sessions)).assertIsDisplayed().assertIsFocused()
        compose.mainClock.autoAdvance = false
        try {
            close.performTouchInput { click() }
            compose.mainClock.advanceTimeBy(80)
            compose.onRoot().performTouchInput { click(composerCenter) }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        editor.assertIsFocused()
        close.assertDoesNotExist()
    }

    private fun showHomeWithFavorites(
        fixture: Fixture,
        fontSizeScale: String = "medium",
        onOpenScheduledTasks: () -> Unit = {},
    ) {
        compose.setContent {
            MuseTheme(fontSizeScale = fontSizeScale) {
                KoinIsolatedContext(fixture.app) {
                    val nav = rememberNavController()
                    NavHost(nav, startDestination = "home") {
                        composable("home") {
                            HomeScreen(
                                onOpenSettings = {},
                                onOpenScheduledTasks = onOpenScheduledTasks,
                                onOpenDrawerDestination = nav::openDrawerDestination,
                            )
                        }
                        assistantNavGraph(nav, fixture.chatVm)
                    }
                }
            }
        }
    }

    @Test
    fun classicMoreHidesFavoritesWithoutAHandler() = mockkObject(GlobalContext) {
        val fixture = buildFixture()
        every { GlobalContext.getOrNull() } returns fixture.app.koin
        var openedKnowledge = false
        compose.setContent {
            MuseTheme {
                KoinIsolatedContext(fixture.app) {
                    HomeScreen(onOpenSettings = {}, onOpenKnowledgeBase = { openedKnowledge = true })
                }
            }
        }

        compose.onNodeWithContentDescription(label(R.string.action_more)).performClick()
        val inMenu = hasAnyAncestor(isDialog())
        val phone = compose.onNode(hasText(label(R.string.home_miniphone_cd)) and inMenu)
        phone.assertDoesNotExist()
        assertEquals(
            FeatureFlags.MINI_PHONE_ENTRY,
            io.zer0.muse.ui.settings.SettingsCatalog.entry(io.zer0.muse.ui.settings.SettingsEntryId.MINIPHONE).browseVisible,
        )
        compose.onNode(hasText(label(R.string.settings_assistant_favorites)) and inMenu).assertDoesNotExist()
        compose.onNode(hasText(label(R.string.home_drawer_hub_knowledge)) and inMenu).performScrollTo().performClick()
        assertTrue(openedKnowledge)
    }

    @Test
    fun museClassicUsesTopTabsAndCanReturnToTheExistingLayouts() = mockkObject(GlobalContext) {
        val fixture = buildFixture(HomeLayoutMode.MUSE_CLASSIC)
        every { GlobalContext.getOrNull() } returns fixture.app.koin
        fixture.homeLaunch.value = HomeLaunchPreferences(layout = HomeLayoutMode.MUSE_CLASSIC, defaultPage = 2)
        compose.setContent {
            MuseTheme {
                KoinIsolatedContext(fixture.app) { HomeScreen(onOpenSettings = {}) }
            }
        }

        compose.onNodeWithTag(MUSE_CLASSIC_HOME_TABS_TAG).assertIsDisplayed()
        compose.onNodeWithTag(CLASSIC_HOME_WORDMARK_TAG).assertDoesNotExist()
        tab(R.string.home_tab_group_chat).assertIsSelected()
        tab(R.string.home_tab_agent).performClick()
        tab(R.string.home_tab_agent).assertIsSelected()
        compose.onNodeWithTag(AGENT_HEADER_NAME_TAG, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.agent_hub_open_workbench)).assertIsDisplayed()
        tab(R.string.home_tab_tasks).performClick()
        tab(R.string.home_tab_tasks).assertIsSelected()
        assertEquals(2, fixture.homeLaunch.value.defaultPage)

        compose.runOnIdle { fixture.homeLaunch.value = HomeLaunchPreferences(layout = HomeLayoutMode.CLASSIC) }
        compose.onNodeWithTag(MUSE_CLASSIC_HOME_TABS_TAG).assertDoesNotExist()
        compose.onNodeWithTag(CLASSIC_HOME_WORDMARK_TAG).assertIsDisplayed()
        tab(R.string.home_classic_tab_bot).assertIsDisplayed()

        compose.runOnIdle { fixture.homeLaunch.value = HomeLaunchPreferences(layout = HomeLayoutMode.DRAWER) }
        compose.onNodeWithTag(MUSE_CLASSIC_HOME_TABS_TAG).assertDoesNotExist()
        tab(R.string.home_classic_tab_bot).assertDoesNotExist()
    }

    @Test
    fun museClassicRestoresTheQuickDockAndKeepsTheLiveBriefingEntry() = mockkObject(GlobalContext) {
        val fixture = buildFixture(HomeLayoutMode.MUSE_CLASSIC)
        every { GlobalContext.getOrNull() } returns fixture.app.koin
        var destination = 0
        compose.setContent {
            MuseTheme {
                KoinIsolatedContext(fixture.app) {
                    HomeScreen(
                        onOpenSettings = {},
                        onOpenProviderSettings = { destination = R.string.model_switch_title },
                        onOpenBriefing = { destination = R.string.daily_briefing_title },
                        onOpenScheduledTasks = { destination = R.string.chat_list_scheduled_tasks },
                        onOpenQuickNotes = { destination = R.string.chat_list_quick_notes },
                        onOpenQuickTranslate = { destination = R.string.chat_list_quick_translate },
                    )
                }
            }
        }

        compose.onNodeWithText("Inline daily summary").assertIsDisplayed()
        compose.onNodeWithText(label(R.string.daily_briefing_title)).performClick()
        assertEquals(R.string.daily_briefing_title, destination)
        listOf(R.string.chat_list_scheduled_tasks, R.string.chat_list_quick_notes, R.string.chat_list_quick_translate).forEach { entry ->
            compose.onNodeWithText(label(entry)).assertIsDisplayed().performClick()
            assertEquals(entry, destination)
        }

        val more = compose.onNodeWithContentDescription(label(R.string.action_more))
        every { fixture.chatVm.modelPickerOrigin(any()) } returns null
        more.performClick()
        compose.onNodeWithText(label(R.string.model_switch_title)).performClick()
        assertEquals(R.string.model_switch_title, destination)

        val create = compose.onNodeWithText(label(R.string.chat_list_new_task))
        create.performSemanticsAction(SemanticsActions.OnLongClick) { assertTrue(it()) }
        val notes = compose.onNodeWithText(label(R.string.chat_list_quick_notes))
        notes.assertDoesNotExist()
        tab(R.string.home_tab_group_chat).performClick()
        more.performClick()
        compose.onNodeWithText(label(R.string.chat_list_scheduled_tasks)).performClick()
        assertEquals(R.string.chat_list_scheduled_tasks, destination)
        tab(R.string.home_tab_tasks).performClick()
        notes.assertDoesNotExist()
        create.performSemanticsAction(SemanticsActions.OnLongClick) { assertTrue(it()) }
        notes.assertIsDisplayed()
        create.performClick()
        verify(exactly = 1) { fixture.chatVm.createNewSession(onReady = any()) }
    }

    @Test
    fun recentWidgetStartsOnChatsAndDoesNotReplaceTheDefaultPage() = mockkObject(GlobalContext) {
        val fixture = buildFixture()
        every { GlobalContext.getOrNull() } returns fixture.app.koin
        fixture.homeLaunch.value = HomeLaunchPreferences(layout = HomeLayoutMode.CLASSIC, defaultPage = 2)
        compose.setContent {
            MuseTheme {
                KoinIsolatedContext(fixture.app) {
                    HomeScreen(onOpenSettings = {}, openRecentSessions = true)
                }
            }
        }
        tab(R.string.home_drawer_navigation_title).assertIsSelected()
        assertEquals(2, fixture.homeLaunch.value.defaultPage)
        // The widget only opens the drawer. A conversation already active behind it is left intact.
        kotlinx.coroutines.runBlocking { assertTrue(fixture.chatVm.openDrawerAssistant(BUILT_IN_ASSISTANT_ID)) }
        compose.runOnIdle {
            fixture.homeLaunch.value = HomeLaunchPreferences(layout = HomeLayoutMode.DRAWER, defaultPage = 1)
        }
        compose.onNodeWithText(compose.activity.getString(R.string.home_summary_title)).assertIsDisplayed()
        assertEquals(1, fixture.homeLaunch.value.defaultPage)
        coVerify(exactly = 1) { fixture.chatVm.openDrawerAssistant(any()) }
        verify(exactly = 0) { fixture.chatVm.createNewSession() }
    }

    @Test
    fun recentConversationsOverridesTheDefaultTabAndOpensTheDrawer() = mockkObject(GlobalContext) {
        val fixture = buildFixture()
        val pending = MutableStateFlow<Int?>(ChatViewModel.RECENT_CONVERSATIONS)
        fixture.homeLaunch.value = HomeLaunchPreferences(layout = HomeLayoutMode.CLASSIC, defaultPage = 2)
        every { fixture.chatVm.pendingHomeTab } returns pending
        every { fixture.chatVm.consumePendingHomeTab() } answers { pending.value = null }
        every { GlobalContext.getOrNull() } returns fixture.app.koin
        compose.setContent {
            MuseTheme(darkTheme = false, themeId = "mono") {
                KoinIsolatedContext(fixture.app) { HomeScreen(onOpenSettings = {}) }
            }
        }
        tab(R.string.home_drawer_navigation_title).assertIsSelected()
        compose.onNodeWithText("周末的徒步计划").assertExists()
        compose.runOnIdle { fixture.homeLaunch.value = HomeLaunchPreferences(layout = HomeLayoutMode.DRAWER, defaultPage = 2) }
        compose.waitForIdle()
        compose.runOnIdle { pending.value = ChatViewModel.RECENT_CONVERSATIONS }
        compose.waitForIdle()
        compose.onNodeWithText(label(R.string.chat_list_section_pinned)).assertExists()
        compose.onNodeWithText("周末的徒步计划").assertExists()
    }

    @Test
    fun homeShortcutHonorsExplicitVisibilityAndOnlyDescribesTheUnreadAssistant() = mockkObject(GlobalContext) {
        val first = AssistantEntity(id = BUILT_IN_ASSISTANT_ID, name = "小聆")
        val second = AssistantEntity(id = "assistant-architect", name = "代码架构师")
        fun owner(a: AssistantEntity) = io.zer0.muse.data.assistant.AssistantOpeningOwner(a.id, a.createdAt)
        val visibility = MutableStateFlow(mapOf(owner(first) to false, owner(second) to true))
        val unread = MutableStateFlow(setOf(first.id, second.id))
        val fixture = buildFixture(HomeLayoutMode.CLASSIC, homeVisibility = visibility, assistantUnread = unread)
        every { GlobalContext.getOrNull() } returns fixture.app.koin
        compose.setContent {
            MuseTheme(darkTheme = false, themeId = "mono") {
                KoinIsolatedContext(fixture.app) { HomeScreen(onOpenSettings = {}) }
            }
        }
        val unreadLabel = label(R.string.agent_inbox_unread_state)
        val partner = hasText(second.name)
        compose.onNode(partner and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, unreadLabel)).assertExists()
        compose.runOnIdle { unread.value = setOf(first.id) }
        compose.onNode(partner).assertExists()
        compose.onNode(partner and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, unreadLabel))
            .assertDoesNotExist()
        compose.runOnIdle { visibility.value = mapOf(owner(first) to false, owner(second) to false) }
        compose.onNode(partner).assertDoesNotExist()
        compose.onNodeWithContentDescription(label(R.string.chat_new_session)).assertExists()
    }

    @Test
    fun switchingCanvasFromResourcesDismissesTheOverlay() = mockkObject(GlobalContext) {
        val fixture = buildFixture(HomeLayoutMode.DRAWER, phaseFour = true)
        every { GlobalContext.getOrNull() } returns fixture.app.koin
        compose.setContent {
            MuseTheme(darkTheme = false, themeId = "mono") {
                KoinIsolatedContext(fixture.app) { HomeScreen(onOpenSettings = {}) }
            }
        }
        compose.onNodeWithContentDescription(label(R.string.action_more)).performClick()
        compose.onNodeWithText(label(R.string.home_drawer_hub_title)).performScrollTo().performClick()
        val groups = label(R.string.home_drawer_mode_groups)
        compose.onNode(hasTestTag("paper_home_resources")).performScrollToNode(hasText(groups))
        compose.onNodeWithText(groups).performClick()
        compose.onNode(hasTestTag("paper_home_resources")).assertDoesNotExist()
        compose.onNodeWithText("设计讨论").assertExists()
    }

    @Test
    fun bothLayoutsOpenTheSameBriefingEntryAndKeepReadState() = mockkObject(GlobalContext) {
        val fixture = buildFixture()
        every { GlobalContext.getOrNull() } returns fixture.app.koin
        var opens = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MuseTheme(darkTheme = false, themeId = "mono") {
                KoinIsolatedContext(fixture.app) {
                    HomeScreen(onOpenSettings = {}, onOpenBriefing = {
                        opens++
                        fixture.briefings.value = fixture.briefings.value.map { it.copy(read = true) }
                    })
                }
            }
        }
        compose.mainClock.advanceTimeBy(600)
        val title = compose.activity.getString(R.string.daily_briefing_title)
        val homeSummary = compose.activity.getString(R.string.home_summary_title)
        compose.onNodeWithText(homeSummary).assertExists()
        compose.onNodeWithText("Inline daily summary").assertExists()
        compose.onNodeWithText(title).performClick()
        compose.runOnIdle {
            assertEquals(1, opens)
            fixture.homeLaunch.value = HomeLaunchPreferences(layout = HomeLayoutMode.DRAWER, defaultPage = 0)
        }
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.daily_briefing_open_drawer_unread))
            .assertDoesNotExist()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.home_drawer_open_cd)).performClick()
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithText(summary).assertDoesNotExist()
        compose.onNodeWithText(homeSummary).assertExists()
        compose.onNodeWithText("Inline daily summary").assertExists()
        compose.onNodeWithText(title).performClick()
        compose.runOnIdle { assertEquals(2, opens) }
    }

    @Test
    fun classicHomeOnlyShowsSummariesWithBodyText() = verifyHomeSummaries(HomeLayoutMode.CLASSIC)

    @Test
    fun drawerHomeOnlyShowsSummariesWithBodyText() = verifyHomeSummaries(HomeLayoutMode.DRAWER)

    private fun verifyHomeSummaries(layout: HomeLayoutMode) = mockkObject(GlobalContext) {
        val fixture = buildFixture(layout)
        every { GlobalContext.getOrNull() } returns fixture.app.koin
        fixture.homeSummaries.value = emptyList()
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        fun timestamp(daysAgo: Long) = today.minusDays(daysAgo).atStartOfDay(zone).toInstant().toEpochMilli()
        val newestBlank = HomeSummaryRecord("blank-today", "blank", "空白总结助手", timestamp(0), " \t\n\u3000")
        val latest = HomeSummaryRecord("valid-yesterday", "reviewer", "复盘助手", timestamp(1), "已完成原型复盘。")
        val olderBlank = newestBlank.copy(id = "blank-earlier", createdAt = timestamp(2), text = "")
        val earlier = HomeSummaryRecord("valid-earlier", "planner", "规划助手", timestamp(3), "已记录下次验证事项。")

        compose.setContent {
            MuseTheme(darkTheme = false, themeId = "mono") {
                KoinIsolatedContext(fixture.app) {
                    HomeScreen(onOpenSettings = {}, onOpenBriefing = {})
                }
            }
        }
        if (layout == HomeLayoutMode.DRAWER) {
            compose.onNodeWithContentDescription(label(R.string.daily_briefing_open_drawer_unread)).performClick()
        }

        fun assertSummaryHidden() {
            compose.onNodeWithText(label(R.string.daily_briefing_title)).assertExists()
            compose.onNodeWithText(label(R.string.home_summary_title)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.home_summary_empty)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.agent_history_show_earlier)).assertDoesNotExist()
        }
        assertSummaryHidden()
        compose.runOnIdle { fixture.homeSummaries.value = listOf(newestBlank, olderBlank) }
        assertSummaryHidden()

        compose.runOnIdle { fixture.homeSummaries.value = listOf(newestBlank, latest, olderBlank) }
        compose.onNodeWithText(label(R.string.home_summary_title)).assertIsDisplayed()
        compose.onNodeWithText(latest.text).assertIsDisplayed()
        compose.onNodeWithText(latest.assistantName, substring = true).assertIsDisplayed()
        compose.onNodeWithText(newestBlank.assistantName, substring = true).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.agent_history_show_earlier)).assertDoesNotExist()

        compose.runOnIdle { fixture.homeSummaries.value = listOf(newestBlank, latest, olderBlank, earlier) }
        compose.onNodeWithText(earlier.text).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.agent_history_show_earlier)).performClick()
        compose.onNodeWithText(earlier.text).assertIsDisplayed()
        compose.onNodeWithText(earlier.assistantName, substring = true).assertIsDisplayed()
        compose.onNodeWithText(newestBlank.assistantName, substring = true).assertDoesNotExist()

        compose.runOnIdle { fixture.homeSummaries.value = listOf(newestBlank, olderBlank) }
        assertSummaryHidden()
        compose.onNodeWithText(earlier.text).assertDoesNotExist()
    }

    @Test
    fun classicBottomTabsAndTopLeftSettingsActionWork() = mockkObject(GlobalContext) {
        val fixture = buildFixture()
        // Keep the composer's optional global lookup inside the fixture's dependency graph.
        every { GlobalContext.getOrNull() } returns fixture.app.koin
        var openedSettings = false
        var openedNotes = false
        var openedSearch = false
        var openedKnowledge = false
        var openedBriefing = false
        compose.setContent {
            MuseTheme(darkTheme = false, themeId = "mono") {
                KoinIsolatedContext(fixture.app) {
                    Surface {
                        HomeScreen(
                            onOpenSettings = { openedSettings = true },
                            onOpenQuickNotes = { openedNotes = true },
                            onOpenSearch = { openedSearch = true },
                            onOpenKnowledgeBase = { openedKnowledge = true },
                            onOpenBriefing = { openedBriefing = true },
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(summary).assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.daily_briefing_title)).performClick()
        assertTrue(openedBriefing)
        compose.onNodeWithText("周末的徒步计划").assertExists()
        tab(R.string.home_drawer_navigation_title).assertIsSelected()
        capture("paper-light")

        compose.onNodeWithContentDescription(compose.activity.getString(R.string.home_settings_cd)).performClick()
        assertTrue(openedSettings)

        compose.onNodeWithContentDescription(compose.activity.getString(R.string.chat_new_session)).performClick()
        verify { fixture.chatVm.createNewSession(onReady = any()) }

        val searchLabel = compose.activity.getString(R.string.home_drawer_global_search)
        val moreLabel = compose.activity.getString(R.string.action_more)
        val search = compose.onNodeWithContentDescription(searchLabel)
        val more = compose.onNodeWithContentDescription(moreLabel)
        val originalBounds = headerButtonBounds()
        assertHeaderCenter(CLASSIC_HOME_WORDMARK_TAG, originalBounds)
        val beforeSearch = compose.onNodeWithText("周末的徒步计划").fetchSemanticsNode().boundsInRoot
        assertTrue(search.fetchSemanticsNode().boundsInRoot.right <= more.fetchSemanticsNode().boundsInRoot.left)
        search.performClick()
        assertTrue(openedSearch)
        tab(R.string.home_drawer_navigation_title).assertIsSelected()
        assertEquals(beforeSearch, compose.onNodeWithText("周末的徒步计划").fetchSemanticsNode().boundsInRoot)

        more.performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.home_drawer_hub_knowledge)).performClick()
        assertTrue(openedKnowledge)
        more.performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.home_drawer_hub_title)).performClick()
        val notes = compose.activity.getString(R.string.home_drawer_hub_notes)
        compose.onNode(hasTestTag("paper_home_resources")).performScrollToNode(hasText(notes))
        compose.onNodeWithText(notes).performClick()
        assertTrue(openedNotes)
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }

        // Switching to the BOT tab keeps bottom bar selectable and avoids crash.
        tab(R.string.home_classic_tab_bot).performClick()
        compose.waitForIdle()
        tab(R.string.home_classic_tab_bot).assertIsSelected()
        assertEquals(originalBounds, headerButtonBounds())
        assertHeaderCenter(AGENT_HEADER_AVATAR_TAG, originalBounds)
        assertHeaderCenter(AGENT_HEADER_NAME_TAG, originalBounds)
        capture("paper-light-agent-tab")
        verify { fixture.chatVm.setAgentMode(true) }
        verify { fixture.assistantRepository.observeAll }

        // Switching to Group Chat tab and pressing Back returns to tab 0.
        tab(R.string.home_tab_group_chat).performClick()
        compose.waitForIdle()
        tab(R.string.home_tab_group_chat).assertIsSelected()
        assertEquals(originalBounds, headerButtonBounds())
        assertHeaderCenter(CLASSIC_HOME_WORDMARK_TAG, originalBounds)
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.groupchat_create_cd)).performClick()
        compose.onNode(
            hasAnyAncestor(hasTestTag("muse-dialog-card")) and hasText(compose.activity.getString(R.string.groupchat_create_title)),
        ).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.common_cancel)).performClick()
        compose.waitForIdle()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        tab(R.string.home_drawer_navigation_title).assertIsSelected()
    }

    @Test
    fun listScrollsBehindBothDockIslandsAndLastConversationRemainsTappable() {
        val fixture = buildFixture(extraSessionCount = 24)
        coEvery { fixture.chatVm.openTaskConversation("extra-23") } returns true
        var opened = false
        compose.setContent {
            MuseTheme(darkTheme = false, themeId = "mono") {
                KoinIsolatedContext(fixture.app) {
                    HomeScreen(onOpenChat = { opened = true }, onOpenSettings = {})
                }
            }
        }
        val list = compose.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and
                SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
        )
        val groupTab = tab(R.string.home_tab_group_chat).fetchSemanticsNode().boundsInRoot
        val create = compose.onNodeWithContentDescription(compose.activity.getString(R.string.chat_new_session))
            .fetchSemanticsNode().boundsInRoot
        val viewport = list.fetchSemanticsNode().boundsInRoot
        assertTrue(groupTab.right < create.left)
        assertTrue(viewport.bottom > maxOf(groupTab.bottom, create.bottom))

        val lastIndex = list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey]("recent_extra-23")
        assertTrue(lastIndex >= 0)
        list.performScrollToIndex(lastIndex)
        val last = compose.onNodeWithText("附加对话 23")
        assertTrue(last.fetchSemanticsNode().boundsInRoot.bottom < minOf(groupTab.top, create.top))
        last.performTouchInput { click() }
        compose.runOnIdle { assertTrue(opened) }
    }

    @Test
    fun paperDarkThemeCapturesDarkContrast() {
        val fixture = buildFixture()
        compose.setContent {
            MuseTheme(darkTheme = true, themeId = "mono") {
                KoinIsolatedContext(fixture.app) {
                    Surface {
                        HomeScreen(onOpenSettings = {})
                    }
                }
            }
        }
        compose.waitForIdle()
        capture("paper-dark")
    }

    @Test
    fun oceanLightThemeCapturesNonGreenAccent() {
        val fixture = buildFixture()
        compose.setContent {
            MuseTheme(darkTheme = false, themeId = "ocean") {
                KoinIsolatedContext(fixture.app) {
                    Surface {
                        HomeScreen(onOpenSettings = {})
                    }
                }
            }
        }
        compose.waitForIdle()
        capture("ocean-light")
    }

    @Test
    fun oceanDarkThemeCapturesNonGreenDarkContrast() {
        val fixture = buildFixture()
        compose.setContent {
            MuseTheme(darkTheme = true, themeId = "ocean") {
                KoinIsolatedContext(fixture.app) {
                    Surface {
                        HomeScreen(onOpenSettings = {})
                    }
                }
            }
        }
        compose.waitForIdle()
        capture("ocean-dark")
    }

    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    @Test
    fun narrowLargeTextBottomTabsStayReadable() {
        val fixture = buildFixture()
        compose.setContent {
            MuseTheme(darkTheme = false, themeId = "ocean", fontSizeScale = "large") {
                KoinIsolatedContext(fixture.app) {
                    Surface {
                        HomeScreen(onOpenSettings = {})
                    }
                }
            }
        }
        compose.waitForIdle()
        tab(R.string.home_drawer_navigation_title).assertIsSelected()
        tab(R.string.home_classic_tab_bot).assertExists()
        tab(R.string.home_tab_group_chat).assertExists()
        capture("narrow-large")
    }

    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    @Test
    fun narrowLargeTextHeaderCentersStayClearOfFixedButtons() = mockkObject(GlobalContext) {
        val fixture = buildFixture(builtInAssistantName = "用于测试窄屏大字布局的超长助手名称")
        every { GlobalContext.getOrNull() } returns fixture.app.koin
        compose.setContent {
            MuseTheme(darkTheme = false, themeId = "mono", fontSizeScale = "1.6") {
                KoinIsolatedContext(fixture.app) {
                    HomeScreen(onOpenSettings = {})
                }
            }
        }
        val buttons = headerButtonBounds()
        assertHeaderCenter(CLASSIC_HOME_WORDMARK_TAG, buttons)

        tab(R.string.home_classic_tab_bot).performClick().assertIsSelected()
        assertEquals(buttons, headerButtonBounds())
        val avatar = assertHeaderCenter(AGENT_HEADER_AVATAR_TAG, buttons)
        val name = assertHeaderCenter(AGENT_HEADER_NAME_TAG, buttons)
        val expectedAvatarSize = with(compose.density) { 65.dp.toPx() }
        assertEquals(expectedAvatarSize, avatar.width, 1f)
        assertEquals(expectedAvatarSize, avatar.height, 1f)
        assertTrue(name.top < avatar.bottom)

        tab(R.string.home_tab_group_chat).performClick().assertIsSelected()
        assertEquals(buttons, headerButtonBounds())
        assertHeaderCenter(CLASSIC_HOME_WORDMARK_TAG, buttons)
    }

    @Test
    fun classicProfilePhoneUsesRegisteredRouteAndReturnsOnce() = mockkObject(GlobalContext) {
        val fixture = buildFixture(phaseFour = true)
        every { GlobalContext.getOrNull() } returns fixture.app.koin
        val bot = fixture.app.koin.get<AgentBotViewModel>()
        val shell = mockk<MiniPhoneShellViewModel>(relaxed = true) {
            every { uiState } returns MutableStateFlow(ShellUiState())
        }
        fixture.app.koin.loadModules(listOf(module { single { shell } }))
        lateinit var nav: NavHostController
        compose.setContent {
            MuseTheme {
                KoinIsolatedContext(fixture.app) {
                    val controller = rememberNavController()
                    nav = controller
                    NavHost(controller, startDestination = HomeRoute) {
                        chatNavGraph(controller, fixture.chatVm)
                    }
                }
            }
        }
        tab(R.string.home_classic_tab_bot).performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("profile-return-draft")
        val home = compose.runOnIdle {
            assertEquals("profile-return-draft", bot.composer.value.text)
            checkNotNull(nav.currentBackStackEntry)
        }
        compose.onNodeWithText("小聆").performClick()
        val phone = compose.onNodeWithText(label(R.string.home_miniphone_cd))
        if (FeatureFlags.MINI_PHONE_PROFILE_ENTRY) {
            phone.performScrollTo().assertIsDisplayed().performClick()
            compose.onNodeWithTag("mp-status-clock", useUnmergedTree = true).assertExists()
            compose.runOnIdle {
                assertTrue(nav.currentDestination?.hasRoute<MiniPhoneRoute>() == true)
                assertTrue(nav.previousBackStackEntry === home)
                compose.activity.onBackPressedDispatcher.onBackPressed()
            }
            phone.performScrollTo().assertIsDisplayed()
        } else {
            phone.assertDoesNotExist()
        }
        compose.runOnIdle {
            assertTrue(nav.currentBackStackEntry === home)
            assertEquals(BUILT_IN_ASSISTANT_ID, bot.composer.value.botId)
            assertEquals("profile-return-draft", bot.composer.value.text)
        }
        compose.onNodeWithContentDescription(label(R.string.action_back)).performClick()
        tab(R.string.home_classic_tab_bot).assertIsSelected()
        compose.onNode(hasSetTextAction() and hasText("profile-return-draft")).assertExists()
        verify(exactly = 0) { bot.confirmMessageHandoff(any()) }
    }

    @Test
    fun classicAgentComposeShortcutFocusesTheCurrentConversation() = mockkObject(GlobalContext) {
        val fixture = buildFixture(phaseFour = true)
        every { GlobalContext.getOrNull() } returns fixture.app.koin
        compose.setContent {
            MuseTheme {
                KoinIsolatedContext(fixture.app) { HomeScreen(onOpenSettings = {}) }
            }
        }

        tab(R.string.home_classic_tab_bot).performClick()
        compose.onNodeWithContentDescription(label(R.string.classic_home_compose_agent_message)).performClick()
        compose.onNode(hasSetTextAction()).assertIsFocused()
        verify(exactly = 0) { fixture.chatVm.createNewSession(onReady = any()) }
    }

    @Test
    fun classicAgentProfileReturnsToAgentAndOpensRealConfigurationActions() = mockkObject(GlobalContext) {
        val fixture = buildFixture(phaseFour = true)
        every { GlobalContext.getOrNull() } returns fixture.app.koin
        val destinations = mutableListOf<Pair<AgentProfileDestination, String>>()
        val groups = mutableListOf<String>()
        compose.setContent {
            MuseTheme(darkTheme = false, themeId = "mono") {
                KoinIsolatedContext(fixture.app) {
                    HomeScreen(
                        onOpenSettings = {},
                        onOpenGroupChat = { groups += it },
                        onOpenAgentProfileDestination = { destination, id -> destinations += destination to id },
                    )
                }
            }
        }
        tab(R.string.home_classic_tab_bot).performClick()
        compose.waitForIdle()
        capture("phase4-agent-classic-light")
        compose.onNodeWithText("小聆").performClick()
        compose.onNodeWithText("Test assistant model").assertExists()
        val computer = onlineProfileComputer().performScrollTo().assertIsDisplayed()
        tab(R.string.home_classic_tab_bot).assertDoesNotExist()
        capture("phase4-profile-light")
        computer.performClick()
        val environmentSheet = hasAnyAncestor(isDialog())
        compose.onNode(environmentSheet and hasText(label(R.string.agent_profile_local))).assertExists()
        compose.onNode(environmentSheet and hasText(label(R.string.compute_node_section_title))).assertExists()
        closeSheet()

        val phone = compose.onNodeWithText(label(R.string.home_miniphone_cd))
        if (FeatureFlags.MINI_PHONE_PROFILE_ENTRY) {
            phone.performScrollTo().assertIsDisplayed().performClick()
            compose.runOnIdle {
                assertEquals(listOf(AgentProfileDestination.MINI_PHONE to BUILT_IN_ASSISTANT_ID), destinations)
            }
        } else {
            phone.assertDoesNotExist()
        }
        val shortcuts = listOf(
            R.string.channel_page_title to AgentProfileDestination.CHANNELS,
            R.string.section_mcp to AgentProfileDestination.MCP,
        )
        for ((resource, destination) in shortcuts) {
            compose.onNodeWithText(label(resource)).performScrollTo().performClick()
            assertEquals(destination to BUILT_IN_ASSISTANT_ID, destinations.last())
        }
        compose.onNodeWithText(label(R.string.agent_profile_memory)).performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.knowledge_title)).performClick()
        assertEquals(AgentProfileDestination.KNOWLEDGE to BUILT_IN_ASSISTANT_ID, destinations.last())
        compose.onNodeWithText(label(R.string.agent_profile_extensions)).performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.agent_profile_assistant_extensions)).performClick()
        assertEquals(AgentProfileDestination.EXTENSIONS to BUILT_IN_ASSISTANT_ID, destinations.last())
        compose.onNodeWithText(label(R.string.agent_profile_permissions)).performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.settings_nav_approval)).performClick()
        assertEquals(AgentProfileDestination.APPROVALS to BUILT_IN_ASSISTANT_ID, destinations.last())
        compose.onNodeWithText(label(R.string.agent_profile_persona)).performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.user_persona_use_global)).assertExists()
        closeSheet()
        compose.onNodeWithText(label(R.string.agent_profile_model_routing)).performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.agent_hub_route_foreground)).assertExists()
        closeSheet()
        compose.onNodeWithContentDescription(label(R.string.action_back)).performClick()
        tab(R.string.home_classic_tab_bot).assertIsSelected()

        tab(R.string.home_tab_group_chat).performClick()
        compose.waitForIdle()
        capture("phase4-group-list-light")
        compose.onNodeWithText("设计讨论").performClick()
        assertEquals(listOf("group"), groups)
    }

    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    @Test
    fun drawerAgentProfileReturnsToConversationAndDrawerAtLargeText() = mockkObject(GlobalContext) {
        val fixture = buildFixture(HomeLayoutMode.DRAWER, phaseFour = true)
        every { GlobalContext.getOrNull() } returns fixture.app.koin
        var inboxOpened = false
        compose.setContent {
            MuseTheme(darkTheme = true, themeId = "mono", fontSizeScale = "large") {
                KoinIsolatedContext(fixture.app) {
                    HomeScreen(onOpenSettings = {}, onOpenAgentInbox = { inboxOpened = true })
                }
            }
        }
        compose.waitForIdle()
        val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val avatarBounds = compose.onNodeWithTag(AGENT_HEADER_AVATAR_TAG, useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val nameBounds = compose.onNodeWithTag(AGENT_HEADER_NAME_TAG, useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(AGENT_HEADER_AVATAR_TAG, screen.center.x, avatarBounds.center.x, 1f)
        assertEquals(AGENT_HEADER_NAME_TAG, screen.center.x, nameBounds.center.x, 1f)
        capture("phase4-agent-drawer-dark-large")
        compose.onNodeWithText("小聆").performClick()
        onlineProfileComputer().performScrollTo().assertIsDisplayed()
        capture("phase4-profile-dark-large")
        compose.onNodeWithText(label(R.string.agent_profile_permissions)).performScrollTo().assertIsDisplayed()
        capture("phase4-profile-config-dark-large")
        back()
        compose.onNodeWithText("小聆").assertExists()
        compose.onNodeWithContentDescription(label(R.string.daily_briefing_open_drawer_unread)).performClick()
        compose.onNodeWithText(label(R.string.action_more)).performClick()
        compose.onNodeWithText(label(R.string.native_drawer_inbox)).performClick()
        assertTrue(inboxOpened)
    }

    private fun onlineProfileComputer() = compose.onNode(
        hasText(compose.activity.getString(R.string.agent_profile_computer, "小聆")) and
            hasText("${label(R.string.agent_profile_cloud_live)} · 工作节点"),
    )

    private fun label(id: Int): String = compose.activity.getString(id)

    private fun closeSheet() {
        compose.runOnIdle {
            val sheet = requireNotNull(ShadowDialog.getLatestDialog() as? ComponentDialog)
            sheet.onBackPressedDispatcher.onBackPressed()
        }
        compose.waitForIdle()
    }

    private fun back() {
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun tab(resource: Int) =
        compose.onNode(hasText(compose.activity.getString(resource)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))

    private fun headerButtonBounds(): List<Rect> = listOf(
        R.string.home_settings_cd,
        R.string.home_drawer_global_search,
        R.string.action_more,
    ).map { compose.onNodeWithContentDescription(label(it)).fetchSemanticsNode().boundsInRoot }

    private fun assertHeaderCenter(tag: String, buttons: List<Rect>): Rect {
        val (settings, search, more) = buttons
        val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val node = compose.onNodeWithTag(tag, useUnmergedTree = true).assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        assertEquals(tag, screen.center.x, node.center.x, 1f)
        assertEquals(settings.top, search.top, 0f)
        assertEquals(search.top, more.top, 0f)
        assertTrue("$tag stays clear of settings", node.left > settings.right)
        assertTrue("$tag stays clear of search", node.right < search.left)
        return node
    }

    private fun capture(name: String) {
        val dir = System.getenv("MUSE_HOME_CAPTURE_DIR")?.let(::File) ?: return
        compose.runOnIdle {
            val content = compose.activity.findViewById<View>(android.R.id.content)
            val bitmap = Bitmap.createBitmap(content.width, content.height, Bitmap.Config.ARGB_8888)
            content.draw(Canvas(bitmap))
            dir.mkdirs()
            File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
