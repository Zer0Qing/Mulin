package io.zer0.muse.ui.common.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.ToolProcessEvidence
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.ui.chat.ChatReplyTrace
import io.zer0.muse.ui.chat.ToolDetailTags
import io.zer0.muse.ui.chat.ToolRunCard
import io.zer0.muse.ui.chat.projectChatReplyTrace
import io.zer0.muse.ui.theme.MuseMotion
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-rUS-w411dp-h891dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReplyProcessCollapsibleComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun label(id: Int, vararg args: Any?): String = compose.activity.getString(id, *args)

    private fun sampleProcess() = ReplyProcess(
        entries = listOf(
            ReplyProcessEntry.Reasoning(ReplyReasoningSegment("first", "First reasoning text", 2_000L)),
            ReplyProcessEntry.Operation(ReplyOperation("web-1", ReplyOperationKind.WEB, ReplyOperationStatus.SUCCEEDED, 1_000L)),
            ReplyProcessEntry.Operation(ReplyOperation("web-2", ReplyOperationKind.WEB, ReplyOperationStatus.SUCCEEDED, 1_200L)),
            ReplyProcessEntry.Operation(ReplyOperation("web-3", ReplyOperationKind.WEB, ReplyOperationStatus.SUCCEEDED, 1_400L)),
            ReplyProcessEntry.Reasoning(ReplyReasoningSegment("second", "Second reasoning text", 3_000L)),
            ReplyProcessEntry.Operation(ReplyOperation("read-fail", ReplyOperationKind.READ, ReplyOperationStatus.FAILED, 4_200L)),
            ReplyProcessEntry.Operation(ReplyOperation("read-ok", ReplyOperationKind.READ, ReplyOperationStatus.SUCCEEDED, 300L)),
        ),
        roundDurationMs = null,
    )

    private fun renderPanel(process: ReplyProcess, initiallyExpanded: Boolean = false) {
        var expanded by mutableStateOf(initiallyExpanded)
        compose.setContent {
            MaterialTheme {
                MuseMotion.Provide {
                    ReplyProcessPanel(
                        process = process,
                        expanded = expanded,
                        onToggle = { expanded = !expanded },
                        translucentBackground = false,
                    )
                }
            }
        }
    }

    @Test
    fun l0StartsCollapsedAndRevealsTimelineWithoutDumpingChildren() {
        renderPanel(sampleProcess())
        val header = compose.onNodeWithTag(ReplyProcessTags.HEADER)
        header.assertIsDisplayed()
        // 失败计数直接写在 L0 摘要里；无已知耗时不再出现占位文案。
        compose.onNodeWithText(label(R.string.chat_process_failed_items, 1), substring = true).assertExists()
        compose.onNodeWithText(label(R.string.ux91_traceui_time_unknown)).assertDoesNotExist()
        compose.onNodeWithText("First reasoning text").assertDoesNotExist()
        compose.onNodeWithTag(ReplyProcessTags.TIMELINE).assertDoesNotExist()

        header.performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(ReplyProcessTags.TIMELINE).assertExists()
        // 历史思考块默认收起（正文未渲染，仅折叠行显示首行预览），连续工具组默认收起。
        compose.onNodeWithTag(ReplyProcessTags.REASONING_BODY).assertDoesNotExist()
        compose.onNodeWithTag(ReplyProcessTags.operation("web-1")).assertDoesNotExist()
        // 失败步骤独立露出，不被并入成功组。
        compose.onNodeWithTag(ReplyProcessTags.operation("read-fail")).assertExists()
        compose.onNodeWithTag(ReplyProcessTags.operation("read-ok")).assertExists()

        // 单独展开某段思考，不影响其余思考块。
        compose.onNodeWithTag(ReplyProcessTags.reasoning("first")).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag(ReplyProcessTags.REASONING_BODY).assertCountEquals(1)
        compose.onNodeWithTag(ReplyProcessTags.REASONING_BODY).assert(hasText("First reasoning text"))

        // 展开连续工具组才显示组内紧凑行。
        val groupToggle = compose.onNode(hasClickAction() and hasText(label(R.string.chat_process_group_count, 3)))
        groupToggle.assertExists()
        groupToggle.performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(ReplyProcessTags.operation("web-1")).assertExists()
        compose.onNodeWithTag(ReplyProcessTags.operation("web-2")).assertExists()
        compose.onNodeWithTag(ReplyProcessTags.operation("web-3")).assertExists()
    }

    @Test
    fun activeThinkingAutoExpandsWhileHistoryStaysCollapsed() {
        val process = ReplyProcess(
            entries = listOf(
                ReplyProcessEntry.Reasoning(ReplyReasoningSegment("old", "Old thought text", 1_000L)),
                ReplyProcessEntry.Reasoning(ReplyReasoningSegment("live", "Live thought text", null, active = true)),
            ),
        )
        renderPanel(process, initiallyExpanded = true)
        compose.waitForIdle()
        compose.onAllNodesWithTag(ReplyProcessTags.REASONING_BODY).assertCountEquals(1)
        compose.onNodeWithTag(ReplyProcessTags.REASONING_BODY).assert(hasText("Live thought text"))
        // 活跃思考也可手动收起。
        compose.onNodeWithTag(ReplyProcessTags.reasoning("live")).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(ReplyProcessTags.REASONING_BODY).assertDoesNotExist()
    }

    @Test
    fun approvalCardStaysVisibleWhileProcessIsCollapsed() {
        compose.setContent {
            MaterialTheme {
                MuseMotion.Provide {
                    Column {
                        ReplyProcessPanel(
                            process = sampleProcess(),
                            expanded = false,
                            onToggle = {},
                            translucentBackground = false,
                        )
                        io.zer0.muse.ui.chat.ToolApprovalCard(
                            toolName = "browser_click",
                            argumentsPreview = """{"selector":"#submit-order"}""",
                            onApprove = {},
                            onDeny = {},
                        )
                    }
                }
            }
        }
        compose.onNodeWithTag(ReplyProcessTags.HEADER).assertExists()
        compose.onNodeWithTag(ReplyProcessTags.TIMELINE).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.tool_approval_title), substring = true).assertExists()
    }

    private fun readReceipt(
        ownerId: String,
        callId: String,
        arguments: String,
        result: String,
        toolName: String = "read_file",
    ) = UIMessage(
        role = MessageRole.ASSISTANT,
        content = "",
        parentMessageId = ownerId,
        toolCallInfo = ToolCallInfo(
            toolName = toolName,
            arguments = arguments,
            result = result,
            isSuccess = true,
            processEvidence = ToolProcessEvidence(callId, "gen", "SUCCEEDED", 1_000L, 1_400L),
        ),
    )

    @Test
    fun compactEmbeddedToolRowExpandsToPreviewAndKeepsDetailSheet() {
        val owner = UIMessage(role = MessageRole.ASSISTANT, content = "")
        val longArg = "x".repeat(140)
        val receipt = readReceipt(
            ownerId = owner.id.toString(),
            callId = "call-read",
            arguments = """{"path":"docs/onboarding.md","note":"$longArg"}""",
            result = "short ok",
        )
        val projection = projectChatReplyTrace(
            owner = owner,
            trace = ChatReplyTrace(listOf(receipt), false, false, null, "gen", showOperations = true),
            taskSteps = emptyList(),
            showReasoning = true,
            currentReasoningMs = null,
            thinkingActive = false,
        )
        var expansion by mutableStateOf(ReplyProcessExpansion())
        compose.setContent {
            MaterialTheme {
                MuseMotion.Provide {
                    ToolRunCard(
                        projection = projection,
                        expanded = true,
                        onToggle = {},
                        translucentBackground = false,
                        expansion = expansion,
                        onExpansionChange = { expansion = it },
                        stateKey = owner.id.toString(),
                    )
                }
            }
        }
        // 紧凑单行：标签 + 目标路径可见，结果默认收起。
        compose.onAllNodesWithTag(ToolDetailTags.HEADER).assertCountEquals(1)
        compose.onNodeWithText(label(R.string.tool_label_read_file)).assertExists()
        compose.onNodeWithText("docs/onboarding.md").assertExists()
        compose.onNodeWithText("short ok").assertDoesNotExist()

        compose.onNodeWithTag(ToolDetailTags.HEADER).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("short ok").assertExists()
        compose.onNodeWithTag(ToolDetailTags.DETAIL_ENTRY).assertExists().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(ToolDetailTags.SHEET_TITLE).assertExists()
        assertTrue(expansion.expandedOperationIds.isNotEmpty() || expansion.collapsedOperationIds.isNotEmpty())
    }

    @Test
    fun compactEmbeddedToolRowHidesSuccessResultWhenProcessResultsOffButKeepsFailureError() {
        fun projectionFor(receipt: UIMessage, owner: UIMessage) = projectChatReplyTrace(
            owner = owner,
            trace = ChatReplyTrace(listOf(receipt), false, false, null, "gen", showOperations = true),
            taskSteps = emptyList(),
            showReasoning = true,
            currentReasoningMs = null,
            thinkingActive = false,
        )
        val okOwner = UIMessage(role = MessageRole.ASSISTANT, content = "")
        val longArg = "x".repeat(140)
        val okReceipt = readReceipt(
            ownerId = okOwner.id.toString(),
            callId = "call-ok",
            arguments = """{"path":"docs/onboarding.md","note":"$longArg"}""",
            result = "short ok",
        )
        val failReceipt = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "",
            parentMessageId = okOwner.id.toString(),
            toolCallInfo = ToolCallInfo(
                toolName = "read_file",
                arguments = """{"path":"missing.md"}""",
                result = "File not found: missing.md",
                isSuccess = false,
                processEvidence = ToolProcessEvidence("call-fail", "gen", "FAILED", 1_000L, 1_400L),
            ),
        )
        val projection = projectChatReplyTrace(
            owner = okOwner,
            trace = ChatReplyTrace(listOf(okReceipt, failReceipt), false, false, null, "gen", showOperations = true),
            taskSteps = emptyList(),
            showReasoning = true,
            currentReasoningMs = null,
            thinkingActive = false,
        )
        var expansion by mutableStateOf(ReplyProcessExpansion())
        compose.setContent {
            MaterialTheme {
                MuseMotion.Provide {
                    ToolRunCard(
                        projection = projection,
                        expanded = true,
                        onToggle = {},
                        translucentBackground = false,
                        expansion = expansion,
                        onExpansionChange = { expansion = it },
                        stateKey = okOwner.id.toString(),
                        showProcessResults = false,
                    )
                }
            }
        }
        compose.onAllNodesWithTag(ToolDetailTags.HEADER).assertCountEquals(2)
        compose.onAllNodesWithTag(ToolDetailTags.HEADER)[0].performClick()
        compose.waitForIdle()
        compose.onNodeWithText("short ok").assertDoesNotExist()
        compose.onNodeWithTag(ToolDetailTags.DETAIL_ENTRY).assertExists()
        compose.onAllNodesWithTag(ToolDetailTags.HEADER)[1].performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("File not found: missing.md", substring = true).assertCountEquals(2)
    }

    @Test
    fun consecutiveWebToolsRenderCompactRowsOnlyAfterGroupExpands() {
        val owner = UIMessage(role = MessageRole.ASSISTANT, content = "")
        val first = readReceipt(
            ownerId = owner.id.toString(),
            callId = "call-fetch-1",
            arguments = """{"url":"https://example.org/a"}""",
            result = "page a",
            toolName = "web_fetch",
        )
        val second = readReceipt(
            ownerId = owner.id.toString(),
            callId = "call-fetch-2",
            arguments = """{"url":"https://example.org/b"}""",
            result = "page b",
            toolName = "web_fetch",
        )
        val projection = projectChatReplyTrace(
            owner = owner,
            trace = ChatReplyTrace(listOf(first, second), false, false, null, "gen", showOperations = true),
            taskSteps = emptyList(),
            showReasoning = true,
            currentReasoningMs = null,
            thinkingActive = false,
        )
        var expansion by mutableStateOf(ReplyProcessExpansion())
        compose.setContent {
            MaterialTheme {
                MuseMotion.Provide {
                    ToolRunCard(
                        projection = projection,
                        expanded = true,
                        onToggle = {},
                        translucentBackground = false,
                        expansion = expansion,
                        onExpansionChange = { expansion = it },
                        stateKey = owner.id.toString(),
                    )
                }
            }
        }
        compose.onAllNodesWithTag(ToolDetailTags.HEADER).assertCountEquals(0)
        val groupToggle = compose.onNode(hasClickAction() and hasText(label(R.string.chat_process_group_count, 2)))
        groupToggle.assertExists().performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag(ToolDetailTags.HEADER).assertCountEquals(2)
        assertFalse(expansion.isGroupExpanded("missing"))
        assertTrue(expansion.expandedGroupIds.isNotEmpty())
    }
}
