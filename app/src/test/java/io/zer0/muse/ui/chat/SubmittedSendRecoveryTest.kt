package io.zer0.muse.ui.chat

import io.zer0.common.AppJson
import io.zer0.muse.data.session.MessageOutboxEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.uuid.Uuid

class SubmittedSendRecoveryTest {
    private fun row() = MessageOutboxEntity(
        id = Uuid.random().toString(),
        sessionId = "session",
        text = "with photo",
        userMessageId = Uuid.random().toString(),
        assistantMessageId = Uuid.random().toString(),
        createdAt = 1L,
    )

    @Test
    fun skipsCorruptPrefixInDaoOrderAndRestoresLegacyNullPayload() {
        val valid = row()
        val rows = listOf(row().copy(userMessageId = "!"), row().copy(assistantMessageId = ""), row().copy(payloadJson = "{"), valid, row())
        val recovered = nextSubmittedSend(rows)
        assertEquals(3, recovered.skipped)
        assertEquals(valid, recovered.send?.row)
        assertNull(recovered.send?.payload)
        assertEquals(recovered, nextSubmittedSend(rows))
    }

    @Test
    fun excludesComposerQueueAndEditedQuestionsFromNormalRecovery() {
        val pending = row().copy(queueOrder = 1L)
        val edited = row().copy(id = "edit/question")
        assertNull(pending.restoreSubmittedSend())
        assertNull(edited.restoreSubmittedSend())
        assertNull(row().copy(userMessageId = "AAAAAAAA-AAAA-AAAA-AAAA-AAAAAAAAAAAA").restoreSubmittedSend())
        assertNull(pending.copy(queueOrder = null, assistantMessageId = pending.userMessageId).restoreSubmittedSend())
    }

    @Test
    fun corruptImagesNeverBecomeTextOnlySends() {
        val broken = listOf("[", "null", "[null]", "{}", "[123]", """[""]""").map { row().copy(imageBase64Json = it) }
        assertEquals(PendingSendRecovery(null, broken.size), nextSubmittedSend(broken))
        val payload = ChatOutboxPayload(route = SubmittedChatRoute("p", "m", true), composer = ChatInputDraft("draft"))
        val valid = row().copy(imageBase64Json = """["photo"]""", payloadJson = AppJson.encodeToString(payload))
        val recovered = requireNotNull(nextSubmittedSend(broken + valid).send)
        assertEquals(listOf("photo"), recovered.images)
        assertEquals(payload, recovered.payload)
        assertEquals(valid.userMessageId, recovered.userId.toString())
        assertEquals(valid.assistantMessageId, recovered.assistantId.toString())
    }
}
