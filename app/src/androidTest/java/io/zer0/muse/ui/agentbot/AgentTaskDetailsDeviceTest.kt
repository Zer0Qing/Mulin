package io.zer0.muse.ui.agentbot

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotTaskEntity
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.TaskRunEntity
import io.zer0.muse.data.agentbot.TaskRunStatus
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.ui.theme.MuseTheme
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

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
            id = UUID.randomUUID().toString(), title = "Task decision fixture", createdAt = 1, updatedAt = 1,
            assistantId = assistant, isAgentSession = true,
        )
        val task = BotTaskEntity(
            taskId = UUID.randomUUID().toString(), botId = assistant, originSessionId = session.id,
            goal = "Review the draft", status = BotTaskStatus.NEEDS_USER, createdAt = 1,
        )
        val run = TaskRunEntity(
            runId = UUID.randomUUID().toString(), taskId = task.taskId, taskRevision = task.revision,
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

    private fun awaitLabel(resource: Int) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasText(context.getString(resource))).fetchSemanticsNodes().isNotEmpty()
    }
}
