package io.zer0.muse.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.channel.ChannelManager
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.FolderEntity
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.skill.SkillRepository
import io.zer0.muse.mcp.McpRegistry
import io.zer0.muse.ui.chat.ChatSessionState
import io.zer0.muse.ui.chat.ChatConversationMenuState
import io.zer0.muse.ui.chat.ChatUiState
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.chat.ConversationListActions
import io.zer0.muse.ui.navigation.FolderDetailRoute
import io.zer0.muse.ui.navigation.assistantNavGraph
import io.zer0.muse.ui.navigation.chatNavGraph
import io.zer0.muse.ui.navigation.openDrawerDestination
import io.zer0.muse.ui.navigation.settingsNavGraph
import io.zer0.muse.ui.screen.DrawerHomeCanvas
import io.zer0.muse.ui.screen.DrawerConversationActions
import io.zer0.muse.ui.screen.DrawerHomeNavigationOverlay
import io.zer0.muse.ui.screen.DrawerResumeMotion
import io.zer0.muse.ui.screen.drawerHomeCanvasShift
import io.zer0.muse.ui.screen.drawerTools
import io.zer0.muse.ui.screen.rememberDrawerResumeMotion
import io.zer0.muse.ui.theme.MuseDrawerSizes
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w390dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DrawerNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun light() = showDrawer("light")

    @Test fun dark() = showDrawer("dark")

    @Test fun searchAndConversationMenuHaveIndependentAdjacentTouchTargets() {
        val menu = ChatConversationMenuState()
        var searches = 0
        compose.setContent { MuseTheme { DrawerConversationActions(menu) { searches++ } } }
        val search = compose.onNodeWithContentDescription(label(R.string.home_drawer_global_search))
        val more = compose.onNodeWithContentDescription(label(R.string.chat_top_menu_cd))
        val left = search.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val right = more.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(left.right, right.left, 1f)
        assertEquals(left.width, right.width, 1f)
        assertTrue(left.width >= with(compose.density) { MuseIconSizes.touchTarget.toPx() })
        search.performClick()
        compose.runOnIdle {
            assertEquals(1, searches)
            assertTrue(!menu.visible.value)
        }
        more.performClick()
        compose.runOnIdle {
            assertEquals(1, searches)
            assertTrue(menu.visible.value)
        }
    }

    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    @Test
    fun narrowLargeText() = showDrawer("narrow-large")

    @Test fun primaryDestinationsAndEveryAssistantUseTheirOwnNavigationCallbacks() {
        showDrawer("destinations")
        val pinned = compose.onNodeWithText("小聆").assertIsDisplayed().assertIsSelected()
        val groups = compose.onNodeWithText(label(R.string.home_drawer_mode_groups))
        assertTrue(groups.fetchSemanticsNode().boundsInRoot.bottom <= pinned.fetchSemanticsNode().boundsInRoot.top)
        val primaryEntries = listOf(
            R.string.home_drawer_mode_groups to "onSelectGroupChats",
            R.string.settings_screen_memory_notification to "onOpenMemory",
            R.string.home_drawer_hub_knowledge to "onOpenKnowledgeBase",
            R.string.home_drawer_hub_notes to "onOpenQuickNotes",
            R.string.home_drawer_hub_translate to "onOpenQuickTranslate",
        )
        for ((resource, expected) in primaryEntries) {
            compose.onNodeWithText(label(resource)).performClick()
            compose.onNodeWithText(expected).assertExists()
            back()
        }
        compose.onNodeWithText(label(R.string.media_studio_title)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.action_more)).performClick()
        val expandedEntries = listOf(
            R.string.media_studio_title to "onOpenMediaStudio",
            R.string.native_drawer_inbox to "onOpenAgentInbox",
            R.string.home_drawer_hub_workspace to "onOpenWorkspace",
            R.string.home_drawer_hub_artifacts to "onOpenArtifactCenter",
            R.string.home_drawer_hub_schedules to "onOpenScheduledTasks",
        )
        for ((resource, expected) in expandedEntries) {
            compose.onNode(hasScrollAction()).performScrollToNode(hasText(label(resource)))
            compose.onNodeWithText(label(resource)).performClick()
            compose.onNodeWithText(expected).assertExists()
            back()
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(label(R.string.action_collapse)))
        compose.onNodeWithText(label(R.string.action_collapse)).performClick()
        compose.onNodeWithText(label(R.string.media_studio_title)).assertDoesNotExist()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("小聆"))
        compose.onNodeWithText("小聆").assertIsSelected()
        compose.onNodeWithText("小聆").performClick()
        compose.onNodeWithText("assistant:default").assertExists()
        back()
        val lastAssistant = "助手 24"
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(lastAssistant))
        compose.onNodeWithText(lastAssistant).performClick()
        compose.onNodeWithText("assistant:fixture-24").assertExists()
    }

    @Config(qualifiers = "zh-rCN-w320dp-h320dp-mdpi")
    @Test fun favoritesIsARegularShortcutOnSmallScreensAndReturnsToTheDrawer() {
        showDrawer("small-favorites")
        val drawerList = compose.onNode(hasScrollAction())
        val favoritesLabel = label(R.string.settings_assistant_favorites)
        val favorites = compose.onNodeWithText(favoritesLabel)
        val knowledge = compose.onNodeWithText(label(R.string.home_drawer_hub_knowledge))
        val notes = compose.onNodeWithText(label(R.string.home_drawer_hub_notes))

        drawerList.performScrollToNode(hasText(favoritesLabel))
        favorites.assertIsDisplayed()
        val favoriteY = favorites.fetchSemanticsNode().positionInRoot.y
        assertTrue(knowledge.fetchSemanticsNode().positionInRoot.y < favoriteY)
        assertTrue(favoriteY < notes.fetchSemanticsNode().positionInRoot.y)
        favorites.performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.favorites_title, 0)).assertIsDisplayed()

        compose.onNodeWithContentDescription(label(R.string.action_back)).performClick()
        favorites.assertIsDisplayed()
        drawerList.performScrollToNode(hasText("小聆"))
        compose.onNodeWithText("小聆").assertIsDisplayed()
    }

    @Test fun favoritesIsHiddenWithoutAHandler() {
        showDrawer("no-favorites-handler")
        compose.onNodeWithText(label(R.string.settings_assistant_favorites)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.home_drawer_hub_knowledge)).performClick()
        compose.onNodeWithText("onOpenKnowledgeBase").assertExists()
    }

    @Test fun drawerHeaderDropsDuplicateWorkMenuAndKeepsSearch() {
        showDrawer("no-assistants")
        compose.onNodeWithText("小聆").assertDoesNotExist()
        compose.onNodeWithText(label(R.string.drawer_assistants_title)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.home_drawer_mode_agent)).assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.drawer_work_menu)).assertDoesNotExist()
        compose.onNodeWithContentDescription(label(R.string.classic_home_search_sessions)).performClick()
        compose.onNode(hasSetTextAction()).assertExists()
        compose.onNodeWithText(label(R.string.drawer_assistants_title)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.home_drawer_mode_agent)).assertDoesNotExist()
    }

    private val services = koinApplication {
        modules(
            module {
                single { mockk<ChannelManager> { every { channels } returns MutableStateFlow(emptyList()) } }
                single {
                    mockk<McpRegistry> {
                        every { servers } returns MutableStateFlow(emptyList())
                        every { serverStatuses } returns MutableStateFlow(emptyMap())
                    }
                }
                single { mockk<SkillRepository> { every { observeAll } returns flowOf(emptyList()) } }
                single {
                    mockk<io.zer0.muse.data.SettingsRepository> {
                        every { homeSummariesFlow } returns flowOf(emptyList())
                        every { dailyBriefingsFlow } returns flowOf(emptyList())
                    }
                }
                single {
                    io.zer0.muse.devicecontext.DeviceContextStore(mockk(relaxed = true), mockk(relaxed = true))
                }
            },
        )
    }
    private val chats = mockk<ChatViewModel> {
        every { state } returns MutableStateFlow(
            ChatUiState(
                sessionState = ChatSessionState(folders = listOf(FolderEntity("project", "写作素材"))),
                isFavoritesLoading = false,
            ),
        )
    }
    private val visits = mutableListOf<String>()
    private fun label(id: Int) = compose.activity.getString(id)
    private fun back() = compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }

    @Test fun inlineMoreExpandsSecondaryShortcutsWithoutOpeningSeparatePage() {
        showDrawer("tools")
        compose.onNodeWithText(label(R.string.home_drawer_hub_workspace)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.action_more)).performClick()
        compose.onNodeWithText(label(R.string.home_drawer_hub_title)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.home_drawer_hub_workspace)).performClick()
        compose.onNodeWithText("onOpenWorkspace").assertExists()
        back()
        compose.onNodeWithText(label(R.string.home_drawer_hub_workspace)).assertExists()
        compose.onNodeWithText(label(R.string.action_collapse)).performClick()
        compose.onNodeWithText(label(R.string.home_drawer_hub_workspace)).assertDoesNotExist()
        compose.onNodeWithText("周末的徒步计划").assertIsSelected()
    }

    @Test fun returningFromAnOffscreenConversationRestoresTheSelectionAndScroll() {
        showDrawer("restore")
        val row = "Scroll target 40"
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(row))
        compose.onNodeWithText(row).performClick()
        compose.onNodeWithText("session:40").assertExists()
        back()
        compose.onNodeWithText(row).assertIsSelected()
        compose.onNodeWithText("周末的徒步计划").assertDoesNotExist()
    }

    @Test fun searchKeepsQueryAcrossDetailAndGlobalSearchAndClearsOnBack() {
        showDrawer("search")
        compose.onNodeWithContentDescription(label(R.string.classic_home_search_sessions)).performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("周六")
        compose.onNodeWithText("读书摘记").assertDoesNotExist()
        compose.onNodeWithText("周末的徒步计划").performClick()
        compose.onNodeWithText("session:travel").assertExists()
        back()
        compose.onNodeWithText("周六").assertExists()
        compose.onNodeWithText(label(R.string.home_drawer_global_search)).performClick()
        compose.onNodeWithText("query:周六").assertExists()
        back()
        compose.onNodeWithContentDescription(label(R.string.action_back)).performClick()
        compose.onNodeWithText("读书摘记").assertExists()
    }

    @Test fun drawerSearchReceivesFocusAndReturnsToItsButtonOnBack() {
        showDrawer("focus")
        val search = compose.onNodeWithContentDescription(label(R.string.classic_home_search_sessions))
        search.assertIsFocused()
        search.performClick()
        compose.onNode(hasSetTextAction()).assertIsFocused()
        back()
        search.assertIsFocused()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test fun newFolderSettingsAndNewChatUseTheirOwnActions() {
        showDrawer("controls")
        compose.onNode(hasScrollAction()).performScrollToNode(hasContentDescription(label(R.string.chat_list_new_folder)))
        compose.onNodeWithContentDescription(label(R.string.chat_list_new_folder)).performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("摄影")
        compose.onNodeWithText(label(R.string.chat_list_create)).performClick()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("写作素材"))
        compose.onNodeWithText("写作素材").performClick()
        compose.onNodeWithText(label(R.string.folder_detail_add_existing)).assertExists()
        back()
        compose.onNodeWithContentDescription(label(R.string.home_drawer_settings)).performClick()
        back()
        compose.onNodeWithText(label(R.string.home_drawer_mode_new_task)).performClick()
        compose.runOnIdle {
            assertEquals(listOf("new-folder:摄影", "folder:project", "settings", "new-chat"), visits)
        }
    }

    @Test fun cancelledPredictiveCloseKeepsFocusInTheDrawer() {
        showDrawer("predictive-cancel")
        val search = compose.onNodeWithContentDescription(label(R.string.classic_home_search_sessions))
        search.assertIsFocused()

        compose.runOnIdle {
            val dispatcher = compose.activity.onBackPressedDispatcher
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(0f, 0f, 0.65f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(0f, 0f, 0.3f, BackEventCompat.EDGE_LEFT))
        }
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.dispatchOnBackCancelled() }

        search.assertIsFocused()
        compose.onNodeWithContentDescription(label(R.string.home_drawer_close_cd)).assertExists()
    }

    @Test fun closingDrawerLetsTheFirstTouchReachTheCanvas() {
        showDrawer("exit-touch")
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithContentDescription(label(R.string.home_drawer_close_cd)).performClick()
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.advanceTimeByFrame()
            compose.onRoot().performTouchInput { click(center) }
            compose.runOnIdle { assertEquals(listOf("canvas-touch"), visits) }
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun originalOpenerPositionStillWorksDuringDrawerExit() {
        showDrawer("reopen-touch")
        back()
        val close = compose.onNodeWithContentDescription(label(R.string.home_drawer_close_cd))
        val openerCenter = compose.onNodeWithTag("drawer-opener").fetchSemanticsNode().boundsInRoot.center
        compose.onRoot().performTouchInput { click(openerCenter) }
        close.assertExists()

        compose.mainClock.autoAdvance = false
        try {
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.mainClock.advanceTimeBy(60)
            compose.onRoot().performTouchInput { click(openerCenter) }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        close.assertExists()
        compose.runOnIdle { assertEquals(listOf("canvas-open", "canvas-open"), visits) }
        assertFullyOpen()
    }

    private lateinit var observedMotion: DrawerResumeMotion

    private fun assertFullyOpen() {
        val panel = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.PaneTitle))
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val bounds = panel.fetchSemanticsNode().boundsInRoot
        compose.runOnIdle { assertEquals(1f, observedMotion.openness.value, 0.001f) }
        assertEquals(root.left, bounds.left, 1f)
        assertEquals(root.width * MuseDrawerSizes.widthFraction, bounds.width, 1f)
        compose.onNodeWithContentDescription(label(R.string.classic_home_search_sessions)).assertIsDisplayed().assertIsFocused()
        compose.onNodeWithText(label(R.string.home_drawer_mode_groups)).assertIsDisplayed()
    }

    @Test fun arrowCloseAndRapidReopenKeepsPanelAndHitTargetsTogether() {
        showDrawer("reopen-touch")
        back()
        val opener = compose.onNodeWithTag("drawer-opener").fetchSemanticsNode().boundsInRoot.center
        val close = compose.onNodeWithContentDescription(label(R.string.home_drawer_close_cd))
        val search = compose.onNodeWithContentDescription(label(R.string.classic_home_search_sessions))
        compose.onRoot().performTouchInput { click(opener) }
        assertFullyOpen()
        for (delay in listOf(60L, 75L, 80L, 91L, 280L)) {
            compose.mainClock.autoAdvance = false
            try {
                close.performTouchInput { click() }
                compose.mainClock.advanceTimeBy(delay, ignoreFrameDuration = true)
                compose.onRoot().performTouchInput { click(opener) }
            } finally {
                compose.mainClock.autoAdvance = true
            }
            close.assertExists()
            assertFullyOpen()
            compose.mainClock.advanceTimeBy(1000)
            assertFullyOpen()
            compose.mainClock.advanceTimeBy(4000)
            assertFullyOpen()
            val before = visits.toList()
            compose.onRoot().performTouchInput { click(opener) }
            search.performTouchInput { click() }
            compose.onNode(hasSetTextAction()).assertIsFocused()
            back()
            compose.runOnIdle { assertEquals(before, visits) }
        }
        compose.onNodeWithText(label(R.string.home_drawer_mode_groups)).performTouchInput { click() }
        compose.onNodeWithText("onSelectGroupChats").assertExists()
        compose.runOnIdle { assertEquals(List(6) { "canvas-open" } + "onSelectGroupChats", visits) }
    }

    private fun showDrawer(variant: String) {
        val captureWithBriefing = variant in setOf("light", "dark", "narrow-large")
        val now = System.currentTimeMillis()
        compose.setContent {
            MuseTheme(darkTheme = variant == "dark", fontSizeScale = if (variant in setOf("narrow-large", "small-favorites")) "large" else "medium") {
                val nav = rememberNavController()
                KoinIsolatedContext(services) {
                    NavHost(nav, startDestination = "drawer") {
                        settingsNavGraph(nav, chats)
                        chatNavGraph(nav, chats)
                        assistantNavGraph(nav, chats)
                        composable("destination") { Text(visits.last()) }
                        composable("drawer") {
                            fun visit(value: String) {
                                visits += value
                                nav.navigate("destination")
                            }
                            Surface {
                                BoxWithConstraints(Modifier.fillMaxSize()) {
                                    var visible by rememberSaveable { mutableStateOf(true) }
                                    var query by rememberSaveable { mutableStateOf("") }
                                    var currentSession by rememberSaveable { mutableStateOf("travel") }
                                    val motion = rememberDrawerResumeMotion(visible, !visible) { visible = true }
                                    observedMotion = motion
                                    if (variant == "exit-touch") {
                                        Box(Modifier.fillMaxSize().clickable(enabled = !visible) { visits += "canvas-touch" })
                                    } else if (variant == "reopen-touch") {
                                        Box(
                                            Modifier.fillMaxSize().drawerHomeCanvasShift(
                                                motion, LocalLayoutDirection.current, MuseMotion.isReducedMotion(),
                                            ),
                                        ) {
                                            Box(
                                                Modifier.padding(MusePaddings.screen)
                                                    .size(MuseIconSizes.touchTarget)
                                                    .testTag("drawer-opener")
                                                    .clickable {
                                                        visits += "canvas-open"
                                                        visible = true
                                                    },
                                            )
                                        }
                                    } else if (!visible) {
                                        Text("session:$currentSession")
                                    }
                                    DrawerHomeNavigationOverlay(
                                        drawerMotion = motion,
                                        resumedTitleId = currentSession, visible = visible, drawerWidth = maxWidth * MuseDrawerSizes.widthFraction,
                                        latestBriefingDate = "2026-12-10".takeIf { captureWithBriefing },
                                        briefingUnread = captureWithBriefing,
                                        onOpenBriefing = { visit("briefing") },
                                        assistants = if (variant == "no-assistants") {
                                            emptyList()
                                        } else {
                                            listOf(AssistantEntity(id = "default", name = "小聆")) +
                                                if (variant == "destinations") {
                                                    (1..24).map {
                                                        AssistantEntity(id = "fixture-$it", name = "助手 $it", enabled = it != 24)
                                                    }
                                                } else {
                                                    emptyList()
                                                }
                                        },
                                        activeAssistantId = if (variant == "destinations") "default" else null,
                                        onOpenAssistant = { visit("assistant:${it.id}") },
                                        activeCanvas = DrawerHomeCanvas.TASK,
                                        currentSessionId = currentSession, openingConversation = false,
                                        sessionsLoading = false, sessionsError = null, onRetrySessions = { visit("retry") },
                                        sessions = listOf(
                                            SessionEntity("travel", "周末的徒步计划", 1, now, "再查一下周六的天气", pinned = true),
                                            SessionEntity("notes", "读书摘记", 1, 3, "第三章值得再读一次"),
                                            SessionEntity("draft", "调整访谈提纲", 1, 2),
                                            SessionEntity("map", "城市散步路线", 1, 1),
                                        ) + if (variant == "restore") {
                                            (1..40).map {
                                                SessionEntity(it.toString(), "Scroll target $it", 1, 1)
                                            }
                                        } else {
                                            emptyList()
                                        },
                                        folders = listOf(FolderEntity("project", "写作素材")), searchQuery = query,
                                        onSearchQueryChange = { query = it }, onClose = { visible = false },
                                        onCreateNewTask = { visit("new-chat") },
                                        onOpenGlobalSearch = { visit("query:$query") },
                                        tools = {
                                            drawerTools(
                                                activeCanvas = DrawerHomeCanvas.TASK,
                                                onSelectAgent = { visit("onSelectAgent") },
                                                onSwitchAssistant = { visit("onSwitchAssistant") },
                                                onSelectGroupChats = { visit("onSelectGroupChats") },
                                                onOpenAssistants = { visit("onOpenAssistants") },
                                                onOpenAgentInbox = { visit("onOpenAgentInbox") },
                                                onOpenCollaboration = { visit("onOpenCollaboration") },
                                                onOpenScheduledTasks = { visit("onOpenScheduledTasks") },
                                                onOpenKnowledgeBase = { visit("onOpenKnowledgeBase") },
                                                onOpenMemory = { visit("onOpenMemory") },
                                                onOpenQuickNotes = { visit("onOpenQuickNotes") },
                                                onOpenArtifactCenter = { visit("onOpenArtifactCenter") },
                                                onOpenWorkspace = { visit("onOpenWorkspace") },
                                                onOpenMediaStudio = { visit("onOpenMediaStudio") },
                                                onOpenQuickTranslate = { visit("onOpenQuickTranslate") },
                                                onOpenSkills = { visit("onOpenSkills") },
                                                onOpenPromptTemplateManager = { visit("onOpenPromptTemplateManager") },
                                                onOpenMiniPhone = { visit("onOpenMiniPhone") },
                                                onOpenArchivedChats = { visit("onOpenArchivedChats") },
                                                onOpenArchivedGroupChats = { visit("onOpenArchivedGroupChats") },
                                                onOpenRecentlyDeleted = { visit("onOpenRecentlyDeleted") },
                                                onOpenDrawerDestination = (nav::openDrawerDestination)
                                                    .takeUnless { variant == "no-favorites-handler" },
                                            )
                                        },
                                        onOpenFolder = { id ->
                                            visits += "folder:$id"
                                            nav.navigate(FolderDetailRoute(id))
                                        },
                                        onCreateFolder = {
                                            visits += "new-folder:$it"
                                            true
                                        }, onRenameFolder = { _, _ -> true },
                                        onMoveFolder = { _, _ -> true }, onDeleteFolder = { true },
                                        conversationActions = ConversationListActions(
                                            { _, _ -> true },
                                            { _, _ -> true },
                                            { _, _, _ -> true },
                                            { _, _ -> true },
                                            { true },
                                        ),
                                        onOpenSession = {
                                            currentSession = it
                                            visible = false
                                        },
                                        onOpenSettings = { visit("settings") },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        if (captureWithBriefing) {
            compose.onNodeWithText("周末行程已经整理好，地图上也标出了两条步行路线。").assertDoesNotExist()
            compose.onNodeWithText(label(R.string.daily_briefing_title)).assertExists()
            capture(variant)
            compose.onNode(hasScrollAction()).performScrollToNode(hasText(label(R.string.action_more)))
            compose.onNodeWithText(label(R.string.action_more)).performClick()
            capture("$variant-tools")
        } else {
            compose.onNodeWithText(label(R.string.home_summary_title)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.daily_briefing_title)).assertExists()
            if (variant == "destinations") {
                compose.onNodeWithText("小聆").assertIsSelected()
                capture("light-no-briefing")
            } else if (variant != "small-favorites") {
                compose.onNodeWithText("周末的徒步计划").assertExists()
            }
        }
    }

    private fun capture(name: String) {
        val directory = System.getenv("MUSE_DRAWER_CAPTURE_DIR") ?: return
        val bitmap = compose.runOnIdle {
            val content = compose.activity.findViewById<View>(android.R.id.content)
            Bitmap.createBitmap(content.width, content.height, Bitmap.Config.ARGB_8888).also {
                content.draw(Canvas(it))
            }
        }
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
