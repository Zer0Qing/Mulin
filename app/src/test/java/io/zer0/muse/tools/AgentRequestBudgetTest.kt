package io.zer0.muse.tools

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * 请求级预算：同一 root 共享预算、独立 root 互不累计、取消不计数、嵌套保留外层、重启恢复本地计数。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentRequestBudgetTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun queuedBackgroundTeamLeavesRoomForForegroundAndCountsOnlyDispatchedMembers() = runTest {
        val limiter = AgentConcurrencyLimiter(maxConcurrent = 2)
        val running = launch(BackgroundDelegation) {
            limiter.withRequest("async-team") {
                limiter.withMemberSlot { limiter.runMember { awaitCancellation() } }
            }
        }
        runCurrent()
        val queued = launch(BackgroundDelegation) {
            limiter.withRequest("async-team") { limiter.runMember { error("Background reservation bypassed") } }
        }
        runCurrent()
        assertEquals(1, limiter.activeCount)
        limiter.withRequest("interactive") { limiter.runMember { assertEquals(2, limiter.activeCount) } }
        queued.cancelAndJoin()
        running.cancelAndJoin()
        assertEquals(1, limiter.requestDispatchCount("async-team"))
        assertEquals(0, limiter.activeCount)
    }

    @Test
    fun `三百独立请求全部完成且不受进程总额限制`() = runTest {
        val limiter = AgentConcurrencyLimiter(maxConcurrent = 8)
        val completed = AtomicInteger(0)
        coroutineScope {
            repeat(300) { index ->
                launch {
                    limiter.withRequest("request-$index") {
                        limiter.runMember { completed.incrementAndGet() }
                    }
                }
            }
        }
        assertEquals(300, completed.get())
        assertEquals(0, limiter.activeCount)
        // 无上下文的旧调用也不沿用进程总额：超过 200 次仍能完成
        repeat(250) {
            assertEquals("ok", limiter.run { "ok" })
        }
        assertEquals(0, limiter.activeCount)
    }

    @Test
    fun `同一 root 最多派发 200 次`() = runTest {
        val limiter = AgentConcurrencyLimiter()
        limiter.withRequest("same-root") {
            repeat(AgentConcurrencyLimiter.DEFAULT_MAX_TOTAL) {
                limiter.runMember { }
            }
            val failure = runCatching { limiter.runMember { } }.exceptionOrNull()
            assertNotNull("超过同一 root 上限必须拒绝", failure)
            assertTrue(
                "拒绝原因应包含上限说明: ${failure?.message}",
                failure is IllegalStateException && failure.message?.contains("上限") == true,
            )
        }
        assertEquals(AgentConcurrencyLimiter.DEFAULT_MAX_TOTAL, limiter.requestDispatchCount("same-root"))
        assertEquals(0, limiter.activeCount)
    }

    @Test
    fun `取消排队的等待不计数且槽位归还`() = runTest {
        val limiter = AgentConcurrencyLimiter(maxConcurrent = 1)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = launch {
            limiter.withRequest("root") {
                limiter.runMember {
                    started.complete(Unit)
                    release.await()
                }
            }
        }
        started.await()
        val waiter = launch {
            limiter.withRequest("root") {
                limiter.runMember { }
            }
        }
        runCurrent()
        advanceTimeBy(250)
        runCurrent()
        assertEquals("排队中的等待尚未计入派发预算", 1, limiter.requestDispatchCount("root"))
        waiter.cancelAndJoin()
        assertEquals("排队取消不得计数", 1, limiter.requestDispatchCount("root"))
        assertEquals(1, limiter.activeCount)

        release.complete(Unit)
        holder.join()
        assertEquals("取消与结束后槽位必须归还", 0, limiter.activeCount)

        val next = withTimeout(2_000L) {
            limiter.withRequest("root") { limiter.runMember { "ok" } }
        }
        assertEquals("ok", next)
        assertEquals(0, limiter.activeCount)
    }

    @Test
    fun `块内异常与取消都会归还槽位`() = runTest {
        val limiter = AgentConcurrencyLimiter(maxConcurrent = 1)
        val failed = runCatching {
            limiter.withRequest("root") {
                limiter.runMember<Unit> { throw IllegalStateException("boom") }
            }
        }
        assertTrue("异常要原样传出去", failed.isFailure)
        assertEquals("抛异常不能漏槽位", 0, limiter.activeCount)

        val entered = CompletableDeferred<Unit>()
        val job = launch {
            limiter.withRequest("root") {
                limiter.runMember<Unit> {
                    entered.complete(Unit)
                    awaitCancellation()
                }
            }
        }
        entered.await()
        job.cancelAndJoin()
        assertEquals("取消执行不能漏槽位", 0, limiter.activeCount)

        val ok = withTimeout(2_000L) {
            limiter.withRequest("root") { limiter.runMember { "ok" } }
        }
        assertEquals("ok", ok)
        assertEquals(0, limiter.activeCount)
    }

    @Test
    fun `嵌套 withRequest 保留外层预算与 root`() = runTest {
        val limiter = AgentConcurrencyLimiter()
        limiter.withRequest("outer", tokenLimit = 100) {
            limiter.accountTokens(30)
            limiter.withRequest("inner", tokenLimit = 1) {
                limiter.accountTokens(20)
                limiter.runMember { }
            }
        }
        assertEquals("嵌套消耗记到外层 root", 50, limiter.requestTokensSpent("outer"))
        assertEquals("嵌套派发记到外层 root", 1, limiter.requestDispatchCount("outer"))
        assertEquals("内层 root 不得新建预算", 0, limiter.requestTokensSpent("inner"))
        assertEquals("内层 root 不得新建预算", 0, limiter.requestDispatchCount("inner"))
    }

    @Test
    fun `token 预算耗尽后拒绝新的成员派发但允许记录消耗`() = runTest {
        val limiter = AgentConcurrencyLimiter()
        limiter.withRequest("limited", tokenLimit = 10) {
            limiter.accountTokens(6)
            limiter.runMember { }
            limiter.accountTokens(4)
            val failure = runCatching { limiter.runMember { } }.exceptionOrNull()
            assertNotNull(failure)
            assertTrue(
                "拒绝原因应说明 token 预算: ${failure?.message}",
                failure is IllegalStateException && failure.message?.contains("token") == true,
            )
        }
        assertEquals(10, limiter.requestTokensSpent("limited"))
        assertEquals(1, limiter.requestDispatchCount("limited"))
        assertEquals(0, limiter.activeCount)
    }

    @Test
    fun `无上下文记账不进入任何 root 也不沿用进程总额`() = runTest {
        val limiter = AgentConcurrencyLimiter(maxTotal = 3)
        repeat(3) {
            limiter.run { limiter.accountTokens(50) }
        }
        val failure = runCatching { limiter.run { } }.exceptionOrNull()
        assertNotNull("显式 maxTotal 仍是进程级兜底", failure)
        assertTrue(failure is IllegalStateException && failure.message?.contains("上限") == true)
        assertEquals(0, limiter.requestTokensSpent("ephemeral"))
    }

    @Test
    fun `外层已持有槽位时 runMember 不重复占槽`() = runTest {
        val limiter = AgentConcurrencyLimiter(maxConcurrent = 1)
        val nested = withTimeout(2_000L) {
            limiter.withRequest("root") {
                limiter.run {
                    limiter.runMember {
                        limiter.runMember { "nested" }
                    }
                }
            }
        }
        assertEquals("nested", nested)
        assertEquals(0, limiter.activeCount)
        assertEquals("外层 run 与两次成员调用都计入同一 root", 3, limiter.requestDispatchCount("root"))

        val gate = BotGoalDispatchGate(awaitPermit = { true }, mayDispatch = { true })
        val goalMember = withTimeout(2_000L) {
            limiter.withRequest("goal-root") {
                gate.run(limiter) {
                    limiter.runMember { "member" }
                }
            }
        }
        assertEquals("member", goalMember)
        assertEquals(0, limiter.activeCount)
    }

    @Test
    fun `后台最多占用非预留槽位且前台始终可用`() = runTest {
        val limiter = AgentConcurrencyLimiter(maxConcurrent = 2)
        val backgroundStarted = AtomicInteger(0)
        val release = CompletableDeferred<Unit>()
        val jobs = List(2) {
            launch {
                limiter.runAsBackground {
                    backgroundStarted.incrementAndGet()
                    release.await()
                }
            }
        }
        runCurrent()
        advanceTimeBy(250)
        runCurrent()
        assertEquals("后台只能占用 maxConcurrent - reservedForForeground", 1, backgroundStarted.get())
        val foreground = async {
            limiter.withRequest("foreground") { limiter.runMember { "fg" } }
        }
        assertEquals("fg", withTimeout(1_000L) { foreground.await() })
        assertEquals("后台仍不能占用预留槽", 1, backgroundStarted.get())
        release.complete(Unit)
        jobs.forEach { it.join() }
        assertEquals(0, limiter.activeCount)
    }

    @Test
    fun `withMemberSlot 只持槽不计数且内部 runMember 只计一次`() = runTest {
        val limiter = AgentConcurrencyLimiter(maxConcurrent = 2)
        limiter.withRequest("wf-root") {
            withTimeout(2_000L) {
                coroutineScope {
                    repeat(2) {
                        launch {
                            limiter.withMemberSlot {
                                limiter.runMember { }
                            }
                        }
                    }
                }
            }
        }
        assertEquals("并行成员路径每名成员只计一次", 2, limiter.requestDispatchCount("wf-root"))
        limiter.withRequest("slot-only") {
            limiter.withMemberSlot { }
            assertEquals("仅持槽不消耗派发预算", 0, limiter.requestDispatchCount("slot-only"))
        }
        assertEquals(0, limiter.activeCount)
    }

    @Test
    fun `同一 lease 的并行子协程不得逃逸槽位且嵌套不死锁`() = runTest {
        val limiter = AgentConcurrencyLimiter(maxConcurrent = 1)
        limiter.withRequest("root") {
            val activeMembers = AtomicInteger(0)
            val observedMax = AtomicInteger(0)
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            coroutineScope {
                val job = launch {
                    limiter.run {
                        coroutineScope {
                            launch {
                                limiter.runMember {
                                    val current = activeMembers.incrementAndGet()
                                    if (current > observedMax.get()) observedMax.set(current)
                                    started.complete(Unit)
                                    release.await()
                                    activeMembers.decrementAndGet()
                                }
                            }
                            launch {
                                limiter.runMember {
                                    val current = activeMembers.incrementAndGet()
                                    if (current > observedMax.get()) observedMax.set(current)
                                    activeMembers.decrementAndGet()
                                }
                            }
                        }
                    }
                }
                started.await()
                runCurrent()
                assertEquals("并行成员必须串行或另取槽位", 1, observedMax.get())
                assertFalse("第二个成员不得与第一个同时逃逸执行", job.isCompleted)
                release.complete(Unit)
                job.join()
            }
            assertEquals("外层 run 与两次成员调用各计一次", 3, limiter.requestDispatchCount("root"))
            assertEquals(0, limiter.activeCount)
        }
    }

    @Test
    fun `重启并发保存后以最新计数为准`() = runBlocking {
        val dir = temp.newFolder("concurrent_budget")
        val clock = AtomicLong(1_000_000L)
        val limiter = AgentConcurrencyLimiter(
            maxConcurrent = 32,
            requestBudget = AgentRequestBudget(dir, now = { clock.get() }, ttlMs = 60_000L),
        )
        val workers = 32
        limiter.withRequest("concurrent-root", tokenLimit = 10_000) {
            coroutineScope {
                repeat(workers) {
                    launch {
                        limiter.runMember { }
                        limiter.accountTokens(2)
                    }
                }
            }
        }
        assertEquals(workers, limiter.requestDispatchCount("concurrent-root"))
        assertEquals(workers * 2, limiter.requestTokensSpent("concurrent-root"))

        val restarted = AgentConcurrencyLimiter(
            requestBudget = AgentRequestBudget(dir, now = { clock.get() }, ttlMs = 60_000L),
        )
        restarted.withRequest("concurrent-root", tokenLimit = 10_000) {
            assertEquals(
                "并发保存不得用旧快照覆盖更新后的计数",
                workers,
                restarted.requestDispatchCount("concurrent-root"),
            )
            assertEquals(
                "并发保存不得用旧快照覆盖更新后的计数",
                workers * 2,
                restarted.requestTokensSpent("concurrent-root"),
            )
        }
    }

    @Test
    fun `退款与取消退款写入最新计数`() = runBlocking {
        val dir = temp.newFolder("refund_budget")
        val clock = AtomicLong(1_000_000L)
        val limiter = AgentConcurrencyLimiter(
            requestBudget = AgentRequestBudget(dir, now = { clock.get() }, ttlMs = 60_000L),
        )
        limiter.withRequest("refund-root") {
            val refuse: suspend () -> Boolean = { false }
            val refused = limiter.runWithGoalAdmission(refuse) { "never" }
            assertNull(refused)
        }
        limiter.withRequest("cancel-root") {
            val cancelled: suspend () -> Boolean = { throw CancellationException("cancelled before start") }
            coroutineScope {
                val job = launch {
                    limiter.runWithGoalAdmission(cancelled) { "never" }
                }
                job.join()
            }
        }
        assertEquals(0, limiter.requestDispatchCount("refund-root"))
        assertEquals(0, limiter.requestDispatchCount("cancel-root"))
        val files = dir.listFiles().orEmpty()
        assertEquals(2, files.size)
        assertTrue("退款后落盘计数必须回到 0", files.all { it.readText().split('\n').getOrNull(1)?.trim() == "0" })

        val restarted = AgentConcurrencyLimiter(
            requestBudget = AgentRequestBudget(dir, now = { clock.get() }, ttlMs = 60_000L),
        )
        restarted.withRequest("refund-root") { assertEquals(0, restarted.requestDispatchCount("refund-root")) }
        restarted.withRequest("cancel-root") { assertEquals(0, restarted.requestDispatchCount("cancel-root")) }
    }

    @Test
    fun `重启后使用稳定任务键和本地计数恢复预算`() = runBlocking {
        val dir = temp.newFolder("request_budget")
        val clock = AtomicLong(1_000_000L)
        val first = AgentConcurrencyLimiter(
            requestBudget = AgentRequestBudget(dir, now = { clock.get() }, ttlMs = 60_000L),
        )
        first.withRequest("stable-task-key", tokenLimit = 10) {
            first.runMember { }
            first.accountTokens(4)
        }

        // 模拟进程重启：新 limiter 只拿到同一存储目录，通过稳定任务键恢复本地计数
        val restarted = AgentConcurrencyLimiter(
            requestBudget = AgentRequestBudget(dir, now = { clock.get() }, ttlMs = 60_000L),
        )
        restarted.withRequest("stable-task-key", tokenLimit = 10) {
            restarted.runMember { }
            val over = runCatching { restarted.accountTokens(7) }.exceptionOrNull()
            assertNotNull("恢复后的 token 消耗应继续生效", over)
            assertTrue(over is IllegalStateException && over.message?.contains("token") == true)
            val denied = runCatching { restarted.runMember { } }.exceptionOrNull()
            assertNotNull("预算耗尽后应拒绝新的成员派发", denied)
            assertTrue(denied is IllegalStateException && denied.message?.contains("token") == true)
        }
        assertEquals(2, restarted.requestDispatchCount("stable-task-key"))
        assertEquals(11, restarted.requestTokensSpent("stable-task-key"))

        val files = dir.listFiles().orEmpty()
        assertEquals(1, files.size)
        val stored = files.single().readText()
        assertFalse("落盘内容不得包含原始任务键或消息", stored.contains("stable-task-key"))
        assertTrue(
            "只允许落盘本地计数与时间戳: $stored",
            stored.split('\n').filter { it.isNotBlank() }.all { it.toLongOrNull() != null },
        )
    }

    @Test
    fun `过期本地记录在清理时删除`() = runBlocking {
        val dir = temp.newFolder("expired_budget")
        val clock = AtomicLong(1_000L)
        val budget = AgentRequestBudget(dir, now = { clock.get() }, ttlMs = 500L)
        val limiter = AgentConcurrencyLimiter(requestBudget = budget)
        limiter.withRequest("old-root") { limiter.runMember { } }
        assertEquals(1, dir.listFiles().orEmpty().size)

        clock.set(2_000L)
        budget.cleanup()
        assertEquals("过期记录应被清理", 0, dir.listFiles().orEmpty().size)

        limiter.withRequest("new-root") { limiter.runMember { } }
        assertEquals(1, dir.listFiles().orEmpty().size)

        val restarted = AgentConcurrencyLimiter(
            requestBudget = AgentRequestBudget(dir, now = { clock.get() }, ttlMs = 500L),
        )
        restarted.withRequest("old-root") { restarted.runMember { } }
        assertEquals("过期键不再恢复旧计数", 1, restarted.requestDispatchCount("old-root"))
    }
}
