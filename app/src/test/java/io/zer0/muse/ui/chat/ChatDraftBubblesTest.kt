package io.zer0.muse.ui.chat

import io.zer0.ai.core.AttachmentRef
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.session.MessageAttachmentPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatDraftBubblesTest {
    @Test
    fun partsReopenInOrderWithoutReassigningMissingImagesOrQuotes() {
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = "Source")
        val turn = assembleQueuedChatTurn(
            listOf(
                PendingMessage("One", images = listOf("missing", "image-one")),
                PendingMessage(
                    "Two",
                    images = listOf("image-two"),
                    replySource = reply,
                    replyOverride = "Quoted line",
                    documents = listOf(PendingDocument("two.txt", "Attached text", 13)),
                ),
            ),
        )
        val payload = MessageAttachmentPayload(turn.attachments, turn.bubbles)
        assertEquals(payload, MessageAttachmentPayload.decode(payload.encode()))
        val message = UIMessage(
            role = MessageRole.USER,
            content = turn.text,
            imageBase64List = listOf("", "image-one", "image-two"),
            attachments = turn.attachments,
            userBubbles = turn.bubbles,
        )
        val (first, second) = message.sentUserBubbles()
        assertEquals("One", first.body)
        assertEquals(listOf("image-one"), first.images)
        assertTrue(first.attachments.isEmpty())
        assertEquals("Quoted line", second.quote)
        assertEquals(reply.id.toString(), second.replyToMessageId)
        assertEquals(listOf("image-two"), second.images)
        assertEquals(listOf("two.txt"), second.attachments.map(AttachmentRef::name))
        assertTrue(message.copy(content = "Edited after sending").sentUserBubbles().isEmpty())
    }

    @Test
    fun legacyAttachmentArraysKeepTheirExistingShape() {
        val payload = MessageAttachmentPayload(listOf(AttachmentRef(id = "existing", name = "file")))
        assertTrue(payload.encode().startsWith("["))
        assertEquals(payload, MessageAttachmentPayload.decode(payload.encode()))
        assertEquals(MessageAttachmentPayload(), MessageAttachmentPayload.decode("[]"))
    }
}
