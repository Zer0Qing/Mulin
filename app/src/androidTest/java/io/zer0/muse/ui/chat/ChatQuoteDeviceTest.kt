package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID
import kotlin.math.abs
import kotlin.uuid.Uuid

@RunWith(AndroidJUnit4::class)
class ChatQuoteDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun replyPreviewUsesCurrentBodyAndReturnsOnlyWithItsOwnDraft() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val repository = koin.get<SessionRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val settings = koin.get<SettingsRepository>()
        val preferences = runBlocking { settings.getChatPreferences() }
        val previous = viewModel.snapshot.currentSessionId
        val original = SessionEntity(UUID.randomUUID().toString(), "Quote fixture", 1, 1)
        val other = SessionEntity(UUID.randomUUID().toString(), "Other chat fixture", 1, 1)
        val sourceId = Uuid.random()
        val initial = "First quote fixture"
        val revised = "Revised quote fixture"
        val rawRevised = "$revised\n\n<think>Internal fixture</think>"
        val source = MessageEntity(sourceId.toString(), original.id, MessageRole.ASSISTANT.name, initial, createdAt = 2, seq = 2)
        val user = MessageEntity(UUID.randomUUID().toString(), original.id, MessageRole.USER.name, "Quote setup", createdAt = 1, seq = 1)
        fun readDraft() = runBlocking { ChatInputDraft.decode(repository.loadInputDraft(original.id)) }
        fun switchTo(session: SessionEntity) {
            compose.runOnIdle { viewModel.switchSession(session.id) }
            compose.waitUntil(10_000) { effectiveChatSessionId(viewModel.snapshot) == session.id }
        }
        fun selectQuote(body: String) {
            val label = context.getString(R.string.message_action_quote)
            val buttons = compose.onAllNodes(hasContentDescription(label))
            compose.waitUntil(10_000) { buttons.fetchSemanticsNodes().size == 2 }
            val bodyBottom = compose.onNodeWithText(body, substring = true, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.bottom
            val buttonIndex = buttons.fetchSemanticsNodes().withIndex().minBy { abs(it.value.boundsInRoot.center.y - bodyBottom) }.index
            buttons[buttonIndex].performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText(context.getString(R.string.quote_label_assistant)).assertIsDisplayed()
        }
        val clearQuote = compose.onNodeWithContentDescription(context.getString(R.string.quote_clear))

        runBlocking {
            database.sessionDao().insert(original)
            database.sessionDao().insert(other)
            database.messageDao().upsert(user)
            database.messageDao().upsert(source)
            settings.updateChatPreferences {
                it.copy(quickActionOrderCustomized = true, quickActionOrder = listOf(QuickAction.QUOTE.id))
            }
        }
        try {
            compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) } }
            switchTo(original)
            selectQuote(initial)
            assertEquals(initial, viewModel.snapshot.replyingTo?.content)
            runBlocking { database.messageDao().upsert(source.copy(content = rawRevised)) }
            compose.runOnIdle { viewModel.onAppForeground() }
            compose.waitUntil(10_000) { viewModel.messages.value.any { it.id == sourceId && it.content.contains(revised) } }
            assertEquals(initial, viewModel.snapshot.replyingTo?.content)
            clearQuote.performClick()

            selectQuote(revised)
            assertEquals(revised, viewModel.snapshot.replyingTo?.content)
            compose.waitUntil(10_000) { readDraft().reply?.excerpt == revised }
            switchTo(other)
            assertNull(viewModel.snapshot.replyingTo)
            switchTo(original)
            assertEquals(sourceId, viewModel.snapshot.replyingTo?.id)
            assertEquals(revised, viewModel.snapshot.replyingTo?.content)

            compose.runOnIdle { viewModel.updateInput("Follow up in this chat") }
            clearQuote.performClick()
            compose.waitUntil(10_000) { readDraft().let { it.reply == null && it.text == "Follow up in this chat" } }
            assertEquals("Follow up in this chat", viewModel.snapshot.input)
            switchTo(other)
            switchTo(original)
            assertNull(viewModel.snapshot.replyingTo)
            assertEquals("Follow up in this chat", viewModel.snapshot.input)
        } finally {
            compose.runOnIdle {
                viewModel.setReplyingTo(null)
                previous?.let(viewModel::switchSession)
            }
            runBlocking {
                database.messageDao().deleteBySession(original.id)
                database.sessionDao().deleteById(original.id)
                database.sessionDao().deleteById(other.id)
                settings.updateChatPreferences {
                    it.copy(
                        quickActionOrderCustomized = preferences.quickActionOrderCustomized,
                        quickActionOrder = preferences.quickActionOrder,
                    )
                }
            }
        }
    }
}
