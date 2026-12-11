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
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.zer0.muse.R
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.common.feedback.MuseToast
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatEntryNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val viewModel = mockk<ChatViewModel>()

    @Test fun missingMessageStaysOnSourceThenAValidSessionOpens() {
        val pending = CompletableDeferred<Boolean>()
        coEvery { viewModel.openSearchResult("chat", "deleted") } coAnswers { pending.await() }
        coEvery { viewModel.openSearchResult("chat", null) } returns true
        compose.setContent {
            val nav = rememberNavController()
            NavHost(nav, startDestination = MemoryRoute) {
                composable<MemoryRoute> { entry ->
                    val open = nav.rememberOpenConversationSource(entry, viewModel)
                    Column {
                        Text("Message", Modifier.clickable { open("chat", "deleted") })
                        Text("Conversation", Modifier.clickable { open("chat", null) })
                    }
                }
                composable<ChatDetailRoute> { Text("Detail") }
            }
        }
        compose.onNodeWithText("Message").performClick().performClick()
        compose.onNodeWithText("Detail").assertDoesNotExist()
        pending.complete(false)
        compose.waitForIdle()
        compose.onNodeWithText("Message").assertExists()
        assertEquals(compose.activity.getString(R.string.chat_open_session_failed), MuseToast.message.value?.text)
        coVerify(exactly = 1) { viewModel.openSearchResult("chat", "deleted") }
        compose.onNodeWithText("Conversation").performClick()
        compose.onNodeWithText("Detail").assertExists()
    }

    @Test fun failedCreationCanRetryAndRepeatedClicksSendOnlyOnce() {
        val failed = Job()
        val retry = Job()
        val ready = mutableListOf<() -> Unit>()
        every { viewModel.sendToNewChat("Note", any()) } answers {
            ready += secondArg<() -> Unit>()
            if (ready.size == 1) failed else retry
        }
        compose.setContent {
            val nav = rememberNavController()
            NavHost(nav, startDestination = QuickNotesRoute) {
                composable<QuickNotesRoute> { entry ->
                    val send = nav.rememberSendQuickNote(entry, viewModel)
                    Text("Send", Modifier.clickable { send("Note") })
                }
                composable<ChatDetailRoute> { Text("Detail") }
            }
        }
        compose.onNodeWithText("Send").performClick().performClick()
        verify(exactly = 1) { viewModel.sendToNewChat("Note", any()) }
        failed.complete()
        compose.onNodeWithText("Detail").assertDoesNotExist()
        compose.onNodeWithText("Send").performClick().performClick()
        compose.runOnIdle { ready.last().invoke() }
        compose.onNodeWithText("Detail").assertExists()
        verify(exactly = 2) { viewModel.sendToNewChat("Note", any()) }
        retry.complete()
    }
}

