package io.zer0.muse.ui.chat

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class MessageCopyDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun quickAndDoubleTapCopyUseTheSameBodyAsSelection() {
        val body = "One reply to copy"
        val reasoning = "Separate reasoning for this reply"
        var message by mutableStateOf(
            UIMessage(role = MessageRole.ASSISTANT, content = "$body\n\n<think>Hidden marker</think>", reasoning = reasoning),
        )
        val quotedBody = "Reply with a quote"
        val quote = "> A visible source excerpt\n\n$quotedBody"
        val prefs = ChatPreferences(
            showReasoning = true,
            quickActionOrderCustomized = true,
            quickActionOrder = listOf(QuickAction.COPY.id, "reasoning"),
        )
        var copied = ""
        var reasoningExpanded by mutableStateOf(false)
        compose.setContent {
            MuseTheme {
                MessageBubble(
                    msg = message,
                    isStreaming = false,
                    isLastAssistant = true,
                    isTranslating = false,
                    chatPrefs = prefs,
                    isReasoningExpanded = reasoningExpanded,
                    onToggleReasoningExpanded = { reasoningExpanded = !reasoningExpanded },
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
        fun assertSelectedText(bodyText: String, expected: String) {
            compose.doubleTapMessageBody(bodyText, substring = true)
            compose.tapChatSheetAction(selectLabel)
            compose.onNode(hasText(expected) and hasAnyAncestor(isDialog())).assertIsDisplayed()
            compose.onNodeWithContentDescription(context.getString(R.string.common_close)).performClick()
        }

        compose.onNodeWithText(context.getString(R.string.ux91_traceui_thinking)).performClick()
        compose.onNodeWithText(reasoning, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription(copyLabel).performClick()
        assertEquals(body, copied)
        compose.runOnIdle { copied = "" }
        compose.doubleTapMessageBody(body, substring = true)
        compose.tapChatSheetAction(copyLabel)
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
        compose.onNodeWithText(reasoning, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun unnamedUserShowsOneAvatarInitialAndNamedUserKeepsTheName() {
        val message = UIMessage(role = MessageRole.USER, content = "User message")
        var name by mutableStateOf(" ")
        var showAvatar by mutableStateOf(true)
        var showName by mutableStateOf(true)
        compose.setContent {
            MuseTheme {
                MessageBubble(
                    msg = message,
                    isStreaming = false,
                    isLastAssistant = false,
                    isTranslating = false,
                    chatPrefs = ChatPreferences(showUserName = showName),
                    showUserAvatar = showAvatar,
                    userName = name,
                    userAvatarText = name.ifBlank { "U" },
                    onEdit = null,
                    onQuote = {},
                    onRegenerate = null,
                    onTranslate = {},
                )
            }
        }

        compose.onAllNodesWithText("U", useUnmergedTree = true).assertCountEquals(1)
        compose.runOnIdle { showAvatar = false }
        compose.onAllNodesWithText("U", useUnmergedTree = true).assertCountEquals(0)
        compose.runOnIdle { name = "Riley" }
        compose.onNodeWithText("Riley").assertIsDisplayed()
        compose.runOnIdle { showAvatar = true }
        compose.onNodeWithText("R").assertIsDisplayed()
        compose.onNodeWithText("Riley").assertIsDisplayed()
        compose.runOnIdle { showName = false }
        compose.onNodeWithText("Riley").assertDoesNotExist()
        compose.onNodeWithText("R").assertIsDisplayed()
    }

    @Test
    fun longPressSelectsTextWithoutOpeningTheMessageMenu() {
        val body = "Select this word"
        val copyOffered = CompletableDeferred<Boolean>()
        val toolbar = object : TextContextMenuProvider {
            override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
                val items = dataProvider.data().components.filterIsInstance<TextContextMenuItem>()
                copyOffered.complete(items.any { it.key === TextContextMenuKeys.CopyKey })
                awaitCancellation()
            }
        }
        compose.setContent {
            MuseTheme {
                CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides toolbar) {
                    MessageBubble(
                        msg = UIMessage(role = MessageRole.USER, content = body),
                        isStreaming = false,
                        isLastAssistant = false,
                        isTranslating = false,
                        onEdit = null,
                        onQuote = {},
                        onRegenerate = null,
                        onTranslate = {},
                    )
                }
            }
        }
        val text = compose.onNodeWithText(body, useUnmergedTree = true).assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        text.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
        val position = layouts.single().getBoundingBox(body.indexOf("this") + 1).center
        text.performTouchInput { longClick(position) }
        compose.waitUntil(5_000) { copyOffered.isCompleted }
        assertTrue(runBlocking { copyOffered.await() })
        compose.onNode(isDialog()).assertDoesNotExist()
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
