package io.zer0.muse.ui.common.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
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
        var expansion by mutableStateOf(ReplyProcessExpansion())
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
                        expansion = expansion,
                        onExpansionChange = { expansion = it },
                    )
                }
            }
        }
        // 合并模式：L0 默认收起，只留一句摘要；失败计数直接可见，思考与工具明细不倾倒。
        val combinedHeader = compose.onNodeWithTag(ReplyProcessTags.HEADER)
        combinedHeader.assertExists()
        compose.onNodeWithText(label(R.string.chat_process_failed_items, 1), substring = true).assertExists()
        compose.onNodeWithText(reasoning).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.tool_label_read_file)).assertDoesNotExist()

        combinedHeader.performClick()
        compose.waitForIdle()
        // L1：思考块正文默认收起（折叠行仅显示首行预览），失败操作单独露出紧凑行。
        compose.onNodeWithTag(ReplyProcessTags.REASONING_BODY).assertDoesNotExist()
        val operationToggle = disclosure(label(R.string.tool_label_read_file))
        operationToggle.assertExists()
        operationToggle.performClick()
        compose.waitForIdle()
        compose.onNodeWithText(label(R.string.chat_tool_result)).assertExists()
        compose.onNodeWithText(label(R.string.common_copy)).assertExists()
        disclosure(label(R.string.ux91_traceui_details)).assertDoesNotExist()
        operationToggle.performClick()
        compose.waitForIdle()
        // 单独展开该段思考才显示正文，不影响其余状态。
        compose.onNodeWithTag(ReplyProcessTags.reasoning(owner.id.toString())).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(ReplyProcessTags.REASONING_BODY).assertExists().assert(hasText(reasoning))

        // 拆分模式：思考与操作各自独立摘要。
        compose.runOnIdle {
            prefs = prefs.copy(combineThinkingAndOperations = false)
            reasoningExpanded = false
            expansion = ReplyProcessExpansion()
        }
        compose.waitForIdle()
        compose.onAllNodesWithTag(ReplyProcessTags.HEADER).assertCountEquals(2)
        compose.onAllNodesWithTag(ReplyProcessTags.HEADER)[0].performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(ReplyProcessTags.REASONING_BODY).assertDoesNotExist()
        compose.onNodeWithTag(ReplyProcessTags.reasoning(owner.id.toString())).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(ReplyProcessTags.REASONING_BODY).assertExists().assert(hasText(reasoning))
        compose.onAllNodesWithTag(ReplyProcessTags.HEADER)[1].performClick()
        compose.waitForIdle()
        val details = disclosure(label(R.string.tool_label_read_file))
        details.assertExists()
        compose.onNodeWithText("Native operation controls").assertExists()
        details.performClick()
        compose.waitForIdle()
        compose.onNodeWithText(label(R.string.chat_tool_result)).assertExists()

        compose.runOnIdle { prefs = prefs.copy(showToolCallDetails = false) }
        compose.waitForIdle()
        details.assertDoesNotExist()
        compose.onNodeWithText("Native operation controls").assertDoesNotExist()
        compose.onAllNodesWithTag(ReplyProcessTags.HEADER).assertCountEquals(1)
        compose.runOnIdle { prefs = prefs.copy(showReasoning = false) }
        compose.waitForIdle()
        compose.onAllNodesWithTag(ReplyProcessTags.HEADER).assertCountEquals(0)
    }

    @Test
    fun searchShowsTheSourcesFirstAndKeepsParametersAndRawOutputAvailable() {
        val query = "Example forecast"
        val title = "City weather"
        compose.setContent {
            MaterialTheme {
                MuseMotion.Provide {
                    io.zer0.muse.ui.chat.ToolCallCard(
                        toolName = "web_search",
                        arguments = """{"query":"$query","max_results":5}""",
                        result = "[1] $title\n    URL: https://www.example.org/path\n    Summary: Sunny",
                        isSuccess = true,
                        durationMs = 211L,
                    )
                }
            }
        }
        compose.onNodeWithText(title).assertDoesNotExist()
        disclosure(query).performClick()
        compose.onNodeWithText("example.org").assertExists()
        compose.onNodeWithText(title).assertExists()
        compose.onNodeWithText("Sunny").assertExists()
        compose.onNodeWithText("max_results").assertDoesNotExist()
        disclosure(label(R.string.tool_receipt_raw)).performClick()
        compose.onNodeWithText("max_results").assertExists()
        compose.onNodeWithText(label(R.string.common_copy)).assertExists()
        disclosure(query).performClick()
        compose.onNodeWithText(title).assertDoesNotExist()
    }

    @Test
    fun oneSearchOpensWithTheProcessAndItsSecretsStayHidden() {
        val receipt = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "",
            toolCallInfo = ToolCallInfo(
                toolName = "web_search",
                arguments = """{"query":"City forecast","token":"testSensitiveField"}""",
                result = "[1] Forecast\n URL: https://www.example.org/forecast\n Snippet: Sunny",
                isSuccess = true,
                processEvidence = ToolProcessEvidence("search", "turn", "SUCCEEDED", 10L, 92L),
            ),
        )
        val projection = projectChatReplyTrace(
            owner = UIMessage(role = MessageRole.ASSISTANT, content = "See the forecast."),
            trace = ChatReplyTrace(listOf(receipt), false, false, null, showOperations = true),
            taskSteps = emptyList(), showReasoning = false, currentReasoningMs = null, thinkingActive = false,
        )
        compose.setContent {
            MaterialTheme {
                MuseMotion.Provide {
                    ToolRunCard(projection, expanded = true, onToggle = {}, translucentBackground = false)
                }
            }
        }
        compose.onNodeWithText("City forecast").assertExists()
        compose.onNodeWithText("example.org").assertExists()
        disclosure(label(R.string.tool_receipt_raw)).performClick()
        compose.onNodeWithText("testSensitiveField", substring = true).assertDoesNotExist()
        compose.onNodeWithText("[REDACTED]").assertExists()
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
        // 拆分模式下思考面板与操作面板各自持有独立摘要。
        compose.onAllNodesWithTag(ReplyProcessTags.HEADER).assertCountEquals(2)
        compose.runOnIdle { prefs = prefs.copy(showReasoning = false) }
        compose.waitForIdle()
        compose.onAllNodesWithTag(ReplyProcessTags.HEADER).assertCountEquals(1)

        compose.runOnIdle { live = false }
        compose.waitForIdle()
        compose.onAllNodesWithTag(ReplyProcessTags.HEADER).assertCountEquals(1)
        compose.onNodeWithText(body).assertExists()
        compose.runOnIdle { prefs = prefs.copy(showReasoning = true, showToolCallDetails = false) }
        compose.waitForIdle()
        compose.onAllNodesWithTag(ReplyProcessTags.HEADER).assertCountEquals(1)
        compose.onNodeWithText(body).assertExists()
        compose.runOnIdle { prefs = prefs.copy(showReasoning = false) }
        compose.waitForIdle()
        compose.onAllNodesWithTag(ReplyProcessTags.HEADER).assertCountEquals(0)
        compose.onNodeWithText(body).assertExists()
    }

    private fun label(id: Int, vararg args: Any?): String = compose.activity.getString(id, *args)

    private fun disclosure(text: String) = compose.onNode(hasClickAction() and hasText(text))
}
