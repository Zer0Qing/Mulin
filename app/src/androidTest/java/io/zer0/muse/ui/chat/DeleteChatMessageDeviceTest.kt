package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.session.GenerationCheckpointEntity
import io.zer0.muse.data.session.MessageOutboxEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DeleteChatMessageDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun resetRequiresConfirmationAndFollowsTheConversationThatOpenedIt() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val repository = koin.get<SessionRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val precedingSession = viewModel.snapshot.currentSessionId
        val original = UUID.randomUUID().toString()
        val other = UUID.randomUUID().toString()
        val originalMessage = UIMessage(role = MessageRole.USER, content = "Message awaiting confirmation")
        val otherMessage = UIMessage(role = MessageRole.USER, content = "Keep this other conversation")

        fun switchTo(id: String) {
            compose.runOnIdle { viewModel.switchSession(id) }
            compose.waitUntil(15_000) {
                effectiveChatSessionId(viewModel.snapshot) == id && !viewModel.snapshot.isSwitchingSession
            }
        }

        val title = compose.onNodeWithText(context.getString(R.string.slash_command_reset_confirm_title))
        val resetBody = compose.onNodeWithText(context.getString(R.string.slash_command_reset_confirm_body))
        fun requestReset() {
            compose.onNodeWithContentDescription(context.getString(R.string.action_send)).assertIsDisplayed().performClick()
            compose.waitUntil(10_000) { title.isDisplayed() }
            resetBody.assertIsDisplayed()
        }

        try {
            runBlocking {
                database.sessionDao().insert(SessionEntity(original, "Reset fixture", 1, 1))
                database.sessionDao().insert(SessionEntity(other, "Other reset fixture", 1, 1))
                repository.appendMessage(original, originalMessage)
                repository.appendMessage(other, otherMessage)
                database.messageDao().setFavorite(originalMessage.id.toString(), true)
                database.messageDao().setFavorite(otherMessage.id.toString(), true)
            }
            compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) } }
            switchTo(original)
            compose.onNodeWithContentDescription(context.getString(R.string.chat_top_menu_cd)).performClick()
            compose.onNodeWithText(context.getString(R.string.chat_more_clear_history)).performScrollTo().performClick()
            resetBody.assertIsDisplayed()
            compose.onNode(hasText(context.getString(R.string.common_cancel)) and hasAnyAncestor(isDialog())).performClick()
            assertEquals(true, runBlocking { database.messageDao().getByMessageId(originalMessage.id.toString())?.favorite })

            compose.runOnIdle { viewModel.updateInput("/reset") }
            requestReset()
            compose.onNode(hasText(context.getString(R.string.common_cancel)) and hasAnyAncestor(isDialog())).performClick()
            assertEquals(listOf(originalMessage.id), viewModel.messages.value.map { it.id })
            assertEquals("/reset", viewModel.snapshot.input)

            requestReset()
            switchTo(other)
            title.assertDoesNotExist()
            assertEquals(listOf(otherMessage.id), viewModel.messages.value.map { it.id })

            switchTo(original)
            assertEquals("/reset", viewModel.snapshot.input)
            requestReset()
            compose.onNode(hasText(context.getString(R.string.common_clear)) and hasAnyAncestor(isDialog())).performClick()
            compose.waitUntil(15_000) { viewModel.messages.value.isEmpty() && viewModel.snapshot.input.isEmpty() }
            runBlocking {
                assertEquals(0, database.messageDao().countBySession(original))
                assertEquals(1, database.messageDao().countBySession(other))
                assertEquals(true, database.messageDao().getByMessageId(otherMessage.id.toString())?.favorite)
            }
        } finally {
            val prior = runBlocking { precedingSession?.let { database.sessionDao().getById(it) } }
            if (prior != null && prior.deletedAt == null) {
                switchTo(prior.id)
            } else {
                val active = effectiveChatSessionId(viewModel.snapshot)?.takeIf { it == original || it == other }
                if (active != null) {
                    runBlocking { database.sessionDao().deleteById(if (active == original) other else original) }
                    compose.runOnIdle { viewModel.deleteSession(active) }
                    compose.waitUntil(
                        15_000,
                    ) { effectiveChatSessionId(viewModel.snapshot) != active && !viewModel.snapshot.isSwitchingSession }
                }
            }
            runBlocking {
                listOf(original, other).forEach { id -> database.sessionDao().deleteById(id) }
            }
        }
    }

    @Test
    fun failedDeletionDoesNotOfferToRegenerateTheLastReply() = withQuotedThread { viewModel, database, sessionId, question, reply ->
        val context = ApplicationProvider.getApplicationContext<Context>()
        val trigger = "reject_single_delete_${sessionId.replace('-', '_')}"
        val db = database.openHelper.writableDatabase
        val messages = database.messageDao()
        runBlocking {
            messages.setFavorite(reply.id.toString(), true)
            assertTrue(requireNotNull(messages.getByMessageId(reply.id.toString())).favorite)
        }
        db.execSQL(
            "CREATE TRIGGER $trigger BEFORE DELETE ON messages " +
                "WHEN OLD.id = '${reply.id}' BEGIN SELECT RAISE(ABORT, 'fixture rejected the deletion'); END",
        )
        try {
            compose.doubleTapMessageBody(reply.content)
            compose.tapChatSheetAction(context.getString(R.string.chat_delete_message))
            compose.onNode(hasText(context.getString(R.string.common_delete)) and hasAnyAncestor(isDialog())).performClick()
            val failure = context.getString(R.string.chat_message_delete_failed)
            val failureText = compose.onNodeWithText(failure)
            compose.waitUntil(8_000) {
                viewModel.snapshot.errors.any { it.message == failure } && failureText.isDisplayed()
            }
            failureText.assertIsDisplayed()
            val banner = hasTestTag("chatFailureBanner") and hasAnyDescendant(hasText(failure))
            compose.onNode(banner).assertIsDisplayed()
            compose.onNode(hasAnyAncestor(banner) and hasText(context.getString(R.string.common_retry))).assertDoesNotExist()
            val error = viewModel.snapshot.errors.single { it.message == failure }
            assertFalse(error.isRecoverable)
            assertNull(error.retryTarget)
            assertEquals(listOf(question.id, reply.id), viewModel.messages.value.map { it.id })
            runBlocking {
                assertEquals(2, messages.countBySession(sessionId))
                val retained = requireNotNull(messages.getByMessageId(reply.id.toString()))
                assertEquals(reply.content, retained.content)
                assertTrue(retained.favorite)
            }
            compose.onNode(hasAnyAncestor(banner) and hasText(context.getString(R.string.common_close)))
                .assertIsDisplayed().performClick()
            compose.onNodeWithText(reply.content).assertIsDisplayed()
        } finally {
            db.execSQL("DROP TRIGGER IF EXISTS $trigger")
            compose.runOnIdle { viewModel.clearErrors() }
        }
    }

    @Test
    fun deletingAQuotedReplyClearsTheQuoteButPreservesTheDraft() = withQuotedThread { viewModel, database, sessionId, question, reply ->
        val context = ApplicationProvider.getApplicationContext<Context>()
        val draft = "Leave this sentence in the composer"
        compose.doubleTapMessageBody(reply.content)
        compose.tapChatSheetAction(context.getString(R.string.message_action_quote))
        compose.runOnIdle {
            assertEquals(reply.id, viewModel.snapshot.replyingTo?.id)
            viewModel.updateInput(draft)
            viewModel.setReplyQuoteOverride("gate three")
        }
        fun savedDraft(): ChatInputDraft {
            val saved = runBlocking { database.sessionDao().getById(sessionId) }
            return ChatInputDraft.decode(saved?.inputDraft.orEmpty())
        }
        compose.waitUntil(8_000) {
            val saved = savedDraft()
            saved.text == draft && saved.reply?.let { it.sourceId == reply.id && it.customText == "gate three" } == true
        }
        compose.doubleTapMessageBody(reply.content)
        compose.tapChatSheetAction(context.getString(R.string.chat_delete_message))
        compose.onNodeWithText(context.getString(R.string.chat_delete_scope_only_reply)).assertIsSelected()
        compose.onNode(hasText(context.getString(R.string.common_delete)) and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(8_000) { viewModel.messages.value.singleOrNull()?.id == question.id }
        assertNull(viewModel.snapshot.replyingTo)
        assertNull(viewModel.snapshot.replyQuoteOverride)
        assertEquals(draft, viewModel.snapshot.input)
        compose.waitUntil(8_000) {
            val restored = savedDraft()
            restored.text == draft && restored.reply == null
        }
    }

    @Test
    fun deletingTheSelectedThreadRemovesItsPinnedQuestion() = withQuotedThread { viewModel, database, sessionId, question, reply ->
        val context = ApplicationProvider.getApplicationContext<Context>()
        compose.runOnIdle { viewModel.updateInput("/pin") }
        compose.onNodeWithContentDescription(context.getString(R.string.action_send)).assertIsDisplayed().performClick()
        compose.waitUntil(8_000) { viewModel.snapshot.pinnedMessageContent == question.content }
        compose.doubleTapMessageBody(reply.content)
        compose.tapChatSheetAction(context.getString(R.string.chat_select_messages))
        val more = compose.onNodeWithText(context.getString(R.string.settings_mcp_more))
        more.performClick()
        compose.onNodeWithText(context.getString(R.string.groupchat_select_all)).performClick()
        assertEquals(setOf(question.id.toString(), reply.id.toString()), viewModel.snapshot.selectedMessageIds)
        more.performClick()
        val delete = hasText(context.getString(R.string.common_delete)) and hasAnyAncestor(isDialog())
        compose.onNode(delete).assertIsDisplayed().performClick()
        compose.onNodeWithText(context.getString(R.string.chat_delete_selected_title)).assertIsDisplayed()
        compose.onNode(delete).assertIsDisplayed().performClick()
        compose.waitUntil(8_000) { viewModel.messages.value.isEmpty() && !viewModel.snapshot.selectionMode }
        assertEquals(0, runBlocking { database.messageDao().countBySession(sessionId) })
        assertNull(viewModel.snapshot.pinnedMessageContent)
    }

    private fun withQuotedThread(checkThread: (ChatViewModel, MuseDb, String, UIMessage, UIMessage) -> Unit) {
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val repository = koin.get<SessionRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val previous = viewModel.snapshot.currentSessionId
        val sessionId = UUID.randomUUID().toString()
        val question = UIMessage(role = MessageRole.USER, content = "Which gate?")
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = "Meet at gate three.", parentGroupId = question.id.toString())
        try {
            runBlocking {
                database.sessionDao().insert(SessionEntity(sessionId, "Quoted reply fixture", 1, 1))
                repository.appendMessage(sessionId, question)
                repository.appendMessage(sessionId, reply)
            }
            compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) } }
            compose.runOnIdle { viewModel.switchSession(sessionId) }
            compose.waitUntil(15_000) {
                !viewModel.snapshot.isSwitchingSession && viewModel.messages.value.lastOrNull()?.id == reply.id
            }
            checkThread(viewModel, database, sessionId, question, reply)
        } finally {
            compose.runOnIdle {
                if (effectiveChatSessionId(viewModel.snapshot) == sessionId) {
                    viewModel.setSelectionMode(false)
                    viewModel.setReplyingTo(null)
                    viewModel.clearPinnedMessage()
                }
                previous?.let(viewModel::switchSession)
            }
            runBlocking {
                database.messageDao().deleteBySession(sessionId)
                database.sessionDao().deleteById(sessionId)
            }
        }
    }

    @Test
    fun deletionKeepsTheThreadOnFailureThenUsesConversationOrderForBothScopes() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val repository = koin.get<SessionRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val previous = viewModel.snapshot.currentSessionId
        val sessionId = UUID.randomUUID().toString()
        val trigger = "reject_reply_delete_${sessionId.replace('-', '_')}"
        val group = "$sessionId-replies"
        val question = UIMessage(role = MessageRole.USER, content = "What should I take?", createdAt = 100)
        val original = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "Bring an umbrella.",
            createdAt = 101,
            variantGroupId = group,
            variantCount = 3,
            parentGroupId = question.id.toString(),
        )
        val firstEdit = original.copy(id = kotlin.uuid.Uuid.random(), content = "Bring a raincoat.", createdAt = 500, variantIndex = 1)
        val secondEdit = original.copy(id = kotlin.uuid.Uuid.random(), content = "Pack hiking boots.", createdAt = 501, variantIndex = 2)
        // This follow-up belongs to the question, so neither reply version owns its lifetime.
        val nextQuestion = UIMessage(
            role = MessageRole.USER,
            content = "Where are we meeting?",
            createdAt = 10,
            parentMessageId = question.id.toString(),
        )
        val nextReply =
            UIMessage(
                role = MessageRole.ASSISTANT,
                content = "Meet at the gate.",
                createdAt = 11,
                parentGroupId = nextQuestion.id.toString(),
            )
        fun openDelete(reply: UIMessage) {
            compose.runOnIdle { viewModel.setTargetMessage(reply.id.toString(), query = null) }
            compose.doubleTapMessageBody(reply.content)
            compose.tapChatSheetAction(context.getString(R.string.chat_delete_message))
        }

        try {
            runBlocking {
                database.sessionDao().insert(SessionEntity(sessionId, "Delete message fixture", 1, 1))
                listOf(question, original, nextQuestion, nextReply, firstEdit, secondEdit).forEach {
                    repository.appendMessage(sessionId, it)
                }
            }
            database.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER $trigger BEFORE DELETE ON messages " +
                    "WHEN OLD.id = '${secondEdit.id}' BEGIN SELECT RAISE(ABORT, 'fixture rejected the deletion'); END",
            )
            compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) } }
            compose.runOnIdle { viewModel.switchSession(sessionId) }
            val expected = listOf(question.id, secondEdit.id, nextQuestion.id, nextReply.id)
            compose.waitUntil(15_000) {
                !viewModel.snapshot.isSwitchingSession && viewModel.messages.value.map { it.id } == expected
            }
            val failure = context.getString(R.string.chat_message_delete_failed)
            val selected = setOf(nextReply.id.toString(), secondEdit.id.toString())
            compose.runOnIdle {
                viewModel.setSelectionMode(true)
                viewModel.selectAllMessages(selected)
                viewModel.deleteSelectedMessages()
            }
            compose.waitUntil(8_000) { viewModel.snapshot.errors.any { it.message == failure } }
            assertFalse(viewModel.snapshot.errors.single { it.message == failure }.isRecoverable)
            assertEquals(selected, viewModel.snapshot.selectedMessageIds)
            assertEquals(expected, viewModel.messages.value.map { it.id })
            assertEquals(6, runBlocking { database.messageDao().countBySession(sessionId) })
            compose.runOnIdle {
                viewModel.setSelectionMode(false)
                viewModel.clearErrors()
            }

            openDelete(secondEdit)
            val onlyReply = context.getString(R.string.chat_delete_scope_only_reply)
            compose.onNodeWithText(onlyReply).assertIsSelected()
            val confirm = compose.onNode(hasText(context.getString(R.string.common_delete)) and hasAnyAncestor(isDialog()))
            confirm.performClick()
            compose.waitUntil(8_000) { viewModel.snapshot.errors.any { it.message == failure } }
            assertFalse(viewModel.snapshot.errors.single { it.message == failure }.isRecoverable)
            assertEquals(expected, viewModel.messages.value.map { it.id })
            assertEquals(6, runBlocking { database.messageDao().countBySession(sessionId) })

            database.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS $trigger")
            openDelete(secondEdit)
            confirm.performClick()
            compose.waitUntil(
                8_000,
            ) { viewModel.messages.value.map { it.id } == listOf(question.id, firstEdit.id, nextQuestion.id, nextReply.id) }
            runBlocking {
                assertNull(repository.getMessageById(secondEdit.id.toString()))
                assertEquals(nextReply.content, database.sessionDao().getById(sessionId)?.lastMessagePreview)
                assertEquals(5, database.messageDao().countBySession(sessionId))
            }

            val queued = MessageOutboxEntity(
                id = UUID.randomUUID().toString(),
                sessionId = sessionId,
                text = "Queued after these replies",
                userMessageId = UUID.randomUUID().toString(),
                assistantMessageId = UUID.randomUUID().toString(),
                createdAt = 600,
            )
            val checkpoint = GenerationCheckpointEntity(
                UUID.randomUUID().toString(),
                sessionId,
                queued.userMessageId,
                "Interrupted queued reply",
                601,
                602,
            )
            runBlocking {
                database.messageOutboxDao().upsert(queued)
                database.generationCheckpointDao().upsert(checkpoint)
            }

            openDelete(firstEdit)
            compose.onNodeWithText(context.getString(R.string.chat_delete_scope_with_following)).performClick()
            confirm.performClick()
            compose.waitUntil(8_000) { viewModel.messages.value.singleOrNull()?.id == question.id }
            compose.onNodeWithText(question.content).assertIsDisplayed()
            runBlocking {
                assertEquals(emptyList<MessageOutboxEntity>(), database.messageOutboxDao().getBySessionId(sessionId))
                assertEquals(emptyList<GenerationCheckpointEntity>(), database.generationCheckpointDao().getBySession(sessionId))
                repository.recoverInterruptedGenerations()
                assertEquals(1, database.messageDao().countBySession(sessionId))
                assertEquals(1, database.sessionDao().getById(sessionId)?.messageCount)
                assertEquals(question.content, database.sessionDao().getById(sessionId)?.lastMessagePreview)
                assertEquals(emptyList<String>(), repository.searchMessagesInSession(sessionId, "raincoat").map { it.messageId })
            }
            compose.runOnIdle { viewModel.onAppForeground() }
            compose.waitForIdle()
            assertEquals(listOf(question.id), viewModel.messages.value.map { it.id })
        } finally {
            database.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS $trigger")
            compose.runOnIdle { previous?.let(viewModel::switchSession) }
            runBlocking {
                database.messageDao().deleteBySession(sessionId)
                database.sessionDao().deleteById(sessionId)
            }
        }
    }
}
