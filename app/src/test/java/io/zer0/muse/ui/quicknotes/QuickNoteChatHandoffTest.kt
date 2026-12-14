package io.zer0.muse.ui.quicknotes

import io.zer0.muse.data.quicknote.QuickNoteEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickNoteChatHandoffTest {
    private val note = QuickNoteEntity("note", "标题", "第一行\n第二行", listOf("tag"))
    private val text = requireNotNull(note.chatHandoffText())
    private val recipient = QuickNoteChatRecipient("assistant-a", "小聆")

    @Test fun draftPreservesTitleAndLongBody() {
        val body = " 第一行\n" + "长文\n".repeat(5_000) + "最后一行 "
        val payload = requireNotNull(note.copy(content = body).chatHandoffText())

        assertEquals("标题\n$body", payload.text)
        assertEquals(body, payload.body)
        assertFalse(payload.supportsDirectSend)
        assertEquals(body, requireNotNull(note.copy(title = "", content = body).chatHandoffText()).text)
        assertEquals("标题", requireNotNull(note.copy(content = "").chatHandoffText()).text)
    }

    @Test fun encryptedAndAttachedNotesHaveOnlyATextDraft() {
        val encrypted = requireNotNull(note.copy(encrypted = true, encryptedContent = "cipher").chatHandoffText())
        val attached = requireNotNull(note.copy(attachmentsJson = "[\"photo\"]").chatHandoffText())

        assertEquals("标题", encrypted.text)
        assertFalse(encrypted.supportsDirectSend)
        assertEquals(text.text, attached.text)
        assertFalse(attached.supportsDirectSend)
        assertFalse(requireNotNull(note.copy(attachmentsJson = "invalid").chatHandoffText()).supportsDirectSend)
        assertTrue(requireNotNull(note.copy(attachmentsJson = "[]").chatHandoffText()).supportsDirectSend)
    }

    @Test fun blankOrDeletedNotesHaveNoChatPayload() {
        assertNull(note.copy(title = " ", content = "\n").chatHandoffText())
        assertNull(note.copy(deleted = true).chatHandoffText())
        assertNull(note.copy(title = "", encrypted = true).chatHandoffText())
    }

    @Test fun changingTitleOrBodyInvalidatesTheConfirmation() {
        val confirmation = QuickNoteSendConfirmation(note.id, text, recipient)

        assertEquals(recipient, confirmation.recipientFor(text))
        assertNull(confirmation.recipientFor(text.copy(title = "修改后的标题")))
        assertNull(confirmation.recipientFor(text.copy(body = "修改后的正文")))
        assertNull(confirmation.recipientFor(text.copy(canSendTextAlone = false)))
    }

    @Test fun openingADraftNeverCallsTheVerifierOrSender() = runBlocking {
        val opened = mutableListOf<Boolean>()

        finishQuickNoteChatHandoff(
            text,
            null,
            { true },
            { error("Verified an unconfirmed send") },
            { error("Sent a draft") },
            { opened += it },
        )

        assertEquals(listOf(false), opened)
    }

    @Test fun confirmedDirectSendChecksTheRecipientAndSendsOnce() = runBlocking {
        val events = mutableListOf<String>()

        finishQuickNoteChatHandoff(
            text,
            recipient,
            { true },
            { requested ->
                assertEquals(recipient, requested)
                events += "verified"
                true
            },
            { events += "send" },
            { events += "open:$it" },
        )

        assertEquals(listOf("verified", "send", "open:false"), events)
    }

    @Test fun changedOrUnavailableRecipientKeepsTheDraft() = runBlocking {
        val opened = mutableListOf<Boolean>()

        finishQuickNoteChatHandoff(
            text,
            recipient,
            { true },
            { false },
            { error("Sent despite failed verification") },
            { opened += it },
        )

        assertEquals(listOf(true), opened)
    }

    @Test fun unreviewableTextCannotBeSentEvenWithAConfirmedRecipient() = runBlocking {
        val opened = mutableListOf<Boolean>()

        finishQuickNoteChatHandoff(
            text.copy(canSendTextAlone = false),
            recipient,
            { true },
            { error("Verified an ineligible payload") },
            { error("Sent an ineligible payload") },
            { opened += it },
        )

        assertEquals(listOf(true), opened)
    }

    @Test fun leavingTheSourceOrSwitchingDuringVerificationCannotOpenOrSend() = runBlocking {
        var current = true
        finishQuickNoteChatHandoff(
            text,
            recipient,
            { current },
            {
                current = false
                true
            },
            { error("Sent after switching") },
            { error("Opened after switching") },
        )

        finishQuickNoteChatHandoff(
            text,
            recipient,
            { false },
            { error("Verified after leaving") },
            { error("Sent after leaving") },
            { error("Opened after leaving") },
        )
    }
}
