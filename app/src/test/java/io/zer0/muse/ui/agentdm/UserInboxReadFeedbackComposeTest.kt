package io.zer0.muse.ui.agentdm

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotRepository
import io.zer0.muse.data.agentdm.AgentDmRepository
import io.zer0.muse.data.agentdm.AgentMessageDao
import io.zer0.muse.data.agentdm.AgentMessageEntity
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.schedule.ScheduledTaskExecutionDao
import io.zer0.muse.data.schedule.ScheduledTaskExecutionEntity
import io.zer0.muse.data.session.MessageDao
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.SessionDao
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w390dp-h840dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UserInboxReadFeedbackComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val message = AgentMessageEntity(
        id = "inbox", fromAgentId = "writer", toAgentId = "local", content = "The requested draft is ready.",
        senderName = "Original writer", originSessionId = "origin", sourceMessageId = "source", localUserDelivery = true,
    )
    private val origin = SessionEntity("origin", "Origin", 1, 1, assistantId = "writer", isAgentSession = true)
    private val rows = MutableStateFlow<AgentMessageEntity?>(message)
    private val inboxDao = mockk<AgentMessageDao> {
        every { observeUserInboxMessage(message.id) } returns rows
    }
    private val sessionDao = mockk<SessionDao>()
    private val messageDao = mockk<MessageDao>()
    private val tasks = mockk<AgentBotRepository>()
    private val executions = mockk<ScheduledTaskExecutionDao>()

    @Test
    fun retryMarkingReadLeavesTheConcurrentSourceFailureAndItsRetryIndependent() {
        var readAttempts = 0
        var sourceAttempts = 0
        coEvery { inboxDao.markUserInboxMessageRead(message.id) } coAnswers {
            if (++readAttempts == 1) error("Read write fixture")
            rows.value = message.copy(isRead = true)
        }
        coEvery { sessionDao.getById(origin.id) } coAnswers {
            if (++sourceAttempts == 1) error("Source resolution fixture")
            origin
        }
        coEvery { messageDao.existsInSession(origin.id, message.sourceMessageId) } returns true
        val opened = mutableListOf<Pair<String, String?>>()
        showMessage { session, source ->
            opened.add(session to source)
            false
        }
        val markFailure = node(R.string.user_inbox_mark_read_failed)
        val sourceFailure = node(R.string.common_load_failed)
        markFailure.performScrollTo().assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        sourceFailure.assertExists()
        node(R.string.user_inbox_mark_read).performScrollTo().performClick()
        markFailure.assertDoesNotExist()
        sourceFailure.assertExists()
        compose.runOnIdle {
            assertTrue(rows.value?.isRead == true)
            assertEquals(1, sourceAttempts)
            assertEquals(emptyList<Pair<String, String?>>(), opened)
        }
        node(R.string.common_retry).performScrollTo().performClick()
        node(R.string.user_inbox_open_original).performScrollTo().performClick()
        node(R.string.chat_open_session_failed).performScrollTo().assertIsDisplayed()
        node(R.string.user_inbox_mark_read).assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(origin.id to message.sourceMessageId), opened) }
        coVerify(exactly = 2) { inboxDao.markUserInboxMessageRead(message.id) }
    }

    @Test
    fun expiredOriginalRetainsTheSnapshotAndOpensOnlyTheParentConversation() {
        rows.value = message.copy(isRead = true)
        coEvery { sessionDao.getById(origin.id) } returns origin
        coEvery { messageDao.existsInSession(origin.id, message.sourceMessageId) } returns false
        val opened = mutableListOf<Pair<String, String?>>()
        showMessage { session, source ->
            opened.add(session to source)
            true
        }
        compose.onNodeWithText(message.senderName).assertIsDisplayed()
        compose.onNodeWithText(message.content).assertIsDisplayed()
        compose.onNodeWithText("Renamed writer").assertDoesNotExist()
        node(R.string.user_inbox_open_original).assertDoesNotExist()
        node(R.string.user_inbox_original_missing).assertExists()
        node(R.string.user_inbox_open_conversation).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(origin.id to null), opened) }
        coVerify(exactly = 0) { inboxDao.markUserInboxMessageRead(message.id) }
    }

    @Test
    fun restrictedOrForeignSessionsAndMismatchedReceiptsDoNotOfferTheirSources() = runBlocking {
        val sessions = sessions()
        coEvery { sessionDao.getById(origin.id) } returns origin.copy(externalA2aSession = true)
        assertEquals(UserInboxSource(false, false, false), resolveUserInboxSource(message, sessions, tasks, executions))
        coEvery { sessionDao.getById(origin.id) } returns origin.copy(assistantId = "another-assistant")
        assertEquals(UserInboxSource(false, false, false), resolveUserInboxSource(message, sessions, tasks, executions))
        coVerify(exactly = 0) { messageDao.existsInSession(any(), any()) }

        coEvery { sessionDao.getById(origin.id) } returns origin
        coEvery { messageDao.existsInSession(origin.id, message.sourceMessageId) } returns true
        val receiptSource = message.copy(taskId = "scheduled", scheduledExecutionId = "receipt")
        val receipt = ScheduledTaskExecutionEntity(
            "receipt", "scheduled", resultSessionId = origin.id, resultAssistantId = "another-assistant",
        )
        coEvery { executions.getExecution("scheduled", "receipt") } returns receipt
        assertEquals(UserInboxSource(true, true, false), resolveUserInboxSource(receiptSource, sessions, tasks, executions))
        coEvery { executions.getExecution("scheduled", "receipt") } returns receipt.copy(resultAssistantId = "writer")
        assertEquals(UserInboxSource(true, true, false, true), resolveUserInboxSource(receiptSource, sessions, tasks, executions))
    }

    @Test
    fun missingOriginalRequiresAnExplicitConversationClick() {
        rows.value = message.copy(isRead = true)
        var exists = true
        coEvery { sessionDao.getById(origin.id) } returns origin
        coEvery { messageDao.existsInSession(origin.id, message.sourceMessageId) } coAnswers { exists }
        val opened = mutableListOf<Pair<String, String?>>()
        showMessage { session, source -> opened.add(session to source) }
        node(R.string.user_inbox_open_original).assertExists()
        compose.runOnIdle { exists = false }
        node(R.string.user_inbox_open_original).performScrollTo().performClick()
        node(R.string.user_inbox_original_missing).assertExists()
        compose.runOnIdle { assertTrue(opened.isEmpty()) }
        node(R.string.user_inbox_open_conversation).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(origin.id to null), opened) }
    }

    private fun showMessage(open: suspend (String, String?) -> Boolean) {
        val sessions = sessions()
        val assistants = mockk<AssistantRepository> {
            every { observeAll } returns flowOf(listOf(AssistantEntity(id = "writer", name = "Renamed writer")))
        }
        compose.setContent {
            MaterialTheme {
                UserInboxMessageScreen(
                    id = message.id,
                    onBack = {},
                    onOpenConversation = open,
                    onOpenTask = { _, _ -> error("No task in fixture") },
                    onOpenScheduledExecution = { _, _ -> error("No execution in fixture") },
                    repository = AgentDmRepository(inboxDao),
                    assistantRepository = assistants,
                    sessions = sessions,
                    tasks = tasks,
                    scheduledExecutions = executions,
                )
            }
        }
    }

    private fun sessions() = SessionRepository(
        sessionDao = sessionDao,
        messageDao = messageDao,
        database = mockk(),
        context = compose.activity,
        messageImageStore = MessageImageStore(File(compose.activity.cacheDir, "inbox-read-fixture")),
    )

    private fun node(id: Int) = compose.onNodeWithText(compose.activity.getString(id))
}
