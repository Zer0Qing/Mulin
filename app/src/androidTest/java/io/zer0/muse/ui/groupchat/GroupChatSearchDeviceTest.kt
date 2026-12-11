package io.zer0.muse.ui.groupchat

import android.content.Context
import android.view.KeyEvent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.R
import io.zer0.muse.data.groupchat.GroupChatEntity
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.ui.theme.MuseTheme
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class GroupChatSearchDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database get() = GlobalContext.get().get<MuseDb>()

    @Test
    fun oldResultShowsNearbyMessagesAndReturningKeepsTheTerm() {
        val chatId = newId()
        val target = "Old message with quarter review"
        val next = "Immediate context after the result"
        val messages = listOf(
            message(chatId, "Older context", 1),
            message(chatId, target, 2),
            message(chatId, next, 3),
        ) + (4..82).map { message(chatId, "Later item $it", it.toLong()) }
        withGroup(chatId, messages) {
            compose.setContent { MuseTheme { GroupChatDetailScreen(chatId, onBack = {}) } }
            waitForText("Group search fixture")
            val term = "quarter review"
            openSearch(term)
            waitForText(target)
            compose.onNodeWithText(target).performClick()
            val match = hasText(target) and hasAnyAncestor(isDialog())
            compose.waitUntil(8_000) { compose.onAllNodes(match).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(match).assertIsDisplayed()
            compose.onNodeWithText(next).assertIsDisplayed()
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.onNode(hasText(term) and hasSetTextAction()).assertIsDisplayed()
            compose.onNodeWithText(target).assertIsDisplayed()
        }
    }

    @Test
    fun loadedSearchResultJumpsFromTheDialogToTheSameMessage() {
        val chatId = newId()
        val target = "A loaded note about dates"
        val messages = listOf(message(chatId, target, 1), message(chatId, "Last message", 2))
        withGroup(chatId, messages) {
            compose.setContent { MuseTheme { GroupChatDetailScreen(chatId, onBack = {}) } }
            waitForText("Last message")
            openSearch("about dates")
            val result = hasText(target) and hasAnyAncestor(isDialog())
            compose.waitUntil(8_000) { compose.onAllNodes(result).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(result).performClick()
            compose.waitUntil(8_000) {
                compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
            }
            compose.onNodeWithText(target).assertIsDisplayed()
        }
    }

    @Test
    fun restoredSearchCanJumpAndReturnToFollowingNewMessages() {
        val chatId = newId()
        val target = "Quarterly milestones to confirm"
        val last = "History entry 53"
        val rows = (1..53).map {
            message(chatId, if (it == 27) target else "History entry $it", it.toLong())
        }
        withGroup(chatId, rows) {
            val restoration = StateRestorationTester(compose)
            restoration.setContent { MuseTheme { GroupChatDetailScreen(chatId, onBack = {}) } }
            waitForText(last)
            val term = "milestones"
            openSearch(term)
            val result = compose.onNode(hasText(target) and hasAnyAncestor(isDialog()))
            compose.waitUntil(8_000) { result.isDisplayed() }

            restoration.emulateSavedInstanceStateRestore()
            compose.onNode(hasText(term) and hasSetTextAction()).assertIsDisplayed()
            compose.waitUntil(8_000) { result.isDisplayed() }
            result.performClick()
            val jumped = compose.onNode(hasText(target) and !hasAnyAncestor(isDialog()))
            compose.waitUntil(8_000) { jumped.isDisplayed() }

            val latest = compose.onNodeWithContentDescription(context.getString(R.string.groupchat_go_to_latest))
            latest.performClick()
            compose.waitUntil(8_000) { compose.onNodeWithText(last).isDisplayed() }
            val newMessage = "New message after returning to the latest"
            runBlocking { database.groupChatMessageDao().upsert(message(chatId, newMessage, 54)) }
            compose.waitUntil(8_000) { compose.onNodeWithText(newMessage).isDisplayed() }
        }
    }

    @Test
    fun searchPunctuationIsLiteralAndContextDoesNotCrossGroups() = runBlocking {
        val repo = GlobalContext.get().get<GroupChatRepository>()
        val chatId = newId()
        val other = newId()
        val match = message(chatId, "Keep 50%_done as written", 1)
        val wildcardOnly = message(chatId, "Keep 509xdone as written", 2)
        val wrongGroup = message(other, "Another 50%_done message", 1)
        withGroup(chatId, listOf(match, wildcardOnly)) {
            withGroup(other, listOf(wrongGroup)) {
                val result = repo.searchMessages(chatId, "50%_DONE")
                assertEquals(listOf(match.id), result.map { it.id })
                assertEquals(null, repo.readMessageContext(chatId, wrongGroup.id))
                val anchored = requireNotNull(repo.readMessageContext(chatId, match.id))
                assertEquals(match.id, anchored.messages[anchored.targetIndex].id)
            }
        }
    }

    private fun openSearch(term: String) {
        compose.onNodeWithContentDescription(context.getString(R.string.chat_top_menu_cd)).performClick()
        compose.onNodeWithText(context.getString(R.string.groupchat_search)).performClick()
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(term)
    }

    private fun waitForText(text: String) {
        compose.waitUntil(8_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    }

    private inline fun withGroup(chatId: String, rows: List<GroupChatMessageEntity>, test: () -> Unit) {
        runBlocking {
            database.groupChatDao().insert(GroupChatEntity(chatId, "Group search fixture", memberIdsJson = "[]"))
            database.groupChatMessageDao().insertAll(rows)
        }
        try {
            test()
        } finally {
            runBlocking {
                database.groupChatMessageDao().deleteByChat(chatId)
                database.groupChatDao().deleteById(chatId)
            }
        }
    }

    private fun message(chatId: String, body: String, time: Long) =
        GroupChatMessageEntity(newId(), chatId, "user", "local_user", "User", body, timestamp = time)

    private fun newId() = UUID.randomUUID().toString()
}
