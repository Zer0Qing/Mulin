package io.zer0.muse.ui.navigation

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.zer0.ai.core.ModelReference
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.assistant.ChatModelPickerSelection
import io.zer0.muse.ui.chat.ChatUiState
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.quicknotes.QuickNoteChatText
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QuickNoteChatEntryNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val note = QuickNoteChatText("Title", "Body", canSendTextAlone = true)
    private val assistant = AssistantEntity("first", "First assistant")
    private val other = AssistantEntity("second", "Second assistant")
    private val state = MutableStateFlow(ChatUiState())
    private val defaultId = MutableStateFlow(assistant.id)
    private val viewModel = mockk<ChatViewModel>(relaxUnitFun = true)
    private val assistants = mockk<AssistantRepository>()
    private val sessions = mockk<SessionRepository>()
    private val settings = mockk<SettingsRepository>()
    private val callbacks = mutableListOf<() -> Unit>()
    private val attempts = mutableListOf<CompletableJob>()

    @Before fun setUp() {
        every { viewModel.state } returns state
        every { viewModel.composerRecipient() } answers { state.value.currentSessionId?.let { "owner/$it" } }
        every { viewModel.createChatDraft(note.text, any()) } answers {
            callbacks += secondArg<() -> Unit>()
            Job().also { attempts += it }
        }
        every { assistants.observeAll } returns flowOf(listOf(assistant, other))
        every { settings.defaultAssistantIdFlow } returns defaultId
        coEvery { settings.getDefaultAssistantId() } answers { defaultId.value }
        coEvery { assistants.getById(assistant.id) } returns assistant
        coEvery { sessions.getSessionById("draft") } returns SessionEntity("draft", "", 0, 0, assistantId = assistant.id)
        every { viewModel.modelPickerSelection(any()) } returns ChatModelPickerSelection(
            globalDefault = null,
            current = ModelReference("test", "test-model"),
            hasSessionOverride = false,
        )
        startKoin {
            modules(
                module {
                    single { assistants }
                    single { sessions }
                    single { settings }
                },
            )
        }
    }

    @After fun tearDown() = stopKoin()

    @Test fun failedCreationCanRetryAndTheDraftReturnsToNotes() {
        mountRoutes()

        compose.onNodeWithText("Draft").performClick().performClick()
        verify(exactly = 1) { viewModel.createChatDraft(note.text, any()) }
        compose.runOnIdle { attempts.single().complete() }
        compose.onNodeWithText("Detail").assertDoesNotExist()

        compose.onNodeWithText("Draft").performClick().performClick()
        ready(assistant)
        compose.onNodeWithText("Detail").assertExists().performClick()
        compose.onNodeWithText("Draft").assertExists()
        verify(exactly = 2) { viewModel.createChatDraft(note.text, any()) }
        verify(exactly = 0) { viewModel.send() }
    }

    @Test fun confirmedSendUsesTheVerifiedNewSessionOnce() {
        mountRoutes()
        compose.onNodeWithText("Send to First assistant").performClick().performClick()
        ready(assistant)

        compose.onNodeWithText("Detail").assertExists()
        verify(exactly = 1) { viewModel.createChatDraft(note.text, any()) }
        verify(exactly = 1) { viewModel.send() }
    }

    @Test fun switchingRecipientsAfterConfirmationOpensOnlyTheDraft() {
        mountRoutes()
        compose.onNodeWithText("Send to First assistant").performClick()
        compose.runOnIdle { defaultId.value = other.id }
        coEvery { sessions.getSessionById("draft") } returns SessionEntity("draft", "", 0, 0, assistantId = other.id)
        ready(other)

        compose.onNodeWithText("Detail").assertExists()
        verify(exactly = 0) { viewModel.send() }
    }

    @Test fun noModelLeavesTheMatchingRecipientDraftUnsent() {
        every { viewModel.modelPickerSelection(any()) } returns ChatModelPickerSelection(null, null, false)
        mountRoutes()
        compose.onNodeWithText("Send to First assistant").performClick()
        ready(assistant)

        compose.onNodeWithText("Detail").assertExists()
        verify(exactly = 0) { viewModel.send() }
    }

    @Test fun leavingNotesBeforeCreationFinishesCancelsThePendingSend() {
        mountRoutes()
        compose.onNodeWithText("Send to First assistant").performClick()
        compose.onNodeWithText("Leave notes").performClick()

        compose.onNodeWithText("Notes entry").assertExists()
        compose.onNodeWithText("Detail").assertDoesNotExist()
        compose.runOnIdle { org.junit.Assert.assertTrue(attempts.single().isCancelled) }
        verify(exactly = 0) { viewModel.send() }
    }

    private fun ready(recipient: AssistantEntity) {
        compose.runOnIdle {
            state.value = state.value.copy(currentSessionId = "draft", currentAssistant = recipient, input = note.text)
            callbacks.last().invoke()
            attempts.last().complete()
        }
    }

    private fun mountRoutes() {
        compose.setContent {
            val nav = rememberNavController()
            NavHost(nav, startDestination = MemoryRoute) {
                composable<MemoryRoute> { Text("Notes entry", Modifier.clickable { nav.navigate(QuickNotesRoute) }) }
                composable<QuickNotesRoute> { entry ->
                    val actions = nav.rememberSendQuickNote(entry, viewModel)
                    Column {
                        Text("Draft", Modifier.clickable { actions.open(note, null) })
                        Text("Leave notes", Modifier.clickable { nav.popBackStack() })
                        actions.recipient?.let { recipient ->
                            Text("Send to ${recipient.name}", Modifier.clickable { actions.open(note, recipient) })
                        }
                    }
                }
                composable<ChatDetailRoute> { Text("Detail", Modifier.clickable { nav.popBackStack() }) }
            }
        }
        compose.onNodeWithText("Notes entry").performClick()
    }
}
