package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.session.FolderEntity
import io.zer0.muse.data.session.ForwardMessageResult
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.theme.MuseTheme
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class ForwardMessageDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun findsOldDestinationsConfirmsExactTextAndPreventsDuplicateWrites() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val repository = koin.get<SessionRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val previous = viewModel.snapshot.currentSessionId
        val prefix = UUID.randomUUID().toString()
        val trigger = "reject_forward_${prefix.replace('-', '_')}"
        val source = SessionEntity("$prefix-source", "Source fixture", 1, 1)
        val sales = SessionEntity("$prefix-sales", "Quarterly report", 1, 1, folderId = "sales")
        val records = SessionEntity("$prefix-records", "Quarterly report", 1, 1, folderId = "records")
        val external = SessionEntity("$prefix-external", "External session", 1, 1, externalA2aSession = true)
        val folders = listOf(FolderEntity("work", "Work"), FolderEntity("sales", "Sales"), FolderEntity("records", "Records", parentId = "work"))
        val persisted = listOf(source, sales, records, external)
        val choices = List(22) { index -> SessionEntity("$prefix-old-$index", "Recent chat $index", 1, 1) } + persisted
        val question = UIMessage(role = MessageRole.USER, content = "What is the agenda?")
        val message = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "Forwarded paragraph\n```a2ui\n{\"internal\":true}\n```",
            reasoning = "Private reasoning",
        )
        val oldTargetMessage = UIMessage(role = MessageRole.USER, content = "Already in the destination")
        fun text(id: Int) = context.getString(id)
        fun click(label: String) = compose.onNodeWithText(label).performSemanticsAction(SemanticsActions.OnClick)
        fun count(session: SessionEntity) = runBlocking { database.messageDao().countBySession(session.id) }

        runBlocking {
            persisted.forEach { database.sessionDao().insert(it) }
            repository.appendMessage(source.id, question)
            repository.appendMessage(source.id, message)
            repository.appendMessage(records.id, oldTargetMessage)
        }
        try {
            compose.runOnIdle { viewModel.switchSession(records.id) }
            compose.waitUntil(10_000) { viewModel.messages.value.singleOrNull()?.id == oldTargetMessage.id }
            compose.runOnIdle { viewModel.switchSession(source.id) }
            compose.waitUntil(10_000) { effectiveChatSessionId(viewModel.snapshot) == source.id && viewModel.messages.value.lastOrNull()?.id == message.id }
            val draft = requireNotNull(viewModel.prepareForwardMessage(message))
            assertEquals("Forwarded paragraph", draft.text)
            assertNotEquals(draft.idForTarget(sales.id), draft.idForTarget(records.id))
            var showing by mutableStateOf(true)
            compose.setContent {
                MuseTheme {
                    if (showing) ForwardMessageDialog(draft, choices, folders, { showing = false }) { target ->
                        viewModel.forwardMessageToSession(target, draft)
                    }
                }
            }
            val query = compose.onNode(hasSetTextAction())
            query.performTextReplacement("External session")
            compose.onNodeWithText(text(R.string.chat_forward_no_match)).assertIsDisplayed()
            query.performTextReplacement("Sales")
            click("Quarterly report")
            compose.onNodeWithText(text(R.string.chat_forward_text_only)).assertIsDisplayed()
            compose.onNodeWithText("Forwarded paragraph").assertIsDisplayed()
            assertEquals(0, count(sales))

            runBlocking { database.sessionDao().softDelete(sales.id, 2) }
            click(text(R.string.chat_forward_confirm))
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText(text(R.string.chat_forward_target_unavailable))).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(text(R.string.chat_forward_confirm)).assertIsNotEnabled()
            assertEquals(0, count(sales))

            click(text(R.string.action_back))
            query.performTextReplacement("Work / Records")
            click("Quarterly report")
            compose.onNodeWithText("Work / Records").assertIsDisplayed()
            val messageId = draft.idForTarget(records.id).toString()
            database.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER $trigger BEFORE INSERT ON messages " +
                    "WHEN NEW.id = '$messageId' BEGIN SELECT RAISE(ABORT, 'fixture rejected forwarded message'); END",
            )
            click(text(R.string.chat_forward_confirm))
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText(text(R.string.chat_forward_retry))).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Forwarded paragraph").assertIsDisplayed()
            assertEquals(1, count(records))
            database.openHelper.writableDatabase.execSQL("DROP TRIGGER $trigger")
            click(text(R.string.chat_forward_confirm))
            compose.waitUntil(5_000) { !showing }
            val saved = requireNotNull(runBlocking { database.messageDao().getByMessageId(messageId) })
            assertEquals(MessageRole.USER.name, saved.role)
            assertEquals("Forwarded paragraph", saved.content)
            assertEquals(ForwardMessageResult.Saved, runBlocking { viewModel.forwardMessageToSession(records.id, draft) })
            assertEquals(2, count(records))
            assertEquals(2, count(source))
            assertEquals(0, count(external))
            compose.runOnIdle { viewModel.switchSession(records.id) }
            compose.waitUntil(10_000) { viewModel.messages.value.lastOrNull()?.id?.toString() == messageId }
            assertFalse(viewModel.snapshot.memoryCacheHit)
            assertEquals(listOf("Already in the destination", "Forwarded paragraph"), viewModel.messages.value.map { it.content })
        } finally {
            database.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS $trigger")
            compose.runOnIdle {
                previous?.let(viewModel::switchSession)
                MuseToast.clear()
            }
            runBlocking { persisted.forEach { database.sessionDao().deleteById(it.id) } }
        }
    }

    @Test
    fun actualChatForwardButtonRefusesADeletedSource() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val repository = koin.get<SessionRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val previous = viewModel.snapshot.currentSessionId
        val source = SessionEntity(UUID.randomUUID().toString(), "Forward live source fixture", 1, 1)
        val destination = SessionEntity(UUID.randomUUID().toString(), "Forward live destination fixture", 1, 1)
        val message = UIMessage(role = MessageRole.USER, content = "Keep this note in the source")

        try {
            runBlocking {
                database.sessionDao().insert(source)
                database.sessionDao().insert(destination)
                repository.appendMessage(source.id, message)
            }
            compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) } }
            compose.runOnIdle { viewModel.switchSession(source.id) }
            compose.waitUntil(10_000) {
                viewModel.messages.value.singleOrNull()?.id == message.id && viewModel.snapshot.sessions.any { it.id == destination.id }
            }
            compose.onNodeWithText(message.content, useUnmergedTree = true).performTouchInput { longClick() }
            compose.onNodeWithText(context.getString(R.string.chat_forward_action)).performClick()
            compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("live destination")
            compose.onNodeWithText(destination.title).performClick()
            runBlocking { repository.deleteMessage(message.id.toString()) }
            val confirm = compose.onNodeWithText(context.getString(R.string.chat_forward_confirm))
            confirm.performClick()
            val unavailable = context.getString(R.string.chat_forward_source_unavailable)
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(unavailable)).fetchSemanticsNodes().isNotEmpty() }
            confirm.assertIsNotEnabled()
            assertEquals(0, runBlocking { database.messageDao().countBySession(destination.id) })
            compose.onNodeWithText(context.getString(R.string.common_close)).performClick()
            compose.onNodeWithText(unavailable).assertDoesNotExist()
        } finally {
            compose.runOnIdle { previous?.let(viewModel::switchSession) }
            runBlocking {
                database.sessionDao().deleteById(source.id)
                database.sessionDao().deleteById(destination.id)
            }
        }
    }
}
