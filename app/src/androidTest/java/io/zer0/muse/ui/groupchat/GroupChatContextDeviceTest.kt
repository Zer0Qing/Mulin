package io.zer0.muse.ui.groupchat

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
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
class GroupChatContextDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val groups get() = GlobalContext.get().get<GroupChatRepository>()
    private val assistants get() = GlobalContext.get().get<AssistantRepository>()

    @Test
    fun sharedDocumentKeepsDraftOnFailureAndCanBeReadAndDeleted() = withGroup { chatId, _ ->
        openContext(chatId)
        val name = "Launch decisions"
        val body = "Confirm that the source PDF includes an event date."
        val titleInput = editor(GROUP_DOCUMENT_TITLE_FIELD)
        val bodyInput = editor(GROUP_DOCUMENT_BODY_FIELD)
        val addDoc = compose.onNodeWithText(label(R.string.groupchat_context_add_doc))
        titleInput.performTextReplacement(name)
        bodyInput.performTextReplacement(body)
        assertTrue(ProcessWriteGate.begin())
        try {
            addDoc.performScrollTo().assertIsDisplayed().assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
            waitForText(label(R.string.common_save_failed))
            titleInput.assertTextContains(name)
            bodyInput.assertTextContains(body)
            assertTrue(runBlocking { groups.parseSharedDocs(requireNotNull(groups.getChat(chatId))).isEmpty() })
        } finally {
            ProcessWriteGate.end()
        }
        addDoc.performScrollTo().performClick()
        compose.waitUntil(8_000) { documents(chatId).size == 1 }
        waitForText(name)
        addDoc.assertIsNotEnabled()
        compose.onNodeWithText(name).performScrollTo().performClick()
        waitForText(body)
        compose.onNodeWithText(label(R.string.common_delete)).performClick()
        val deleteTitle = label(R.string.groupchat_context_delete_doc_title)
        waitForText(deleteTitle)
        compose.onNodeWithText(label(R.string.common_cancel)).performClick()
        assertEquals(1, documents(chatId).size)

        compose.onNodeWithText(name).performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.common_delete)).performClick()
        waitForText(deleteTitle)
        compose.onNodeWithText(label(R.string.common_delete)).performClick()
        waitForText(label(R.string.groupchat_context_no_docs))
        assertTrue(documents(chatId).isEmpty())
    }

    @Test
    fun privateContextCanRetryAndClearsOnlyAfterConfirmation() = withGroup { chatId, member ->
        openContext(chatId)
        val text = "Read the assigned evidence before replying."
        val edit = compose.onNodeWithText(label(R.string.common_edit))
        val save = compose.onNodeWithText(label(R.string.common_save))
        val noteInput = editor(GROUP_MEMBER_NOTE_FIELD)
        edit.performScrollTo().performClick()
        noteInput.performScrollTo().performTextReplacement(text)
        assertTrue(ProcessWriteGate.begin())
        try {
            save.performScrollTo().performClick()
            waitForText(label(R.string.common_save_failed))
            noteInput.assertTextContains(text)
            assertTrue(notes(chatId).isEmpty())
        } finally {
            ProcessWriteGate.end()
        }
        save.performScrollTo().performClick()
        compose.waitUntil(8_000) { notes(chatId)[member.id] == text }
        edit.performScrollTo().performClick()
        val clear = label(R.string.groupchat_context_clear)
        compose.onNodeWithText(clear).performScrollTo().performClick()
        val confirm = label(R.string.groupchat_context_clear_note_title)
        waitForText(confirm)
        val confirmationCard = hasAnyAncestor(hasTestTag(MUSE_DIALOG_CARD_TAG))
        compose.onNode(hasText(label(R.string.common_cancel)) and confirmationCard).performClick()
        assertEquals(text, notes(chatId)[member.id])

        compose.onNodeWithText(clear).performScrollTo().performClick()
        waitForText(confirm)
        compose.onNode(hasText(clear) and confirmationCard).performClick()
        waitForText(label(R.string.groupchat_context_private_context_empty))
        assertTrue(notes(chatId).isEmpty())
    }

    @Test
    fun repeatAddKeepsOneCopyAndWritesRejectStaleRestoreOrRemovedMember() = withGroup { chatId, member ->
        runBlocking {
            val generation = ProcessWriteGate.generation
            val doc = UUID.randomUUID().toString()
            assertTrue(groups.addSharedDoc(chatId, "Agenda", "Follow up", doc, generation))
            assertTrue(groups.addSharedDoc(chatId, "Agenda", "Follow up", doc, generation))
            assertFalse(groups.addSharedDoc(chatId, "Agenda", "Different body", doc, generation))
            assertTrue(groups.setMemberPrivateContext(chatId, member.id, "Saved note", generation))
            assertTrue(ProcessWriteGate.begin())
            ProcessWriteGate.end()
            assertFalse(groups.removeSharedDoc(chatId, doc, generation))
            assertFalse(groups.setMemberPrivateContext(chatId, member.id, "", generation))
            val current = requireNotNull(groups.getChat(chatId))
            assertEquals("Follow up", groups.parseSharedDocs(current).single().content)
            assertEquals("Saved note", groups.parseMemberPrivateContext(current)[member.id])
            val replacement = AssistantEntity(UUID.randomUUID().toString(), "Replacement")
            assertFalse(groups.updateChat(chatId, memberIds = listOf(replacement.id)))
            assistants.upsert(replacement)
            try {
                assertTrue(groups.updateChat(chatId, memberIds = listOf(replacement.id)))
                val currentGeneration = ProcessWriteGate.generation
                assertFalse(groups.setMemberPrivateContext(chatId, member.id, "Changed note", currentGeneration))
                for (type in listOf("vote", "summary")) {
                    assertNull(groups.sendMessage(chatId, "assistant", member.id, member.name, "Late", messageType = type))
                }
                assertEquals("Saved note", groups.parseMemberPrivateContext(requireNotNull(groups.getChat(chatId)))[member.id])
                assertFalse(groups.clearFormerMemberContext(chatId, member.id, generation))
                assertTrue(groups.clearFormerMemberContext(chatId, member.id, currentGeneration))
                assertTrue(groups.updateChat(chatId, memberIds = listOf(member.id)))
                assertTrue(groups.parseMemberPrivateContext(requireNotNull(groups.getChat(chatId))).isEmpty())
                assertFalse(groups.clearFormerMemberContext(chatId, member.id, currentGeneration))
            } finally {
                assistants.delete(replacement.id)
            }
        }
    }

    @Test
    fun publicSummaryInputsKeepPublicMessagesEvenAfterNewerWhispers() = withGroup { chatId, member ->
        runBlocking {
            groups.sendMessage(chatId, "user", "local_user", "User", "First public point")
            groups.sendMessage(chatId, "assistant", member.id, member.name, "Second public point")
            repeat(4) {
                groups.sendMessage(chatId, "user", "local_user", "User", "Private question", whisperTargetId = member.id)
                groups.sendMessage(chatId, "assistant", member.id, member.name, "Private answer", whisperTargetId = "local_user")
            }
            val public = groups.getRecentPublicMessages(chatId, 2)
            assertEquals(setOf("First public point", "Second public point"), public.map { it.body }.toSet())
            assertTrue(public.all { it.whisperTargetId == null })
        }
    }

    @Test
    fun publicSummaryCardSavesToTheCurrentGroupDocuments() = withGroup { chatId, member ->
        val body = "Two decisions from the public discussion."
        val summary = runBlocking {
            requireNotNull(groups.sendMessage(chatId, "assistant", member.id, member.name, body, messageType = "summary"))
        }
        compose.setContent { MuseTheme { GroupChatDetailScreen(chatId = chatId, onBack = {}) } }
        val saveSummary = label(R.string.groupchat_summary_save_doc)
        waitForText(saveSummary)
        compose.onNodeWithText(saveSummary).performClick()
        compose.waitUntil(8_000) { documents(chatId).isNotEmpty() }
        val saved = documents(chatId).single()
        assertEquals("summary:$summary", saved.id)
        assertEquals(body, saved.content)
    }

    private fun withGroup(body: (String, AssistantEntity) -> Unit) {
        val member = AssistantEntity(id = UUID.randomUUID().toString(), name = "Context fixture member")
        val id = runBlocking {
            assistants.upsert(member)
            groups.createChat("Context fixture group", listOf(member.id))
        }
        try {
            body(id, member)
        } finally {
            runBlocking {
                groups.deleteChat(id)
                assistants.delete(member.id)
            }
        }
    }

    private fun openContext(id: String) {
        compose.setContent { MuseTheme { GroupChatDetailScreen(chatId = id, onBack = {}) } }
        waitForText("Context fixture group")
        compose.onNodeWithContentDescription(label(R.string.chat_top_menu_cd)).performClick()
        compose.onNodeWithText(label(R.string.groupchat_tool_context)).performClick()
        waitForText(label(R.string.groupchat_context_shared_docs))
    }

    private fun documents(id: String) = runBlocking { groups.parseSharedDocs(requireNotNull(groups.getChat(id))) }
    private fun notes(id: String) = runBlocking { groups.parseMemberPrivateContext(requireNotNull(groups.getChat(id))) }
    private fun label(id: Int) = context.getString(id)

    private fun editor(tag: String) = compose.onNode(
        hasSetTextAction() and hasAnyAncestor(hasTestTag(tag)),
        useUnmergedTree = true,
    )

    private fun waitForText(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    }
}
