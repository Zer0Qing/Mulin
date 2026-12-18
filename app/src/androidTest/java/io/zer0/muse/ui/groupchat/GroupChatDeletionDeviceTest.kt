package io.zer0.muse.ui.groupchat

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.groupchat.GroupArchiveResult
import io.zer0.muse.data.groupchat.GroupChatMemoryEntity
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.subagent.SubagentSessionStore
import io.zer0.muse.data.subagent.SubagentThreadEntity
import io.zer0.muse.ui.common.feedback.MUSE_DIALOG_CARD_TAG
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.androidx.compose.koinViewModel
import org.koin.core.context.GlobalContext
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class GroupChatDeletionDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repository get() = GlobalContext.get().get<GroupChatRepository>()
    private val db get() = GlobalContext.get().get<MuseDb>()
    private val assistantId = UUID.randomUUID().toString()

    @Test
    fun batchDeleteKeepsSelectionOnFailureAndRemovesOnlySelectedMessagesOnRetry() {
        val chatId = createGroup("Message removal")
        try {
            val first = send(chatId, "First selected message")
            val kept = send(chatId, "Unselected message")
            val last = send(chatId, "Last selected message")
            compose.setContent { MuseTheme { GroupChatDetailScreen(chatId, onBack = {}) } }
            waitForText("Last selected message")
            compose.onNodeWithText("First selected message", useUnmergedTree = true).performScrollTo().performTouchInput { doubleClick() }
            compose.onNodeWithText(label(R.string.groupchat_select)).performScrollTo().performClick()
            compose.onNodeWithText("Last selected message").performClick()
            waitForText(context.getString(R.string.groupchat_selected_count, 2))
            compose.onNodeWithText(label(R.string.settings_mcp_more)).performClick()
            compose.onNodeWithText(label(R.string.common_delete)).performClick()
            waitForText(context.getString(R.string.groupchat_delete_selected_title, 2))

            assertTrue(ProcessWriteGate.begin())
            try {
                clickDialogButton(R.string.common_delete)
                waitForText(label(R.string.groupchat_delete_failed))
                assertEquals(3, runBlocking { db.groupChatMessageDao().countByChat(chatId) })
            } finally {
                ProcessWriteGate.end()
            }

            clickDialogButton(R.string.common_retry)
            waitUntilNoText(context.getString(R.string.groupchat_delete_selected_title, 2))
            waitUntilNoText("First selected message")
            waitUntilNoText("Last selected message")
            compose.onNodeWithText("Unselected message").assertIsDisplayed()
            runBlocking {
                assertNull(db.groupChatMessageDao().getById(first))
                assertNull(db.groupChatMessageDao().getById(last))
                assertNotNull(db.groupChatMessageDao().getById(kept))
                val chat = requireNotNull(repository.getChat(chatId))
                assertEquals(1, chat.messageCount)
                assertEquals("Unselected message", chat.lastMessagePreview)
            }
        } finally {
            runBlocking { repository.deleteChat(chatId) }
        }
    }

    @Test
    fun batchDeleteRejectsMixedGroupsAndAnOldRestoreGeneration() {
        val chatId = createGroup("First group")
        val otherId = createGroup("Second group")
        try {
            val first = send(chatId, "First message")
            val other = send(otherId, "Second message")
            val generation = ProcessWriteGate.generation
            runBlocking {
                assertFalse(repository.deleteMessages(chatId, setOf(first, other), generation))
                assertFalse(repository.deleteMessages(chatId, setOf(first), generation - 1))
                assertNotNull(db.groupChatMessageDao().getById(first))
                assertNotNull(db.groupChatMessageDao().getById(other))
                assertTrue(repository.deleteMessages(chatId, setOf(first), generation))
                assertTrue(repository.deleteMessages(chatId, setOf(first), generation))
                assertNull(db.groupChatMessageDao().getById(first))
                assertNotNull(db.groupChatMessageDao().getById(other))
            }
        } finally {
            runBlocking {
                repository.deleteChat(chatId)
                repository.deleteChat(otherId)
            }
        }
    }

    @Test
    fun clearingFromTheListRemovesOnlyTheSelectedGroupsMemory() {
        val name = "Memory removal ${UUID.randomUUID().toString().take(6)}"
        val chatId = createGroup(name)
        val otherId = createGroup("Keep other memory")
        try {
            val message = send(chatId, "Keep original message")
            val otherMemory = addMemory(otherId)
            val memory = addMemory(chatId)
            compose.setContent { MuseTheme { GroupChatListScreen(onOpenChat = {}) } }
            waitForText(name)
            compose.onNodeWithContentDescription(context.getString(R.string.groupchat_card_actions_cd, name)).performClick()
            compose.onNodeWithText(label(R.string.groupchat_clear_memory)).performClick()
            val scope = context.getString(R.string.groupchat_clear_memory_scope, name)
            waitForText(scope)
            clickDialogButton(R.string.common_cancel)
            waitUntilNoText(scope)
            assertEquals(listOf(memory), runBlocking { db.groupChatMemoryDao().getByGroupChat(chatId) })

            compose.onNodeWithContentDescription(context.getString(R.string.groupchat_card_actions_cd, name)).performClick()
            compose.onNodeWithText(label(R.string.groupchat_clear_memory)).performClick()
            waitForText(scope)
            clickDialogButton(R.string.common_clear)
            waitUntilNoText(scope)
            runBlocking {
                assertTrue(db.groupChatMemoryDao().getByGroupChat(chatId).isEmpty())
                assertNotNull(db.groupChatMessageDao().getById(message))
                assertEquals(listOf(otherMemory), db.groupChatMemoryDao().getByGroupChat(otherId))
            }
        } finally {
            runBlocking {
                repository.deleteChat(chatId)
                repository.deleteChat(otherId)
            }
        }
    }

    @Test
    fun deletingFromArchiveRemovesMessagesMemoryAndWhisperHistoryForThatGroup() {
        val name = "Archived removal ${UUID.randomUUID().toString().take(6)}"
        val chatId = createGroup(name)
        val otherId = createGroup("Keep other group")
        val store = GlobalContext.get().get<SubagentSessionStore>()
        try {
            val message = send(chatId, "Archived message")
            addMemory(chatId)
            val otherMemory = addMemory(otherId)
            val whisper = addWhisper(chatId, store)
            val otherWhisper = addWhisper(otherId, store)
            assertEquals(GroupArchiveResult.CHANGED, runBlocking { repository.setArchived(chatId, true) })
            compose.setContent {
                val vm: GroupChatViewModel = koinViewModel()
                val groups by vm.archivedList.collectAsState()
                MuseTheme {
                    ArchivedGroupChatsScreen(
                        list = groups.copy(entries = groups.entries.filter { it.id == chatId }),
                        onRetry = { vm.retryGroupList(archived = true) },
                        onBack = {},
                        onOpenChat = {},
                        onSetArchived = vm::setArchived,
                        onDelete = vm::deleteChat,
                    )
                }
            }
            waitForText(name)
            compose.onNodeWithContentDescription(context.getString(R.string.groupchat_delete_named, name)).performClick()
            waitForText(context.getString(R.string.groupchat_delete_scope, name))
            clickDialogButton(R.string.common_delete)
            waitUntilNoText(name)
            compose.waitUntil(10_000) { !store.pathOf(whisper.threadId).exists() }
            runBlocking {
                assertNull(repository.getChat(chatId))
                assertNull(db.groupChatMessageDao().getById(message))
                assertTrue(db.groupChatMemoryDao().getByGroupChat(chatId).isEmpty())
                assertNull(db.subagentThreadDao().getById(whisper.threadId))
                assertEquals(listOf(otherMemory), db.groupChatMemoryDao().getByGroupChat(otherId))
                assertNotNull(db.subagentThreadDao().getById(otherWhisper.threadId))
                assertTrue(store.pathOf(otherWhisper.threadId).exists())
            }
        } finally {
            runBlocking {
                repository.deleteChat(chatId)
                repository.deleteChat(otherId)
            }
        }
    }

    private fun createGroup(name: String) = runBlocking { repository.createChat(name, listOf(assistantId)) }

    private fun send(chatId: String, text: String) = runBlocking {
        requireNotNull(repository.sendMessage(chatId, "user", "user", "Device test", text))
    }

    private fun addMemory(chatId: String) = runBlocking {
        val row = GroupChatMemoryEntity(UUID.randomUUID().toString(), chatId, assistantId, "Test summary")
        db.groupChatMemoryDao().insert(row)
        row
    }

    private fun addWhisper(chatId: String, store: SubagentSessionStore) = runBlocking {
        val threadId = "whisper:$chatId:$assistantId"
        val file = store.pathOf(threadId)
        val row = SubagentThreadEntity(threadId, "agent_phone:$chatId", childSessionPath = file.path, assistantId = assistantId)
        file.parentFile?.mkdirs()
        file.writeText("Test whisper transcript")
        db.subagentThreadDao().upsert(row)
        row
    }

    private fun label(id: Int) = context.getString(id)

    private fun clickDialogButton(id: Int) {
        val inDialog = hasAnyAncestor(hasTestTag(MUSE_DIALOG_CARD_TAG))
        compose.onNode(hasText(label(id)) and hasClickAction() and inDialog)
            .assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun waitForText(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text).assertIsDisplayed()
    }

    private fun waitUntilNoText(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isEmpty() }
    }
}
