package io.zer0.muse.live

import io.zer0.ai.core.CallReceipt
import io.zer0.ai.core.CallReceiptStatus
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.ui.chat.CallReceiptRetries
import io.zer0.muse.ui.chat.PendingCallReceipt
import io.zer0.muse.ui.chat.speechAction
import io.zer0.muse.ui.speech.VoiceConversationOrigin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class LiveAudioRecoveryTest {
    @Test
    fun earlySpeechIsCopiedInOrderAndAbandonedSpeechNeverFlushes() {
        val buffer = ManualAudioBuffer()
        val first = byteArrayOf(1)
        val sent = mutableListOf<Int>()
        assertTrue(buffer.buffer(first))
        first[0] = 9
        assertTrue(buffer.buffer(byteArrayOf(2)))
        assertTrue(sent.isEmpty())
        assertTrue(buffer.flush { sent.add(it.single().toInt()) })
        assertEquals(listOf(1, 2), sent)
        buffer.buffer(byteArrayOf(3))
        buffer.clear()
        assertTrue(buffer.flush { error("cancelled") })
        assertFalse(buffer.buffer(ByteArray(LIVE_SAMPLE_RATE * 10 + 1)))
    }

    @Test
    fun latestUserCaptionFollowsTurnOrder() {
        val history = mutableListOf(
            LiveCaption("a", "", true),
            LiveCaption("b", "second", true),
            LiveCaption("c", "answer", false),
        )
        assertEquals("second", latestUserCaption(history))
        history[0] = history[0].copy(text = "first")
        assertEquals("second", latestUserCaption(history))
    }

    @Test
    fun differentHeadsetsWithSameNameRemainDistinct() {
        val first = LiveRoute(LiveRoute.Kind.HEADSET, 1, "USB")
        val other = first.copy(deviceId = 2)
        assertNotEquals(first, other)
        assertEquals(2, setOf(first, other).size)
    }

    @Test
    fun failedReceiptIsRetryableOnceAndSuccessClearsPendingItem() = runTest {
        val queue = CallReceiptRetries()
        val receipt = CallReceipt(Uuid.random(), 1L, 2L, CallReceiptStatus.COMPLETED, emptyList())
        val item = PendingCallReceipt(VoiceConversationOrigin("chat", "assistant", 1L), receipt)
        assertFalse(queue.save(item) { false })
        assertFalse(queue.save(item) { error("write failed") })
        assertEquals(listOf(item), queue.pending.value)
        assertTrue(queue.take(item))
        assertFalse(queue.take(item))
        assertTrue(
            queue.save(item) {
                delay(200)
                true
            },
        )
        assertTrue(queue.pending.value.isEmpty())
    }

    @Test
    fun stableRowReadsTheLastStreamUpdate() {
        var message = UIMessage(role = MessageRole.ASSISTANT, content = "", createdAt = 1L)
        var spoken = ""
        val action = speechAction({ message }) { id, text ->
            assertEquals(message.id, id)
            spoken = text
        }
        message = message.copy(content = "early")
        message = message.copy(content = "early and final")
        action()
        assertEquals("early and final", spoken)
    }
}
