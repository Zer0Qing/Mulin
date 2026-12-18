package io.zer0.muse.ui

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.ui.chat.ChatListEditOperation
import io.zer0.muse.ui.chat.ConversationListActions
import io.zer0.muse.ui.screen.DrawerSessionRow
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
class DrawerConversationActionsTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun aFailedRenameKeepsTheEnteredTitleAndRetryUpdatesTheRow() {
        val session = mutableStateOf(SessionEntity("chat", "Travel plans", 1, 1))
        val calls = mutableListOf<Pair<String, String>>()
        val firstSave = CompletableDeferred<Boolean>()
        var opened = ""
        compose.setContent {
            MaterialTheme {
                DrawerSessionRow(
                    session = session.value,
                    fallbackTitle = "New chat",
                    selected = false,
                    folders = emptyList(),
                    actions = actions(rename = { id, title ->
                        calls += id to title
                        val saved = calls.size > 1 || firstSave.await()
                        if (saved) session.value = session.value.copy(title = title)
                        saved
                    }),
                    onOpenSession = { opened = it },
                )
            }
        }
        openMenu("Travel plans")
        compose.onNodeWithText(context.getString(R.string.chat_list_rename)).performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("  New travel plans  ")
        val save = compose.onNodeWithText(context.getString(R.string.common_save))
        save.performClick()
        save.assertIsNotEnabled()
        firstSave.complete(false)
        compose.onNodeWithText(context.getString(R.string.common_save_failed)).assertExists()
        compose.onNodeWithText("  New travel plans  ").assertExists()
        save.performClick()
        save.assertDoesNotExist()
        compose.onNodeWithText("New travel plans").performClick()
        compose.runOnIdle {
            assertEquals(listOf("chat" to "New travel plans", "chat" to "New travel plans"), calls)
            assertEquals("chat", opened)
        }
    }

    @Test
    fun pinnedMoveAndDeleteUseTheSameMenuAndKeepFailureVisible() {
        val session = SessionEntity("chat", "Travel plans", 1, 1, pinned = true)
        val reorders = mutableListOf<List<String>>()
        val edits = mutableListOf<Pair<ChatListEditOperation, String>>()
        compose.setContent {
            MaterialTheme {
                DrawerSessionRow(
                    session = session,
                    fallbackTitle = "New chat",
                    selected = true,
                    folders = emptyList(),
                    pinnedIds = listOf("older", session.id, "newer"),
                    actions = actions(
                        reorder = {
                            reorders += it
                            true
                        },
                        edit = { operation, id ->
                            edits += operation to id
                            edits.size > 1
                        },
                    ),
                    onOpenSession = {},
                )
            }
        }
        openMenu(session.title)
        compose.onNodeWithText(context.getString(R.string.assistant_move_up)).performClick()
        openMenu(session.title)
        compose.onNodeWithText(context.getString(R.string.common_delete)).performScrollTo().assertIsDisplayed().performClick()
        val delete = compose.onNode(hasText(context.getString(R.string.common_delete)) and hasAnyAncestor(isDialog()))
        delete.performClick()
        val failure = hasText(context.getString(R.string.chat_list_session_action_failed))
        compose.waitUntil { compose.onAllNodes(failure).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(failure).assertExists()
        compose.onNodeWithText(context.getString(R.string.chat_list_delete_session_title)).assertExists()
        delete.performClick()
        compose.onNodeWithText(context.getString(R.string.chat_list_delete_session_title)).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(listOf(session.id, "older", "newer")), reorders)
            assertEquals(List(2) { ChatListEditOperation.Delete to session.id }, edits)
        }
    }

    private fun openMenu(title: String) = compose.onNodeWithText(title).performTouchInput { longClick() }

    private fun actions(
        rename: suspend (String, String) -> Boolean = { _, _ -> true },
        reorder: suspend (List<String>) -> Boolean = { true },
        edit: suspend (ChatListEditOperation, String) -> Boolean = { _, _ -> true },
    ) = ConversationListActions(rename, { _, _ -> true }, { _, _, _ -> true }, edit, reorder)
}
