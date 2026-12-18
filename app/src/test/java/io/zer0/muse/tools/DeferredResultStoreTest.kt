package io.zer0.muse.tools

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 审查修复 (2.0) 配套测试:
 * - B-33: resolve/fail 并发不丢条目(CAS 原子更新)
 * - A-15: abort 后 resolve/fail 拒绝回灌 + abort 取消登记的 Job
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DeferredResultStoreTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()

    @Test
    fun `restart creates one receipt for each unconfirmed child and preserves completed results`() {
        val journal = temporaryFolder.root.resolve("child-journal.json")
        val store = DeferredResultStore(journal)
        store.defer("pending", "s1", null, null, "work")
        store.defer("finished", "s2", "child", "label", "work")
        store.resolve("finished", "result")
        val firstDelivery = store.consumeCompleted("s2").single()

        val restarted = DeferredResultStore(journal)
        val interrupted = restarted.pendingCompletions("s1").single()
        assertEquals(DeferredResultStore.TaskStatus.FAILED, interrupted.status)
        assertTrue(interrupted.error.orEmpty().contains("中断"))
        assertTrue(restarted.listPendingTasks().isEmpty())
        val receipt = restarted.pendingCompletions("s2").single()
        assertEquals("result", receipt.result)
        assertEquals(firstDelivery.receiptMessageId, receipt.receiptMessageId)
        restarted.acknowledgeCompletion(receipt.taskId)
        val reopened = DeferredResultStore(journal)
        assertTrue(reopened.pendingCompletions("s2").isEmpty())
        assertEquals(interrupted, reopened.pendingCompletions("s1").single())
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // ── A-15: abort 语义 ────────────────────────────────────────────

    @Test
    fun `abort 后 resolve 拒绝回灌`() = runTest {
        val store = DeferredResultStore()
        store.defer("t1", "s1", null, null, "task")
        store.abort("t1")
        store.resolve("t1", "结果")

        assertEquals(0, store.consumeCompleted("s1").size)
        assertEquals(DeferredResultStore.TaskStatus.ABORTED, store.getTask("t1")?.status)
    }

    @Test
    fun `abort 后 fail 拒绝回灌`() = runTest {
        val store = DeferredResultStore()
        store.defer("t1", "s1", null, null, "task")
        store.abort("t1")
        store.fail("t1", "err")

        assertEquals(0, store.consumeCompleted("s1").size)
        assertEquals(DeferredResultStore.TaskStatus.ABORTED, store.getTask("t1")?.status)
    }

    @Test
    fun `abort 取消登记的后台 Job`() = runTest {
        val store = DeferredResultStore()
        var cancelled = false
        val job = Job()
        job.invokeOnCompletion { cancelled = true }
        store.attachJob("t1", job)
        store.abort("t1")

        assertTrue("abort 必须取消登记的后台 Job", cancelled)
    }

    @Test
    fun `未中止任务 resolve 正常回灌`() = runTest {
        val store = DeferredResultStore()
        store.defer("t1", "s1", null, null, "task")
        store.resolve("t1", "结果")

        val consumed = store.consumeCompleted("s1")
        assertEquals(1, consumed.size)
        assertEquals("结果", consumed[0].result)
        assertEquals(DeferredResultStore.TaskStatus.RESOLVED, consumed[0].status)
    }

    // ── B-33: 并发原子性 ────────────────────────────────────────────

    @Test
    fun `并发 resolve 多个任务不丢条目`() = runTest {
        val store = DeferredResultStore()
        repeat(50) { i -> store.defer("t$i", "s1", null, null, "task$i") }

        // 模拟多子任务并发完成:全部在各自协程中 resolve
        val jobs = (0 until 50).map { i ->
            launch(Dispatchers.IO) { store.resolve("t$i", "result$i") }
        }
        jobs.forEach { it.join() }

        val consumed = store.consumeCompleted("s1")
        assertEquals("并发 resolve 后全部条目都应回灌", 50, consumed.size)
        assertEquals(
            "结果内容不得丢失",
            (0 until 50).map { "result$it" }.toSet(),
            consumed.map { it.result }.toSet(),
        )
    }

    @Test
    fun `并发 resolve 与 abort 竞争时已中止任务不出现`() = runTest {
        val store = DeferredResultStore()
        repeat(20) { i -> store.defer("t$i", "s1", null, null, "task$i") }

        val jobs = (0 until 20).map { i ->
            launch(Dispatchers.IO) {
                if (i % 2 == 0) {
                    store.abort("t$i")
                } else {
                    store.resolve("t$i", "r$i")
                }
            }
        }
        jobs.forEach { it.join() }

        val consumed = store.consumeCompleted("s1")
        // 只有奇数任务(未中止)应回灌
        assertEquals(10, consumed.size)
        assertTrue(consumed.all { it.status == DeferredResultStore.TaskStatus.RESOLVED })
        assertFalse(consumed.any { it.taskId.removePrefix("t").toInt() % 2 == 0 })
    }

    @Test
    fun `consumeCompleted 消费后不残留`() = runTest {
        val store = DeferredResultStore()
        store.defer("t1", "s1", null, null, "task")
        store.resolve("t1", "r")
        store.consumeCompleted("s1")
        assertEquals(0, store.consumeCompleted("s1").size)
    }

    @Test
    fun cancelledWaitDoesNotResumeOnReentryAndExplicitWaitCanClaimRetainedResultOnce() {
        val file = temporaryFolder.root.resolve("wait.json")
        val store = DeferredResultStore(file)
        store.defer("a", "origin", null, null, "work")
        store.registerWaiter("a", "origin", "watch")
        store.cancelWaiter("a", "watch")
        store.resolve("a", "answer")
        store.defer("b", "origin", null, null, "other")
        store.resolve("b", "done")
        val reopened = DeferredResultStore(file)
        assertFalse(reopened.prepareDelivery("a", "origin"))
        assertFalse(reopened.prepareDelivery("b", "other"))
        assertTrue(reopened.prepareDelivery("b", "origin"))
        reopened.acknowledgeCompletion("b")
        assertEquals("answer", reopened.pendingCompletions("origin").single().result)
        assertTrue(reopened.completedTasks.value.isEmpty())
        reopened.registerWaiter("a", "origin", "watch-again")
        assertEquals("a", reopened.completedTasks.value.getValue("origin").single().taskId)
        assertTrue(reopened.prepareDelivery("a", "origin"))
        val result = reopened.markDeliveredOnce("a", "origin", requireActiveWaiter = true)
        assertTrue(result is DeferredResultStore.DeliveryClaimResult.Claimed)
        val last = DeferredResultStore(file)
        assertTrue(last.isDelivered("a"))
        assertTrue(last.isDelivered("b"))
        assertFalse(last.prepareDelivery("a", "origin"))
        assertTrue(last.pendingCompletions("origin").isEmpty())
        assertTrue(runCatching { last.defer("a", "origin", null, null, "again") }.isFailure)
    }

    @Test
    fun restartBeforeConversationCommitDoesNotConsumeTheReceipt() {
        val file = temporaryFolder.root.resolve("pending.json")
        val store = DeferredResultStore(file)
        store.defer("task", "one", null, null, "request")
        store.resolve("task", "saved")
        assertTrue(store.prepareDelivery("task", "one"))
        val receipt = store.pendingCompletions("one").single()
        val next = DeferredResultStore(file)
        assertEquals(receipt, next.pendingCompletions("one").single())
        assertTrue(next.prepareDelivery("task", "one"))
        next.cancelWaiter("task")
        assertFalse(next.prepareDelivery("task", "one"))
        assertTrue(
            next.markDeliveredOnce("task", "one", requireActiveWaiter = true) is
                DeferredResultStore.DeliveryClaimResult.WaiterCancelled,
        )
        assertFalse(DeferredResultStore(file).isDelivered("task"))
    }
}
