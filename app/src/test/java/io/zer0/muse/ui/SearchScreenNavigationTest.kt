package io.zer0.muse.ui

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.tools.SkillMediaToolsImpl
import io.zer0.muse.ui.chat.ChatHistoryResetRequest
import io.zer0.muse.ui.chat.ChatSessionState
import io.zer0.muse.ui.chat.ChatUiState
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.chat.homeShortcutCommands
import io.zer0.muse.ui.navigation.InstalledPluginRoute
import io.zer0.muse.ui.screen.LibraryHit
import io.zer0.muse.ui.screen.LibraryHitKind
import io.zer0.muse.ui.screen.SearchScreen
import io.zer0.muse.ui.screen.isExplicitSearchCommand
import io.zer0.muse.ui.screen.withoutShownPlugins
import io.zer0.muse.ui.settings.SettingsActionId
import io.zer0.muse.ui.settings.SettingsEntryAction
import io.zer0.muse.ui.settings.SettingsSearchRecord
import io.zer0.muse.ui.settings.ExpectedSetting
import io.zer0.muse.ui.settings.boundaryQueries
import io.zer0.muse.ui.settings.reviewedQueries
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SearchScreenNavigationTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun explicitCommandInputLeavesOrdinarySearchTextAndPathsAlone() {
        listOf("/", "/new", " /settings ", "/plugin with text").forEach {
            assertTrue(it, isExplicitSearchCommand(it))
        }
        listOf("", "new", "notes /draft", "/folder/topic", "/标题").forEach {
            assertFalse(it, isExplicitSearchCommand(it))
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun allBoundaryQueriesDispatchTheExpectedSettingOrStayEmpty() = exercise(boundaryQueries + reviewedQueries)

    @Test
    @Config(qualifiers = "en")
    fun globalResultsKeepTheReviewedEnglishControlsDistinct() = exercise(reviewedQueries)

    private fun exercise(queries: List<ExpectedSetting>) {
        val state = MutableStateFlow(ChatUiState(searchQuery = "默认深度思考", searchTab = 0))
        val viewModel = mockk<ChatViewModel>(relaxed = true)
        every { viewModel.state } returns state
        val opened = mutableListOf<SettingsSearchRecord>()
        var busy by mutableStateOf<SettingsActionId?>(null)
        compose.setContent {
            MaterialTheme {
                SearchScreen(
                    onBack = {},
                    onOpenSession = { false },
                    onOpenMessage = { _, _, _ -> false },
                    onConversationOpened = {},
                    onOpenKnowledge = { _, _ -> },
                    onOpenPlugin = {},
                    onOpenTask = {},
                    onOpenSetting = { opened += it },
                    settingsBusyAction = busy,
                    viewModel = viewModel,
                )
            }
        }
        for (expected in queries) {
            compose.runOnIdle {
                opened.clear()
                state.value = state.value.copy(searchQuery = expected.query)
            }
            val results = compose.onAllNodesWithTag("settings-global-result")
            if (expected.action == null) {
                results.assertCountEquals(0)
            } else {
                results[0].assertIsDisplayed().performClick()
                compose.runOnIdle { expected.checkHit(opened.single()) }
            }
        }
        compose.runOnIdle {
            state.value = state.value.copy(searchQuery = "检查更新")
            busy = SettingsActionId.CHECK_UPDATE
        }
        compose.onAllNodesWithTag("settings-global-result")[0].assertIsNotEnabled()
        val context = ApplicationProvider.getApplicationContext<Context>()
        compose.onNodeWithText(context.getString(R.string.search_tab_sessions)).performClick()
        compose.onNodeWithTag("settings-global-result").assertDoesNotExist()
    }

    @Test
    fun combinedResultsDeduplicateOnlyTheSamePluginKindAndInstance() {
        val external = LibraryHit(LibraryHitKind.EXTERNAL_PLUGIN, "fixture", "Reader", "")
        val imported = external.copy(kind = LibraryHitKind.PROVIDER_PLUGIN)
        val library = listOf(external, imported)
        assertEquals(library, library.withoutShownPlugins(emptySet()))
        assertEquals(listOf(imported), library.withoutShownPlugins(setOf(InstalledPluginRoute("fixture", false))))
        assertEquals(listOf(external), library.withoutShownPlugins(setOf(InstalledPluginRoute("fixture", true))))
    }

    @Test
    fun settingsSubpageIsSelectableFromTheSameResultsAsConversations() {
        val query = "launcher icon"
        val session = SessionEntity("launcher", "My launcher icon notes", 1L, 1L)
        val viewModel = mockk<ChatViewModel>(relaxed = true)
        every { viewModel.state } returns MutableStateFlow(
            ChatUiState(
                searchQuery = query,
                searchTab = 0,
                sessionState = ChatSessionState(sessions = listOf(session)),
            ),
        )
        val opened = mutableListOf<SettingsSearchRecord>()
        compose.setContent {
            MaterialTheme {
                SearchScreen(
                    onBack = {},
                    onOpenSession = { false },
                    onOpenMessage = { _, _, _ -> false },
                    onConversationOpened = {},
                    onOpenKnowledge = { _, _ -> },
                    onOpenPlugin = {},
                    onOpenTask = {},
                    onOpenSetting = { opened += it },
                    viewModel = viewModel,
                )
            }
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        compose.onNodeWithText(session.title).assertExists()
        compose.onAllNodesWithText(context.getString(R.string.settings_launcher_icon_title))[0].performClick()
        compose.runOnIdle {
            assertEquals(R.string.settings_launcher_icon_title, opened.single().titleRes)
            assertTrue(opened.single().action is SettingsEntryAction.Navigate)
        }
    }

    @Config(qualifiers = "zh-rCN")
    @Test
    fun emptyGlobalSearchShowsTheScopeAndAdvertisesOnlyAvailableCommands() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val state = MutableStateFlow(ChatUiState(sessionState = ChatSessionState(currentSessionId = "active")))
        val viewModel = mockk<ChatViewModel>(relaxed = true)
        every { viewModel.state } returns state
        every { viewModel.updateSearchQuery(any()) } answers {
            state.value = state.value.copy(searchQuery = firstArg())
        }
        val reset = ChatHistoryResetRequest("active", "recipient", "/reset")
        every { viewModel.executeSlashCommand("/reset", fromSearch = true, onResetRequested = any()) } answers {
            thirdArg<(ChatHistoryResetRequest) -> Unit>()(reset)
            true
        }
        val app = koinApplication {
            modules(module {
                single<SettingsRepository> { mockk(relaxed = true) }
                single<PluginManager> { mockk(relaxed = true) }
                single<SkillMediaToolsImpl> { mockk(relaxed = true) }
            })
        }
        var commandsAvailable by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                KoinIsolatedContext(app) {
                    SearchScreen(
                        onBack = {},
                        onOpenSession = { false },
                        onOpenMessage = { _, _, _ -> false },
                        onConversationOpened = {},
                        onOpenKnowledge = { _, _ -> },
                        onOpenPlugin = {},
                        onOpenTask = {},
                        viewModel = viewModel,
                        includeLibraryInAll = true,
                        shortcuts = if (commandsAvailable) homeShortcutCommands({}, {}, {}) else emptyList(),
                    )
                }
            }
        }
        val editor = compose.onNode(hasSetTextAction() and hasContentDescription(context.getString(R.string.global_search_scope)))
        val hint = compose.onNodeWithText(context.getString(R.string.global_search_commands_hint))
        val execute = compose.onNodeWithText(context.getString(R.string.search_command_run))
        editor.assertIsDisplayed()
        hint.assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.ui107_search_hint)).assertDoesNotExist()
        compose.runOnIdle { commandsAvailable = true }
        hint.assertIsDisplayed()

        editor.performTextReplacement("/")
        hint.assertDoesNotExist()
        execute.assertDoesNotExist()
        compose.onNodeWithText("/reset").performClick()
        verify(exactly = 0) { viewModel.executeSlashCommand(any(), any(), any()) }
        execute.performClick()
        compose.onNodeWithText(context.getString(R.string.slash_command_reset_confirm_title)).assertIsDisplayed()
        compose.onNodeWithText("本会话的所有消息都会永久删除，包括已收藏的消息。").assertIsDisplayed()
        verify(exactly = 0) { viewModel.confirmChatHistoryReset(any()) }
        compose.onNodeWithText(context.getString(R.string.common_clear)).performClick()
        verify(exactly = 1) { viewModel.confirmChatHistoryReset(reset) }
    }

    @Test
    fun conversationSearchKeepsItsLabelWhileHandlingChineseInputAndSingleEmptyStatus() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val state = MutableStateFlow(ChatUiState())
        val viewModel = mockk<ChatViewModel>(relaxed = true)
        every { viewModel.state } returns state
        every { viewModel.updateSearchQuery(any()) } answers {
            state.value = state.value.copy(searchQuery = firstArg())
        }
        every { viewModel.search() } returns null
        compose.setContent {
            MaterialTheme {
                SearchScreen(
                    onBack = {},
                    onOpenSession = { false },
                    onOpenMessage = { _, _, _ -> false },
                    onConversationOpened = {},
                    onOpenKnowledge = { _, _ -> },
                    onOpenPlugin = {},
                    onOpenTask = {},
                    viewModel = viewModel,
                )
            }
        }
        val field = compose.onNode(hasSetTextAction() and hasContentDescription(context.getString(R.string.command_palette_placeholder)))
        field.performTextReplacement("没有匹配的对话")
        field.assertIsDisplayed().performImeAction()
        val emptyStatus = compose.onAllNodesWithText(context.getString(R.string.search_no_result))
        compose.waitUntil { emptyStatus.fetchSemanticsNodes().isNotEmpty() }
        emptyStatus.assertCountEquals(1)
        compose.onNodeWithText(context.getString(R.string.search_try_other)).assertDoesNotExist()
        compose.onNodeWithContentDescription(context.getString(R.string.global_search_scope)).assertDoesNotExist()
        compose.runOnIdle { assertEquals("没有匹配的对话", state.value.searchQuery) }
    }

    @Test
    fun messageSearchDistinguishesDebounceRunningAndCompletedEmpty() {
        val state = MutableStateFlow(ChatUiState(searchQuery = "amber-2", searchTab = 1))
        val viewModel = mockk<ChatViewModel>(relaxed = true)
        every { viewModel.state } returns state
        var lookup = Job()
        var requests = 0
        every { viewModel.searchMessageContent() } answers {
            requests++
            state.value = state.value.copy(isSearchingMessages = true)
            lookup
        }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme {
                SearchScreen(
                    onBack = {},
                    onOpenSession = { false },
                    onOpenMessage = { _, _, _ -> false },
                    onConversationOpened = {},
                    onOpenKnowledge = { _, _ -> },
                    onOpenPlugin = {},
                    onOpenTask = {},
                    viewModel = viewModel,
                )
            }
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        val noResults = context.getString(R.string.search_no_result)
        val searching = context.getString(R.string.search_searching)
        compose.mainClock.advanceTimeBy(48)
        compose.onNodeWithText(noResults).assertDoesNotExist()
        compose.onNodeWithText(searching).assertExists()
        compose.runOnIdle { assertEquals(0, requests) }

        compose.onNode(hasSetTextAction()).performImeAction()
        compose.mainClock.advanceTimeBy(48)
        compose.runOnIdle { assertEquals(1, requests) }
        compose.onNodeWithText(noResults).assertDoesNotExist()

        compose.runOnIdle {
            state.value = state.value.copy(isSearchingMessages = false, messageSearchError = "Synthetic query failure")
            lookup.complete()
        }
        compose.mainClock.advanceTimeBy(400)
        compose.onNodeWithText("Synthetic query failure").assertExists()
        compose.onNodeWithText(noResults).assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, requests) }

        compose.runOnIdle { lookup = Job() }
        compose.onNodeWithText(context.getString(R.string.common_retry)).performClick()
        compose.mainClock.advanceTimeBy(48)
        compose.runOnIdle {
            assertEquals(2, requests)
            state.value = state.value.copy(isSearchingMessages = false, messageSearchError = null)
            lookup.complete()
        }
        compose.mainClock.advanceTimeBy(48)
        compose.onNodeWithText(searching).assertDoesNotExist()
        compose.onNodeWithText(noResults).assertExists()
    }

    @Test
    fun resultSelectionKeepsTheQueryOpenOnFailureAndNavigatesOnRetry() {
        val result = SessionEntity("travel", "Travel plans", 1L, 1L)
        val state = ChatUiState(searchQuery = "travel", searchTab = 0, sessionState = ChatSessionState(sessions = listOf(result)))
        val viewModel = mockk<ChatViewModel>(relaxed = true)
        every { viewModel.state } returns MutableStateFlow(state)
        val firstOpen = CompletableDeferred<Boolean>()
        val attempts = mutableListOf<String>()
        var navigations = 0
        compose.setContent {
            MaterialTheme {
                SearchScreen(
                    onBack = {},
                    onOpenSession = { id ->
                        attempts += id
                        attempts.size > 1 || firstOpen.await()
                    },
                    onOpenMessage = { _, _, _ -> false },
                    onConversationOpened = { navigations++ },
                    onOpenKnowledge = { _, _ -> },
                    onOpenPlugin = {},
                    onOpenTask = {},
                    viewModel = viewModel,
                )
            }
        }
        val resultRow = compose.onNodeWithText(result.title)
        resultRow.performClick()
        resultRow.performClick()
        compose.runOnIdle {
            assertEquals(listOf(result.id), attempts)
            assertEquals(0, navigations)
        }

        firstOpen.complete(false)
        val context = ApplicationProvider.getApplicationContext<Context>()
        compose.onNodeWithText(context.getString(R.string.chat_open_session_failed)).assertExists()
        compose.onNodeWithText(state.searchQuery).assertExists()
        resultRow.performClick()
        compose.runOnIdle {
            assertEquals(listOf(result.id, result.id), attempts)
            assertEquals(1, navigations)
        }
    }
}
