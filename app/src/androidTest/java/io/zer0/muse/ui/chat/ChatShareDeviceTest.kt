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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.util.ShareIntentHelper
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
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

@RunWith(AndroidJUnit4::class)
class ChatShareDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val chooser = AtomicReference<Intent>()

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
    fun quickLongPressAndExpandedMenusShareOnlyVisibleMessageText() {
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
        compose.onNodeWithContentDescription(label).performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(body, sharedIntent().getStringExtra(Intent.EXTRA_TEXT))

        compose.runOnIdle { prefs = prefs.copy(quickActionOrder = emptyList()) }
        fun openMenu() = compose.onNodeWithText(body, substring = true, useUnmergedTree = true).performTouchInput { longClick() }
        openMenu()
        compose.onNodeWithText(label).performClick()
        assertEquals(body, sharedIntent().getStringExtra(Intent.EXTRA_TEXT))

        openMenu()
        compose.onNodeWithContentDescription(context.getString(R.string.action_more)).performClick()
        compose.onNodeWithText(label).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(body, sharedIntent().getStringExtra(Intent.EXTRA_TEXT))
        assertEquals(0, conversationRequests)

        openMenu()
        compose.onNodeWithContentDescription(context.getString(R.string.action_more)).performClick()
        compose.onNodeWithText(context.getString(R.string.chat_export_format_confirm)).performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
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
            val whole = context.getString(R.string.chat_share_whole_conversation)
            compose.onNodeWithContentDescription(context.getString(R.string.chat_top_menu_cd)).performClick()
            compose.onNodeWithText(whole).performSemanticsAction(SemanticsActions.OnClick)
            val summary = context.getString(R.string.chat_share_conversation_scope, requested.title)
            compose.onNodeWithText(summary).assertIsDisplayed()
            assertNull(chooser.get())

            compose.onNodeWithText(context.getString(R.string.chat_export_format_confirm)).performClick()
            val send = sharedIntent()
            assertEquals("text/markdown", send.type)
            val markdown = requireNotNull(send.getStringExtra(Intent.EXTRA_TEXT))
            assertTrue(markdown.contains(bodies[0]) && markdown.contains(bodies[1]))
            assertFalse(markdown.contains(bodies[2]))

            val stale = requireNotNull(viewModel.captureSessionExport())
            compose.runOnIdle { viewModel.switchSession(other.id) }
            compose.waitUntil(10_000) { effectiveChatSessionId(viewModel.snapshot) == other.id }
            assertNull(runBlocking { viewModel.prepareSessionShare(context, stale, io.zer0.muse.data.export.ExportFormat.MARKDOWN) })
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
