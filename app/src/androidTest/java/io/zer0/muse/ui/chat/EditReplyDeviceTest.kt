package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.schedule.ChatGenerationManager
import io.zer0.muse.ui.theme.MuseTheme
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class EditReplyDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun editAnEarlierReplyKeepsTheDraftOnFailureAndSavesAnIndependentVersion() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val repository = koin.get<SessionRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val manager = koin.get<ChatGenerationManager>()
        val previous = viewModel.snapshot.currentSessionId
        val sessionId = UUID.randomUUID().toString()
        val otherId = UUID.randomUUID().toString()
        val trigger = "reject_edited_reply_${sessionId.replace('-', '_')}"
        val oldQuestion = UIMessage(role = MessageRole.USER, content = "What should I bring?", createdAt = 1)
        val oldReply = UIMessage(role = MessageRole.ASSISTANT, content = "Pack a water bottle.", reasoning = "Original reasoning", createdAt = 2)
        val laterQuestion = UIMessage(role = MessageRole.USER, content = "Where are we meeting?", createdAt = 3)
        val laterReply = UIMessage(role = MessageRole.ASSISTANT, content = "Meet at the main gate.", createdAt = 4)
        val otherQuestion = UIMessage(role = MessageRole.USER, content = "Another conversation")
        val edited = "Pack a waterproof jacket."
        val contents = listOf(oldQuestion.content, edited, laterQuestion.content, laterReply.content)

        try {
            runBlocking {
                database.sessionDao().insert(SessionEntity(sessionId, "Edit reply fixture", 1, 1))
                database.sessionDao().insert(SessionEntity(otherId, "Different fixture", 1, 1))
                listOf(oldQuestion, oldReply, laterQuestion, laterReply).forEach { repository.appendMessage(sessionId, it) }
                repository.appendMessage(otherId, otherQuestion)
            }
            database.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER $trigger BEFORE INSERT ON messages " +
                    "WHEN NEW.sessionId = '$sessionId' AND NEW.content = '$edited' " +
                    "BEGIN SELECT RAISE(ABORT, 'fixture rejected the edited reply'); END",
            )
            compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) } }
            compose.runOnIdle { viewModel.switchSession(sessionId) }
            compose.waitUntil(15_000) { viewModel.messages.value.lastOrNull()?.id == laterReply.id }
            val previewBefore = runBlocking { database.sessionDao().getById(sessionId)?.lastMessagePreview }
            compose.runOnIdle { viewModel.setTargetMessage(oldReply.id.toString(), query = null) }
            compose.onNodeWithText(oldReply.content, useUnmergedTree = true).performTouchInput { longClick() }
            val editLabel = context.getString(R.string.common_edit)
            compose.onNodeWithText(editLabel).assertIsDisplayed().performClick()
            val editor = hasSetTextAction() and hasAnyAncestor(isDialog())
            val save = compose.onNode(hasText(context.getString(R.string.common_save)) and hasAnyAncestor(isDialog()))
            save.assertIsNotEnabled()
            compose.onNode(editor).performTextReplacement("  ")
            save.assertIsNotEnabled()
            compose.onNode(editor).performTextReplacement(edited)
            save.performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText(context.getString(R.string.common_save_failed))).fetchSemanticsNodes().size == 1
            }
            compose.onNode(editor and hasText(edited)).assertIsDisplayed()
            assertEquals(4, runBlocking { database.messageDao().countBySession(sessionId) })
            assertEquals(oldReply.content, viewModel.messages.value[1].content)

            database.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS $trigger")
            save.performClick()
            compose.waitUntil(8_000) { viewModel.messages.value.map { it.content } == contents }
            compose.onNode(editor).assertDoesNotExist()
            assertFalse(sessionId in manager.activeGenerations.value)
            runBlocking {
                assertEquals(5, database.messageDao().countBySession(sessionId))
                assertEquals(previewBefore, database.sessionDao().getById(sessionId)?.lastMessagePreview)
                val variants = repository.getVariants(oldReply.id.toString())
                assertEquals(listOf(oldReply.content, edited), variants.map { it.content })
                assertEquals(listOf(2, 2), variants.map { it.variantCount })
                assertEquals(listOf(oldQuestion.id.toString(), oldQuestion.id.toString()), variants.map { it.parentGroupId })
                assertEquals(oldReply.reasoning, variants.first().reasoning)
                assertNull(variants.last().reasoning)
                assertTrue(repository.searchMessagesInSession(sessionId, "waterproof").any { it.messageId == variants.last().id })
            }

            compose.onNodeWithContentDescription(context.getString(R.string.branch_previous)).performClick()
            assertEquals(listOf(oldQuestion.content, oldReply.content, laterQuestion.content, laterReply.content), viewModel.messages.value.map { it.content })
            compose.onNodeWithContentDescription(context.getString(R.string.branch_next)).performClick()
            assertEquals(contents, viewModel.messages.value.map { it.content })

            compose.onNodeWithText(edited, useUnmergedTree = true).performTouchInput { longClick() }
            compose.onNodeWithText(editLabel).performClick()
            compose.onNode(editor).performTextReplacement("This must remain unsaved")
            compose.runOnIdle { viewModel.switchSession(otherId) }
            compose.waitUntil(8_000) { viewModel.messages.value.singleOrNull()?.id == otherQuestion.id }
            compose.onNode(editor).assertDoesNotExist()
            assertEquals(1, runBlocking { database.messageDao().countBySession(otherId) })
            assertEquals(5, runBlocking { database.messageDao().countBySession(sessionId) })
        } finally {
            database.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS $trigger")
            compose.runOnIdle { previous?.let(viewModel::switchSession) }
            runBlocking {
                database.messageDao().deleteBySession(sessionId)
                database.messageDao().deleteBySession(otherId)
                database.sessionDao().deleteById(sessionId)
                database.sessionDao().deleteById(otherId)
            }
        }
    }
}
