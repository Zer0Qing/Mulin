package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.quickmsg.QuickMessageEntity
import io.zer0.muse.data.quickmsg.QuickMessageRepository
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.Dispatchers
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
class ReplySourceDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun openingMessagesSurviveSwitchingBetweenTaskAndAgentAndLocateTheirExactVersion() {
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val repository = koin.get<SessionRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val before = viewModel.snapshot
        val taskId = UUID.randomUUID().toString()
        val agentId = UUID.randomUUID().toString()
        val first = UIMessage(role = MessageRole.ASSISTANT, content = "Opening reminder, original wording", variantGroupId = taskId)
        val newer = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "Opening reminder, revised wording",
            variantGroupId = taskId,
            variantIndex = 1,
        )
        val agentOpening = UIMessage(role = MessageRole.ASSISTANT, content = "Agent opened with a reminder")
        try {
            runBlocking {
                database.sessionDao().insert(SessionEntity(taskId, "Opening task fixture", 1, 1))
                database.sessionDao().insert(SessionEntity(agentId, "Opening Agent fixture", 1, 1, isAgentSession = true))
                repository.appendMessage(taskId, first)
                repository.appendMessage(taskId, newer)
                repository.appendMessage(agentId, agentOpening)
            }
            compose.setContent {
                val state by viewModel.state.collectAsStateWithLifecycle()
                MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel, isAgentMode = state.isAgentMode) }
            }

            fun awaitMessage(sessionId: String, message: UIMessage) {
                compose.waitUntil(15_000) {
                    effectiveChatSessionId(viewModel.snapshot) == sessionId && !viewModel.snapshot.isSwitchingSession &&
                        viewModel.messages.value.singleOrNull()?.id == message.id
                }
                compose.onNodeWithText(message.content, substring = true).assertIsDisplayed()
            }

            compose.runOnIdle { viewModel.switchSession(taskId) }
            awaitMessage(taskId, newer)
            compose.onNodeWithContentDescription(context.getString(R.string.chat_regenerate_cd)).assertDoesNotExist()
            val versionPosition = context.getString(R.string.ux89_wall_version_position, 2, 2)
            compose.onNodeWithContentDescription(versionPosition).performClick()
            val versionSheet = hasAnyAncestor(isDialog())
            compose.onNode(hasText(first.content) and versionSheet).assertIsDisplayed()
            compose.onNode(hasText(context.getString(R.string.ui107_chat_current_version)) and versionSheet).assertIsDisplayed()
            compose.onNode(
                hasText(context.getString(R.string.ui107_chat_version_number, 1)) and hasClickAction() and versionSheet,
            ).performClick()
            awaitMessage(taskId, first)
            compose.onNodeWithContentDescription(context.getString(R.string.branch_next)).assertIsDisplayed()

            compose.runOnIdle { viewModel.setAgentMode(true, agentId) }
            awaitMessage(agentId, agentOpening)
            compose.runOnIdle { viewModel.setAgentMode(false) }
            awaitMessage(taskId, first)

            compose.runOnIdle { viewModel.openMessageFromSearch(taskId, newer.id.toString(), query = "") }
            awaitMessage(taskId, newer)
            assertEquals(newer.id.toString(), viewModel.snapshot.highlightedMessageId)
            assertNull(viewModel.snapshot.searchHighlightQuery)

            compose.runOnIdle { viewModel.deleteMessage(newer.id, taskId) }
            awaitMessage(taskId, first)
            compose.runOnIdle { viewModel.setAgentMode(true, agentId) }
            awaitMessage(agentId, agentOpening)
            compose.runOnIdle { viewModel.setAgentMode(false) }
            awaitMessage(taskId, first)
            assertNull(runBlocking { repository.getMessageById(newer.id.toString()) })
        } finally {
            compose.runOnIdle {
                viewModel.cancelMessageLocation()
                if (before.isAgentMode) {
                    viewModel.setAgentMode(true, before.agentSessionId)
                } else {
                    before.currentSessionId?.let(viewModel::switchSession)
                }
            }
            runBlocking {
                database.sessionDao().deleteById(taskId)
                database.sessionDao().deleteById(agentId)
            }
        }
    }

    @Test
    fun quickMessageFromTheConversationMenuFillsOnlyItsDraftAndRemovalRevokesSelection() {
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val shortcuts = koin.get<QuickMessageRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val previous = viewModel.snapshot
        val session = SessionEntity(UUID.randomUUID().toString(), "Quick message draft fixture", 1, 1)
        val shortcut = QuickMessageEntity(
            id = UUID.randomUUID().toString(),
            name = "Quick message draft fixture",
            content = "Revise: {{input}}",
        )
        try {
            runBlocking {
                database.sessionDao().insert(session)
                shortcuts.upsert(shortcut)
            }
            compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) } }
            compose.runOnIdle { viewModel.switchSession(session.id) }
            compose.waitUntil(10_000) {
                effectiveChatSessionId(viewModel.snapshot) == session.id && !viewModel.snapshot.isSwitchingSession &&
                    viewModel.snapshot.sessions.any { it.id == session.id } &&
                    viewModel.snapshot.quickMessages.any { it.id == shortcut.id }
            }
            compose.runOnIdle { viewModel.updateInput("Keep these words") }
            compose.onNodeWithContentDescription(context.getString(R.string.chat_top_menu_cd)).performClick()
            compose.tapChatSheetAction(context.getString(R.string.quick_msg_screen_title))
            val dialog = hasAnyAncestor(isDialog())
            val row = hasTestTag("quick-message-${shortcut.id}") and dialog
            val list = hasScrollToIndexAction() and dialog
            compose.waitUntil(10_000) { compose.onAllNodes(list).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(list).performScrollToNode(row)
            val fill = hasText(context.getString(R.string.ui107_chat_quick_fill)) and hasClickAction() and hasAnyAncestor(row)
            compose.onNode(fill, useUnmergedTree = true).performClick()
            compose.waitUntil(5_000) { viewModel.snapshot.input == "Revise: Keep these words" }
            assertTrue(viewModel.messages.value.isEmpty())

            runBlocking { shortcuts.delete(shortcut.id) }
            compose.waitUntil(5_000) { viewModel.snapshot.quickMessages.none { it.id == shortcut.id } }
            val recipient = requireNotNull(viewModel.composerRecipient())
            val applied = runBlocking(Dispatchers.Main.immediate) {
                viewModel.insertCurrentQuickMessage(shortcut, recipient) { error("Deleted shortcut requested the clipboard") }
            }
            assertFalse(applied)
            assertEquals("Revise: Keep these words", viewModel.snapshot.input)
        } finally {
            compose.runOnIdle {
                if (previous.isAgentMode) {
                    viewModel.setAgentMode(true, previous.agentSessionId)
                } else {
                    previous.currentSessionId?.let(viewModel::switchSession)
                }
            }
            runBlocking {
                shortcuts.delete(shortcut.id)
                database.sessionDao().deleteById(session.id)
            }
        }
    }

    @Test
    fun replyOpensTheExactSourceAndOffersAReadOnlyPreviewForOlderHistory() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val repository = koin.get<SessionRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val previous = viewModel.snapshot.currentSessionId
        val session = SessionEntity(UUID.randomUUID().toString(), "Reply source fixture", 1, 1)
        val otherSession = SessionEntity(UUID.randomUUID().toString(), "Search source fixture", 1, 1)
        val draft = "Keep the composer while reading old messages"
        val olderBody = "Complete older message from device fixture"
        val repeated = "The same wording"
        val history = List(160) { index ->
            val text = when (index) {
                1 -> olderBody
                157, 159 -> repeated
                else -> "History row $index"
            }
            MessageEntity(
                id = UUID.randomUUID().toString(),
                sessionId = session.id,
                role = if (index % 2 == 0) MessageRole.USER.name else MessageRole.ASSISTANT.name,
                content = text,
                createdAt = index.toLong() + 1,
                seq = index.toLong() + 1,
            )
        }
        val recentSource = history[157]
        val olderSource = history[1]
        val linked = UIMessage(
            role = MessageRole.USER,
            content = buildQuotedContent(repeated, "Follow up on the exact original"),
            replyToMessageId = recentSource.id,
        )
        val olderExcerpt = "An excerpt from older history"
        val olderReply = UIMessage(
            role = MessageRole.USER,
            content = buildQuotedContent(olderExcerpt, "Follow up on older history"),
            replyToMessageId = olderSource.id,
        )
        val legacy = UIMessage(role = MessageRole.USER, content = buildQuotedContent("Old quotation", "Legacy follow up"))
        runBlocking {
            database.sessionDao().insert(session)
            database.sessionDao().insert(otherSession)
            database.messageDao().upsertAll(history)
            repository.appendMessage(session.id, legacy)
            repository.appendMessage(session.id, olderReply)
            repository.appendMessage(session.id, linked)
        }
        try {
            val showChat = mutableStateOf(false)
            compose.setContent {
                MuseTheme { if (showChat.value) ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) }
            }
            compose.runOnIdle { viewModel.switchSession(session.id) }
            compose.waitUntil(10_000) {
                effectiveChatSessionId(viewModel.snapshot) == session.id && !viewModel.snapshot.isSwitchingSession &&
                    viewModel.messages.value.any { it.id == linked.id }
            }
            // Mount at the restored position. An empty list would request earlier pages before the quote is tapped.
            compose.runOnIdle { showChat.value = true }
            assertEquals(recentSource.id, viewModel.messages.value.first { it.id == linked.id }.replyToMessageId)
            assertNull(viewModel.messages.value.first { it.id == legacy.id }.replyToMessageId)
            assertFalse(viewModel.messages.value.any { it.id.toString() == olderSource.id })
            compose.runOnIdle { viewModel.updateInput(draft) }
            val linkLabel = context.getString(R.string.quote_open_source)
            fun clickReplySource(reply: UIMessage, excerpt: String, expectedUnloadedSource: MessageEntity? = null) {
                compose.runOnIdle { viewModel.setTargetMessage(reply.id.toString(), query = null) }
                val link = hasText(linkLabel) and hasText(excerpt) and hasClickAction()
                compose.waitUntil(10_000) { compose.onAllNodes(link).fetchSemanticsNodes().size == 1 }
                if (expectedUnloadedSource != null) {
                    assertFalse(viewModel.messages.value.any { it.id.toString() == expectedUnloadedSource.id })
                }
                compose.onNode(link).assertIsDisplayed().performClick()
            }

            clickReplySource(linked, repeated)
            compose.waitUntil(5_000) { viewModel.snapshot.highlightedMessageId == recentSource.id }

            clickReplySource(olderReply, olderExcerpt, expectedUnloadedSource = olderSource)
            compose.waitUntil(5_000) { viewModel.replySourcePreview.value != null }
            assertEquals(olderBody, viewModel.replySourcePreview.value?.body)
            compose.onNodeWithText(context.getString(R.string.quote_source_title)).assertIsDisplayed()
            compose.onNodeWithText(olderBody).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.chat_message_context_open)).performClick()
            val dialog = hasAnyAncestor(isDialog())
            val targetBody = dialog and hasText(olderBody)
            compose.waitUntil(10_000) { compose.onAllNodes(targetBody).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(targetBody).assertIsDisplayed()
            val newer = context.getString(R.string.agent_chat_history_newer)
            compose.onNode(hasScrollToIndexAction() and dialog).performScrollToNode(hasText(newer))
            compose.onNode(hasText(newer) and dialog).performClick()
            compose.waitUntil(10_000) { compose.onAllNodes(hasText("History row 14") and dialog).fetchSemanticsNodes().isNotEmpty() }
            val back = hasContentDescription(context.getString(R.string.action_back)) and dialog
            compose.onNode(back).performClick()
            assertEquals(draft, viewModel.snapshot.input)

            compose.runOnIdle { viewModel.switchSession(otherSession.id) }
            compose.waitUntil(
                10_000,
            ) { effectiveChatSessionId(viewModel.snapshot) == otherSession.id && !viewModel.snapshot.isSwitchingSession }
            compose.runOnIdle { viewModel.openMessageFromSearch(session.id, olderSource.id, "older message") }
            compose.waitUntil(10_000) { compose.onAllNodes(targetBody).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(session.id, effectiveChatSessionId(viewModel.snapshot))
            compose.onNode(back).performClick()
            assertEquals(draft, viewModel.snapshot.input)

            val menu = hasContentDescription(context.getString(R.string.chat_top_menu_cd))
            compose.onNode(menu).performClick()
            compose.tapChatSheetAction(context.getString(R.string.chat_more_find))
            compose.onNodeWithText(context.getString(R.string.chat_find_placeholder)).performTouchInput { click() }
            val focusedInput = hasSetTextAction() and isFocused()
            compose.waitUntil(5_000) { compose.onAllNodes(focusedInput).fetchSemanticsNodes().size == 1 }
            compose.onNode(focusedInput).performTextInput("Complete older message")
            val countLabel = context.getString(R.string.chat_find_count, 1, 1)
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(countLabel) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
            assertNull(viewModel.messageLocation.value)
            compose.onNodeWithText(countLabel).assertIsDisplayed().performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasText(olderBody)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(olderBody).assertIsDisplayed()
            if (viewModel.messageLocation.value != null) {
                assertEquals(olderSource.id, viewModel.messageLocation.value?.messageId)
                compose.onNode(back).performClick()
            }
            compose.onNode(hasContentDescription(context.getString(R.string.chat_find_close))).performClick()

            runBlocking { database.messageDao().upsert(recentSource.copy(deletedAt = 200)) }
            compose.runOnIdle {
                viewModel.consumeTargetMessage()
                viewModel.clearHighlightedMessage()
                viewModel.openReplySource(recentSource.id)
            }
            val unavailable = context.getString(R.string.quote_source_unavailable)
            compose.waitUntil(5_000) { MuseToast.message.value?.text == unavailable }
            assertNull(viewModel.snapshot.targetMessageId)
            assertNull(viewModel.replySourcePreview.value)
            assertTrue(requireNotNull(runBlocking { repository.getMessageById(linked.id.toString()) }).content.contains(repeated))
        } finally {
            compose.runOnIdle {
                viewModel.cancelMessageLocation()
                viewModel.replySourcePreview.value?.let(viewModel::dismissReplySourcePreview)
                previous?.let(viewModel::switchSession)
                MuseToast.clear()
            }
            runBlocking {
                database.messageDao().deleteBySession(session.id)
                database.sessionDao().deleteById(session.id)
                database.sessionDao().deleteById(otherSession.id)
            }
        }
    }
}
