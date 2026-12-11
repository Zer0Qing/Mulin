package io.zer0.muse.ui.chat

import io.zer0.ai.core.CallOutput
import io.zer0.ai.core.CallReceipt
import io.zer0.ai.core.CallReceiptStatus
import io.zer0.ai.core.CallSpeaker
import io.zer0.ai.core.CallTranscriptTurn
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.data.export.ConversationExporter
import io.zer0.muse.data.export.ConversationExportDocument
import io.zer0.muse.data.session.toHistoryMessage
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.uuid.Uuid

class ChatCallReceiptTest {
    @Test
    fun receiptIsIndependentFromReplyVariantsAndKeepsHistoryPosition() {
        val user = UIMessage(role = MessageRole.USER, content = "Before", seq = 1)
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = "Reply", seq = 2)
        val call = sample().toHistoryMessage().copy(seq = 3)
        val after = UIMessage(role = MessageRole.USER, content = "After", seq = 4)
        val messages = listOf(user, reply, call, after)
        val tree = ConversationTree.build(messages)
        assertEquals(messages.map { it.id }, tree.displayMessages.map { it.id })
        assertEquals(reply.id, tree.userNodes.first().currentVariant?.assistantNodes?.single()?.currentVariant?.id)
        assertEquals(call.id, tree.standaloneAssistantNodes.single().currentVariant?.id)
        assertFalse(canEditAssistantReply(call))
    }

    @Test
    fun connectedCallWithoutWordsStillRendersAsOneCard() {
        val receipt = sample().copy(turns = emptyList(), outputs = emptyList())
        val message = receipt.toHistoryMessage()
        assertEquals("", message.content)
        assertNull(receipt.preview)
        assertTrue(isRenderableChatMessage(message))
        val longContent = message.copy(content = "a".repeat(100_000))
        val row = ChatMessageRenderRows.project(longContent, isStreaming = false, hasRichContent = false).single()
        assertEquals(ChatMessageRenderRowKind.Complete, row.kind)
    }

    @Test
    fun exportsOneReceiptWithBothSpeakersAndOnlySavedOutputs() {
        val receipt = sample()
        val messages = listOf(receipt.toHistoryMessage())
        val markdown = ConversationExporter.exportToMarkdown(messages, "Chat", Locale.ENGLISH)
        assertTrue(markdown.contains("**Call interrupted · 01:05**"))
        assertTrue(markdown.contains("You: Collect the docs"))
        assertTrue(markdown.contains("Assistant: Saved the checklist"))
        assertTrue(markdown.contains("- Passport"))
        val html = ConversationExporter.exportToHtml(messages, "Chat", Locale.ENGLISH)
        assertTrue(html.contains("Call interrupted · 01:05"))
        assertTrue(html.contains("&lt;sample&gt;"))
        val json = ConversationExporter.exportToJson("chat", messages, "Chat", Locale.ENGLISH)
        val doc = Json.decodeFromString<ConversationExportDocument>(json)
        assertEquals(receipt, doc.messages.single().callReceipt)
        assertNull(receipt.summary)
    }

    private fun sample() = CallReceipt(
        callId = Uuid.random(),
        startedAt = 1_000,
        endedAt = 66_000,
        status = CallReceiptStatus.INTERRUPTED,
        turns = listOf(
            CallTranscriptTurn(CallSpeaker.USER, "Collect the docs <sample>"),
            CallTranscriptTurn(CallSpeaker.ASSISTANT, "Saved the checklist"),
        ),
        outputs = listOf(CallOutput("saved", "Travel", listOf("Passport"))),
    )
}
