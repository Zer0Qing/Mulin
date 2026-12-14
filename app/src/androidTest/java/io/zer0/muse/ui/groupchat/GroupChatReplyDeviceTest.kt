package io.zer0.muse.ui.groupchat

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.groupchat.GroupChatEntity
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class GroupChatReplyDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database get() = GlobalContext.get().get<MuseDb>()

    @Test
    fun roundCanBeExpandedAndCollapsedAgain() {
        val chatId = newId()
        val rows = (1..4).map { message(chatId, "Round line $it", it.toLong()) }
        withGroup(chatId, rows) {
            compose.setContent { MuseTheme { GroupChatDetailScreen(chatId, onBack = {}) } }
            val expand = context.getString(R.string.groupchat_collapsed_round, 1)
            val collapse = label(R.string.groupchat_collapse_round)
            val hidden = rows[2].body
            waitForText(expand)
            compose.onNodeWithText(hidden).assertDoesNotExist()

            compose.onNodeWithText(expand).performClick()
            waitForText(hidden)
            compose.onNodeWithText(hidden).assertIsDisplayed()
            compose.onNodeWithText(collapse).performClick()

            compose.onNodeWithText(expand).assertIsDisplayed()
            compose.onNodeWithText(hidden).assertDoesNotExist()
        }
    }

    @Test
    fun quotedReplyPersistsAndOpensItsFoldedOriginalAfterReentering() {
        val chatId = newId()
        val rows = (1..4).map { message(chatId, "Reply source line $it", it.toLong()) }
        val source = rows[2]
        val replyText = "Requested follow-up in the group"
        withGroup(chatId, rows) {
            var showing by mutableStateOf(true)
            compose.setContent { MuseTheme { if (showing) GroupChatDetailScreen(chatId, onBack = {}) } }
            val showFolded = context.getString(R.string.groupchat_collapsed_round, 1)
            waitForText(showFolded)
            compose.onNodeWithText(showFolded).performClick()
            waitForText(source.body)
            openQuote(source.body, replyText)
            compose.onNode(hasText(label(R.string.groupchat_send)) and hasAnyAncestor(isDialog())).performClick()
            val postedReply = hasText(replyText) and !hasAnyAncestor(isDialog())
            compose.waitUntil(8_000) { compose.onAllNodes(postedReply).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(postedReply).assertIsDisplayed()
            val persisted = runBlocking { database.groupChatMessageDao().getRecentMessages(chatId, 8) }
                .single { it.body == replyText }
            assertEquals(source.id, persisted.replyToId)

            compose.runOnIdle { showing = false }
            compose.waitForIdle()
            compose.runOnIdle { showing = true }
            val openSource = label(R.string.quote_open_source)
            waitForText(openSource)
            compose.onNodeWithText(source.body).assertDoesNotExist()
            compose.onNodeWithText(openSource).performClick()
            waitForText(source.body)
            compose.onNodeWithText(source.body).assertIsDisplayed()
        }
    }

    @Test
    fun deletedSourceKeepsReplyDraftAndRejectsTheWrite() {
        val chatId = newId()
        val source = message(chatId, "Source to remove", 1)
        val draft = "Keep this reply in the dialog"
        withGroup(chatId, listOf(source)) {
            compose.setContent { MuseTheme { GroupChatDetailScreen(chatId, onBack = {}) } }
            waitForText(source.body)
            openQuote(source.body, draft)
            runBlocking { database.groupChatMessageDao().deleteById(source.id) }
            compose.onNode(hasText(label(R.string.groupchat_send)) and hasAnyAncestor(isDialog())).performClick()
            waitForText(label(R.string.quote_source_unavailable))
            compose.onNodeWithText(label(R.string.quote_source_unavailable)).assertIsDisplayed()
            compose.onNode(hasText(draft) and hasAnyAncestor(isDialog())).assertIsDisplayed()
            assertEquals(0, runBlocking { database.groupChatMessageDao().getRecentMessages(chatId, 5).size })
        }
    }

    @Test
    fun replyToAnOlderMessageOpensAReadOnlyPreview() {
        val chatId = newId()
        val old = message(chatId, "Older referenced group message", 1)
        val newer = (2..76).map { message(chatId, "Newer group message $it", it.toLong()) }
        val reply = message(chatId, "Reply linked to older history", 77, senderType = "user").copy(replyToId = old.id)
        withGroup(chatId, listOf(old) + newer + reply) {
            compose.setContent { MuseTheme { GroupChatDetailScreen(chatId, onBack = {}) } }
            val openSource = label(R.string.quote_open_source)
            waitForText(openSource)
            compose.onNodeWithText(old.body).assertDoesNotExist()
            compose.onNodeWithText(openSource).performClick()
            waitForText(label(R.string.quote_source_title))
            compose.onNode(hasText(old.body) and hasAnyAncestor(isDialog())).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.quote_source_title)).assertIsDisplayed()
        }
    }

    @Test
    fun writesRejectPrivateAndCrossGroupSourcesAndReuseTheSameMessageId() {
        val repository = GlobalContext.get().get<GroupChatRepository>()
        val chatId = newId()
        val otherChatId = newId()
        val source = message(chatId, "Shared source", 1)
        val whisper = message(chatId, "Private source", 2).copy(whisperTargetId = "another-assistant")
        val other = message(otherChatId, "Other group source", 1)
        withGroup(otherChatId, listOf(other)) {
            withGroup(chatId, listOf(source, whisper)) {
                runBlocking {
                    suspend fun send(sourceId: String, replyId: String) = repository.sendMessage(
                        chatId,
                        "user",
                        "local_user",
                        "User",
                        "Group reply",
                        replyToId = sourceId,
                        messageId = replyId,
                    )
                    assertNull(send(whisper.id, newId()))
                    assertNull(send(other.id, newId()))
                    val replyId = newId()
                    assertEquals(replyId, send(source.id, replyId))
                    assertEquals(replyId, send(source.id, replyId))
                    assertNotNull(database.groupChatMessageDao().getById(replyId))
                    assertEquals(3, database.groupChatMessageDao().getRecentMessages(chatId, 10).size)
                    assertEquals(
                        listOf(source.id),
                        repository.getReplySources(chatId, listOf(source.id, whisper.id, other.id)).map { it.id },
                    )
                }
            }
        }
    }

    private fun openQuote(source: String, text: String) {
        compose.onNodeWithText(source, useUnmergedTree = true).performScrollTo().performTouchInput { doubleClick() }
        compose.onNodeWithText(label(R.string.groupchat_reply)).performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(text)
    }

    private fun withGroup(chatId: String, messages: List<GroupChatMessageEntity>, run: () -> Unit) {
        runBlocking {
            database.groupChatDao().insert(GroupChatEntity(chatId, "Group quote fixture", memberIdsJson = "[]"))
            database.groupChatMessageDao().insertAll(messages)
        }
        try {
            run()
        } finally {
            runBlocking {
                database.groupChatMessageDao().deleteByChat(chatId)
                database.groupChatDao().deleteById(chatId)
            }
        }
    }

    private fun waitForText(text: String) {
        compose.waitUntil(8_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun message(chatId: String, body: String, timestamp: Long, senderType: String = "assistant") =
        GroupChatMessageEntity(newId(), chatId, senderType, "sender", "Sender", body, timestamp = timestamp)

    private fun newId(): String = UUID.randomUUID().toString()

    private fun label(id: Int): String = context.getString(id)
}
