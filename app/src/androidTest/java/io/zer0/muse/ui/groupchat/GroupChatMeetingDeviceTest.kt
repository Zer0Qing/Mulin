package io.zer0.muse.ui.groupchat

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.ui.common.feedback.MUSE_DIALOG_CARD_TAG
import io.zer0.muse.ui.theme.MuseTheme
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class GroupChatMeetingDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val groups get() = GlobalContext.get().get<GroupChatRepository>()
    private val assistants get() = GlobalContext.get().get<AssistantRepository>()
    private val dialogContent = hasAnyAncestor(hasTestTag(MUSE_DIALOG_CARD_TAG))

    @Test
    fun actionsAreVisibleAndMentionInsertsTheSelectedName() = withMeeting { _, members ->
        openMeeting()
        listOf(
            R.string.groupchat_tool_vote,
            R.string.groupchat_tool_summary,
            R.string.groupchat_tool_mention,
            R.string.groupchat_whisper,
            R.string.groupchat_tool_members,
            R.string.groupchat_tool_context,
            R.string.groupchat_edit_cd,
        ).forEach { compose.onNodeWithText(label(it)).performScrollTo().assertIsDisplayed().assertIsEnabled() }
        compose.onNodeWithText(label(R.string.groupchat_tool_mention)).performScrollTo().performClick()
        compose.onNodeWithText(members.last().name).performClick()
        compose.onNode(hasSetTextAction()).assertTextContains("@${members.last().name} ")
    }

    @Test
    fun voteKeepsItsTopicWhenTheGroupCannotStart() = withMeeting { chatId, _ ->
        openMeeting()
        compose.onNodeWithText(label(R.string.groupchat_tool_vote)).performScrollTo().performClick()
        val confirm = compose.onNode(hasText(label(R.string.groupchat_vote)) and hasClickAction() and dialogContent)
        confirm.assertIsNotEnabled()
        val topic = compose.onNode(hasSetTextAction() and dialogContent)
        topic.performTextReplacement("Approve the agenda?")
        assertTrue(ProcessWriteGate.begin())
        try {
            confirm.assertIsDisplayed().assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
            waitForText(label(R.string.groupchat_meeting_restoring))
            topic.assertTextContains("Approve the agenda?")
            assertEquals(0, runBlocking { groups.countMessages(chatId) })
        } finally {
            ProcessWriteGate.end()
        }
    }

    @Test
    fun summaryUsesAnExplicitAssistantAndExplainsWhenOnlyWhispersExist() = withMeeting { chatId, members ->
        runBlocking {
            groups.sendMessage(chatId, "user", "local_user", "User", "Private only", whisperTargetId = members.first().id)
        }
        openMeeting()
        compose.onNodeWithText(label(R.string.groupchat_tool_summary)).performScrollTo().performClick()
        compose.onNodeWithText(members.first().name).assertIsSelected()
        compose.onNodeWithText(members.last().name).performClick()
        compose.onNodeWithText(members.last().name).assertIsSelected()
        compose.onNodeWithText(label(R.string.groupchat_summary_start)).performClick()
        waitForText(label(R.string.groupchat_summary_no_public_messages))
        assertEquals(1, runBlocking { groups.countMessages(chatId) })
    }

    @Test
    fun whisperCanStartBeforeAnyReplyAndKeepsTheDraftWhenSendingIsBlocked() = withMeeting { chatId, members ->
        openMeeting()
        compose.onNodeWithText(label(R.string.groupchat_whisper)).performScrollTo().performClick()
        val recipient = members.last()
        compose.onNodeWithText(recipient.name).performClick()
        val whisperTitle = context.getString(R.string.groupchat_whisper_to, recipient.name)
        waitForText(whisperTitle)
        val send = compose.onNode(hasText(label(R.string.groupchat_send)) and hasClickAction() and dialogContent)
        send.assertIsNotEnabled()
        val draft = compose.onNode(hasSetTextAction() and dialogContent)
        draft.performTextReplacement("Private fixture")
        assertTrue(ProcessWriteGate.begin())
        try {
            send.assertIsDisplayed().assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
            waitForText(label(R.string.groupchat_meeting_restoring))
            draft.assertTextContains("Private fixture")
            assertEquals(0, runBlocking { groups.countMessages(chatId) })
        } finally {
            ProcessWriteGate.end()
        }
        compose.onNode(hasText(label(R.string.common_cancel)) and dialogContent).performClick()
        runBlocking {
            val generation = ProcessWriteGate.generation
            val messageId = UUID.randomUUID().toString()
            val sent = groups.sendMessage(
                chatId, "user", "local_user", "User", "Private fixture",
                whisperTargetId = recipient.id, messageId = messageId, expectedWriteGeneration = generation,
                expectedWhisperMemberId = recipient.id,
            )
            assertEquals(messageId, sent)
            assertNull(
                groups.sendMessage(chatId, "user", "local_user", "User", "Private fixture", messageId = messageId),
            )
            assertNull(
                groups.sendMessage(
                    chatId, "user", "local_user", "User", "Private fixture",
                    whisperTargetId = members.first().id, messageId = messageId, expectedWriteGeneration = generation,
                    expectedWhisperMemberId = members.first().id,
                ),
            )
            groups.sendMessage(
                chatId,
                "assistant",
                recipient.id,
                recipient.name,
                "Private answer",
                whisperTargetId = "local_user",
                expectedWriteGeneration = generation,
                expectedWhisperMemberId = recipient.id,
            )
            assertTrue(groups.getRecentPublicMessages(chatId, 20).isEmpty())
        }
        waitForText(whisperTitle)
        compose.onNodeWithText(label(R.string.groupchat_whisper_reply)).assertIsDisplayed()
    }

    private fun withMeeting(test: (String, List<AssistantEntity>) -> Unit) {
        val members = listOf("Meeting fixture lead", "Meeting fixture reader").map {
            AssistantEntity(id = UUID.randomUUID().toString(), name = it)
        }
        val chatId = runBlocking {
            members.forEach { assistants.upsert(it) }
            groups.createChat("Meeting fixture", members.map { it.id })
        }
        try {
            compose.setContent { MuseTheme { GroupChatDetailScreen(chatId = chatId, onBack = {}) } }
            val editor = compose.onNode(hasSetTextAction() and isEnabled())
            compose.waitUntil(10_000) { compose.onNodeWithText("Meeting fixture").isDisplayed() && editor.isDisplayed() }
            test(chatId, members)
        } finally {
            runBlocking {
                groups.deleteChat(chatId)
                members.forEach { assistants.delete(it.id) }
            }
        }
    }

    private fun openMeeting() {
        val input = hasSetTextAction() and isEnabled()
        compose.waitUntil(10_000) { compose.onAllNodes(input).fetchSemanticsNodes().isNotEmpty() }
        val meeting = compose.onNodeWithContentDescription(label(R.string.groupchat_meeting))
        meeting.assertDoesNotExist()
        compose.onNode(input).performClick().assertIsFocused()
        compose.waitUntil(10_000) { meeting.isDisplayed() }
        meeting.assertIsDisplayed().assertIsEnabled().performClick()
        waitForText(label(R.string.groupchat_tool_vote))
    }

    private fun label(id: Int) = context.getString(id)

    private fun waitForText(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    }
}
