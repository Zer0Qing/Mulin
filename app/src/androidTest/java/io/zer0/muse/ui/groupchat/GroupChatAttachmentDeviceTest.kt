package io.zer0.muse.ui.groupchat

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.common.AppJson
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.backup.BackupBinaryFiles
import io.zer0.muse.data.groupchat.GroupAttachmentStore
import io.zer0.muse.data.groupchat.GroupAttachmentTooLarge
import io.zer0.muse.data.groupchat.GroupChatEntity
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.data.groupchat.decodeGroupAttachments
import io.zer0.muse.data.groupchat.groupAttachmentSerializer
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.ui.theme.MuseTheme
import java.io.File
import java.io.RandomAccessFile
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class GroupChatAttachmentDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database get() = GlobalContext.get().get<MuseDb>()
    private val repository get() = GlobalContext.get().get<GroupChatRepository>()

    @Test
    fun choosingSendingAndReopeningAFileKeepsTheOriginalBytes() {
        val chatId = UUID.randomUUID().toString()
        val contents = "Group attachment text fixture."
        val displayName = "Group review.txt"
        val file = File.createTempFile("group-input-", ".txt", context.cacheDir).apply { writeText(contents) }
        val exported = File.createTempFile("group-output-", ".txt", context.cacheDir)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file, displayName)
        val destination = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", exported)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val picker = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? = when (intent.action) {
                Intent.ACTION_OPEN_DOCUMENT -> Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri))
                Intent.ACTION_CREATE_DOCUMENT -> Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(destination))
                else -> null
            }
        }
        val chooser = AtomicReference<Intent>()
        instrumentation.addMonitor(picker)
        try {
            withGroup(chatId) {
                var showing by mutableStateOf(true)
                compose.setContent {
                    val base = LocalContext.current
                    val recording = remember(base) {
                        object : ContextWrapper(base) {
                            override fun startActivity(intent: Intent) {
                                if (intent.action == Intent.ACTION_CHOOSER) chooser.set(intent) else super.startActivity(intent)
                            }
                        }
                    }
                    CompositionLocalProvider(LocalContext provides recording) {
                        MuseTheme { if (showing) GroupChatDetailScreen(chatId, onBack = {}) }
                    }
                }
                val tools = label(R.string.groupchat_tools)
                compose.onNodeWithContentDescription(tools).performClick()
                val attachment = label(R.string.chat_tool_attachment)
                waitForText(attachment)
                compose.onNodeWithText(attachment).performClick()
                waitForText(displayName)
                assertTrue(ProcessWriteGate.begin())
                try {
                    compose.onNodeWithContentDescription(label(R.string.groupchat_send)).performClick()
                    waitForText(label(R.string.groupchat_send_failed))
                    compose.onNodeWithText(displayName).assertIsDisplayed()
                    assertEquals(0, runBlocking { database.groupChatMessageDao().countByChat(chatId) })
                } finally {
                    ProcessWriteGate.end()
                }
                compose.onNodeWithContentDescription(label(R.string.groupchat_send)).performClick()
                compose.waitUntil(8_000) {
                    runBlocking { database.groupChatMessageDao().countByChat(chatId) == 1 }
                }
                val saved = runBlocking { database.groupChatMessageDao().getRecentMessages(chatId, 1).single() }
                val metadata = decodeGroupAttachments(saved.fileAttachmentsJson).single()
                assertEquals("", metadata.base64)
                assertEquals(contents, metadata.excerpt)
                assertNotNull(metadata.storageId)

                compose.runOnIdle { showing = false }
                compose.waitForIdle()
                compose.runOnIdle { showing = true }
                waitForText(displayName)
                compose.onNodeWithText(displayName).performClick()
                waitForText(contents)
                compose.onNodeWithText(contents).assertIsDisplayed()
                compose.onNodeWithText(label(R.string.channel_attachment_open)).performClick()
                compose.waitUntil(8_000) { chooser.get() != null }
                val wrapper = requireNotNull(chooser.getAndSet(null))
                val viewer = requireNotNull(wrapper.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
                assertEquals(Intent.ACTION_VIEW, viewer.action)
                assertTrue(viewer.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
                assertEquals(contents, requireNotNull(context.contentResolver.openInputStream(requireNotNull(viewer.data))).bufferedReader().use { it.readText() })
                compose.onNodeWithText(label(R.string.workspace_export)).performClick()
                compose.waitUntil(8_000) { exported.readText() == contents }
                val original = runBlocking { requireNotNull(repository.readAttachment(chatId, saved.id, 0)).second }
                assertTrue(BackupBinaryFiles.listForStreaming(context.filesDir).any { (_, source) -> source == original })
            }
        } finally {
            instrumentation.removeMonitor(picker)
            file.delete()
            exported.delete()
        }
    }

    @Test
    fun anInlineAttachmentLargerThanACursorWindowRemainsReadable() = runBlocking {
        val chatId = UUID.randomUUID().toString()
        withGroup(chatId) {
            val bytes = ByteArray(2_500_000) { (it * 31).toByte() }
            val attachment = FileAttachment("Legacy group note.txt", "text/plain", Base64.getEncoder().encodeToString(bytes))
            val row = GroupChatMessageEntity(
                UUID.randomUUID().toString(), chatId, "user", "local_user", "User", "Legacy file",
                fileAttachmentsJson = AppJson.encodeToString(groupAttachmentSerializer, listOf(attachment)),
            )
            database.groupChatMessageDao().upsert(row)
            val restored = repository.getRecentMessagesPaged(chatId).single()
            assertTrue(restored.fileAttachmentsJson.length < 512)
            val (metadata, file) = requireNotNull(repository.readAttachment(chatId, row.id, 0))
            assertEquals(attachment.name, metadata.name)
            assertArrayEquals(bytes, file.readBytes())
        }
    }

    @Test
    fun readingOneByteOverTheLimitRejectsTheFileAndRemovesThePartialCopy() = runBlocking {
        val chatId = UUID.randomUUID().toString()
        val file = File.createTempFile("oversized-group-input-", ".txt", context.cacheDir)
        try {
            RandomAccessFile(file, "rw").use { it.setLength(GroupAttachmentStore.MAX_BYTES + 1) }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val before = BackupBinaryFiles.listForStreaming(context.filesDir).map { it.first }.toSet()
            val result = runCatching { repository.importAttachment(chatId, uri) {} }
            assertTrue(result.exceptionOrNull() is GroupAttachmentTooLarge)
            assertEquals(before, BackupBinaryFiles.listForStreaming(context.filesDir).map { it.first }.toSet())
        } finally {
            file.delete()
        }
    }

    private inline fun withGroup(chatId: String, run: () -> Unit) {
        runBlocking { database.groupChatDao().insert(GroupChatEntity(chatId, "Group attachment fixture", memberIdsJson = "[]")) }
        try {
            run()
        } finally {
            runBlocking { repository.deleteChat(chatId) }
        }
    }

    private fun waitForText(text: String) {
        compose.waitUntil(8_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun label(id: Int): String = context.getString(id)
}
