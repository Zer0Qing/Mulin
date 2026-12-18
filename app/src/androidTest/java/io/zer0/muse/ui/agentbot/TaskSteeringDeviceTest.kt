package io.zer0.muse.ui.agentbot

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotUiState.TaskRow
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.PendingTaskInstruction
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TaskSteeringDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun instructionsFailInPlaceAndTheSameDraftCanBeQueuedOnRetry() {
        val task = TaskRow("running", "Test task", BotTaskStatus.RUNNING)
        val submissions = mutableListOf<String>()
        compose.setContent {
            MuseTheme {
                AgentLiveMissionCard(
                    row = task,
                    onOpenDetails = {},
                    onSteer = { _, text ->
                        submissions.add(text)
                        submissions.size > 1
                    },
                    onOpenSteeringQueue = {},
                    onSaveAsRoutine = {},
                    onContinue = {},
                    onRetry = {},
                    onCancel = {},
                )
            }
        }
        val instruction = "Use the revised input"
        compose.onNodeWithText(text(R.string.agent_hub_mission_steer)).performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement(instruction)
        val queue = compose.onNodeWithText(text(R.string.agent_task_steering_queue_submit))
        queue.performClick()
        compose.onNodeWithText(text(R.string.agent_task_steering_submit_failed)).assertIsDisplayed()
        compose.onNodeWithText(instruction).assertIsDisplayed()
        queue.performClick()
        compose.onNodeWithText(text(R.string.agent_task_steering_submitted)).assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(instruction, instruction), submissions) }
    }

    @Test
    fun anInstructionLeavingTheQueueKeepsEditsVisibleButCannotBeSaved() {
        val original = PendingTaskInstruction(1, "Original instruction")
        var state by mutableStateOf<TaskSteeringQueueState>(TaskSteeringQueueState.Ready(listOf(original)))
        val draft = "My edited instruction"
        compose.setContent {
            MuseTheme {
                TaskSteeringQueueEditor("Queue fixture", state, onClose = {}, onUpdate = { _, _ -> false })
            }
        }
        compose.onNodeWithText(text(R.string.agent_task_steering_edit)).performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement(draft)
        compose.onNodeWithText(text(R.string.common_save)).performClick()
        compose.onNodeWithText(text(R.string.agent_task_steering_update_failed)).assertIsDisplayed()
        compose.runOnIdle { state = TaskSteeringQueueState.Ready(emptyList()) }
        compose.onNodeWithText(text(R.string.agent_task_steering_edit_stale)).assertIsDisplayed()
        compose.onNodeWithText(draft).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.common_save)).assertDoesNotExist()
    }

    private fun text(resource: Int) = context.getString(resource)
}
