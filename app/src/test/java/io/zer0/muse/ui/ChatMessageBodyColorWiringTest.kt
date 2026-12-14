package io.zer0.muse.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.ChatTextColorMode
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.ui.agentbot.AgentStreamingBubble
import io.zer0.muse.ui.agentbot.ReadOnlyHistoryMessageBubble
import io.zer0.muse.ui.chat.MessageBubble
import io.zer0.muse.ui.common.chat.LocalChatMessageCanvas
import io.zer0.muse.ui.groupchat.GroupChatLiveReply
import io.zer0.muse.ui.groupchat.GroupChatMessageBubble
import io.zer0.muse.ui.groupchat.GroupLiveReply
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatMessageBodyColorWiringTest {
    @get:Rule val compose = createComposeRule()

    private val mine = Color(0xFF171772)
    private val theirs = Color(0xFF711317)
    private val colors = ChatPreferences(
        userTextColorMode = ChatTextColorMode.CUSTOM,
        assistantTextColorMode = ChatTextColorMode.CUSTOM,
        userTextColorArgb = 0xFF171772.toInt(),
        assistantTextColorArgb = 0xFF711317.toInt(),
        showAssistantReplyBubbles = false,
        showTimestamp = false,
    )

    @Test
    fun ordinaryChatUsesSeparateSlotsAndReadsRestoredThemeImmediately() {
        val prefs = mutableStateOf(colors)
        val user = UIMessage(role = MessageRole.USER, content = "My message")
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = "**Assistant message**")
        compose.setContent {
            MuseTheme(darkTheme = false) {
                Column {
                    MessageBubble(
                        msg = user, chatPrefs = prefs.value, isStreaming = false, isLastAssistant = false,
                        isTranslating = false, onEdit = {}, onQuote = {}, onRegenerate = {}, onTranslate = {},
                    )
                    MessageBubble(
                        msg = reply, chatPrefs = prefs.value, isStreaming = false, isLastAssistant = true,
                        isTranslating = false, onEdit = {}, onQuote = {}, onRegenerate = {}, onTranslate = {},
                    )
                }
            }
        }
        assertEquals(mine, style("My message").color)
        assertEquals(theirs, style("Assistant message").color)
        compose.runOnIdle { prefs.value = colors.copy(userTextColorMode = ChatTextColorMode.THEME) }
        assertNotEquals(mine, style("My message").color)
        assertEquals(theirs, style("Assistant message").color)
    }

    @Test
    fun ordinaryAssistantSplitUsesTheColorForPlainAndRichSegments() {
        val first = "This is the first standalone sentence in the assistant reply."
        val second = "The second standalone sentence includes **strong emphasis** in a separate bubble."
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = "$first\n\n$second")
        compose.setContent {
            MuseTheme(darkTheme = false) {
                MessageBubble(
                    msg = reply, chatPrefs = colors.copy(showAssistantReplyBubbles = true),
                    isStreaming = false, isLastAssistant = true, isTranslating = false,
                    onEdit = {}, onQuote = {}, onRegenerate = {}, onTranslate = {},
                )
            }
        }
        assertEquals(theirs, style(first).color)
        assertEquals(theirs, style("The second standalone sentence includes strong emphasis in a separate bubble.").color)
    }

    @Test
    fun historyAndAssistantStreamingUseTheAssistantSlotOnAnUnknownCanvas() {
        val prefs = colors.copy(assistantBubbleless = true)
        val history = UIMessage(role = MessageRole.ASSISTANT, content = "> Historical quotation")
        compose.setContent {
            MuseTheme(darkTheme = false) {
                CompositionLocalProvider(LocalChatMessageCanvas provides null) {
                    Column {
                        ReadOnlyHistoryMessageBubble(history, prefs) { _, _ -> }
                        AgentStreamingBubble(
                            AgentBotUiState.StreamingBubble(active = true, text = "Assistant live"),
                            chatPreferences = prefs,
                        )
                    }
                }
            }
        }
        awaitText("Assistant live")
        for (text in listOf("Historical quotation", "Assistant live")) {
            val style = style(text)
            assertEquals(theirs, style.color)
            assertEquals(1f, style.background.alpha, 0f)
        }
    }

    @Test
    fun groupHistoryAndLiveReplyShareTheAssistantSlotAndKeepSpeakerLabel() {
        val user = GroupChatMessageEntity(
            id = "color-user",
            chatId = "color-group",
            senderType = "user",
            senderId = "local-user",
            senderName = "Me",
            body = "Group user message",
        )
        val assistant = user.copy(
            id = "color-assistant",
            senderType = "assistant",
            senderId = "test-assistant",
            senderName = "History speaker",
            body = "Group assistant message",
        )
        val live = GroupLiveReply(
            speakerId = "test-assistant",
            speaker = null,
            speakerName = "Live speaker",
            turnStartedAt = 1L,
            whisper = false,
            meetingAction = null,
            reasoning = null,
            content = "Group live reply",
        )
        compose.setContent {
            MuseTheme(darkTheme = false) {
                CompositionLocalProvider(LocalChatMessageCanvas provides MaterialTheme.colorScheme.background) {
                    Column {
                        GroupChatMessageBubble(user, emptyList(), chatPrefs = colors)
                        GroupChatMessageBubble(assistant, emptyList(), chatPrefs = colors)
                        GroupChatLiveReply(live, colors)
                    }
                }
            }
        }
        awaitText("Group live reply")
        assertEquals(mine, style("Group user message").color)
        assertEquals(theirs, style("Group assistant message").color)
        assertEquals(theirs, style("Group live reply").color)
        assertNotEquals(theirs, style("History speaker", substring = true).color)
    }

    private fun awaitText(text: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun style(text: String, substring: Boolean = false): TextStyle {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, substring = substring, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read -> assertTrue(read(layouts)) }
        return layouts.single().layoutInput.style
    }
}
