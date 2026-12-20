package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ApCardToolApprovalTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val politeLiveRegion = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)

    @Test
    fun approveLocksAfterFirstClick() {
        var approvals = 0
        composeTestRule.setContent {
            MaterialTheme {
                ToolApprovalCard(
                    toolName = "web_search",
                    argumentsPreview = "{\"q\":\"weather\"}",
                    onApprove = { approvals++ },
                    onDeny = { error("Unexpected denial") },
                )
            }
        }
        composeTestRule.onNodeWithText(context.getString(R.string.tool_approval_approve)).performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, approvals)
        composeTestRule.onNodeWithText(context.getString(R.string.tool_approval_approve)).assertDoesNotExist()
        composeTestRule.onNodeWithText(context.getString(R.string.agent_approval_saving_decision))
            .assertExists()
            .assert(politeLiveRegion)
    }

    @Test
    fun expiredCardHidesActionsAndKeepsTaskEntry() {
        var approvals = 0
        var opened = 0
        composeTestRule.setContent {
            MaterialTheme {
                ToolApprovalCard(
                    toolName = "write_file",
                    argumentsPreview = "{\"path\":\"notes.md\"}",
                    countdownSeconds = 0,
                    taskLabel = "整理会议纪要",
                    onApprove = { approvals++ },
                    onDeny = { approvals++ },
                    onOpenTask = { opened++ },
                )
            }
        }
        val expired = context.getString(R.string.agent_history_approval_expired)
        composeTestRule.onNode(hasText(expired) and politeLiveRegion).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.tool_approval_approve)).assertDoesNotExist()
        composeTestRule.onNodeWithText(context.getString(R.string.tool_approval_deny)).assertDoesNotExist()
        composeTestRule.onNodeWithText(context.getString(R.string.agent_screen_open_task)).performClick()
        assertEquals(0, approvals)
        assertEquals(1, opened)
    }

    @Test
    fun alreadyHandledAndCancelledCardsCannotBeDecidedAgain() {
        var opened = 0
        composeTestRule.setContent {
            MaterialTheme {
                Column {
                    ToolApprovalCard(
                        toolName = "write_file",
                        argumentsPreview = "{\"path\":\"a.md\"}",
                        requestKey = "handled",
                        taskLabel = "第一份周报",
                        decisionState = ToolApprovalCardState.ALREADY_DECIDED,
                        secondsLeft = kotlinx.coroutines.flow.MutableStateFlow(41),
                        onApprove = { error("Handled approval must not run again") },
                        onDeny = { error("Handled approval must not run again") },
                        onOpenTask = { opened++ },
                    )
                    ToolApprovalCard(
                        toolName = "write_file",
                        argumentsPreview = "{\"path\":\"b.md\"}",
                        requestKey = "cancelled",
                        taskLabel = "第二份周报",
                        decisionState = ToolApprovalCardState.CANCELLED,
                        onApprove = { error("Cancelled approval must not run") },
                        onDeny = { error("Cancelled approval must not run") },
                    )
                    ToolApprovalCard(
                        toolName = "write_file",
                        argumentsPreview = "{\"path\":\"c.md\"}",
                        requestKey = "invalidated",
                        taskLabel = "第三份周报",
                        decisionState = ToolApprovalCardState.INVALIDATED,
                        countdownSeconds = 0,
                        onApprove = { error("Invalidated approval must not run") },
                        onDeny = { error("Invalidated approval must not run") },
                    )
                }
            }
        }
        composeTestRule.onNodeWithText(context.getString(R.string.agent_bot_error_already_decided)).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.agent_history_approval_cancelled)).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.agent_history_approval_invalidated)).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.tool_approval_countdown, 41)).assertDoesNotExist()
        composeTestRule.onAllNodesWithText(context.getString(R.string.tool_approval_approve)).assertCountEquals(0)
        composeTestRule.onNodeWithText(context.getString(R.string.apcard_task, "第一份周报")).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.apcard_task, "第二份周报")).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.agent_screen_open_task)).performClick()
        assertEquals(1, opened)
    }

    @Test
    fun sameNamedTasksKeepIndependentDenyConfirmation() {
        var deniedFirst = 0
        var deniedSecond = 0
        composeTestRule.setContent {
            MaterialTheme {
                Column {
                    ToolApprovalCard(
                        toolName = "write_file",
                        argumentsPreview = "{\"path\":\"report.md\"}",
                        requestKey = "request-a",
                        taskLabel = "报表 A",
                        onApprove = {},
                        onDeny = { deniedFirst++ },
                    )
                    ToolApprovalCard(
                        toolName = "write_file",
                        argumentsPreview = "{\"path\":\"report.md\"}",
                        requestKey = "request-b",
                        taskLabel = "报表 B",
                        onApprove = {},
                        onDeny = { deniedSecond++ },
                    )
                }
            }
        }
        val deny = context.getString(R.string.tool_approval_deny)
        val confirm = context.getString(R.string.tool_approval_confirm_deny)
        composeTestRule.onAllNodesWithText(deny)[0].performClick()
        composeTestRule.onAllNodesWithText(confirm).assertCountEquals(1)
        composeTestRule.onNodeWithText(confirm).performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, deniedFirst)
        assertEquals(0, deniedSecond)
        composeTestRule.onAllNodesWithText(deny).assertCountEquals(1)
        composeTestRule.onNodeWithText(context.getString(R.string.apcard_task, "报表 B")).assertExists()
    }

    @Test
    fun credentialsAndSensitivePayloadsAreNotRendered() {
        val preview = "{\"url\":\"https://user:pass@example.com/path?token=secret123\",\"password\":\"hunter2\"}"
        composeTestRule.setContent {
            MaterialTheme {
                Column {
                    ToolApprovalCard(
                        toolName = "open_url",
                        argumentsPreview = preview,
                        requestKey = "url",
                        onApprove = {},
                        onDeny = {},
                    )
                    ToolApprovalCard(
                        toolName = "browser_type",
                        argumentsPreview = "{}",
                        argumentsFull = mapOf("text" to "private typed text"),
                        requestKey = "typing",
                        onApprove = {},
                        onDeny = {},
                    )
                }
            }
        }
        composeTestRule.onNodeWithText("hunter2", substring = true).assertDoesNotExist()
        composeTestRule.onNodeWithText("secret123", substring = true).assertDoesNotExist()
        composeTestRule.onNodeWithText("user:pass", substring = true).assertDoesNotExist()
        composeTestRule.onNodeWithText("private typed text", substring = true).assertDoesNotExist()
        composeTestRule.onNodeWithText("example.com", substring = true).assertExists()
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-mdpi")
    fun narrowLargeFontCardKeepsTargetScopeAndOpenTaskReachable() {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.5f)) {
                MaterialTheme {
                    ToolApprovalCard(
                        toolName = "write_file",
                        argumentsPreview = "{\"path\":\"周报/2026-12.md\"}",
                        requestKey = "narrow",
                        targetAssistant = "小聆",
                        taskLabel = "整理十二月周报",
                        deviceLabel = "此设备",
                        scopeText = "工作区 / 周报",
                        onApprove = {},
                        onDeny = {},
                        onOpenTask = {},
                    )
                }
            }
        }
        composeTestRule.onNodeWithText(context.getString(R.string.apcard_target_assistant, "小聆")).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.apcard_task, "整理十二月周报")).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.apcard_device, "此设备")).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.agent_screen_approval_scope, "工作区 / 周报")).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.tool_approval_approve)).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.agent_screen_open_task)).assertExists()
    }

    @Test
    fun approvingStateHidesActionsAndAnnouncesProgress() {
        composeTestRule.setContent {
            MaterialTheme {
                ToolApprovalCard(
                    toolName = "web_search",
                    argumentsPreview = "{\"q\":\"weather\"}",
                    decisionState = ToolApprovalCardState.SAVING,
                    onApprove = { error("Approval is already saving") },
                    onDeny = { error("Approval is already saving") },
                )
            }
        }
        composeTestRule.onNodeWithText(context.getString(R.string.tool_approval_approve)).assertDoesNotExist()
        composeTestRule.onNodeWithText(context.getString(R.string.agent_approval_saving_decision))
            .assertExists()
            .assert(politeLiveRegion)
    }

    @Test
    fun unboundApprovalAndOldDecisionNeverGuessThePhone() {
        composeTestRule.setContent {
            MaterialTheme {
                androidx.compose.foundation.layout.Column {
                    listOf(ToolApprovalCardState.PENDING, ToolApprovalCardState.APPROVED).forEach { state ->
                        ToolApprovalCard(
                            toolName = "execute_python_script",
                            argumentsPreview = "{}",
                            requestKey = state.name,
                            decisionState = state,
                            onApprove = {},
                            onDeny = {},
                        )
                    }
                }
            }
        }
        val device = context.getString(R.string.apcard_device_this)
        composeTestRule.onNodeWithText(context.getString(R.string.apcard_device, device)).assertDoesNotExist()
    }

    @Test
    fun terminalCardShowsCloseButtonAndPendingCardDoesNot() {
        var dismissed = 0
        val closeLabel = context.getString(R.string.common_close)
        composeTestRule.setContent {
            MaterialTheme {
                Column {
                    ToolApprovalCard(
                        toolName = "browser_click",
                        argumentsPreview = "",
                        requestKey = "pending-no-close",
                        decisionState = ToolApprovalCardState.PENDING,
                        onApprove = {},
                        onDeny = {},
                        onDismiss = { dismissed++ },
                    )
                    ToolApprovalCard(
                        toolName = "browser_click",
                        argumentsPreview = "",
                        requestKey = "approved-close",
                        decisionState = ToolApprovalCardState.APPROVED,
                        onApprove = {},
                        onDeny = {},
                        onDismiss = { dismissed++ },
                    )
                }
            }
        }
        composeTestRule.onNodeWithContentDescription(closeLabel).assertExists().performClick()
        assertEquals(1, dismissed)
    }
}
