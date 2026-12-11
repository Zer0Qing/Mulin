package io.zer0.muse.ui.agentbot

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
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
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.agentbot.AgentBotUiState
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
class AgentMessageCopyDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun activeAgentCopiesOnlyTheBodyAndKeepsSelectionStableAcrossUpdates() {
        val body = "Agent reply for copying"
        val reasoning = "Separate agent reasoning"
        var message by mutableStateOf(
            AgentBotUiState.PublishedMessage(
                messageId = UUID.randomUUID().toString(),
                role = AgentBotUiState.Role.BOT,
                text = "$body\n\n<think>Hidden marker</think>\n\n$card",
                createdAt = 1L,
                reasoning = reasoning,
            ),
        )
        compose.setContent {
            MuseTheme {
                AgentMessageBubble(
                    message = message,
                    reactions = emptyList(),
                    onRetry = {},
                    onDelete = {},
                    onReact = {},
                    onRemoveReaction = {},
                    chatPreferences = ChatPreferences(agentShowThinking = true, reasoningExpandedByDefault = true),
                )
            }
        }
        withClipboard { clipboard ->
            val copy = label(R.string.common_copy)
            val select = label(R.string.action_select_text)
            val copyReasoning = label(R.string.message_quick_copy_reasoning)
            longPress(body)
            compose.onNodeWithText(copy).performClick()
            waitForClipboard(clipboard, body)
            longPress(body)
            compose.onNodeWithText(copyReasoning).performClick()
            waitForClipboard(clipboard, reasoning)

            longPress(body)
            compose.onNodeWithText(select).performClick()
            compose.runOnIdle { message = message.copy(text = "Updated while selecting") }
            compose.onNode(hasText(body) and hasAnyAncestor(isDialog())).assertIsDisplayed()
            compose.onNodeWithContentDescription(copy).performClick()
            waitForClipboard(clipboard, body)

            compose.runOnIdle { message = message.copy(text = card) }
            longPress(reasoning)
            compose.onNodeWithText(copy).assertDoesNotExist()
            compose.onNodeWithText(select).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.chat_share_message_text)).assertDoesNotExist()
            compose.onNodeWithText(copyReasoning).performClick()
            waitForClipboard(clipboard, reasoning)
        }
    }

    @Test
    fun userMessageShowsResendAndOnlyTheActionsSuppliedByItsHost() {
        var actionsAvailable by mutableStateOf(true)
        var resends = 0
        var selectedReaction: String? = null
        val body = "User message for menu"
        val message = AgentBotUiState.PublishedMessage(UUID.randomUUID().toString(), AgentBotUiState.Role.USER, body, 1L)
        compose.setContent {
            MuseTheme {
                AgentMessageBubble(
                    message = message,
                    reactions = emptyList(),
                    onRetry = if (actionsAvailable) ({ resends++ }) else null,
                    onDelete = {},
                    onReact = { selectedReaction = it },
                    onRemoveReaction = {},
                )
            }
        }
        longPress(body)
        compose.onNodeWithText("👍").assertDoesNotExist()
        compose.onNodeWithContentDescription(label(R.string.chat_reaction_like)).performClick()
        compose.runOnIdle { assertEquals("👍", selectedReaction) }
        longPress(body)
        compose.onNodeWithText(label(R.string.agent_screen_retry_message)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.common_edit)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.message_action_quote)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.agent_message_resend)).performClick()
        compose.runOnIdle {
            assertEquals(1, resends)
            actionsAvailable = false
        }
        longPress(body)
        compose.onNodeWithText(label(R.string.agent_message_resend)).assertDoesNotExist()
    }

    @Test
    fun readOnlyHistoryCopiesAuthoredMarkupAndClosingLeavesClipboardIntact() {
        val database = GlobalContext.get().get<MuseDb>()
        val assistantId = UUID.randomUUID().toString()
        val session = SessionEntity(
            id = UUID.randomUUID().toString(),
            title = "Agent clipboard history fixture",
            createdAt = 1L,
            updatedAt = 2L,
            assistantId = assistantId,
            isAgentSession = true,
        )
        val marker = "Saved question with markup"
        val body = "> A visible excerpt\n\n$marker\n\n```xml\n<think>Authored example</think>\n```"
        val message = MessageEntity(
            id = UUID.randomUUID().toString(),
            sessionId = session.id,
            role = MessageRole.USER.name,
            content = body,
            createdAt = 2L,
            seq = 1L,
        )
        runBlocking {
            database.sessionDao().insert(session)
            database.messageDao().upsert(message)
        }
        try {
            compose.setContent {
                MuseTheme { AgentChatHistoryDialog(assistantId, currentSessionId = null, onDismiss = {}) }
            }
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(session.title)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(session.title).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText(marker, substring = true)).fetchSemanticsNodes().isNotEmpty()
            }
            withClipboard { clipboard ->
                val seed = "Clipboard before opening history selection"
                clipboard.setPrimaryClip(ClipData.newPlainText(null, seed))
                longPress(marker)
                compose.onNodeWithText(body).assertIsDisplayed()
                compose.onNodeWithContentDescription(label(R.string.common_close)).performClick()
                assertEquals(seed, clipboard.primaryClip?.getItemAt(0)?.text?.toString())

                longPress(marker)
                compose.onNodeWithContentDescription(label(R.string.common_copy)).performClick()
                waitForClipboard(clipboard, body)
            }
        } finally {
            runBlocking {
                database.messageDao().deleteById(message.id)
                database.sessionDao().deleteById(session.id)
            }
        }
    }

    private fun longPress(text: String) {
        compose.onNodeWithText(text, substring = true, useUnmergedTree = true).performTouchInput { longClick() }
    }

    private fun label(id: Int): String = context.getString(id)

    private fun waitForClipboard(clipboard: ClipboardManager, expected: String) {
        compose.waitUntil(5_000) { clipboard.primaryClip?.getItemAt(0)?.text?.toString() == expected }
    }

    private fun withClipboard(action: (ClipboardManager) -> Unit) {
        val clipboard = requireNotNull(context.getSystemService(ClipboardManager::class.java))
        val saved = clipboard.primaryClip
        try {
            action(clipboard)
        } finally {
            if (saved == null) clipboard.clearPrimaryClip() else clipboard.setPrimaryClip(saved)
        }
    }

    private val card = """
        ```a2ui
        {"version":"1.0","createSurface":{"surfaceId":"packing","catalogId":"muse://task-cards/v1","components":[{"id":"root","component":"Checklist","title":"Packing","items":["Bring boots"]}]}}
        ```
    """.trimIndent()
}
