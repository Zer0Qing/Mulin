package io.zer0.muse.ui.groupchat

import android.app.Application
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
        assertTrue(first.update("group-A") {
            it.copy(text = "Draft for A", images = listOf("image-data"), files = listOf(attachment))
        })
        assertTrue(first.update("group-B") { it.copy(text = "Draft for B") })
        runCurrent()

        val recreated = GroupChatComposerStore(backgroundScope, dispatcher)
        recreated.configureStorage(directory.root) { _, _ -> false }
        val restored = recreated.observe("group-A").first()
        assertEquals("Draft for A", restored.text)
        assertEquals(listOf("image-data"), restored.images)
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
            assertTrue(original.send(chat, original.read(chat), clearOnSuccess = true) { _, messageId ->
                savedId[chat] = messageId
                awaitCancellation()
            })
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
}
