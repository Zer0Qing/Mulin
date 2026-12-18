package io.zer0.muse.ui.agentbot

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotProjection
import io.zer0.muse.data.agentbot.AgentBotPrompt
import io.zer0.muse.data.agentbot.AgentBotUiState.TaskAction
import io.zer0.muse.data.agentbot.AgentBotUiState.TaskRow
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.LiveMissionProgressBus.ActiveVirtualDisplay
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
@Config(application = Application::class, sdk = [33], qualifiers = "en-w390dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WorkbenchTaskCardComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun expandedTitleReplacesCollapsedDetailsAndPreservesActionsForTheSameTask() {
        val goal = "Check the monthly report"
        val progress = "Checking the source"
        val taskId = "report-task"
        var task by mutableStateOf(
            TaskRow(taskId, goal, BotTaskStatus.RUNNING, note = progress, actions = setOf(TaskAction.CANCEL)),
        )
        val ownDisplay = ActiveVirtualDisplay(22, "fixture.viewer", taskId)
        var displays by mutableStateOf(listOf(ownDisplay.copy(taskId = "unrelated-task")))
        val opened = mutableListOf<String>()
        val previews = mutableListOf<ActiveVirtualDisplay>()
        val stops = mutableListOf<String>()
        val retries = mutableListOf<String>()
        compose.setContent {
            MuseTheme {
                val projection = when (task.status) {
                    BotTaskStatus.NEEDS_USER -> AgentBotProjection("assistant", "session", needsAction = listOf(task))
                    BotTaskStatus.RUNNING -> AgentBotProjection("assistant", "session", inProgress = listOf(task))
                    else -> AgentBotProjection("assistant", "session", recent = listOf(task))
                }
                WorkbenchFollowUpTab(
                    projection = projection,
                    showExecutionDetails = false,
                    watchers = emptyList(),
                    githubScheduleEnabled = false,
                    goals = emptyList(),
                    sandboxLogs = emptyList(),
                    activeVirtualDisplays = displays,
                    onOpenLiveDisplay = { previews.add(it) },
                    onOpenTask = { opened.add(it) },
                    onSteerTask = { _, _ -> false },
                    onOpenSteeringQueue = {},
                    onVoiceSteerTask = {},
                    onSaveTaskAsRoutine = {},
                    onContinueTask = {},
                    onRetryTask = { retries.add(it) },
                    onCancelTask = { stops.add(it) },
                    approvalFeedback = AgentApprovalFeedback(),
                    onDismissApprovalReceipt = {},
                    onDecideApproval = { _, _ -> },
                    onClearSandboxLogs = {},
                    watcherFeedback = AgentWatcherFeedback(),
                    onWatcherAction = { _, _ -> },
                    onDismissEndedWatcher = {},
                    onToggleGoalMilestone = { _, _, _ -> },
                    onRefineGoalInChat = { _, _ -> },
                    reconnectFeedback = AgentReconnectFeedback(),
                    reconnectFixActions = emptyMap(),
                    onRetryReconnect = {},
                    onDismissReconnect = {},
                    onDismissReconnectReceipt = {},
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            }
        }
        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        val detailsLabel = label(R.string.agent_task_open_details_action)
        val title = labeledClick(detailsLabel)
        val collapsedDetails = hasContentDescription(detailsLabel)
        val expandedState = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, label(R.string.bot_details_expanded))
        val collapsedState = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, label(R.string.bot_details_collapsed))

        compose.onNode(title).assertDoesNotExist()
        compose.onNode(hasText(goal) and collapsedState and button).assertIsDisplayed()
        compose.onNode(collapsedDetails and button).performClick()
        compose.onNode(hasText(goal) and collapsedState and button).performClick()
        compose.onNode(collapsedDetails).assertDoesNotExist()
        compose.onAllNodes(title).assertCountEquals(1)
        val summary = label(R.string.agent_bot_status_running) + " · " + progress
        compose.onNode(title and button and hasText(goal) and hasText(summary)).performScrollTo().assertIsDisplayed().performClick()

        val previewLabel = label(R.string.agent_task_open_live_display)
        val cardPreview = compose.onNode(labeledClick(previewLabel) and hasText(previewLabel) and button)
        cardPreview.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(taskId, taskId), opened)
            assertTrue(previews.isEmpty())
            displays = listOf(ownDisplay)
        }
        cardPreview.performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(listOf(ownDisplay), previews)
            assertEquals(listOf(taskId, taskId), opened)
        }

        tapAction(R.string.agent_task_stop)
        compose.onNodeWithText(label(R.string.agent_task_stop_effects)).assertIsDisplayed()
        compose.runOnIdle { assertTrue(stops.isEmpty()) }
        tapConfirmation(R.string.agent_task_stop)
        compose.runOnIdle {
            assertEquals(listOf(taskId), stops)
            task = task.copy(status = BotTaskStatus.NEEDS_USER, needsUser = AgentBotPrompt.NEEDS_DECISION, actions = emptySet())
            displays = emptyList()
        }
        tapAction(R.string.agent_task_decision_action)
        compose.runOnIdle {
            assertEquals(listOf(taskId, taskId, taskId), opened)
            task = task.copy(status = BotTaskStatus.FAILED, needsUser = null, actions = setOf(TaskAction.RETRY))
        }
        tapAction(R.string.agent_screen_retry_task)
        compose.onNodeWithText(label(R.string.agent_screen_retry_task_confirm_body)).assertIsDisplayed()
        compose.runOnIdle { assertTrue(retries.isEmpty()) }
        tapConfirmation(R.string.agent_screen_retry_task)
        compose.runOnIdle {
            assertEquals(listOf(taskId), retries)
            task = task.copy(status = BotTaskStatus.PARTIAL, actions = setOf(TaskAction.VERIFY))
        }
        tapAction(R.string.agent_screen_verify_result)
        compose.runOnIdle { assertEquals(listOf(taskId, taskId, taskId, taskId), opened) }

        compose.onNode(hasText(goal) and expandedState and button).performScrollTo().performClick()
        compose.onNode(title).assertDoesNotExist()
        compose.onNode(collapsedDetails and button).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.agent_screen_verify_result)).assertDoesNotExist()
    }

    private fun labeledClick(label: String) = SemanticsMatcher("click label: $label") {
        it.config.getOrNull(SemanticsActions.OnClick)?.label == label
    }

    private fun tapAction(id: Int) = compose.onNodeWithText(label(id)).performScrollTo().assertIsDisplayed().performClick()
    private fun tapConfirmation(id: Int) = compose.onNode(hasText(label(id)) and hasAnyAncestor(isDialog())).performClick()
    private fun label(id: Int) = compose.activity.getString(id)
}
