package io.zer0.muse.ui.navigation

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.zer0.memory.runtime.ConversationMemoryAuthorization
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.ui.chat.ChatSessionState
import io.zer0.muse.ui.chat.ChatUiState
import io.zer0.muse.ui.chat.ChatViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ConversationSourceNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val chat = mockk<ChatViewModel>()
    private val empty = ChatUiState(sessionState = ChatSessionState(currentSessionId = "original"))
    private val state = MutableStateFlow(empty)
    private val results = mutableListOf<Boolean>()

    private val owner = AssistantEntity("assistant", "Fixture", createdAt = 41L)
    private var liveOwner = owner

    private fun showBriefing(checkAccess: suspend () -> Boolean = { true }) {
        coEvery { chat.briefingOwner("target") } answers { liveOwner }
        every { chat.state } returns state
        every { chat.composerRecipient() } answers { state.value.currentSessionId }
        compose.setContent {
            val nav = rememberNavController()
            NavHost(nav, startDestination = DailyBriefingRoute) {
                composable<DailyBriefingRoute> { entry ->
                    val scope = rememberCoroutineScope()
                    Text("Discuss", Modifier.clickable {
                        scope.launch {
                            results += nav.openBriefingDiscussion(entry, chat, "target", "question", checkAccess)
                        }
                    })
                }
                composable<ChatDetailRoute> { Text("Conversation") }
            }
        }
    }

    @Test fun occupiedComposerRejectsBeforeSelectingTargetOrWriting() {
        showBriefing()
        val occupied = listOf(
            empty.copy(hasDraft = true),
            empty.copy(input = "existing"),
            empty.copy(inputHistoryDraft = "history"),
            empty.copy(pendingImages = listOf("image")),
            empty.copy(pendingDocuments = listOf(mockk())),
            empty.copy(replyingTo = mockk()),
            empty.copy(replyQuoteOverride = "quote"),
            empty.copy(isStreaming = true),
            empty.copy(currentSessionId = "target", isSessionLocked = true),
        )
        for (original in occupied) {
            state.value = original
            compose.onNodeWithText("Discuss").performClick()
            compose.onNodeWithText("Conversation").assertDoesNotExist()
            assertSame(original, state.value)
        }
        assertEquals(List(occupied.size) { false }, results)
        coVerify(exactly = 0) { chat.openBriefingSource(any(), any()) }
        verify(exactly = 0) { chat.applyChatDraft(any(), any(), any(), any()) }
    }

    @Test fun targetRefusalKeepsSourceThenOnlyAcceptedWriteOpensDetail() {
        var available = false
        coEvery { chat.openBriefingSource("target", any()) } coAnswers {
            if (available) state.value = empty.copy(currentSessionId = "target", currentAssistant = owner)
            available
        }
        every { chat.applyChatDraft("question", "target", false, "") } returnsMany listOf(false, true)
        showBriefing()
        compose.onNodeWithText("Discuss").performClick()
        compose.waitForIdle()
        assertSame(empty, state.value)
        available = true
        compose.onNodeWithText("Discuss").performClick()
        compose.onNodeWithText("Conversation").assertDoesNotExist()
        compose.onNodeWithText("Discuss").performClick()
        compose.onNodeWithText("Conversation").assertExists()
        assertEquals(listOf(false, false, true), results)
        verify(exactly = 2) { chat.applyChatDraft("question", "target", false, "") }
    }

    @Test fun assistantChangeDuringFinalAuthorizationNeverPrefillsOrNavigates() {
        coEvery { chat.openBriefingSource("target", any()) } coAnswers {
            state.value = empty.copy(currentSessionId = "target", currentAssistant = owner)
            true
        }
        var checks = 0
        var action = 0
        showBriefing {
            if (++checks == 2) {
                when (action) {
                    0 -> liveOwner = owner.copy(enabled = false)
                    1 -> liveOwner = owner.copy(createdAt = 42L)
                    else -> ConversationMemoryAuthorization.changeAssistant(owner.id) {
                        liveOwner = owner.copy(enabled = false)
                        liveOwner = owner
                    }
                }
            }
            true
        }
        for (case in 0..2) {
            action = case
            checks = 0
            liveOwner = owner
            compose.onNodeWithText("Discuss").performClick()
            compose.onNodeWithText("Conversation").assertDoesNotExist()
            assertEquals(2, checks)
            assertEquals("", state.value.input)
        }
        assertEquals(listOf(false, false, false), results)
        verify(exactly = 0) { chat.applyChatDraft(any(), any(), any(), any()) }
    }

    @Test fun executionRejectsCoveredAndStaleSourcesAndOpensOnlyOnce() {
        lateinit var nav: NavHostController
        lateinit var source: NavBackStackEntry
        compose.setContent {
            nav = rememberNavController()
            NavHost(nav, startDestination = UserInboxRoute) {
                composable<UserInboxRoute> {}
                composable<UserInboxMessageRoute> { source = it }
                composable<ScheduledTaskRoute> {}
            }
        }
        compose.runOnIdle { nav.navigate(UserInboxMessageRoute("message")) }
        compose.runOnIdle {
            assertTrue(nav.openInboxExecution(source, "task", "run"))
            assertFalse(nav.openInboxExecution(source, "task", "second"))
            assertSame(source, nav.previousBackStackEntry)
            assertEquals(ScheduledTaskRoute("task", "run"), nav.currentBackStackEntry?.toRoute<ScheduledTaskRoute>())
        }
        compose.runOnIdle { nav.popBackStack() }
        compose.runOnIdle { nav.popBackStack() }
        compose.runOnIdle { assertFalse(nav.openInboxExecution(source, "task", "stale")) }
    }
}
