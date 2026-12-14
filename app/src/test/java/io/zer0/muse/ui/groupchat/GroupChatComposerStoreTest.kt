package io.zer0.muse.ui.groupchat

import android.app.Application
import io.zer0.muse.ui.chat.SavedTextBubble
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, manifest = Config.NONE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class GroupChatComposerStoreTest {
    @get:Rule val directory = TemporaryFolder()

    @Test
    fun clearingLastContentRemovesPersistedDraftAndLeavesOtherGroupsAlone() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        fun newStore() = GroupChatComposerStore(backgroundScope, dispatcher).apply {
            configureStorage(directory.root) { _, _ -> false }
        }
        val store = newStore()
        for (id in listOf("a", "b")) {
            store.observe(id).first()
            assertTrue(store.update(id) { it.copy(text = id) })
        }
        runCurrent()
        assertTrue(store.update("a") { it.copy(text = "") })
        runCurrent()
        val reopened = newStore()
        assertEquals("", reopened.observe("a").first().text)
        assertEquals("b", reopened.observe("b").first().text)
    }

    @Test
    fun deletingTheLastImageOrFileDoesNotRestoreTheOldReference() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        fun newStore() = GroupChatComposerStore(backgroundScope, dispatcher).apply {
            configureStorage(directory.root) { _, _ -> false }
        }
        val store = newStore()
        val attachment = FileAttachment("test.txt", "text/plain", storageId = "06292f7885744890923fe730d7129951")
        store.observe("image").first()
        store.observe("file").first()
        assertTrue(store.update("image") { it.copy(images = listOf("sample")) })
        assertTrue(store.update("file") { it.copy(files = listOf(attachment)) })
        runCurrent()
        val restored = newStore()
        assertEquals(listOf("sample"), restored.observe("image").first().images)
        assertEquals(listOf(attachment), restored.observe("file").first().files)
        assertTrue(restored.update("image") { it.copy(images = emptyList()) })
        assertTrue(restored.update("file") { it.copy(files = emptyList()) })
        runCurrent()
        val disk = GroupChatDraftFiles(directory.root)
        assertEquals(null, disk.read("image"))
        assertEquals(null, disk.read("file"))
        val reopened = newStore()
        assertEquals(GroupComposerDraft(), reopened.observe("image").first())
        assertEquals(GroupComposerDraft(), reopened.observe("file").first())
    }

    @Test
    fun `knowledge links do not use local file excerpt slots`() {
        val localFiles = List(GROUP_FILE_EXCERPT_LIMIT) { FileAttachment("file-$it", "text/plain") }
        val knowledge = FileAttachment("Reference", "text/plain", knowledgeDocumentId = "document")
        assertEquals(GROUP_FILE_EXCERPT_LIMIT, (localFiles + knowledge).groupFileExcerptCount())
    }

    @Test
    fun `recreated store restores each group's text and attachment references`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val first = GroupChatComposerStore(backgroundScope, dispatcher)
        first.configureStorage(directory.root) { _, _ -> false }
        first.observe("group-A").first()
        first.observe("group-B").first()
        val attachment = FileAttachment("notes.txt", "text/plain", storageId = "06292f7885744890923fe730d7129951")
        val images = (25 downTo 1).map { "image-data-$it" }
        assertTrue(
            first.update("group-A") {
                it.copy(text = "Draft for A", images = images, files = listOf(attachment))
            },
        )
        assertTrue(first.update("group-B") { it.copy(text = "Draft for B") })
        runCurrent()

        val recreated = GroupChatComposerStore(backgroundScope, dispatcher)
        recreated.configureStorage(directory.root) { _, _ -> false }
        val restored = recreated.observe("group-A").first()
        assertEquals("Draft for A", restored.text)
        assertEquals(images, restored.images)
        assertEquals(listOf(attachment), restored.files)
        assertEquals("Draft for B", recreated.observe("group-B").first().text)
        assertFalse(restored.sending)
    }

    @Test
    fun `recreated store discards a committed submission and keeps an unfinished one`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val original = GroupChatComposerStore(backgroundScope, dispatcher)
        original.configureStorage(directory.root) { _, _ -> false }
        val savedId = mutableMapOf<String, String>()
        for (chat in listOf("committed", "unfinished")) {
            original.observe(chat).first()
            original.update(chat) { it.copy(text = chat) }
            assertTrue(
                original.send(chat, original.read(chat), clearOnSuccess = true) { _, messageId ->
                    savedId[chat] = messageId
                    awaitCancellation()
                },
            )
        }
        runCurrent()
        val recreated = GroupChatComposerStore(backgroundScope, dispatcher)
        recreated.configureStorage(directory.root) { chat, id -> chat == "committed" && savedId[chat] == id }

        assertEquals("", recreated.observe("committed").first().text)
        val unfinished = recreated.observe("unfinished").first()
        assertEquals("unfinished", unfinished.text)
        assertEquals(savedId["unfinished"], unfinished.pendingMessageId)
        assertTrue(unfinished.sendFailed)
        assertFalse(unfinished.sending)
    }

    @Test
    fun newPhotoSendAnnouncesItsExactIdAndRetryDoesNotAnnounceAgain() = runTest {
        val store = GroupChatComposerStore(backgroundScope, StandardTestDispatcher(testScheduler))
        val chatId = "group"
        assertTrue(store.update(chatId) { it.copy(images = listOf("photo")) })
        val announced = mutableListOf<String>()
        val attempted = mutableListOf<String>()

        assertTrue(
            store.send(chatId, store.read(chatId), clearOnSuccess = true, onNewMessageQueued = { announced += it }) { _, id ->
                attempted += id
                false
            },
        )
        val firstId = announced.single()
        assertEquals(firstId, store.read(chatId).pendingMessageId)
        runCurrent()
        assertTrue(store.read(chatId).sendFailed)
        assertEquals(listOf("photo"), store.read(chatId).images)

        assertTrue(
            store.send(chatId, store.read(chatId), clearOnSuccess = true, onNewMessageQueued = { announced += it }) { _, id ->
                attempted += id
                true
            },
        )
        runCurrent()
        assertEquals(listOf(firstId, firstId), attempted)
        assertEquals(listOf(firstId), announced)
        assertTrue(store.read(chatId).images.isEmpty())
    }

    @Test
    fun `saved text reopens independently of editor and only the accepted selection is consumed`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val first = SavedTextBubble("First")
        val second = SavedTextBubble("Second")
        val third = SavedTextBubble("Third")
        val accepted = CompletableDeferred<String>()
        var attempts = 0
        fun newStore(submitted: suspend (String, String) -> Boolean) =
            GroupChatComposerStore(backgroundScope, dispatcher).apply { configureStorage(directory.root, submitted) }
        val original = newStore { _, _ -> false }
        original.observe("A").first()
        assertTrue(original.update("A") { it.copy(text = "Editor draft") })
        assertTrue(original.changeSavedText("A") { it.copy(savedText = listOf(first, second, third)) })
        assertEquals(0, attempts)
        val started = original.send("A", original.read("A"), clearOnSuccess = false, selectedText = listOf(first, second)) { _, messageId ->
            attempts += 1
            accepted.complete(messageId)
            awaitCancellation()
        }
        assertTrue(started)
        runCurrent()
        assertEquals(1, attempts)

        val acceptedId = accepted.await()
        val onDisk = checkNotNull(GroupChatDraftFiles(directory.root).read("A"))
        assertEquals(acceptedId, onDisk.pendingSavedTextId)
        assertEquals(listOf(first, second), onDisk.submittedText)
        val reopened = newStore { chat, id -> chat == "A" && id == acceptedId }
        val restored = reopened.observe("A").first()
        assertEquals("Editor draft", restored.text)
        assertEquals(listOf(third), restored.savedText)
        assertEquals(null, restored.pendingSavedTextId)
        assertTrue(reopened.observe("B").first().savedText.isEmpty())
        assertEquals(1, attempts)
        assertTrue(reopened.send("A", restored, clearOnSuccess = true) { _, _ -> true })
        runCurrent()
        assertEquals("", reopened.read("A").text)
        assertEquals(listOf(third), reopened.read("A").savedText)
    }
}
