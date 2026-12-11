package io.zer0.muse.ui.agentbot

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotUiState.ApprovalRow
import io.zer0.muse.data.agentbot.ApprovalService
import io.zer0.muse.data.agentbot.ApprovalStatus
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AgentBackgroundApprovalDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val request = ApprovalRow(
        approvalId = "approval",
        taskId = "task",
        toolName = "workspace_write",
        risk = "NORMAL",
        argumentsPreview = "",
        argumentsHash = "hash",
        resourceVersion = "v1",
        expiresAt = 0,
        restoreGeneration = 0,
    )

    @Test
    fun duplicateTapLocksBothChoicesAndWriteFailureAllowsRetry() {
        var feedback by mutableStateOf(AgentApprovalFeedback())
        var pending by mutableStateOf(true)
        val decisions = mutableListOf<Boolean>()
        compose.setContent {
            MuseTheme {
                Column {
                    if (pending) {
                        AgentInlineApprovalCard(
                            row = request,
                            submission = feedback.submissions[request.approvalId],
                            onOpenTask = {},
                            onDecide = { row, allow ->
                                feedback.start(row.approvalId)?.let {
                                    feedback = it
                                    decisions += allow
                                }
                            },
                        )
                    }
                    feedback.receipt?.let { receipt ->
                        AgentApprovalReceipt(receipt) { feedback = feedback.copy(receipt = null) }
                    }
                }
            }
        }
        val allow = node(R.string.agent_mcp_approval_allow_once)
        val deny = node(R.string.agent_bot_deny)
        allow.assertIsEnabled()
        deny.performClick()
        deny.assertIsNotEnabled()
        allow.assertIsNotEnabled()
        node(R.string.agent_approval_saving_decision).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf(false), decisions)
            feedback = feedback.finish(request, outcome = null, stillVisible = true)
        }
        node(R.string.agent_approval_decision_save_failed).assertIsDisplayed()
        deny.assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(listOf(false, false), decisions)
            pending = false
            feedback = feedback.finish(request, ApprovalService.Outcome.Settled(ApprovalStatus.DENIED), stillVisible = false)
        }
        node(R.string.agent_history_denied).assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.common_close)).performClick()
        node(R.string.agent_history_denied).assertDoesNotExist()
    }

    @Test
    fun expiredCardShowsStatusWithoutDecisionButtons() {
        compose.setContent {
            MuseTheme {
                AgentInlineApprovalCard(
                    row = request.copy(expiresAt = System.currentTimeMillis() - 1),
                    onOpenTask = {},
                    onDecide = { _, _ -> error("Expired request accepted a decision") },
                )
            }
        }
        node(R.string.agent_history_approval_expired).assertIsDisplayed()
        node(R.string.agent_mcp_approval_allow_once).assertDoesNotExist()
        node(R.string.agent_bot_deny).assertDoesNotExist()
    }

    @Test
    fun approvalShowsDestinationWithoutRawArguments() {
        val preview = """{"from":"draft/a.txt","to":"archive/a.txt","api_key":"hidden-fixture-value","value":"private fixture"}"""
        compose.setContent {
            MuseTheme {
                AgentInlineApprovalCard(
                    row = request.copy(toolName = "workspace_move", argumentsPreview = preview),
                    onOpenTask = {},
                    onDecide = { _, _ -> },
                )
            }
        }
        node(R.string.agent_screen_tool_move).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.bot_approval_source, "draft/a.txt")).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.bot_approval_destination, "archive/a.txt")).assertIsDisplayed()
        compose.onNodeWithText("hidden-fixture-value", substring = true, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("private fixture", substring = true, useUnmergedTree = true).assertDoesNotExist()
        node(R.string.agent_mcp_approval_allow_once).assertIsEnabled()
    }

    private fun node(resource: Int) = compose.onNodeWithText(context.getString(resource))
}
