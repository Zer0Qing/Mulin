package io.zer0.muse.ui

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.ui.chat.ChatSessionState
import io.zer0.muse.ui.chat.ChatUiState
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.screen.SearchScreen
import io.zer0.muse.ui.screen.isExplicitSearchCommand
import io.zer0.muse.ui.settings.SettingsEntryAction
import io.zer0.muse.ui.settings.SettingsSearchRecord
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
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
