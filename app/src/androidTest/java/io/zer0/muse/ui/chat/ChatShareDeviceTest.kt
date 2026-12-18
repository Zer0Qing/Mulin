package io.zer0.muse.ui.chat

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.export.ExportFormat
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.util.ShareIntentHelper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class ChatShareDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val chooser = AtomicReference<Intent>()

    @Test
    fun incomingTextCreatesANewDraftAndKeepsThePreviousOne() {
        val database = GlobalContext.get().get<MuseDb>()
        val model = GlobalContext.get().get<ChatViewModel>()
        val previous = model.snapshot.currentSessionId
        val source = SessionEntity(UUID.randomUUID().toString(), "Original draft", 1, 1)
        var created: String? = null
        runBlocking { database.sessionDao().insert(source) }
        try {
            compose.runOnIdle { model.switchSession(source.id) }
            compose.waitUntil(10_000) { model.snapshot.currentSessionId == source.id && !model.snapshot.isSwitchingSession }
            compose.runOnIdle { model.updateInput("Old unsent text") }
            val delivery = runBlocking {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    model.receiveExternalDraft("Shared text", emptyList())
                }
            }
            assertTrue(delivery.recipient != null)
            val targetId = requireNotNull(model.snapshot.currentSessionId)
            assertNotEquals(source.id, targetId)
            created = targetId
            assertEquals("Shared text", model.snapshot.input)
            val original = runBlocking { requireNotNull(database.sessionDao().getById(source.id)) }
            assertEquals("Old unsent text", ChatInputDraft.decode(original.inputDraft.orEmpty()).text)
            val target = runBlocking { requireNotNull(database.sessionDao().getById(targetId)) }
            assertEquals("Shared text", ChatInputDraft.decode(target.inputDraft.orEmpty()).text)
            assertTrue(model.messages.value.isEmpty())
        } finally {
            compose.runOnIdle { previous?.let(model::switchSession) }
            runBlocking {
                created?.let { database.sessionDao().deleteById(it) }
                database.sessionDao().deleteById(source.id)
            }
        }
    }

    @Test
    fun privateSingleImageGetsAReadableProviderUriAndMatchingClip() {
        val file = java.io.File.createTempFile("single-image-", ".png", context.cacheDir)
        try {
            file.writeText("fixture")
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, Uri.fromFile(file))
            }
            val chooserIntent = ShareIntentHelper.buildChooserIntent(context, send)
            val granted = requireNotNull(send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
            assertEquals("content", granted.scheme)
            assertEquals(granted, send.clipData?.getItemAt(0)?.uri)
            assertTrue(chooserIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertEquals("fixture", context.contentResolver.openInputStream(granted)?.bufferedReader()?.use { it.readText() })
        } finally {
            file.delete()
        }
    }

    @Test
    fun largeUtf8MessagesUseDistinctFilesWithReadableChooserUris() {
        val body = "汉".repeat(34_000)
        val initial = ShareIntentHelper.buildTextOrFileIntent(context, "text/plain", body, "Message", "muse-test", "txt")
        val later = ShareIntentHelper.buildTextOrFileIntent(context, "text/plain", body + " edited", "Message", "muse-test", "txt")
        val initialUri = requireNotNull(initial.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        val laterUri = requireNotNull(later.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        try {
            assertNotEquals(initialUri, laterUri)
            assertNull(initial.getStringExtra(Intent.EXTRA_TEXT))
            assertEquals(initialUri, initial.clipData?.getItemAt(0)?.uri)
            val chooserIntent = ShareIntentHelper.buildChooserIntent(context, initial, "Share text")
            assertTrue(chooserIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertEquals(body, context.contentResolver.openInputStream(initialUri)?.bufferedReader()?.use { it.readText() })
            assertEquals(body + " edited", context.contentResolver.openInputStream(laterUri)?.bufferedReader()?.use { it.readText() })
        } finally {
            context.contentResolver.delete(initialUri, null, null)
            context.contentResolver.delete(laterUri, null, null)
        }
    }

    @Test
    fun quickButtonMoreAndDoubleTapShareOnlyVisibleMessageText() {
        val body = "One reply to share"
        val msg = UIMessage(role = MessageRole.ASSISTANT, content = "$body\n\n<think>Private thought</think>")
        var prefs by mutableStateOf(ChatPreferences(quickActionOrderCustomized = true, quickActionOrder = listOf(QuickAction.SHARE.id)))
        var conversationRequests = 0
        compose.setContent {
            val base = LocalContext.current
            val recording = remember(base) { RecordingContext(base) }
            CompositionLocalProvider(LocalContext provides recording) {
                MuseTheme {
                    MessageBubble(
                        msg = msg,
                        isStreaming = false,
                        isLastAssistant = true,
                        isTranslating = false,
                        onEdit = {},
                        onQuote = {},
                        onRegenerate = {},
                        onTranslate = {},
                        onShareConversation = { conversationRequests++ },
                        chatPrefs = prefs,
                    )
                }
            }
        }

        val label = context.getString(R.string.chat_share_message_text)
        compose.onNodeWithContentDescription(label).assertIsDisplayed().performClick()
        assertEquals(body, sharedIntent().getStringExtra(Intent.EXTRA_TEXT))

        compose.onNodeWithContentDescription(context.getString(R.string.action_more)).performClick()
        compose.tapChatSheetAction(label)
        assertEquals(body, sharedIntent().getStringExtra(Intent.EXTRA_TEXT))

        compose.runOnIdle { prefs = prefs.copy(quickActionOrder = emptyList()) }
        compose.onNodeWithContentDescription(label).assertDoesNotExist()
        compose.doubleTapMessageBody(body, substring = true)
        compose.tapChatSheetAction(label)
        assertEquals(body, sharedIntent().getStringExtra(Intent.EXTRA_TEXT))
        assertEquals(0, conversationRequests)

        compose.doubleTapMessageBody(body, substring = true)
        compose.tapChatSheetAction(context.getString(R.string.chat_share_whole_conversation))
        compose.runOnIdle { assertEquals(1, conversationRequests) }
        assertNull(chooser.get())
    }

    @Test
    fun conversationMenuPreviewsTheNamedSessionAndExportsItsMessages() {
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val viewModel = koin.get<ChatViewModel>()
        val previous = viewModel.snapshot.currentSessionId
        val requested = SessionEntity(UUID.randomUUID().toString(), "Whole share fixture", 1, 1)
        val other = SessionEntity(UUID.randomUUID().toString(), "Other share fixture", 1, 1)
        val bodies = listOf("Question from this chat", "Reply from this chat", "Text from the unrelated chat")
        val messages = bodies.mapIndexed { index, body ->
            MessageEntity(
                id = UUID.randomUUID().toString(),
                sessionId = if (index < 2) requested.id else other.id,
                role = if (index == 1) MessageRole.ASSISTANT.name else MessageRole.USER.name,
                content = body,
                createdAt = index.toLong() + 1,
                seq = index.toLong() + 1,
            )
        }
        runBlocking {
            database.sessionDao().insert(requested)
            database.sessionDao().insert(other)
            messages.forEach { database.messageDao().upsert(it) }
        }
        try {
            compose.setContent {
                val base = LocalContext.current
                val recording = remember(base) { RecordingContext(base) }
                CompositionLocalProvider(LocalContext provides recording) {
                    MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) }
                }
            }
            compose.runOnIdle { viewModel.switchSession(requested.id) }
            compose.waitUntil(10_000) {
                effectiveChatSessionId(viewModel.snapshot) == requested.id && viewModel.snapshot.sessions.any { it.id == requested.id } &&
                    viewModel.messages.value.any { it.content == bodies[1] }
            }
            val export = context.getString(R.string.chat_export_format_confirm)
            val summary = context.getString(R.string.ux89_share_session, requested.title)
            fun openPreview() {
                compose.onNodeWithContentDescription(context.getString(R.string.chat_top_menu_cd)).performClick()
                compose.tapChatSheetAction(export)
                compose.waitUntil(10_000) { compose.onNodeWithText(summary).isDisplayed() }
            }
            openPreview()
            val pdf = hasText("PDF") and hasClickAction()
            if (compose.onAllNodes(pdf).fetchSemanticsNodes().isEmpty()) {
                compose.onNodeWithContentDescription(context.getString(R.string.ux89_share_format)).performClick()
            }
            compose.onNode(pdf).performClick()
            val fileSummary = context.getString(R.string.ux89_share_attachments, 1)
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(fileSummary)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(fileSummary).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.common_cancel)).performClick()
            compose.onNodeWithText(summary).assertDoesNotExist()
            assertNull(chooser.get())

            openPreview()
            compose.onNodeWithText(summary).assertIsDisplayed()
            assertNull(chooser.get())

            compose.onNodeWithText(context.getString(R.string.ux89_share_continue)).assertIsDisplayed().performClick()
            val send = sharedIntent()
            assertEquals("text/markdown", send.type)
            val markdown = requireNotNull(send.getStringExtra(Intent.EXTRA_TEXT))
            assertTrue(markdown.contains(bodies[0]) && markdown.contains(bodies[1]))
            assertFalse(markdown.contains(bodies[2]))

            val plainRequest = requireNotNull(viewModel.captureSessionExport())
            val template = viewModel.snapshot.shareTemplate
            val prepared = AtomicReference<Intent>()
            assertTrue(
                runBlocking {
                    val preview = requireNotNull(viewModel.previewSessionShare(plainRequest, ExportFormat.PLAIN_TEXT, template))
                    viewModel.prepareSessionShare(context, preview) { intent ->
                        prepared.set(intent)
                        true
                    }
                },
            )
            val plain = requireNotNull(prepared.get())
            assertEquals("text/plain", plain.type)
            assertTrue(plain.getStringExtra(Intent.EXTRA_TEXT).orEmpty().contains(bodies[1]))
            val staleRequest = requireNotNull(viewModel.captureSessionExport())
            val stale = requireNotNull(
                runBlocking {
                    viewModel.previewSessionShare(staleRequest, ExportFormat.MARKDOWN, template)
                },
            )
            compose.runOnIdle { viewModel.switchSession(other.id) }
            compose.waitUntil(10_000) { effectiveChatSessionId(viewModel.snapshot) == other.id }
            assertFalse(
                runBlocking {
                    viewModel.prepareSessionShare(context, stale) { error("Stale preview must not start sharing") }
                },
            )
        } finally {
            compose.runOnIdle { previous?.let(viewModel::switchSession) }
            runBlocking {
                messages.forEach { database.messageDao().deleteById(it.id) }
                database.sessionDao().deleteById(requested.id)
                database.sessionDao().deleteById(other.id)
            }
        }
    }

    private fun sharedIntent(): Intent {
        compose.waitUntil(5_000) { chooser.get() != null }
        val wrapper = requireNotNull(chooser.getAndSet(null))
        assertEquals(Intent.ACTION_CHOOSER, wrapper.action)
        return requireNotNull(wrapper.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
    }

    private inner class RecordingContext(base: Context) : ContextWrapper(base) {
        override fun startActivity(intent: Intent) {
            if (intent.action == Intent.ACTION_CHOOSER) chooser.set(intent) else super.startActivity(intent)
        }
    }
}
