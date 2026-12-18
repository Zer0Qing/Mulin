package io.zer0.ai.decorator

import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.ChatRequest
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.Provider
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.UIMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * 供应商级共享限流回归：同一 provider ID 的多个装饰器（配置切换、凭证轮换、跨模型、诊断探测）
 * 共用同一个 [ProviderRateLimitGate]，在途计数与 RPM 窗口按供应商累计；
 * 探针请求（healthCheck/listModels）同样计入门控，且等待取消不占名额、积压不突发。
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ProviderRateLimitGateSharingTest {

    private class GateProbe {
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        val completed = AtomicInteger(0)

        fun enter() {
            val current = active.incrementAndGet()
            var previous = maxActive.get()
            while (current > previous && !maxActive.compareAndSet(previous, current)) {
                previous = maxActive.get()
            }
        }

        fun exit() {
            active.decrementAndGet()
        }
    }

    private class FakeProvider(
        private val probe: GateProbe,
        private val block: suspend () -> Unit = {},
    ) : Provider {
        override val id: String = "gate-test"
        override val displayName: String = "Gate Test"
        val listModelsCalls = AtomicInteger(0)
        val completed = AtomicInteger(0)

        override suspend fun completeText(request: ChatRequest): ChatCompletion {
            probe.enter()
            try {
                block()
                probe.completed.incrementAndGet()
                completed.incrementAndGet()
                return ChatCompletion(text = "ok")
            } finally {
                probe.exit()
            }
        }

        override suspend fun listModels(config: ProviderConfig): List<Model> {
            probe.enter()
            try {
                block()
                listModelsCalls.incrementAndGet()
                return listOf(Model(id = "probe-model", providerId = config.id))
            } finally {
                probe.exit()
            }
        }

        override fun streamChat(request: ChatRequest): Flow<ChatStreamEvent> = flow {
            probe.enter()
            try {
                emit(ChatStreamEvent.ContentDelta("first"))
                block()
                probe.completed.incrementAndGet()
                emit(ChatStreamEvent.Done())
            } finally {
                probe.exit()
            }
        }
    }

    private fun request(): ChatRequest = ChatRequest(
        messages = listOf(UIMessage(role = MessageRole.USER, content = "hi")),
        model = Model(id = "m", name = "M", providerId = "gate-test"),
    )

    @Test
    fun `decorators on the same gate share one concurrency budget`() = runTest {
        val probe = GateProbe()
        val gate = ProviderRateLimitGate()
        val first = RateLimitDecorator(FakeProvider(probe) { delay(100) }, 0, 1, gate)
        val second = RateLimitDecorator(FakeProvider(probe) { delay(100) }, 0, 1, gate)

        listOf(
            async { first.completeText(request()) },
            async { second.completeText(request()) },
            async { first.completeText(request()) },
            async { second.completeText(request()) },
        ).awaitAll()

        assertEquals(4, probe.completed.get())
        assertEquals(1, probe.maxActive.get())
        assertEquals(0, gate.activeCount())
    }

    @Test
    fun `streams on the same gate share one concurrency budget`() = runTest {
        val probe = GateProbe()
        val gate = ProviderRateLimitGate()
        val first = RateLimitDecorator(FakeProvider(probe) { delay(100) }, 0, 1, gate)
        val second = RateLimitDecorator(FakeProvider(probe) { delay(100) }, 0, 1, gate)

        listOf(
            async { first.streamChat(request()).toList() },
            async { second.streamChat(request()).toList() },
            async { first.completeText(request()) },
        ).awaitAll()

        assertEquals(3, probe.completed.get())
        assertEquals(1, probe.maxActive.get())
        assertEquals(0, gate.activeCount())
    }

    @Test
    fun `different provider gates do not share concurrency`() = runTest {
        val probe = GateProbe()
        val first = RateLimitDecorator(FakeProvider(probe) { delay(100) }, 0, 1, ProviderRateLimitGate())
        val second = RateLimitDecorator(FakeProvider(probe) { delay(100) }, 0, 1, ProviderRateLimitGate())

        listOf(
            async { first.completeText(request()) },
            async { second.completeText(request()) },
        ).awaitAll()

        assertEquals(2, probe.completed.get())
        assertEquals(2, probe.maxActive.get())
    }

    @Test
    fun `config switch to a higher limit admits new request without waiting for in-flight`() = runTest {
        val probe = GateProbe()
        val gate = ProviderRateLimitGate()
        val release = CompletableDeferred<Unit>()
        val older = RateLimitDecorator(FakeProvider(probe) { release.await() }, 0, 1, gate)
        val inFlight = async { older.completeText(request()) }
        runCurrent()
        assertEquals(1, gate.activeCount())

        val newer = RateLimitDecorator(FakeProvider(probe), 0, 2, gate)
        val next = async { newer.completeText(request()) }
        runCurrent()
        assertTrue(next.isCompleted)
        assertEquals(2, probe.maxActive.get())

        release.complete(Unit)
        runCurrent()
        assertTrue(inFlight.isCompleted)
        assertEquals(2, probe.completed.get())
        assertEquals(0, gate.activeCount())
    }

    @Test
    fun `config switch to a lower limit queues new request until in-flight releases`() = runTest {
        val probe = GateProbe()
        val gate = ProviderRateLimitGate()
        val releaseA = CompletableDeferred<Unit>()
        val releaseB = CompletableDeferred<Unit>()
        val olderA = RateLimitDecorator(FakeProvider(probe) { releaseA.await() }, 0, 2, gate)
        val olderB = RateLimitDecorator(FakeProvider(probe) { releaseB.await() }, 0, 2, gate)
        val a = async { olderA.completeText(request()) }
        val b = async { olderB.completeText(request()) }
        runCurrent()
        assertEquals(2, gate.activeCount())

        val stricter = RateLimitDecorator(FakeProvider(probe), 0, 1, gate)
        val c = async { stricter.completeText(request()) }
        runCurrent()
        assertFalse(c.isCompleted)
        assertEquals(2, gate.activeCount())

        releaseA.complete(Unit)
        runCurrent()
        assertTrue(a.isCompleted)
        assertFalse(c.isCompleted)
        assertEquals(1, gate.activeCount())

        releaseB.complete(Unit)
        runCurrent()
        assertTrue(b.isCompleted)
        assertTrue(c.isCompleted)
        assertEquals(0, gate.activeCount())
        assertEquals(3, probe.completed.get())
    }

    @Test
    fun `zero limits stay unlimited on a shared gate`() = runTest {
        val probe = GateProbe()
        val gate = ProviderRateLimitGate()
        val release = CompletableDeferred<Unit>()
        val limited = RateLimitDecorator(FakeProvider(probe) { release.await() }, 0, 1, gate)
        val inFlight = async { limited.completeText(request()) }
        runCurrent()
        assertEquals(1, gate.activeCount())

        val unlimited = RateLimitDecorator(FakeProvider(probe), 0, 0, gate)
        val bypass = async { unlimited.completeText(request()) }
        runCurrent()
        assertTrue(bypass.isCompleted)
        assertEquals(1, gate.activeCount())

        release.complete(Unit)
        runCurrent()
        assertTrue(inFlight.isCompleted)
        assertEquals(0, gate.activeCount())
        assertEquals(2, probe.completed.get())
    }

    @Test
    fun `cancelling an in-flight request releases its shared slot`() = runTest {
        val probe = GateProbe()
        val gate = ProviderRateLimitGate()
        val release = CompletableDeferred<Unit>()
        val holding = RateLimitDecorator(FakeProvider(probe) { release.await() }, 0, 1, gate)
        val inFlight = launch { holding.completeText(request()) }
        runCurrent()
        assertEquals(1, gate.activeCount())
        assertEquals(1, probe.active.get())

        inFlight.cancelAndJoin()
        assertEquals(0, gate.activeCount())
        assertEquals(0, probe.active.get())

        val next = RateLimitDecorator(FakeProvider(probe), 0, 1, gate)
        assertEquals("ok", withTimeout(1_000) { next.completeText(request()) }.text)
        assertEquals(0, gate.activeCount())
    }

    @Test
    fun `cancelling a waiting request does not consume the shared slot`() = runTest {
        val probe = GateProbe()
        val gate = ProviderRateLimitGate()
        val release = CompletableDeferred<Unit>()
        val holding = RateLimitDecorator(FakeProvider(probe) { release.await() }, 0, 1, gate)
        val inFlight = async { holding.completeText(request()) }
        runCurrent()

        val waiter = RateLimitDecorator(FakeProvider(probe), 0, 1, gate)
        val waiting = launch { waiter.completeText(request()) }
        runCurrent()
        assertFalse(waiting.isCompleted)
        waiting.cancelAndJoin()
        assertEquals(1, gate.activeCount())

        release.complete(Unit)
        runCurrent()
        assertTrue(inFlight.isCompleted)
        assertEquals(0, gate.activeCount())

        assertEquals("ok", withTimeout(1_000) { waiter.completeText(request()) }.text)
        assertEquals(0, gate.activeCount())
    }

    @Test
    fun `cancelling a collected stream releases the shared slot`() = runTest {
        val probe = GateProbe()
        val gate = ProviderRateLimitGate()
        val streamHold = CompletableDeferred<Unit>()
        val streaming = RateLimitDecorator(FakeProvider(probe) { streamHold.await() }, 0, 1, gate)
        val started = CompletableDeferred<Unit>()
        val job = launch {
            streaming.streamChat(request()).collect { event ->
                if (event is ChatStreamEvent.ContentDelta) started.complete(Unit)
            }
        }
        runCurrent()
        assertTrue(started.isCompleted)
        assertEquals(1, gate.activeCount())
        assertEquals(1, probe.active.get())

        job.cancelAndJoin()
        assertEquals(0, gate.activeCount())
        assertEquals(0, probe.active.get())

        val next = RateLimitDecorator(FakeProvider(probe), 0, 1, gate)
        val events = withTimeout(1_000) { next.streamChat(request()).toList() }
        assertTrue(events.any { it is ChatStreamEvent.Done })
        assertEquals(0, gate.activeCount())
    }

    @Test
    fun `rpm window is shared across decorators on the same gate`() = runTest {
        val probe = GateProbe()
        val gate = ProviderRateLimitGate(clock = { testScheduler.currentTime })
        val first = RateLimitDecorator(FakeProvider(probe), 2, 0, gate)
        val second = RateLimitDecorator(FakeProvider(probe), 2, 0, gate)

        first.completeText(request())
        second.completeText(request())
        assertEquals(0L, testScheduler.currentTime)

        val third = async { second.completeText(request()) }
        runCurrent()
        assertFalse(third.isCompleted)

        advanceTimeBy(60_000L)
        runCurrent()
        assertTrue(third.isCompleted)
        assertEquals(60_000L, testScheduler.currentTime)
        assertEquals(3, probe.completed.get())
    }

    @Test
    fun `config switch updates the shared rpm limit`() = runTest {
        val probe = GateProbe()
        val gate = ProviderRateLimitGate(clock = { testScheduler.currentTime })
        val limited = RateLimitDecorator(FakeProvider(probe), 2, 0, gate)
        limited.completeText(request())
        limited.completeText(request())

        val raised = RateLimitDecorator(FakeProvider(probe), 3, 0, gate)
        assertEquals("ok", withTimeout(1_000) { raised.completeText(request()) }.text)
        assertEquals(0L, testScheduler.currentTime)

        val unlimited = RateLimitDecorator(FakeProvider(probe), 0, 0, gate)
        assertEquals("ok", withTimeout(1_000) { unlimited.completeText(request()) }.text)
        assertEquals(0L, testScheduler.currentTime)

        val restored = RateLimitDecorator(FakeProvider(probe), 2, 0, gate)
        val blocked = async { restored.completeText(request()) }
        runCurrent()
        assertFalse(blocked.isCompleted)
        advanceTimeBy(60_000L)
        runCurrent()
        assertTrue(blocked.isCompleted)
        assertEquals(5, probe.completed.get())
    }

    @Test
    fun `healthCheck and listModels share the provider gate with chat requests`() = runBlocking {
        // 健康检查切换到真实 IO 线程，虚拟时钟会在该线程返回之前触发超时。
        val probe = GateProbe()
        val gate = ProviderRateLimitGate()
        val release = CompletableDeferred<Unit>()
        val holder = RateLimitDecorator(FakeProvider(probe) { release.await() }, 0, 1, gate)
        val chat = async(start = CoroutineStart.UNDISPATCHED) { holder.completeText(request()) }
        assertEquals(1, gate.activeCount())

        val backend = FakeProvider(probe)
        val switched = RateLimitDecorator(backend, 0, 1, gate)
        val health = async(start = CoroutineStart.UNDISPATCHED) { switched.healthCheck(Model(id = "m", name = "M", providerId = "gate-test")) }
        val listing = async(start = CoroutineStart.UNDISPATCHED) { switched.listModels(ProviderConfig(id = "gate-test", displayName = "Gate Test")) }
        assertFalse(health.isCompleted)
        assertFalse(listing.isCompleted)
        assertEquals(0, backend.completed.get())
        assertEquals(0, backend.listModelsCalls.get())

        release.complete(Unit)
        withTimeout(1_000) { chat.join(); health.join(); listing.join() }
        assertTrue(health.isCompleted)
        assertTrue(listing.isCompleted)
        assertTrue(health.await().success)
        assertEquals(listOf("probe-model"), listing.await().map { it.id })
        assertEquals(1, backend.completed.get())
        assertEquals(1, backend.listModelsCalls.get())
        assertEquals(0, gate.activeCount())
        assertEquals(1, probe.maxActive.get())
        assertTrue(chat.isCompleted)
    }

    @Test
    fun `healthCheck occupies the shared gate exactly once`() = runBlocking {
        val probe = GateProbe()
        val clockReads = AtomicInteger(0)
        val gate = ProviderRateLimitGate(clock = { clockReads.incrementAndGet(); 0L })
        val backend = FakeProvider(probe)
        val decorator = RateLimitDecorator(backend, requestLimitPerMinute = 2, maxConcurrentRequests = 1, gate = gate)
        val model = Model(id = "m", name = "M", providerId = "gate-test")

        val first = withTimeout(1_000) { decorator.healthCheck(model) }
        val second = withTimeout(1_000) { decorator.healthCheck(model) }

        assertTrue(first.success)
        assertTrue(second.success)
        assertEquals(2, backend.completed.get())
        assertEquals(2, clockReads.get())
        assertEquals(0, gate.activeCount())
        assertEquals(1, probe.maxActive.get())
    }

    @Test
    fun `listModels occupies the shared gate exactly once`() = runTest {
        val probe = GateProbe()
        val gate = ProviderRateLimitGate(clock = { testScheduler.currentTime })
        val backend = FakeProvider(probe)
        val decorator = RateLimitDecorator(backend, requestLimitPerMinute = 2, maxConcurrentRequests = 1, gate = gate)
        val config = ProviderConfig(id = "gate-test", displayName = "Gate Test")

        val first = withTimeout(1_000) { decorator.listModels(config) }
        val second = withTimeout(1_000) { decorator.listModels(config) }

        assertEquals(listOf("probe-model"), first.map { it.id })
        assertEquals(1, second.size)
        assertEquals(2, backend.listModelsCalls.get())
        assertEquals(0L, testScheduler.currentTime)
        assertEquals(0, gate.activeCount())
    }

    @Test
    fun `cancelling a request waiting on concurrency does not consume RPM`() = runTest {
        val probe = GateProbe()
        val gate = ProviderRateLimitGate(clock = { testScheduler.currentTime })
        val release = CompletableDeferred<Unit>()
        val holder = RateLimitDecorator(FakeProvider(probe) { release.await() }, 0, 1, gate)
        val chat = async { holder.completeText(request()) }
        runCurrent()
        assertEquals(1, gate.activeCount())

        val waiter = RateLimitDecorator(FakeProvider(probe), 1, 1, gate)
        val waiting = launch { waiter.completeText(request()) }
        runCurrent()
        assertFalse(waiting.isCompleted)
        waiting.cancelAndJoin()
        assertEquals(1, gate.activeCount())

        release.complete(Unit)
        runCurrent()
        assertTrue(chat.isCompleted)
        assertEquals(0, gate.activeCount())

        val next = RateLimitDecorator(FakeProvider(probe), 1, 1, gate)
        assertEquals("ok", withTimeout(1_000) { next.completeText(request()) }.text)
        assertEquals(0L, testScheduler.currentTime)
        assertEquals(0, gate.activeCount())
    }

    @Test
    fun `cancelling a request waiting on RPM releases its concurrency slot`() = runTest {
        val probe = GateProbe()
        val gate = ProviderRateLimitGate(clock = { testScheduler.currentTime })
        val first = RateLimitDecorator(FakeProvider(probe), 1, 1, gate)
        assertEquals("ok", first.completeText(request()).text)
        assertEquals(0, gate.activeCount())

        val second = RateLimitDecorator(FakeProvider(probe), 1, 1, gate)
        val waiting = launch { second.completeText(request()) }
        runCurrent()
        assertEquals(1, gate.activeCount())
        assertEquals(0, probe.active.get())

        waiting.cancelAndJoin()
        assertEquals(0, gate.activeCount())

        val third = RateLimitDecorator(FakeProvider(probe), 1, 1, gate)
        val pending = async { third.completeText(request()) }
        runCurrent()
        assertFalse(pending.isCompleted)
        advanceTimeBy(60_000L)
        runCurrent()
        assertTrue(pending.isCompleted)
        assertEquals(60_000L, testScheduler.currentTime)
        assertEquals(0, gate.activeCount())
    }

    @Test
    fun `backlog drains at RPM pace after concurrency frees`() = runTest {
        val probe = GateProbe()
        val gate = ProviderRateLimitGate(clock = { testScheduler.currentTime })
        val holder = RateLimitDecorator(FakeProvider(probe) { delay(50_000) }, 0, 1, gate)
        val held = async { holder.completeText(request()) }
        runCurrent()

        val queued = listOf(1, 2).map {
            async {
                RateLimitDecorator(FakeProvider(probe), 2, 1, gate).completeText(request())
            }
        }
        runCurrent()
        assertEquals(1, gate.activeCount())

        advanceTimeBy(50_000L)
        runCurrent()
        assertTrue(held.isCompleted)
        assertTrue(queued[0].isCompleted)
        assertTrue(queued[1].isCompleted)
        assertEquals(3, probe.completed.get())

        val next = RateLimitDecorator(FakeProvider(probe), 2, 1, gate)
        val blocked = async { next.completeText(request()) }
        runCurrent()
        assertFalse(blocked.isCompleted)

        advanceTimeBy(60_000L)
        runCurrent()
        assertTrue(blocked.isCompleted)
        assertEquals(110_000L, testScheduler.currentTime)
        assertEquals(4, probe.completed.get())
        assertEquals(0, gate.activeCount())
    }
}
