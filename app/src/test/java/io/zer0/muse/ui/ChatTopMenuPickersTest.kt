package io.zer0.muse.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.ui.chat.ChatAssistantPicker
import io.zer0.muse.ui.chat.ChatSessionPicker
import io.zer0.muse.ui.common.MuseFloatingActionItem
import io.zer0.muse.ui.common.MuseFloatingActionMenu
import io.zer0.muse.ui.common.floatingActionMenuPosition
import io.zer0.muse.ui.common.icons.MuseIcons
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatTopMenuPickersTest {
    @get:Rule
    val compose = createComposeRule()

    private fun text(id: Int) = ApplicationProvider.getApplicationContext<Context>().getString(id)

    @Test
    fun aConversationBeyondTheOriginalListLimitCanBeFoundAndRetried() {
        val open = mutableStateOf(true)
        val sessions = List(26) { SessionEntity("chat-$it", "Conversation $it", 1, 1) } +
            SessionEntity("target", "Project Atlas", 1, 1)
        val selected = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                if (open.value) {
                    ChatSessionPicker(
                        sessions = sessions,
                        folders = emptyList(),
                        currentId = "chat-0",
                        loading = false,
                        error = null,
                        onRetry = {},
                        onDismiss = { open.value = false },
                        onOpen = { id ->
                            selected += id
                            selected.size > 1
                        },
                    )
                }
            }
        }
        compose.onNode(hasSetTextAction()).performTextInput("Atlas")
        compose.onNodeWithText("Project Atlas").performClick()
        compose.onNodeWithText(text(R.string.chat_open_session_failed)).assertExists()
        compose.onNodeWithText("Atlas").assertExists()
        compose.onNodeWithText("Project Atlas").performClick()
        compose.onNodeWithText(text(R.string.chat_switch_session_title)).assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("target", "target"), selected) }
    }

    @Test
    fun assistantChoiceOnlyDismissesAfterPersistenceSucceeds() {
        val open = mutableStateOf(true)
        val firstWrite = CompletableDeferred<Boolean>()
        var writes = 0
        compose.setContent {
            MaterialTheme {
                if (open.value) {
                    ChatAssistantPicker(
                        assistants = listOf(AssistantEntity("old", "Current assistant"), AssistantEntity("new", "Next assistant")),
                        currentId = "old",
                        originChanged = false,
                        onDismiss = { open.value = false },
                        onPick = { ++writes > 1 || firstWrite.await() },
                    )
                }
            }
        }
        val next = compose.onNodeWithText("Next assistant")
        next.performClick()
        next.assertIsNotEnabled()
        firstWrite.complete(false)
        compose.onNodeWithText(text(R.string.common_save_failed)).assertExists()
        next.performClick()
        compose.onNodeWithText(text(R.string.chat_switch_assistant_title)).assertDoesNotExist()
        compose.runOnIdle { assertEquals(2, writes) }
    }

    @Test
    @Config(qualifiers = "w320dp-h480dp")
    fun aShortWindowCanReachTheLastMenuActionAndExposeSwitchState() {
        var clicked = -1
        compose.setContent {
            MaterialTheme {
                Box {
                    MuseFloatingActionMenu(
                        items = List(18) { index ->
                            MuseFloatingActionItem(
                                key = "item-$index",
                                icon = MuseIcons.chat,
                                label = "Action $index",
                                checked = true.takeIf { index == 0 },
                                onClick = { clicked = index },
                            )
                        },
                        onDismiss = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Action 0").assertIsOn()
        compose.onNodeWithText("Action 17").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(17, clicked) }
    }

    @Test
    fun popupAlignsWithTheLogicalEndAndStaysInsideTheWindow() {
        val anchor = IntRect(150, 35, 190, 75)
        val window = IntSize(250, 250)
        val content = IntSize(100, 100)
        assertEquals(IntOffset(90, 83), floatingActionMenuPosition(anchor, window, LayoutDirection.Ltr, content, 8, IntOffset.Zero))
        assertEquals(IntOffset(150, 83), floatingActionMenuPosition(anchor, window, LayoutDirection.Rtl, content, 8, IntOffset.Zero))
        val bottom = IntRect(150, 200, 190, 240)
        assertEquals(IntOffset(90, 92), floatingActionMenuPosition(bottom, window, LayoutDirection.Ltr, content, 8, IntOffset.Zero))
    }
}
