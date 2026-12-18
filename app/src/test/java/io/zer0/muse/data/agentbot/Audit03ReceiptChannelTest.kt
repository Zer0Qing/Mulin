package io.zer0.muse.data.agentbot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class Audit03ReceiptChannelTest {

    private val identity = BotTaskReceiptIdentity("bot-a", "session-a", "task-a", "run-a")

    @Test
    fun `same receipt delivery claims each channel once and survives restart`() {
        val saved = mutableSetOf<String>()
        val ledger = BotReceiptChannelLedger(persist = { saved.clear(); saved += it })
        assertTrue(ledger.claim(identity, BotReceiptChannel.NOTIFICATION))
        assertFalse(ledger.claim(identity, BotReceiptChannel.NOTIFICATION))
        assertTrue(ledger.claim(identity, BotReceiptChannel.BUBBLE))
        assertTrue(ledger.claim(identity, BotReceiptChannel.VOICE))
        assertTrue(ledger.claim(identity, BotReceiptChannel.DELIVERY_FACT))
        assertTrue(ledger.hasClaimed(identity, BotReceiptChannel.VOICE))
        assertTrue(saved.isNotEmpty())

        val restarted = BotReceiptChannelLedger(initialKeys = saved)
        assertFalse(restarted.claim(identity, BotReceiptChannel.NOTIFICATION))
        assertFalse(restarted.claim(identity, BotReceiptChannel.VOICE))
        assertTrue(restarted.hasClaimed(identity, BotReceiptChannel.DELIVERY_FACT))
    }

    @Test
    fun `released channel can fire once after authorization returns`() {
        val ledger = BotReceiptChannelLedger()
        assertTrue(ledger.claim(identity, BotReceiptChannel.NOTIFICATION))
        assertFalse(ledger.claim(identity, BotReceiptChannel.NOTIFICATION))
        ledger.release(identity, BotReceiptChannel.NOTIFICATION)
        assertFalse(ledger.hasClaimed(identity, BotReceiptChannel.NOTIFICATION))
        assertTrue(ledger.claim(identity, BotReceiptChannel.NOTIFICATION))
        assertFalse(ledger.claim(identity, BotReceiptChannel.NOTIFICATION))
    }

    @Test
    fun `another run of the same task keeps its own channels`() {
        val ledger = BotReceiptChannelLedger()
        assertTrue(ledger.claim(identity, BotReceiptChannel.NOTIFICATION))
        val otherRun = identity.copy(runId = "run-b")
        assertTrue(ledger.claim(otherRun, BotReceiptChannel.NOTIFICATION))
        val otherTarget = identity.copy(deliveryTarget = BotReceiptDeliveryTarget.ExternalChannel("webhook", "group"))
        assertTrue(ledger.claim(otherTarget, BotReceiptChannel.NOTIFICATION))
        assertEquals(3, ledger.exportClaims().size)
    }

    @Test
    fun `concurrent claims and releases only let one caller fire`() {
        val ledger = BotReceiptChannelLedger()
        val workers = 8
        val start = CountDownLatch(1)
        val winners = AtomicInteger(0)
        val pool = Executors.newFixedThreadPool(workers)
        try {
            repeat(workers) {
                pool.submit {
                    start.await()
                    if (ledger.claim(identity, BotReceiptChannel.NOTIFICATION)) winners.incrementAndGet()
                }
            }
            start.countDown()
            pool.shutdown()
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        assertEquals(1, winners.get())
        // 撤权时退回记账，重新授权后仍只能响一次。
        ledger.release(identity, BotReceiptChannel.NOTIFICATION)
        assertTrue(ledger.claim(identity, BotReceiptChannel.NOTIFICATION))
        assertFalse(ledger.claim(identity, BotReceiptChannel.NOTIFICATION))
    }
}
