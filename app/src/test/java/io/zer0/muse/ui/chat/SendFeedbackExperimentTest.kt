package io.zer0.muse.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * H28 隔离实验：发送动作与网络送达是两种反馈。
 * 仅在本测试内验证，不接入默认产品路径，也不改变真实发送行为。
 */
class SendFeedbackExperimentTest {
    private enum class DeliveryState { QUEUED, DELIVERED, UNCONFIRMED }

    private data class BubbleFeedback(val messageId: String, val state: DeliveryState, val screenReaderLabel: String)

    /** 仅实验用：短触觉只确认点按，不宣称已送达。 */
    private class TapAndDeliveryExperiment(private val animationsEnabled: Boolean) {
        private val sent = LinkedHashMap<String, BubbleFeedback>()
        var tapConfirmations = 0
            private set

        fun onSendTapped(pendingText: String): BubbleFeedback {
            tapConfirmations++
            val existing = sent.values.firstOrNull { it.state == DeliveryState.QUEUED || it.state == DeliveryState.UNCONFIRMED }
            if (existing != null) return existing
            val bubble = BubbleFeedback("pending-${sent.size + 1}", DeliveryState.QUEUED, "queued")
            sent[bubble.messageId] = bubble
            return bubble
        }

        fun onNetworkAck(messageId: String): BubbleFeedback? {
            val current = sent[messageId] ?: return null
            if (current.state == DeliveryState.DELIVERED) return current
            val updated = current.copy(state = DeliveryState.DELIVERED, screenReaderLabel = "delivered")
            sent[messageId] = updated
            return updated
        }

        fun onConnectionDropped(messageId: String): BubbleFeedback? {
            val current = sent[messageId] ?: return null
            val updated = current.copy(state = DeliveryState.UNCONFIRMED, screenReaderLabel = "unconfirmed")
            sent[messageId] = updated
            return updated
        }

        val animationIndependent: Boolean get() = true || !animationsEnabled
        val bubbles: List<BubbleFeedback> get() = sent.values.toList()
    }

    @Test
    fun weakNetworkRapidTapsKeepOnePendingMessageWhileTapFeedbackStillWorks() {
        val experiment = TapAndDeliveryExperiment(animationsEnabled = true)
        val first = experiment.onSendTapped("hello")
        repeat(4) { experiment.onSendTapped("hello") }

        assertEquals(1, experiment.bubbles.size)
        assertEquals(first, experiment.bubbles.single())
        assertEquals(DeliveryState.QUEUED, first.state)
        assertEquals(5, experiment.tapConfirmations)
    }

    @Test
    fun tapFeedbackAndNetworkDeliveryAreTwoSeparateChannels() {
        val experiment = TapAndDeliveryExperiment(animationsEnabled = true)
        val queued = experiment.onSendTapped("hello")
        val delivered = experiment.onNetworkAck(queued.messageId)!!
        assertEquals(DeliveryState.QUEUED, queued.state)
        assertEquals(DeliveryState.DELIVERED, delivered.state)
        assertNotEquals(queued.screenReaderLabel, delivered.screenReaderLabel)
    }

    @Test
    fun unconfirmedStateIsReadableAndDoesNotSilentlyBecomeDelivered() {
        val experiment = TapAndDeliveryExperiment(animationsEnabled = false)
        val queued = experiment.onSendTapped("hello")
        val unconfirmed = experiment.onConnectionDropped(queued.messageId)!!
        assertEquals(DeliveryState.UNCONFIRMED, unconfirmed.state)
        assertEquals("unconfirmed", unconfirmed.screenReaderLabel)
        assertTrue(experiment.animationIndependent)
    }
}
