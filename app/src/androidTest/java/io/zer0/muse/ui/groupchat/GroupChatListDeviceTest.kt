package io.zer0.muse.ui.groupchat

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.groupchat.GroupArchiveResult
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.ui.common.feedback.MuseToastHost
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class GroupChatListDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repository get() = GlobalContext.get().get<GroupChatRepository>()

    @Test
    fun previewTracksPublicMessagesAndDeletionWhileKeepingWhispersOutOfTheList() {
        withGroup { id, _ ->
            val original = send(id, "Visible original")
            send(id, "Private fixture text", whisper = true)
            compose.setContent { MuseTheme { GroupChatListScreen(onOpenChat = {}) } }
            waitForText("Visible original")
            compose.onNodeWithText("Private fixture text", substring = true).assertDoesNotExist()
            assertEquals("Visible original", runBlocking { repository.getChat(id)?.lastMessagePreview })

            val recent = send(id, "Visible update")
            waitForText("Visible update")
            runBlocking { repository.deleteMessage(recent) }
            waitForText("Visible original")
            assertEquals(2, runBlocking { repository.getChat(id)?.messageCount })

            runBlocking { repository.deleteMessage(original) }
            waitForText(context.getString(R.string.groupchat_no_messages))
            compose.onNodeWithText("Private fixture text", substring = true).assertDoesNotExist()
            val entity = runBlocking { requireNotNull(repository.getChat(id)) }
            assertEquals("", entity.lastMessagePreview)
            assertEquals(1, entity.messageCount)
        }
    }

    @Test
    fun moreActionsCanPinTheCardWithoutOpeningTheConversation() {
        withGroup { id, name ->
            val opened = AtomicReference<String>()
            compose.setContent {
                MuseTheme {
                    GroupChatListScreen(onOpenChat = opened::set)
                    MuseToastHost()
                }
            }
            waitForText(name)
            val more = compose.onNodeWithContentDescription(context.getString(R.string.groupchat_card_actions_cd, name))
            more.assertIsDisplayed()
            more.performClick()
            assertNull(opened.get())
            val pinAction = compose.onNodeWithText(context.getString(R.string.groupchat_pin))
            assertTrue(ProcessWriteGate.begin())
            try {
                pinAction.performClick()
                compose.waitUntil(10_000) {
                    io.zer0.muse.ui.common.feedback.MuseToast.message.value?.text == context.getString(R.string.groupchat_pin_failed)
                }
                pinAction.assertDoesNotExist()
                assertNull(opened.get())
                assertFalse(runBlocking { requireNotNull(repository.getChat(id)).pinned })
            } finally {
                ProcessWriteGate.end()
            }
            more.assertIsEnabled().performClick()
            pinAction.assertIsDisplayed().assertIsEnabled().performClick()
            val pin = hasContentDescription(context.getString(R.string.chat_list_section_pinned))
            compose.waitUntil(8_000) { compose.onAllNodes(pin).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(pin).assertIsDisplayed()
            assertTrue(runBlocking { requireNotNull(repository.getChat(id)).pinned })

            more.performClick()
            compose.onNodeWithText(context.getString(R.string.groupchat_unpin)).performClick()
            compose.waitUntil(8_000) { compose.onAllNodes(pin).fetchSemanticsNodes().isEmpty() }
            assertFalse(runBlocking { requireNotNull(repository.getChat(id)).pinned })
            assertNull(opened.get())
            compose.onNodeWithText(name).performClick()
            assertEquals(id, opened.get())
        }
    }

    @Test
    fun archiveFromTheListCanBeRetriedAndUndoneAfterSaving() = withGroup { id, name ->
        compose.setContent { MuseTheme { GroupChatListScreen(onOpenChat = {}) } }
        waitForText(name)
        val more = compose.onNodeWithContentDescription(context.getString(R.string.groupchat_card_actions_cd, name))
        val archive = compose.onNodeWithText(context.getString(R.string.groupchat_archive))
        more.performClick()
        assertTrue(ProcessWriteGate.begin())
        try {
            archive.performClick()
            waitForText(context.getString(R.string.groupchat_archive_failed, name))
            compose.onNodeWithText(context.getString(R.string.action_undo)).assertDoesNotExist()
            assertFalse(runBlocking { requireNotNull(repository.getChat(id)).isArchived })
        } finally {
            ProcessWriteGate.end()
        }
        compose.onNodeWithText(context.getString(R.string.common_retry)).performClick()
        waitForText(context.getString(R.string.groupchat_archived, name))
        assertTrue(runBlocking { requireNotNull(repository.getChat(id)).isArchived })
        compose.onNodeWithText(context.getString(R.string.action_undo)).performClick()
        waitForText(context.getString(R.string.groupchat_unarchived, name))
        assertFalse(runBlocking { requireNotNull(repository.getChat(id)).isArchived })
    }

    @Test
    fun undoCannotChangeAGroupAfterABackupRestoreWindow() = withGroup { id, name ->
        compose.setContent { MuseTheme { GroupChatListScreen(onOpenChat = {}) } }
        waitForText(name)
        compose.onNodeWithContentDescription(context.getString(R.string.groupchat_card_actions_cd, name)).performClick()
        compose.onNodeWithText(context.getString(R.string.groupchat_archive)).performClick()
        val undo = context.getString(R.string.action_undo)
        waitForText(undo)
        val oldGeneration = ProcessWriteGate.generation
        assertTrue(ProcessWriteGate.begin())
        ProcessWriteGate.end()
        runBlocking {
            assertEquals(GroupArchiveResult.FAILED, repository.setArchived(id, false, oldGeneration))
            assertFalse(repository.setPinned(id, true, oldGeneration))
        }
        compose.onNodeWithText(undo).performClick()
        waitForText(context.getString(R.string.groupchat_unarchive_failed, name))
        compose.onNodeWithText(context.getString(R.string.common_retry)).assertDoesNotExist()
        assertTrue(runBlocking { requireNotNull(repository.getChat(id)).isArchived })
        assertFalse(runBlocking { requireNotNull(repository.getChat(id)).pinned })
    }

    @Test
    fun listShowsAnImageLabelWithoutLoadingLargeLegacyImageData() {
        withGroup { id, _ ->
            val legacyImage = "A".repeat(2_300_000)
            runBlocking {
                val db = GlobalContext.get().get<MuseDb>()
                db.groupChatMessageDao().upsert(
                    GroupChatMessageEntity(
                        id = UUID.randomUUID().toString(),
                        chatId = id,
                        senderType = "user",
                        senderId = "legacy-user",
                        senderName = "Legacy",
                        body = "",
                        imageBase64Json = "[\"$legacyImage\"]",
                    ),
                )
                val preview = requireNotNull(repository.observeListEntries(false).first().single { it.id == id }.preview)
                assertTrue(preview.hasImage)
                assertEquals("", preview.body)
            }
            compose.setContent { MuseTheme { GroupChatListScreen(onOpenChat = {}) } }
            waitForText(context.getString(R.string.groupchat_image))
        }
    }

    private fun waitForText(text: String) {
        val match = hasText(text, substring = true)
        compose.waitUntil(10_000) { compose.onAllNodes(match).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(match).assertIsDisplayed()
    }

    private fun send(id: String, body: String, whisper: Boolean = false): String = runBlocking {
        requireNotNull(
            repository.sendMessage(
                chatId = id,
                senderType = "assistant",
                senderId = "analyst-id",
                senderName = "Analyst",
                body = body,
                whisperTargetId = if (whisper) "analyst-id" else null,
            ),
        )
    }

    private inline fun withGroup(block: (String, String) -> Unit) {
        val name = "List fixture ${UUID.randomUUID().toString().take(6)}"
        val id = runBlocking { repository.createChat(name, listOf("analyst-id")) }
        try {
            block(id, name)
        } finally {
            runBlocking { repository.deleteChat(id) }
        }
    }
}
