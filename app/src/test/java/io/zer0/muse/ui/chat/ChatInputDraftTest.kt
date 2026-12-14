package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatInputDraftTest {
    private val report = PendingDocument(
        name = "result.pdf",
        content = "附件已存入工作区：attachments/result.pdf（1 KB）",
        charCount = 0,
        mimeType = "application/pdf",
        sizeBytes = 1024L,
        workspacePath = "attachments/result.pdf",
        persistWithDraft = true,
    )

    @Test
    fun fileOnlyDraftRetainsItsOrderedAttachments() {
        val image = report.copy(name = "sample.jpg", workspacePath = "attachments/sample.jpg", mimeType = "image/jpeg")
        val draft = ChatInputDraft(documents = listOf(report, image))

        assertTrue(draft.hasContent)
        assertEquals(draft, ChatInputDraft.decode(draft.encode()))
        assertEquals(listOf(report.workspacePath, image.workspacePath), draft.documents.map { it.toAttachmentRef().workspacePath })
    }

    @Test
    fun imageReferenceOrderSurvivesDraftReopen() {
        val imageRefs = listOf(4, 1, 3, 2).map { "file:///chat/$it.jpg" }
        val draft = ChatInputDraft(imageRefs = imageRefs)

        assertEquals(imageRefs, ChatInputDraft.decode(draft.encode()).imageRefs)
    }

    @Test
    fun legacyTextAndReservedPrefixRemainEditable() {
        val legacy = "旧草稿\n附件已存入工作区：attachments/result.pdf（1 KB）"
        assertEquals(legacy, ChatInputDraft.decode(legacy).text)

        val prefixedText = ChatInputDraft("\u001eMuseDraft:1\n{\"text\":\"user text\"}")
        assertEquals(prefixedText, ChatInputDraft.decode(prefixedText.encode()))
    }

    @Test
    fun restoredAttachmentDraftIsSuppressedAfterItsMessageWasSubmitted() {
        val draft = ChatInputDraft("summarize", listOf(report))
        val submitted = buildSendText(draft.text, listOf(report.content))
        assertFalse(draft.forRestore(listOf(submitted), null).hasContent)
        assertFalse(draft.forRestore(emptyList(), submitted).hasContent)
        assertEquals(draft, draft.forRestore(emptyList(), "other message"))
    }

    @Test
    fun managedDraftWithTheSameTextIsAnIndependentEdit() {
        val source = UIMessage(role = MessageRole.ASSISTANT, content = "Excerpt")
        val edited = ChatInputDraft.capture("Follow up", listOf(report), source, "Selected excerpt").withRevision()
        val sent = buildQuotedContent("Selected excerpt", buildSendText(edited.text, listOf(report.content)))
        val restored = ChatInputDraft.decode(edited.encode()).forRestore(listOf(sent), sent)
        assertEquals(edited, restored)

        val textOnly = ChatInputDraft("hello").withRevision()
        assertEquals(textOnly, ChatInputDraft.decode(textOnly.encode()).forRestore(listOf("hello"), "hello"))
    }

    @Test
    fun draftCaptureExcludesTransientDocumentsAndClearsOriginalUris() {
        val shared = report.copy(uri = "content://external/document/1")
        val draft = ChatInputDraft.capture("notes", listOf(shared, report.copy(persistWithDraft = false)))
        assertEquals(listOf(report), draft.documents)
        assertEquals("notes", ChatInputDraft.capture("notes", emptyList()).encode())
    }

    @Test
    fun quoteOnlyDraftRemainsAndSubmittedQuoteAndAttachmentsAreNotRestored() {
        val source = UIMessage(role = MessageRole.ASSISTANT, content = "Excerpt")
        val onlyQuote = ChatInputDraft.capture("", emptyList(), source)
        assertTrue(onlyQuote.hasContent)
        assertEquals(onlyQuote, ChatInputDraft.decode(onlyQuote.encode()).forRestore(emptyList(), null))

        val draft = ChatInputDraft.capture("Follow up", listOf(report), source, "Selected excerpt")
        val submitted = buildQuotedContent("Selected excerpt", buildSendText("Follow up", listOf(report.content)))
        val recovered = ChatInputDraft.decode(draft.encode())
        assertEquals(draft, recovered)
        assertEquals(source.id, recovered.reply?.toSourceMessage()?.id)
        assertFalse(recovered.forRestore(listOf(submitted), null).hasContent)
        assertFalse(recovered.forRestore(emptyList(), submitted).hasContent)
        assertEquals(draft, recovered.forRestore(emptyList(), buildQuotedContent("Other excerpt", "Follow up")))
    }
}
