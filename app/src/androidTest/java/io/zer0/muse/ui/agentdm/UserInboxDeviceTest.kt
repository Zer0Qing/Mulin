package io.zer0.muse.ui.agentdm

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotRepository
import io.zer0.muse.data.agentbot.AgentBotResultPublisher
import io.zer0.muse.data.agentbot.BotEventKind
import io.zer0.muse.data.agentbot.BotTaskStatusMachine
import io.zer0.muse.data.agentbot.PublicationService
import io.zer0.muse.data.agentdm.AgentDmRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class UserInboxDeviceTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createComposeRule(effectContext = StandardTestDispatcher())

    @Test
    fun twoBotPublicationsShareTheUserInboxAndResolveTheirOwnTaskSources() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        val users = AgentDmRepository(db.agentMessageDao())
        val assistants = AssistantRepository(db.assistantDao(), context)
        val sessions = SessionRepository(
            sessionDao = db.sessionDao(),
            messageDao = db.messageDao(),
            database = db,
            context = context,
            messageImageStore = MessageImageStore(File(context.cacheDir, "inbox_device_images")),
        )
        val bots = AgentBotRepository(
            taskDao = db.botTaskDao(),
            runDao = db.taskRunDao(),
            stepDao = db.taskStepDao(),
            eventDao = db.botEventDao(),
            approvalDao = db.approvalRequestDao(),
            publicationDao = db.publicationOutboxDao(),
            bindingDao = db.botBindingDao(),
        )
        val publisher = AgentBotResultPublisher(context, PublicationService(db, bots, sessions))
        val selected = mutableStateOf<String?>(null)
        val visible = mutableStateOf(true)
        val opened = mutableListOf<Pair<String, String>>()
        val senders = listOf("Writer fixture", "Reviewer fixture")
        fun awaitText(text: String) {
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
        }

        try {
            compose.setContent {
                MuseTheme {
                    if (visible.value) {
                        val id = selected.value
                        if (id == null) {
                            UserInboxScreen(
                                onBack = {},
                                onOpenMessage = { selected.value = it },
                                repository = users,
                                assistantRepository = assistants,
                            )
                        } else {
                            UserInboxMessageScreen(
                                id = id,
                                onBack = { selected.value = null },
                                onOpenConversation = { _, _ -> false },
                                onOpenTask = { taskId, originId ->
                                    opened.add(taskId to originId)
                                    selected.value = null
                                    true
                                },
                                onOpenScheduledExecution = { _, _ -> error("Unexpected execution navigation") },
                                repository = users,
                                assistantRepository = assistants,
                                sessions = sessions,
                                tasks = bots,
                                scheduledExecutions = db.scheduledTaskExecutionDao(),
                            )
                        }
                    }
                }
            }
            awaitText(context.getString(R.string.user_inbox_empty))
            val expected = runBlocking {
                users.sendMessage("team-sender", "team-target", "Private fixture")
                senders.mapIndexed { index, name ->
                    val sender = "synthetic-assistant-$index"
                    db.assistantDao().upsert(AssistantEntity(id = sender, name = name))
                    val origin = sessions.createAgentSession(sender)
                    val fallback = sessions.createAgentSession(sender)
                    val task = bots.createTask(
                        botId = sender,
                        originSessionId = origin,
                        requestMessageId = "fixture-input-$index",
                        goal = "Synthetic task",
                        acceptanceCriteria = "",
                        resourceScope = "",
                    )
                    val run = checkNotNull(bots.openRun(task.taskId))
                    checkNotNull(bots.transition(task.taskId, BotTaskStatusMachine.Event.START))
                    checkNotNull(bots.transition(task.taskId, BotTaskStatusMachine.Event.FAIL_BEFORE_EXECUTION))
                    val event = bots.appendEvent(
                        botId = sender,
                        originSessionId = origin,
                        taskId = task.taskId,
                        runId = run.runId,
                        kind = BotEventKind.TASK_FAILED,
                        dedupeKey = "fixture-failure-$index",
                    )
                    // A failed task alone is insufficient while its execution is still outstanding.
                    assertEquals(AgentBotResultPublisher.Outcome.REFUSED, publisher.dispatch(event, sender, fallback))
                    checkNotNull(bots.closeRun(run.runId, io.zer0.muse.data.agentbot.TaskRunStatus.FAILED))
                    repeat(2) {
                        assertEquals(AgentBotResultPublisher.Outcome.PUBLISHED, publisher.dispatch(event, sender, fallback))
                    }
                    db.assistantDao().upsert(AssistantEntity(id = sender, name = "$name renamed"))
                    task.taskId to origin
                }
            }
            for (name in senders) {
                awaitText(name)
                compose.onNodeWithText(name).performClick()
                val openTask = context.getString(R.string.agent_dm_open_task)
                awaitText(openTask)
                compose.onNodeWithText(name).assertExists()
                compose.onNodeWithText("$name renamed").assertDoesNotExist()
                compose.onNodeWithText(openTask).performClick()
            }
            compose.runOnIdle { assertEquals(expected, opened) }
            compose.onNodeWithText("Private fixture").assertDoesNotExist()
            val unread = runBlocking { users.observeUserInbox(null, true, 10).first().messages }
            assertEquals(emptyList<String>(), unread.map { it.id })
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            db.close()
        }
    }
}
