package io.zer0.muse.data.media

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Synthetic checks for the cancellable paid-submission limiter. */
class MediaGenerationLimiterTest {

    @Test
    fun globalAndPerProviderPeaksStayWithinLimits() = runBlocking {
        val limiter = MediaGenerationLimiter(maxActive = 4, maxPerProvider = 2)
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val activeByProvider = ConcurrentHashMap<String, AtomicInteger>()
        val peakByProvider = ConcurrentHashMap<String, AtomicInteger>()
        val started = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        val jobs = (0 until 10).map { index ->
            val providerId = "p${index % 5}"
            launch(Dispatchers.Default) {
                limiter.withPermit(providerId) {
                    val now = active.incrementAndGet()
                    peak.updateAndGet { maxOf(it, now) }
                    val current = activeByProvider.computeIfAbsent(providerId) { AtomicInteger() }.incrementAndGet()
                    peakByProvider.computeIfAbsent(providerId) { AtomicInteger() }.updateAndGet { maxOf(it, current) }
                    started.incrementAndGet()
                    try {
                        gate.await()
                    } finally {
                        active.decrementAndGet()
                        activeByProvider.getValue(providerId).decrementAndGet()
                    }
                }
            }
        }
        withTimeout(5_000) {
            while (started.get() < 4) delay(10)
        }
        delay(150)
        assertEquals(4, started.get())
        assertTrue(peak.get() <= 4)
        assertTrue(peakByProvider.values.all { it.get() <= 2 })
        gate.complete(Unit)
        withTimeout(5_000) { jobs.forEach { it.join() } }
        assertTrue(peak.get() <= 4)
        assertTrue(peakByProvider.values.all { it.get() <= 2 })
        assertEquals(10, started.get())
    }

    @Test
    fun saturatedProviderQueueDoesNotBlockAnotherProvider() = runBlocking {
        val limiter = MediaGenerationLimiter(maxActive = 4, maxPerProvider = 2)
        val release = CompletableDeferred<Unit>()
        val started = Channel<String>(Channel.UNLIMITED)
        val queuedStarted = AtomicInteger()
        val blockers = List(2) {
            launch(Dispatchers.Default) {
                limiter.withPermit("p_full") {
                    started.send("p_full")
                    release.await()
                }
            }
        }
        withTimeout(5_000) { repeat(2) { assertEquals("p_full", started.receive()) } }
        val queued = List(3) {
            launch(Dispatchers.Default) {
                limiter.withPermit("p_full") {
                    queuedStarted.incrementAndGet()
                    release.await()
                }
            }
        }
        delay(150)
        assertEquals(0, queuedStarted.get())
        val other = async(Dispatchers.Default) { limiter.withPermit("p_other") { "entered" } }
        assertEquals("entered", withTimeout(5_000) { other.await() })
        assertEquals(0, queuedStarted.get())
        release.complete(Unit)
        withTimeout(5_000) { (blockers + queued).forEach { it.join() } }
        assertEquals(3, queuedStarted.get())
    }

    @Test
    fun cancelledWaiterNeverRunsBlockAndLeaksNoPermit() = runBlocking {
        val limiter = MediaGenerationLimiter(maxActive = 4, maxPerProvider = 2)
        val release = CompletableDeferred<Unit>()
        val started = Channel<Unit>(Channel.UNLIMITED)
        val ran = AtomicInteger()
        val blockers = List(2) {
            launch(Dispatchers.Default) {
                limiter.withPermit("p_same") {
                    started.send(Unit)
                    release.await()
                }
            }
        }
        withTimeout(5_000) { repeat(2) { started.receive() } }
        val waiter = launch(Dispatchers.Default) {
            limiter.withPermit("p_same") { ran.incrementAndGet() }
        }
        delay(150)
        waiter.cancelAndJoin()
        release.complete(Unit)
        withTimeout(5_000) { blockers.forEach { it.join() } }
        assertEquals(0, ran.get())
        // 两个在途完成后，同名服务商仍可并发两个，说明取消的等待者没有泄漏或吞掉许可。
        val gate = CompletableDeferred<Unit>()
        val active = AtomicInteger()
        val again = List(2) {
            launch(Dispatchers.Default) {
                limiter.withPermit("p_same") {
                    active.incrementAndGet()
                    gate.await()
                }
            }
        }
        withTimeout(5_000) {
            while (active.get() < 2) delay(10)
        }
        gate.complete(Unit)
        withTimeout(5_000) { again.forEach { it.join() } }
        val results = List(2) { async(Dispatchers.Default) { limiter.withPermit("p_same") { 1 } } }.awaitAll()
        assertEquals(listOf(1, 1), results)
        assertEquals(0, ran.get())
    }
}
