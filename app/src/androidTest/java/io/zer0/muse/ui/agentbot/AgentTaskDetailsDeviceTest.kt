package io.zer0.muse.ui.agentbot

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.BotGoalControlState
import io.zer0.muse.data.agentbot.BotGoalPlan
import io.zer0.muse.data.agentbot.BotGoalPlanRun
import io.zer0.muse.data.agentbot.BotGoalStepProgress
import io.zer0.muse.data.agentbot.BotGoalStepState
import io.zer0.muse.data.agentbot.BotTaskEntity
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.TaskHistoryEntry
import io.zer0.muse.data.agentbot.TaskHistoryEvent
import io.zer0.muse.data.agentbot.TaskRunEntity
import io.zer0.muse.data.agentbot.TaskRunModelUsage
import io.zer0.muse.data.agentbot.TaskRunStatus
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.util.RuntimeLocaleProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AgentTaskDetailsDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun aFailedSubmitKeepsTheTaskDialogAndTypedDecision() {
        val koin = GlobalContext.get()
        val db = koin.get<MuseDb>()
        val agent = koin.get<AgentBotViewModel>()
        val assistant = UUID.randomUUID().toString()
        val session = SessionEntity(
            id = UUID.randomUUID().toString(),
            title = "Task decision fixture",
            createdAt = 1,
            updatedAt = 1,
            assistantId = assistant,
            isAgentSession = true,
        )
        val task = BotTaskEntity(
            taskId = UUID.randomUUID().toString(),
            botId = assistant,
            originSessionId = session.id,
            goal = "Review the draft",
            status = BotTaskStatus.NEEDS_USER,
            createdAt = 1,
        )
        val run = TaskRunEntity(
            runId = UUID.randomUUID().toString(),
            taskId = task.taskId,
            taskRevision = task.revision,
            status = TaskRunStatus.WAITING_USER,
        )
        val sqlite = db.openHelper.writableDatabase
        val instruction = "Keep the current draft"
        try {
            runBlocking {
                db.sessionDao().insert(session)
                db.botTaskDao().upsert(task)
                db.taskRunDao().upsert(run)
                sqlite.execSQL(
                    "CREATE TRIGGER reject_fixture_resume BEFORE UPDATE ON bot_tasks " +
                        "WHEN OLD.taskId = '${task.taskId}' BEGIN SELECT RAISE(ABORT, 'fixture requeue failure'); END",
                )
            }
            compose.runOnUiThread { agent.bind(assistant, session.id) }
            compose.waitUntil(10_000) { agent.boundSessionId.value == session.id }
            compose.runOnUiThread { agent.openTaskDetails(task.taskId) }
            compose.setContent {
                MuseTheme {
                    val details by agent.taskDetails.collectAsStateWithLifecycle()
                    details?.let { AgentTaskDetailsDialog(it, agent) }
                }
            }
            awaitLabel(R.string.agent_bot_continue)
            val editor = compose.onNode(hasSetTextAction())
            editor.performTextInput(instruction)
            awaitLabel(R.string.agent_task_decision_continue)
            compose.onNodeWithText(context.getString(R.string.agent_task_decision_continue)).performClick()

            awaitLabel(R.string.agent_task_decision_failed)
            compose.onNodeWithText(context.getString(R.string.agent_screen_task_details)).assertIsDisplayed()
            compose.onNode(hasSetTextAction() and hasText(instruction)).assertIsDisplayed()
            assertEquals(BotTaskStatus.NEEDS_USER, runBlocking { db.botTaskDao().getById(task.taskId)?.status })
        } finally {
            compose.runOnIdle {
                agent.closeTaskDetails()
                agent.bind("default", "")
            }
            runBlocking {
                sqlite.execSQL("DROP TRIGGER IF EXISTS reject_fixture_resume")
                db.taskRunDao().deleteByTask(task.taskId)
                db.botTaskDao().deleteById(task.taskId)
                db.sessionDao().deleteById(session.id)
            }
        }
    }

    @Test
    fun timedOutTaskShowsItsRequestAndReasonWithHistoryCollapsed() {
        val task = AgentBotUiState.TaskDetails(
            taskId = "fixture-history",
            goal = "Review the public sample",
            acceptanceCriteria = "Check the public source",
            status = BotTaskStatus.UNKNOWN,
            history = listOf(
                TaskHistoryEntry(1, TaskHistoryEvent.Planned),
                TaskHistoryEntry(
                    2,
                    TaskHistoryEvent.RunFinished(1, TaskRunStatus.TIMED_OUT, 1, TaskRunModelUsage()),
                ),
            ),
        )
        val agent = GlobalContext.get().get<AgentBotViewModel>()
        compose.setContent {
            RuntimeLocaleProvider("en") {
                MuseTheme { AgentTaskDetailsDialog(task, agent) }
            }
        }

        compose.onNodeWithText(task.goal).assertIsDisplayed()
        compose.onNodeWithText("Timed out").assertIsDisplayed()
        compose.onNodeWithTag("agent_task_view_plan").assertDoesNotExist()
        compose.onNodeWithText(task.acceptanceCriteria).assertDoesNotExist()
        compose.onNodeWithText("Search history").assertDoesNotExist()
        compose.onNodeWithText("Execution history").performScrollTo().performClick()
        compose.onNodeWithText(task.acceptanceCriteria).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Search history").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun viewingTheBoundPlanOpensItsStepsAndClosingReturnsToTheTask() {
        val task = BotTaskEntity(taskId = "fixture-plan-task", goal = "Review the public sample")
        val details = AgentBotUiState.TaskDetails(
            taskId = task.taskId,
            goal = task.goal,
            acceptanceCriteria = "",
            status = task.status,
            taskRevision = task.revision,
        )
        val step = "Read the public source"
        val run = BotGoalPlanRun(
            plan = BotGoalPlan("fixture-plan", 1, "Public sample plan", listOf(step), "fixture-old-source"),
            task = task,
            goalId = "fixture-goal",
            runId = null,
            control = BotGoalControlState.RUNNING,
            steps = listOf(BotGoalStepProgress(0, step, BotGoalStepState.PENDING, detail = null)),
        )
        val agent = GlobalContext.get().get<AgentBotViewModel>()
        compose.setContent {
            RuntimeLocaleProvider("en") {
                MuseTheme { AgentTaskDetailsDialog(details, agent, goalPlan = run) }
            }
        }

        compose.onNodeWithTag("agent_task_view_plan").performScrollTo().performClick()
        compose.onNodeWithText(run.plan.title).assertIsDisplayed()
        compose.onNodeWithText(step).assertIsDisplayed()
        compose.onNodeWithText(task.goal).assertDoesNotExist()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText(task.goal).assertIsDisplayed()
    }

    private fun awaitLabel(resource: Int) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasText(context.getString(resource))).fetchSemanticsNodes().isNotEmpty()
    }
}
