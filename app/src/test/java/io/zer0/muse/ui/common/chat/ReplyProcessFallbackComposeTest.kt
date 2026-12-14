package io.zer0.muse.ui.common.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.ToolProcessEvidence
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.ui.chat.ChatReplyTrace
import io.zer0.muse.ui.chat.ToolRunCard
import io.zer0.muse.ui.chat.projectChatReplyTrace
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.groupchat.GroupChatActivityHub
import io.zer0.muse.ui.groupchat.GroupChatLiveReply
import io.zer0.muse.ui.groupchat.GroupChatMessageBubble
import io.zer0.muse.ui.groupchat.GroupChatUiState
import io.zer0.muse.ui.groupchat.GroupLiveProcess
import io.zer0.muse.ui.groupchat.GroupReplyProcessData
import io.zer0.muse.ui.groupchat.GroupReplyProcessMetadata
import io.zer0.muse.ui.groupchat.liveReplyFor
import io.zer0.muse.ui.settings.replyProcessLayoutSetting
import io.zer0.muse.ui.theme.MuseMotion
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-rUS-w320dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReplyProcessFallbackComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun settingsRowExposesAnIndependentSwitch() {
        var prefs by mutableStateOf(ChatPreferences(showReasoning = false, showToolCallDetails = false))
        compose.setContent {
            MaterialTheme {
                CardGroup {
                    replyProcessLayoutSetting(prefs.combineThinkingAndOperations) {
                        prefs = prefs.copy(combineThinkingAndOperations = it)
                    }
                }
            }
        }
        val row = disclosure(label(R.string.ux91_fallback_combine_thinking_and_operations))
        row.assertIsOn().performClick()
        row.assertIsOff().performClick()
        row.assertIsOn()
    }

    @Test
    fun normalChatSeparatesTheDisclosuresAndRetainsReceiptDetails() {
        val reasoning = "Check the source document."
        val owner = UIMessage(role = MessageRole.ASSISTANT, content = "The document is unavailable.", reasoning = reasoning)
        val receipt = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "",
            toolCallInfo = ToolCallInfo(
                toolName = "read_file",
                arguments = "{}",
                result = "The file is missing.",
                isSuccess = false,
                processEvidence = ToolProcessEvidence("read", "round", "FAILED", 1_000L, 3_000L),
            ),
        )
        var prefs by mutableStateOf(ChatPreferences(showReasoning = true, showToolCallDetails = true))
        var reasoningExpanded by mutableStateOf(false)
        compose.setContent {
            val projection = projectChatReplyTrace(
                owner = owner,
                trace = ChatReplyTrace(listOf(receipt), false, false, null, showOperations = prefs.showToolCallDetails),
                taskSteps = emptyList(),
                showReasoning = prefs.showReasoning,
                currentReasoningMs = null,
                thinkingActive = false,
            )
            MaterialTheme {
                MuseMotion.Provide {
                    ToolRunCard(
                        projection = projection,
                        expanded = reasoningExpanded,
                        onToggle = { reasoningExpanded = !reasoningExpanded },
                        translucentBackground = false,
                        combineThinkingAndOperations = prefs.combineThinkingAndOperations,
                        nativeDetails = { Text("Native operation controls") },
                    )
                }
            }
        }
        val thinking = disclosure(label(R.string.ux91_traceui_thinking))
        val operation = disclosure(operationLabel(ReplyOperationStatus.FAILED))
        val details = disclosure(label(R.string.ux91_traceui_details))
        operation.assertExists()
        thinking.assertDoesNotExist()
        operation.performClick()
        compose.onNodeWithText(reasoning).assertExists()
        details.assertExists()
        operation.performClick()

        compose.runOnIdle { prefs = prefs.copy(combineThinkingAndOperations = false) }
        thinking.performClick()
        compose.onNodeWithText(reasoning).assertExists()
        details.assertDoesNotExist()
        operation.performClick()
        details.assertExists()
        compose.onNodeWithText("Native operation controls").assertExists()
        thinking.performClick()
        compose.onNodeWithText(reasoning).assertDoesNotExist()
        details.assertExists()

        compose.runOnIdle { prefs = prefs.copy(showToolCallDetails = false) }
        operation.assertDoesNotExist()
        details.assertDoesNotExist()
        compose.onNodeWithText("Native operation controls").assertDoesNotExist()
        thinking.assertExists()
        compose.runOnIdle { prefs = prefs.copy(showReasoning = false) }
        thinking.assertDoesNotExist()
    }

    @Test
    fun groupHistoryAndLiveReplyRespectEachVisibilitySettingInSeparateMode() {
        val reasoning = "Look up the group notes."
        val body = "The group notes are unavailable."
        val steps = GroupReplyProcessData(
            operations = listOf(ReplyOperation("group-read", ReplyOperationKind.READ, ReplyOperationStatus.FAILED, 1_200L)),
            roundDurationMs = 4_000L,
        )
        val message = GroupChatMessageEntity(
            id = "group-reply",
            chatId = "group",
            senderType = "assistant",
            senderId = "member",
            senderName = "Member",
            body = body,
            reasoning = reasoning,
            reasoningDurationMs = 2_000L,
            reasoningReceiptJson = GroupReplyProcessMetadata.encode(null, steps),
        )
        val group = GroupChatUiState(
            historyChatId = "group",
            isAgentResponding = true,
            currentSpeakerId = "member",
            currentTurnStartedAt = 1_000L,
            streamingContent = body,
            streamingReasoning = GroupChatActivityHub.StreamingReasoning(
                text = reasoning,
                startedAtMs = 1_000L,
                durationMs = 2_000L,
                process = GroupLiveProcess(message.id, message.senderId, 1_000L, 1_000L, steps),
            ),
        )
        var live by mutableStateOf(true)
        var prefs by mutableStateOf(
            ChatPreferences(
                combineThinkingAndOperations = false,
                showReasoning = true,
                showToolCallDetails = true,
            ),
        )
        compose.setContent {
            MaterialTheme {
                MuseMotion.Provide {
                    if (live) {
                        val reply = requireNotNull(group.copy(chatPreferences = prefs).liveReplyFor(message.chatId))
                        GroupChatLiveReply(reply, prefs)
                    } else {
                        GroupChatMessageBubble(message, assistants = emptyList(), chatPrefs = prefs)
                    }
                }
            }
        }
        val thinking = disclosure(label(R.string.ux91_traceui_thinking))
        val operation = disclosure(operationLabel(ReplyOperationStatus.FAILED))
        thinking.assertExists()
        operation.assertExists()
        compose.runOnIdle { prefs = prefs.copy(showReasoning = false) }
        thinking.assertDoesNotExist()
        operation.assertExists()

        compose.runOnIdle { live = false }
        thinking.assertDoesNotExist()
        operation.assertExists()
        compose.onNodeWithText(body).assertExists()
        compose.runOnIdle { prefs = prefs.copy(showReasoning = true, showToolCallDetails = false) }
        thinking.assertExists()
        operation.assertDoesNotExist()
        compose.onNodeWithText(body).assertExists()
        compose.runOnIdle { prefs = prefs.copy(showReasoning = false) }
        thinking.assertDoesNotExist()
        operation.assertDoesNotExist()
        compose.onNodeWithText(body).assertExists()
    }

    private fun label(id: Int): String = compose.activity.getString(id)

    private fun operationLabel(status: ReplyOperationStatus): String =
        compose.activity.getString(R.string.ux91_traceui_action_status, label(ReplyOperationKind.READ.label), label(status.label))

    private fun disclosure(text: String) = compose.onNode(hasClickAction() and hasText(text))
}
