package io.zer0.muse.tools

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class JsSandboxPoolTest {
    private class Page(val key: String)

    private val disposed = mutableListOf<Page>()
    private val pool = JsSandboxPool(2, ::Page) { disposed.add(it) }

    @Test
    fun hitAtCapacityReusesPageAndRefreshesEvictionOrder() = runTest {
        val first = pool.use("a") { it }
        val second = pool.use("b") { it }
        assertSame(first, pool.use("a") { it })
        assertTrue(disposed.isEmpty())
        pool.use("c") { it }
        assertEquals(listOf(second), disposed)
        assertSame(first, pool.use("a") { it })
    }

    @Test
    fun initializingAndRunningPagesAreBothReservedUntilRelease() = runTest {
        val ready = CompletableDeferred<Unit>()
        val cold = async(start = CoroutineStart.UNDISPATCHED) {
            pool.use("cold") { page ->
                ready.await()
                page
            }
        }
        pool.use("running") {
            val third = async(start = CoroutineStart.UNDISPATCHED) {
                pool.use("third") { it.key }
            }
            assertFalse(third.isCompleted)
            assertTrue(disposed.isEmpty())
            ready.complete(Unit)
            assertEquals("third", third.await())
            assertEquals(listOf(cold.await()), disposed)
        }
    }

    @Test
    fun queuedSameScopeCancellationDoesNotReleaseItsOwner() = runTest {
        pool.use("a") { owner ->
            val timedOut = withTimeoutOrNull<Unit>(100L) {
                pool.use("a") { error("reentered busy scope") }
            }
            assertNull(timedOut)
            pool.use("b") { it }
            pool.use("c") { it }
            assertEquals(listOf("b"), disposed.map { it.key })
            assertFalse(owner in disposed)
        }
    }

    @Test
    fun cancelledOwnerWakesSameScopeWaiterAndDoesNotDisposeItsPeer() = runTest {
        val wait = CompletableDeferred<Unit>()
        val owner = async(start = CoroutineStart.UNDISPATCHED) {
            pool.use("a") { wait.await() }
        }
        val queued = async(start = CoroutineStart.UNDISPATCHED) {
            pool.use("a") { it.key }
        }
        assertFalse(queued.isCompleted)
        val peer = pool.use("b") { it }
        owner.cancelAndJoin()
        assertEquals("a", queued.await())
        assertSame(peer, pool.use("b") { it })
        assertTrue(disposed.isEmpty())
    }

    @Test
    fun destroyDoesNotLetASignalledWaiterRepopulateThePool() = runTest {
        val gate = CompletableDeferred<Unit>()
        val owner = async(start = CoroutineStart.UNDISPATCHED) {
            pool.use("a") { gate.await() }
        }
        val waiter = async<Unit>(start = CoroutineStart.UNDISPATCHED) {
            pool.use("a") { error("old request started after destroy") }
        }
        pool.use("b") { it }
        pool.clear()
        val fresh = pool.use("a") { it }
        gate.complete(Unit)
        owner.await()
        waiter.join()
        assertTrue(waiter.isCancelled)
        assertEquals(2, disposed.size)
        assertSame(fresh, pool.use("a") { it })
        pool.clear()
        assertEquals(3, disposed.size)
    }
}
