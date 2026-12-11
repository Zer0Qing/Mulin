package io.zer0.muse.ui.chat

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class MessageCopyDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun quickAndLongPressCopyUseTheSameBodyAsSelection() {
        val body = "One reply to copy"
        val reasoning = "Separate reasoning to copy"
        var message by mutableStateOf(
            UIMessage(role = MessageRole.ASSISTANT, content = "$body\n\n<think>Hidden marker</think>", reasoning = reasoning),
        )
        val quotedBody = "Reply with a quote"
        val quote = "> A visible source excerpt\n\n$quotedBody"
        val prefs = ChatPreferences(
            quickActionOrderCustomized = true,
            quickActionOrder = listOf(QuickAction.COPY.id, QuickAction.REASONING.id),
        )
        var copied = ""
        compose.setContent {
            MuseTheme {
                MessageBubble(
                    msg = message,
                    isStreaming = false,
                    isLastAssistant = true,
                    isTranslating = false,
                    chatPrefs = prefs,
                    onEdit = null,
                    onQuote = {},
                    onRegenerate = {},
                    onTranslate = {},
                    onCopyMessage = { copied = it },
                )
            }
        }
        val copyLabel = context.getString(R.string.common_copy)
        val selectLabel = context.getString(R.string.action_select_text)
        fun openMenu(bodyText: String) {
            compose.onNodeWithText(bodyText, substring = true, useUnmergedTree = true).performTouchInput { longClick() }
        }
        fun assertSelectedText(bodyText: String, expected: String) {
            openMenu(bodyText)
            compose.onNodeWithText(selectLabel).performClick()
            compose.onNode(hasText(expected) and hasAnyAncestor(isDialog())).assertIsDisplayed()
            compose.onNodeWithContentDescription(context.getString(R.string.common_close)).performClick()
        }

        compose.onNodeWithContentDescription(copyLabel).performClick()
        assertEquals(body, copied)
        compose.onNodeWithContentDescription(context.getString(R.string.message_quick_copy_reasoning)).performClick()
        assertEquals(reasoning, copied)
        openMenu(body)
        compose.onNodeWithText(copyLabel).performClick()
        assertEquals(body, copied)
        assertSelectedText(body, body)

        compose.runOnIdle { message = UIMessage(role = MessageRole.USER, content = quote) }
        assertSelectedText(quotedBody, quote)
        compose.onNodeWithContentDescription(copyLabel).performClick()
        assertEquals(quote, copied)

        compose.runOnIdle {
            message = UIMessage(role = MessageRole.ASSISTANT, content = "<think>Hidden marker</think>", reasoning = reasoning)
        }
        compose.onNodeWithContentDescription(copyLabel).assertDoesNotExist()
        compose.onNodeWithContentDescription(context.getString(R.string.message_quick_copy_reasoning)).performClick()
        assertEquals(reasoning, copied)
    }

    @Test
    fun selectionCopiesOrderedBodiesToTheSystemClipboard() {
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val viewModel = koin.get<ChatViewModel>()
        val previous = viewModel.snapshot.currentSessionId
        val session = SessionEntity(UUID.randomUUID().toString(), "Clipboard fixture", 1, 1)
        val roles = listOf(MessageRole.USER, MessageRole.ASSISTANT)
        val bodies = listOf("> The source excerpt\n\nQuestion for selection", "Answer for selection")
        val messages = roles.mapIndexed { index, role ->
            MessageEntity(
                id = UUID.randomUUID().toString(),
                sessionId = session.id,
                role = role.name,
                content = if (role == MessageRole.ASSISTANT) "${bodies[index]}\n\n<think>Hidden marker</think>" else bodies[index],
                createdAt = index.toLong() + 1,
                seq = index.toLong() + 1,
            )
        }
        val clipboard = requireNotNull(context.getSystemService(ClipboardManager::class.java))
        runBlocking {
            database.sessionDao().insert(session)
            messages.forEach { database.messageDao().upsert(it) }
        }
        try {
            compose.setContent {
                MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) }
            }
            compose.runOnIdle { viewModel.switchSession(session.id) }
            compose.waitUntil(10_000) {
                effectiveChatSessionId(viewModel.snapshot) == session.id &&
                    viewModel.messages.value.any { it.id.toString() == messages.last().id }
            }
            val savedClip = clipboard.primaryClip
            try {
                compose.runOnIdle { viewModel.setSelectionMode(true) }
                val copy = compose.onNodeWithText(context.getString(R.string.common_copy))
                copy.assertIsNotEnabled()
                compose.onNodeWithText(context.getString(R.string.settings_mcp_more)).performClick()
                compose.onNodeWithText(context.getString(R.string.groupchat_select_all)).performClick()
                copy.performClick()
                val userLabel = context.getString(R.string.favorites_role_user)
                val assistantLabel = context.getString(R.string.channel_conversation_role_assistant)
                val expected = "$userLabel\n${bodies.first()}\n\n$assistantLabel\n${bodies.last()}"
                compose.waitUntil(5_000) { clipboard.primaryClip?.getItemAt(0)?.text?.toString() == expected }
            } finally {
                if (savedClip == null) clipboard.clearPrimaryClip() else clipboard.setPrimaryClip(savedClip)
            }
        } finally {
            compose.runOnIdle {
                viewModel.setSelectionMode(false)
                previous?.let(viewModel::switchSession)
            }
            runBlocking {
                messages.forEach { database.messageDao().deleteById(it.id) }
                database.sessionDao().deleteById(session.id)
            }
        }
    }
}
