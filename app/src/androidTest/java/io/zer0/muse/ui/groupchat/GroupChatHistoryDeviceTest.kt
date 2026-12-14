package io.zer0.muse.ui.groupchat

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.groupchat.GroupChatEntity
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class GroupChatHistoryDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database get() = GlobalContext.get().get<MuseDb>()

    @Test
    fun longGroupFollowsNewMessagesUntilEarlierHistoryIsRequested() {
        val total = 84
        val firstRecent = total - GroupChatRepository.INITIAL_PAGE_SIZE + 1
        withGroup("First", total) { chatId ->
            compose.setContent { MuseTheme { GroupChatDetailScreen(chatId, onBack = {}) } }
            waitUntilDisplayed("First message $total")

            appendMessage(chatId, "First", total + 1)
            waitUntilDisplayed("First message ${total + 1}")

            val list = compose.onNode(hasScrollToIndexAction())
            list.performScrollToIndex(0)
            val loadOlder = context.getString(R.string.groupchat_load_older)
            compose.onNodeWithText(loadOlder).assertIsDisplayed()
            compose.onNodeWithText("First message $firstRecent").assertIsDisplayed()
            compose.onNodeWithText(loadOlder).performClick()
            compose.waitUntil(8_000) { !compose.onNodeWithText(loadOlder).isDisplayed() }
            compose.onNodeWithText("First message $firstRecent").assertIsDisplayed()

            appendMessage(chatId, "First", total + 2)
            compose.waitForIdle()
            compose.onNodeWithText("First message $firstRecent").assertIsDisplayed()
            list.performScrollToIndex(0)
            compose.onNodeWithText("First message ${firstRecent - GroupChatRepository.LOAD_MORE_PAGE_SIZE}")
                .assertIsDisplayed()
            compose.onNodeWithContentDescription(context.getString(R.string.groupchat_go_to_latest)).performClick()
            waitUntilDisplayed("First message ${total + 2}")
        }
    }

    @Test
    fun earlierPageKeepsTheFirstVisibleReplyWhenItJoinsAFoldedRound() {
        withGroup("Replies", 84, assistantRows = 52..62) { chatId ->
            compose.setContent { MuseTheme { GroupChatDetailScreen(chatId, onBack = {}) } }
            waitUntilDisplayed("Replies message 84")
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
            compose.onNodeWithText("Replies message 55").assertIsDisplayed()

            val loadEarlier = context.getString(R.string.groupchat_load_older)
            compose.onNodeWithText(loadEarlier).performClick()
            compose.waitUntil(8_000) { !compose.onNodeWithText(loadEarlier).isDisplayed() }
            compose.onNodeWithText("Replies message 55").assertIsDisplayed()
        }
    }

    @Test
    fun switchingLongGroupsStartsAtLatestAndKeepsDraftsWithTheirOwnGroup() {
        withGroup("First", 70) { first ->
            withGroup("Second", 75) { second ->
                var selected by mutableStateOf(first)
                compose.setContent { MuseTheme { GroupChatDetailScreen(selected, onBack = {}) } }
                waitUntilDisplayed("First message 70")
                compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
                compose.onNodeWithText(context.getString(R.string.groupchat_load_older)).assertIsDisplayed()
                compose.onNode(hasSetTextAction()).performTextReplacement("Draft for the first group")

                compose.runOnIdle { selected = second }
                waitUntilDisplayed("Second message 75")
                compose.onNodeWithText("First message 70").assertDoesNotExist()
                compose.onNode(hasSetTextAction() and hasText("Draft for the first group")).assertDoesNotExist()
                compose.onNode(hasSetTextAction()).performTextReplacement("Draft for the second group")

                compose.runOnIdle { selected = first }
                compose.onNode(hasSetTextAction() and hasText("Draft for the first group")).assertIsDisplayed()
                compose.onNode(hasSetTextAction() and hasText("Draft for the second group")).assertDoesNotExist()
            }
        }
    }

    private fun waitUntilDisplayed(text: String) {
        compose.waitUntil(12_000) {
            compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() &&
                compose.onNodeWithText(text).isDisplayed()
        }
    }

    private fun appendMessage(chatId: String, label: String, index: Int) = runBlocking {
        database.groupChatMessageDao().upsert(message(chatId, label, index))
    }

    private inline fun withGroup(label: String, total: Int, assistantRows: IntRange = IntRange.EMPTY, test: (String) -> Unit) {
        val chatId = UUID.randomUUID().toString()
        runBlocking {
            database.groupChatDao().insert(GroupChatEntity(chatId, "$label history fixture", memberIdsJson = "[]"))
            val rows = (1..total).map { index ->
                val row = message(chatId, label, index)
                if (index in assistantRows) row.copy(senderType = "assistant", senderId = "fixture-assistant") else row
            }
            database.groupChatMessageDao().insertAll(rows)
        }
        try {
            test(chatId)
        } finally {
            runBlocking {
                database.groupChatMessageDao().deleteByChat(chatId)
                database.groupChatDao().deleteById(chatId)
            }
        }
    }

    private fun message(chatId: String, label: String, index: Int) = GroupChatMessageEntity(
        UUID.randomUUID().toString(),
        chatId,
        "user",
        "local_user",
        "User",
        "$label message $index",
        timestamp = index.toLong(),
    )
}
