package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.schedule.PendingMessageManager
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.schedule.ScheduledTaskRunner
import io.zer0.muse.ui.common.feedback.MUSE_DIALOG_CARD_TAG
import io.zer0.muse.ui.theme.MuseTheme
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class ScheduledMessageDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun composeScheduleCancelsInItsChatAndDeliveryRespectsTheBackgroundSwitch() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val sessions = koin.get<SessionRepository>()
        val manager = koin.get<PendingMessageManager>()
        val runner = koin.get<ScheduledTaskRunner>()
        val settings = koin.get<SettingsRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val previous = viewModel.snapshot.currentSessionId
        val wasEnabled = runBlocking { settings.scheduleWorkEnabledFlow.first() }
        val session = UUID.randomUUID().toString()
        val other = UUID.randomUUID().toString()
        val draft = "Remember to double-check the notes."
        val title = context.getString(R.string.chat_scheduled_message_title)

        fun switchTo(id: String) {
            compose.runOnIdle { viewModel.switchSession(id) }
            compose.waitUntil(15_000) {
                effectiveChatSessionId(viewModel.snapshot) == id && !viewModel.snapshot.isSwitchingSession
            }
        }

        try {
            runBlocking {
                settings.saveScheduleWorkEnabled(false)
                database.sessionDao().insert(SessionEntity(session, "Scheduled fixture", 1, 1))
                database.sessionDao().insert(SessionEntity(other, "Other fixture", 1, 1))
            }
            compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) } }
            switchTo(session)
            compose.runOnIdle { viewModel.updateInput(draft) }
            compose.onNodeWithContentDescription(context.getString(R.string.chat_tools_cd)).assertIsDisplayed().performClick()
            val scheduleAction = compose.onNodeWithText(context.getString(R.string.chat_schedule_message_action))
            compose.waitUntil(10_000) { scheduleAction.isDisplayed() }
            scheduleAction.performClick()
            compose.onNodeWithText(context.getString(R.string.chat_schedule_message_confirm)).performClick()
            compose.waitUntil(15_000) {
                viewModel.snapshot.input.isEmpty() && compose.onNodeWithText(title, substring = true).isDisplayed()
            }
            val saved = runBlocking { manager.pendingMessagesFlow.first().single { it.sessionId == session } }
            assertEquals(draft, saved.content)

            switchTo(other)
            compose.onNodeWithText(title, substring = true).assertDoesNotExist()
            switchTo(session)
            compose.onNodeWithText(title, substring = true).performClick()
            compose.onNodeWithText(draft).assertIsDisplayed()
            val changeTime = context.getString(R.string.chat_schedule_message_reschedule)
            compose.onNodeWithText(changeTime).performClick()
            val saveTime = compose.onNodeWithText(context.getString(R.string.chat_schedule_message_confirm))
            compose.waitUntil(10_000) { saveTime.isDisplayed() }
            saveTime.performClick()
            compose.waitUntil(10_000) { !saveTime.isDisplayed() }
            assertEquals(saved, runBlocking { manager.pendingMessagesFlow.first().single { it.sessionId == session } })

            val cancel = context.getString(R.string.schedule_msg_cancel)
            compose.onNodeWithText(cancel).performClick()
            val confirmCancel = context.getString(R.string.chat_schedule_message_cancel_title)
            compose.onNodeWithText(confirmCancel).assertIsDisplayed()
            compose.onNode(hasText(cancel) and hasAnyAncestor(hasTestTag(MUSE_DIALOG_CARD_TAG))).performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithText(title, substring = true).fetchSemanticsNodes().isEmpty() }
            assertTrue(runBlocking { manager.pendingMessagesFlow.first().none { it.sessionId == session } })

            val dueAt = System.currentTimeMillis() + 120_000
            val delivered = runBlocking {
                val waiting = manager.scheduleMessage("Write this only once.", session, "default", dueAt)
                runner.deliverPendingMessages(dueAt)
                assertTrue(manager.pendingMessagesFlow.first().any { it.id == waiting.id })
                assertTrue(sessions.getRecentMessages(session, 10).isEmpty())
                settings.saveScheduleWorkEnabled(true)
                runner.deliverPendingMessages(dueAt)
                runner.deliverPendingMessages(dueAt)
                waiting
            }
            compose.waitUntil(15_000) { viewModel.messages.value.any { it.id == delivered.deliveredMessageId } }
            assertEquals(listOf(delivered.deliveredMessageId), runBlocking {
                sessions.getRecentMessages(session, 10).map { it.id }
            })
            assertTrue(runBlocking { sessions.getRecentMessages(other, 10).isEmpty() })
        } finally {
            compose.runOnIdle { previous?.let(viewModel::switchSession) }
            runBlocking {
                settings.saveScheduleWorkEnabled(wasEnabled)
                manager.pendingMessagesFlow.first().filter { it.sessionId == session }.forEach {
                    manager.cancelMessage(session, it.id) { false }
                }
                listOf(session, other).forEach { id ->
                    database.messageDao().deleteBySession(id)
                    database.sessionDao().deleteById(id)
                }
            }
        }
    }
}
