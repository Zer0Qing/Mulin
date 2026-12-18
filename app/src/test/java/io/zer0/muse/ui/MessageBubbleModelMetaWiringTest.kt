package io.zer0.muse.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import io.zer0.ai.core.AcceptedModelRequest
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.ReasoningSelection
import io.zer0.muse.data.ReasoningSource
import io.zer0.muse.data.ReplyReasoningReceipt
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.ui.agentbot.AgentMessageBubble
import io.zer0.muse.ui.agentbot.ReadOnlyHistoryMessageBubble
import io.zer0.muse.ui.chat.ChatReplyDebugInfo
import io.zer0.muse.ui.chat.MessageBubble
import io.zer0.muse.ui.groupchat.GroupChatMessageBubble
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w320dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MessageBubbleModelMetaWiringTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `model metadata is only shown for assistant replies with the preference enabled and aligns to the trailing edge`() {
        val showModelName = mutableStateOf(false)
        val role = mutableStateOf(MessageRole.ASSISTANT)
        val modelLabel = "Test model"
        compose.setContent {
            MuseTheme {
                Box(Modifier.width(300.dp).testTag("message-frame")) {
                    val message = remember(role.value) { UIMessage(role = role.value, content = "Message body") }
                    MessageBubble(
                        msg = message,
                        modelName = modelLabel,
                        chatPrefs = ChatPreferences(showModelName = showModelName.value, showReasoningReceipt = false),
                        isStreaming = false,
                        isLastAssistant = true,
                        isTranslating = false,
                        onEdit = {},
                        onQuote = {},
                        onRegenerate = {},
                        onTranslate = {},
                        rendersBody = false,
                        rendersHeader = false,
                    )
                }
            }
        }

        val metadata = compose.onNodeWithText(modelLabel, useUnmergedTree = true)
        metadata.assertDoesNotExist()
        compose.runOnIdle { showModelName.value = true }
        metadata.assertIsDisplayed()
        val layoutResults = mutableListOf<TextLayoutResult>()
        metadata.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read -> assertTrue(read(layoutResults)) }
        val layout = layoutResults.single()
        assertEquals(1, layout.lineCount)
        assertEquals(layout.size.width.toFloat(), layout.getLineRight(0), 1f)
        val messageFrame = compose.onNodeWithTag("message-frame").fetchSemanticsNode().boundsInRoot
        val inset = with(compose.density) { MusePaddings.screen.toPx() }
        assertEquals(messageFrame.right - inset, metadata.fetchSemanticsNode().boundsInRoot.right, 1f)

        compose.runOnIdle { role.value = MessageRole.USER }
        metadata.assertDoesNotExist()
    }

    @Test
    fun `turning off model names during streaming retains receipt and statistics after completion`() {
        val prefs = mutableStateOf(ChatPreferences(showModelName = true, showReasoningReceipt = true))
        val streaming = mutableStateOf(true)
        val model = "fixture-wire-model"
        val debugModel = "fixture-debug-model"
        val effort = "fixture-request-level"
        val message = UIMessage(role = MessageRole.ASSISTANT, content = "Fixture reply", reasoningReceiptJson = receipt(model, effort))
        compose.setContent {
            MuseTheme {
                MessageBubble(
                    msg = message,
                    modelName = "fixture-display-model",
                    chatPrefs = prefs.value,
                    isStreaming = streaming.value,
                    isLastAssistant = true,
                    isTranslating = false,
                    debugInfo = ChatReplyDebugInfo(debugModel, "Fixture debug metrics"),
                    tokenStats = { Text("Fixture token statistics") },
                    onEdit = {},
                    onQuote = {},
                    onRegenerate = {},
                    onTranslate = {},
                    hasBackgroundImage = true,
                )
            }
        }
        fun text(value: String) = compose.onNodeWithText(value, substring = true, useUnmergedTree = true)
        text(model).assertDoesNotExist()
        compose.runOnIdle {
            prefs.value = prefs.value.copy(showModelName = false)
            streaming.value = false
        }
        text(effort).assertIsDisplayed()
        text("Fixture token statistics").assertIsDisplayed()
        text("Fixture debug metrics").assertIsDisplayed()
        text(model).assertDoesNotExist()
        text(debugModel).assertDoesNotExist()
        text("fixture-display-model").assertDoesNotExist()

        compose.runOnIdle { prefs.value = prefs.value.copy(showModelName = true) }
        text(model).assertIsDisplayed()
        text(debugModel).assertIsDisplayed()
    }

    @Test
    fun `chat context and group replies follow chat preference independently of the standalone agent`() {
        val prefs = mutableStateOf(ChatPreferences(showModelName = true, agentShowModelName = false, showReasoningReceipt = true))
        val contextReply = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "Historical chat reply",
            reasoningReceiptJson = receipt("fixture-context-model", "fixture-context-effort"),
        )
        val agentReply = AgentBotUiState.PublishedMessage(
            messageId = "fixture-agent-reply",
            role = AgentBotUiState.Role.BOT,
            text = "Standalone assistant reply",
            createdAt = 0L,
            reasoningReceiptJson = receipt("fixture-agent-model", "fixture-agent-effort"),
        )
        val groupReply = GroupChatMessageEntity(
            id = "fixture-group-reply",
            chatId = "fixture-group",
            senderType = "assistant",
            senderId = "fixture-member",
            senderName = "Group fixture member",
            body = "Group reply",
            reasoningReceiptJson = receipt("fixture-group-model", "fixture-group-effort"),
        )
        compose.setContent {
            MuseTheme {
                Column {
                    ReadOnlyHistoryMessageBubble(contextReply, prefs.value) { _, _ -> }
                    AgentMessageBubble(
                        message = agentReply,
                        reactions = emptyList(),
                        onDelete = {},
                        onReact = {},
                        onRemoveReaction = {},
                        chatPreferences = prefs.value,
                    )
                    GroupChatMessageBubble(groupReply, emptyList(), chatPrefs = prefs.value)
                }
            }
        }
        fun text(value: String) = compose.onNodeWithText(value, substring = true, useUnmergedTree = true)
        text("fixture-context-model").assertExists()
        text("fixture-group-model").assertExists()
        text("fixture-agent-model").assertDoesNotExist()
        compose.runOnIdle { prefs.value = prefs.value.copy(showModelName = false, agentShowModelName = true) }
        text("fixture-context-model").assertDoesNotExist()
        text("fixture-group-model").assertDoesNotExist()
        text("fixture-agent-model").assertExists()
        listOf("fixture-context-effort", "fixture-group-effort", "fixture-agent-effort", "Group fixture member").forEach {
            text(it).assertExists()
        }
    }

    private fun receipt(model: String, effort: String) = ReplyReasoningReceipt(
        ReasoningSelection(ReasoningLevel.LOW, ReasoningSource.CONVERSATION),
        AcceptedModelRequest("fixture-provider", model, ProviderType.OPENAI, mapOf("reasoning_effort" to effort)),
    ).encode()
}
