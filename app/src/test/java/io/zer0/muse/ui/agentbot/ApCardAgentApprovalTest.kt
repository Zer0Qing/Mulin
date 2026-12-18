package io.zer0.muse.ui.agentbot

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.ApprovalService
import io.zer0.muse.data.agentbot.ApprovalStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ApCardAgentApprovalTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val politeLiveRegion = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)

    private fun row(
        approvalId: String = "approval-a",
        taskId: String = "task-a",
        toolName: String = "write_file",
        preview: String = "{\"path\":\"reports/a.md\"}",
        resourceScope: String = "工作区/报表",
        expiresAt: Long = System.currentTimeMillis() + 60_000,
    ) = AgentBotUiState.ApprovalRow(
        approvalId = approvalId,
        taskId = taskId,
        toolName = toolName,
        risk = "HIGH",
        argumentsPreview = preview,
        argumentsHash = "hash-$approvalId",
        resourceVersion = "rv-$approvalId",
        expiresAt = expiresAt,
        restoreGeneration = 0,
        resourceScope = resourceScope,
    )

    @Test
    fun inlineApprovalShowsTargetObjectScopeAndLocksAfterFirstDecision() {
        val decisions = mutableListOf<Boolean>()
        val opened = mutableListOf<String>()
        composeTestRule.setContent {
            MaterialTheme {
                AgentInlineApprovalCard(
                    row = row(),
                    onDecide = { _, allow -> decisions.add(allow) },
                    onOpenTask = { opened.add(it) },
                    assistantName = "小聆",
                    taskLabel = "整理月报",
                    deviceLabel = "此设备",
                )
            }
        }
        composeTestRule.onNodeWithText(context.getString(R.string.apcard_target_assistant, "小聆")).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.apcard_task, "整理月报")).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.apcard_device, "此设备")).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.agent_screen_approval_scope, "工作区/报表")).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.bot_approval_target, "reports/a.md")).assertExists()

        composeTestRule.onNodeWithText(context.getString(R.string.agent_mcp_approval_allow_once)).performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(true), decisions)
        composeTestRule.onNodeWithText(context.getString(R.string.agent_mcp_approval_allow_once)).assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription(context.getString(R.string.agent_screen_open_task)).performClick()
        assertEquals(listOf("task-a"), opened)
    }

    @Test
    fun savingStateDisablesDecisionAndRecordedStateHidesIt() {
        val saving = row()
        composeTestRule.setContent {
            MaterialTheme {
                Column {
                    AgentInlineApprovalCard(
                        row = saving,
                        onDecide = { _, _ -> error("Saving approval must not run twice") },
                        onOpenTask = {},
                        submission = AgentApprovalFeedback.Submission.SAVING,
                    )
                    AgentInlineApprovalCard(
                        row = row(approvalId = "approval-b", taskId = "task-b"),
                        onDecide = { _, _ -> error("Recorded approval must not run") },
                        onOpenTask = {},
                        submission = AgentApprovalFeedback.Submission.RECORDED,
                    )
                }
            }
        }
        composeTestRule.onAllNodesWithText(context.getString(R.string.agent_mcp_approval_allow_once))[0]
            .assertIsNotEnabled()
        composeTestRule.onAllNodesWithText(context.getString(R.string.agent_mcp_approval_allow_once)).assertCountEquals(1)
    }

    @Test
    fun expiredApprovalHidesActionsButKeepsOriginalTaskEntry() {
        val opened = mutableListOf<String>()
        composeTestRule.setContent {
            MaterialTheme {
                AgentInlineApprovalCard(
                    row = row(expiresAt = System.currentTimeMillis() - 1_000),
                    onDecide = { _, _ -> error("Expired approval must not run") },
                    onOpenTask = { opened.add(it) },
                )
            }
        }
        composeTestRule.onNodeWithText(context.getString(R.string.agent_history_approval_expired)).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.agent_mcp_approval_allow_once)).assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription(context.getString(R.string.agent_screen_open_task)).performClick()
        assertEquals(listOf("task-a"), opened)
    }

    @Test
    fun sameNameTasksKeepDistinctContextAndOpenTheirOwnTask() {
        val opened = mutableListOf<String>()
        composeTestRule.setContent {
            MaterialTheme {
                Column {
                    AgentInlineApprovalCard(
                        row = row(approvalId = "a", taskId = "task-one", resourceScope = "周报/一月"),
                        onDecide = { _, _ -> },
                        onOpenTask = { opened.add(it) },
                        taskLabel = "一月周报",
                    )
                    AgentInlineApprovalCard(
                        row = row(approvalId = "b", taskId = "task-two", resourceScope = "周报/二月"),
                        onDecide = { _, _ -> },
                        onOpenTask = { opened.add(it) },
                        taskLabel = "二月周报",
                    )
                }
            }
        }
        composeTestRule.onNodeWithText(context.getString(R.string.apcard_task, "一月周报")).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.apcard_task, "二月周报")).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.agent_screen_approval_scope, "周报/一月")).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.agent_screen_approval_scope, "周报/二月")).assertExists()
        composeTestRule.onAllNodesWithContentDescription(context.getString(R.string.agent_screen_open_task))[1].performClick()
        assertEquals(listOf("task-two"), opened)
    }

    @Test
    fun alreadyDecidedReceiptKeepsTaskLinkAndLiveStatus() {
        var opened = 0
        var closed = 0
        val receipt = AgentApprovalFeedback.Receipt(
            approvalId = "approval-a",
            toolName = "write_file",
            decision = AgentApprovalFeedback.Decision.ALREADY_DECIDED,
            taskId = "task-a",
        )
        composeTestRule.setContent {
            MaterialTheme {
                AgentApprovalReceipt(
                    receipt = receipt,
                    emphasis = null,
                    taskLabel = "整理月报",
                    onOpenTask = { opened++ },
                ) { closed++ }
            }
        }
        val handled = context.getString(R.string.agent_bot_error_already_decided)
        composeTestRule.onNodeWithText(handled).assertExists()
        composeTestRule.onNode(politeLiveRegion).assertExists()
        composeTestRule.onNodeWithText("整理月报").assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.agent_screen_open_task)).performClick()
        composeTestRule.onNodeWithContentDescription(context.getString(R.string.common_close)).performClick()
        assertEquals(1, opened)
        assertEquals(1, closed)
    }

    @Test
    fun cancelledReceiptShowsCancelledAndKeepsTaskLink() {
        var opened = 0
        val receipt = AgentApprovalFeedback.Receipt(
            approvalId = "approval-c",
            toolName = "write_file",
            decision = AgentApprovalFeedback.Decision.CANCELLED,
            taskId = "task-c",
        )
        composeTestRule.setContent {
            MaterialTheme {
                AgentApprovalReceipt(
                    receipt = receipt,
                    emphasis = null,
                    taskLabel = "已取消的周报",
                    onOpenTask = { opened++ },
                ) {}
            }
        }
        composeTestRule.onNodeWithText(context.getString(R.string.agent_history_approval_cancelled)).assertExists()
        composeTestRule.onNodeWithText("已取消的周报").assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.agent_screen_open_task)).performClick()
        assertEquals(1, opened)
    }

    @Test
    fun foregroundApprovalLocksAfterFirstDecision() {
        var approvals = 0
        composeTestRule.setContent {
            MaterialTheme {
                AgentForegroundMcpApprovalCard(
                    request = AgentBotUiState.ForegroundMcpApproval("request-1", null, "clipboard_write", "写入剪贴板", "{\"text\":\"secret\"}"),
                    onApprove = { approvals++ },
                    onDeny = { error("Unexpected denial") },
                    assistantName = "小聆",
                    taskLabel = "整理剪贴板",
                    scopeText = "本次操作",
                )
            }
        }
        composeTestRule.onNodeWithText(context.getString(R.string.apcard_target_assistant, "小聆")).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.apcard_task, "整理剪贴板")).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.agent_screen_approval_scope, "本次操作")).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.agent_mcp_approval_allow_once)).performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, approvals)
        composeTestRule.onNodeWithText(context.getString(R.string.agent_mcp_approval_allow_once)).assertIsNotEnabled()
        composeTestRule.onNodeWithText(context.getString(R.string.agent_approval_saving_decision))
            .assertExists()
            .assert(politeLiveRegion)
    }

    @Test
    fun botApprovalContextShowsMetaAndRedactsUrlCredentials() {
        composeTestRule.setContent {
            MaterialTheme {
                BotApprovalContext(
                    toolName = "open_url",
                    preview = "{\"url\":\"https://user:pass@example.com/a?token=secret123\"}",
                    resourceScope = "工作区 A",
                    assistantName = "小聆",
                    taskLabel = "打开报表",
                )
            }
        }
        composeTestRule.onNodeWithText(context.getString(R.string.apcard_target_assistant, "小聆")).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.apcard_task, "打开报表")).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.apcard_device, context.getString(R.string.apcard_device_this)))
            .assertDoesNotExist()
        composeTestRule.onNodeWithText(context.getString(R.string.agent_screen_approval_scope, "工作区 A")).assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.bot_approval_target, "https://example.com/a")).assertExists()
        composeTestRule.onNodeWithText("secret123", substring = true).assertDoesNotExist()
        composeTestRule.onNodeWithText("user:pass", substring = true).assertDoesNotExist()
    }

    @Test
    fun externalApprovalOmitsLocalDeviceFallback() {
        composeTestRule.setContent {
            MaterialTheme {
                BotApprovalContext(
                    toolName = "remote_tool",
                    preview = "{}",
                    external = true,
                    assistantName = "小聆",
                )
            }
        }
        composeTestRule.onNodeWithText(context.getString(R.string.apcard_device_this)).assertDoesNotExist()
        composeTestRule.onNodeWithText(context.getString(R.string.agent_screen_approval_scope, context.getString(R.string.apcard_scope_once)))
            .assertExists()
    }

    @Test
    fun liveApprovalOutcomeDistinguishesHandledChangedExpiredAndStale() {
        assertEquals(BotLiveApprovalOutcome.HANDLED, botLiveApprovalOutcome(completed = true, current = false, pageCurrent = false, stillWaiting = false))
        assertEquals(BotLiveApprovalOutcome.PAGE_CHANGED, botLiveApprovalOutcome(completed = false, current = true, pageCurrent = false, stillWaiting = true))
        assertEquals(BotLiveApprovalOutcome.EXPIRED, botLiveApprovalOutcome(completed = false, current = true, pageCurrent = true, stillWaiting = false))
        assertNull(botLiveApprovalOutcome(completed = false, current = false, pageCurrent = true, stillWaiting = true))
        assertNull(botLiveApprovalOutcome(completed = false, current = true, pageCurrent = true, stillWaiting = true))
    }

    @Test
    fun `handled or remote-settled approval leaves pending area and offline keeps last update`() {
        assertTrue(botLivePendingVisible(matched = true, enabled = true, web = true, revoked = false, hasPendingControl = false))
        assertFalse(botLivePendingVisible(matched = false, enabled = true, web = true, revoked = false, hasPendingControl = false))
        assertFalse(botLivePendingVisible(matched = true, enabled = true, web = true, revoked = true, hasPendingControl = false))
        assertFalse(botLivePendingVisible(matched = true, enabled = true, web = true, revoked = false, hasPendingControl = true))
        assertFalse(botLivePendingVisible(matched = true, enabled = false, web = true, revoked = false, hasPendingControl = false))
        assertEquals(0L, botLiveOfflineUpdatedAt(current = true, storedUpdatedAt = 9_000L))
        assertEquals(0L, botLiveOfflineUpdatedAt(current = false, storedUpdatedAt = null))
        assertEquals(0L, botLiveOfflineUpdatedAt(current = false, storedUpdatedAt = 0L))
        assertEquals(9_000L, botLiveOfflineUpdatedAt(current = false, storedUpdatedAt = 9_000L))
    }

    @Test
    fun approvalFeedbackCarriesTaskIdForReturnToTask() {
        val state = AgentApprovalFeedback().finish(
            row = row(approvalId = "approval-x", taskId = "task-x"),
            outcome = ApprovalService.Outcome.AlreadySettled(ApprovalStatus.DENIED),
            stillVisible = true,
        )
        val receipt = state.receipt
        assertTrue(receipt != null)
        assertEquals("approval-x", receipt?.approvalId)
        assertEquals("task-x", receipt?.taskId)
        assertEquals(AgentApprovalFeedback.Decision.DENIED, receipt?.decision)
        assertEquals(AgentApprovalFeedback.Submission.RECORDED, state.submissions["approval-x"])
        val expired = AgentApprovalFeedback().receiptFor(
            row(approvalId = "approval-y", taskId = "task-y"),
            ApprovalStatus.EXPIRED,
        )
        assertEquals("task-y", expired.taskId)
        assertEquals(AgentApprovalFeedback.Decision.EXPIRED, expired.decision)
        val missing = AgentApprovalFeedback().receiptFor(
            row(approvalId = "approval-z", taskId = "task-z"),
            status = null,
        )
        assertEquals(AgentApprovalFeedback.Decision.ALREADY_DECIDED, missing.decision)
    }
}
