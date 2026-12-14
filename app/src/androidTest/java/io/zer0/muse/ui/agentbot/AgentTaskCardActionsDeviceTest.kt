package io.zer0.muse.ui.agentbot

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotUiState.TaskAction
import io.zer0.muse.data.agentbot.AgentBotUiState.TaskCardActionFeedback
import io.zer0.muse.data.agentbot.AgentBotUiState.TaskCardOperation
import io.zer0.muse.data.agentbot.AgentBotUiState.TaskRow
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.LiveMissionProgressBus.ActiveVirtualDisplay
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AgentTaskCardActionsDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun savingShowsSuccessOnlyWhenTheRowReportsAPersistedAutomation() {
        var task by mutableStateOf(TaskRow("task", "Completed task", BotTaskStatus.SUCCEEDED))
        var calls = 0
        compose.setContent {
            MuseTheme {
                AgentLiveMissionCard(
                    row = task,
                    onOpenDetails = {},
                    onSteer = { _, _ -> false },
                    onOpenSteeringQueue = {},
                    onSaveAsRoutine = { calls++ },
                    onContinue = {},
                    onRetry = {},
                    onCancel = {},
                )
            }
        }
        val save = compose.onNodeWithText(text(R.string.agent_hub_mission_save_routine))
        val saved = compose.onNodeWithText(text(R.string.agent_hub_mission_saved_routine))
        save.performClick()
        compose.runOnIdle { assertEquals(1, calls) }
        saved.assertDoesNotExist()

        compose.runOnIdle { task = task.copy(actionFeedback = TaskCardActionFeedback(TaskCardOperation.SAVE_ROUTINE, pending = true)) }
        save.assertIsNotEnabled()
        compose.runOnIdle { task = task.copy(actionFeedback = task.actionFeedback?.copy(pending = false)) }
        compose.onNodeWithText(text(R.string.agent_task_routine_save_failed)).assertIsDisplayed()
        save.performClick()
        compose.runOnIdle {
            assertEquals(2, calls)
            task = task.copy(savedAsRoutine = true, actionFeedback = null)
        }
        saved.assertIsDisplayed()
        save.assertDoesNotExist()
    }

    @Test
    fun stoppingRequiresConfirmationAndAQueuedRetryOpensTheNewTask() {
        var task by mutableStateOf(TaskRow("initial-task", "Task in progress", BotTaskStatus.RUNNING, actions = setOf(TaskAction.CANCEL)))
        var stopped: String? = null
        var opened: String? = null
        compose.setContent {
            MuseTheme {
                AgentLiveMissionCard(
                    row = task,
                    onOpenDetails = { opened = it },
                    onSteer = { _, _ -> false },
                    onOpenSteeringQueue = {},
                    onSaveAsRoutine = {},
                    onContinue = {},
                    onRetry = {},
                    onCancel = { stopped = it },
                )
            }
        }
        val stop = text(R.string.agent_task_stop)
        compose.onNodeWithText(stop).performClick()
        compose.onNodeWithText(text(R.string.agent_task_stop_effects)).assertIsDisplayed()
        compose.runOnIdle { assertNull(stopped) }
        compose.onNode(hasText(stop) and hasAnyAncestor(isDialog())).performClick()
        compose.runOnIdle {
            assertEquals(task.taskId, stopped)
            task = task.copy(status = BotTaskStatus.FAILED, actions = emptySet(), retryTaskId = "new-attempt")
        }
        compose.onNodeWithText(text(R.string.agent_screen_retry_task)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.agent_task_open_retry)).performClick()
        compose.runOnIdle { assertEquals("new-attempt", opened) }
    }

    @Test
    fun progressOpensTaskDetailsAndOnlyTheTasksOwnDisplayCanOpenItsPreview() {
        val task = TaskRow("task-a", "Task with a display", BotTaskStatus.RUNNING)
        var display by mutableStateOf(ActiveVirtualDisplay(9, "fixture", "task-b"))
        var showEndedPreview by mutableStateOf(false)
        var detailsOpened: String? = null
        compose.setContent {
            MuseTheme {
                AgentLiveMissionCard(
                    row = task,
                    onOpenDetails = { detailsOpened = it },
                    onSteer = { _, _ -> false },
                    onOpenSteeringQueue = {},
                    onSaveAsRoutine = {},
                    onContinue = {},
                    onRetry = {},
                    onCancel = {},
                    activeVirtualDisplay = display,
                    onOpenVirtualDisplay = { showEndedPreview = true },
                )
                if (showEndedPreview) {
                    AgentTaskDisplayPreview(
                        display = null,
                        showExecutionDetails = false,
                        screenIsCurrent = { false },
                        onClose = { showEndedPreview = false },
                        onVoiceSteer = null,
                    )
                }
            }
        }
        val preview = compose.onNodeWithText(text(R.string.agent_task_open_live_display))
        preview.assertDoesNotExist()
        val detailsAction = SemanticsMatcher("task details click label") {
            it.config.getOrNull(SemanticsActions.OnClick)?.label == text(R.string.agent_task_open_details_action)
        }
        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        compose.onAllNodes(detailsAction).assertCountEquals(1)
        compose.onNode(detailsAction and button and hasText(task.goal) and hasText(text(R.string.agent_bot_status_running)))
            .assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(task.taskId, detailsOpened)
            display = display.copy(taskId = task.taskId)
        }
        preview.performClick()
        compose.onNodeWithText(text(R.string.agent_task_live_display_ended)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.common_close)).performClick()
        compose.waitUntil(5_000) { !showEndedPreview }
    }

    private fun text(resource: Int) = context.getString(resource)
}
