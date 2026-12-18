package io.zer0.muse.tools

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 需要真实渲染线程，才能验证同伴死循环期间建页、复用与取消后重建。 */
@RunWith(AndroidJUnit4::class)
class JsSandboxInstancePoolInstrumentedTest {

    @Before
    fun setUp() {
        JsSandbox.init(ApplicationProvider.getApplicationContext<Context>())
    }

    @After
    fun cleanUp() = runBlocking {
        withContext(Dispatchers.Main) {
            JsSandbox.destroy()
            JsSandbox.resetCircuitBreaker(SLOW_SCOPE)
        }
    }

    @Test
    fun expressionsAndPromisesReturnValuesAndScriptErrors() = runBlocking {
        val scope = "script-contract"
        for ((code, expected) in listOf(
            "1+2*3" to "7",
            "Promise.resolve(7)" to "7",
            "(async () => { return await Promise.resolve(7); })()" to "7",
            "'__MUSE_ASYNC__'" to "\"__MUSE_ASYNC__\"",
        )) {
            val result = JsSandbox.execute(code, scopeKey = scope).getOrThrow()
            assertNull(result.error)
            assertEquals(expected, result.value.toString())
        }
        assertTrue(JsSandbox.execute("return 7", scopeKey = scope).getOrThrow().error?.contains("return", ignoreCase = true) == true)
        assertEquals("fixture", JsSandbox.execute("Promise.reject(new Error('fixture'))", scopeKey = scope).getOrThrow().error)
    }

    @Test
    fun warmInstanceNotBlockedByHangingPeer() = runBlocking {
        warmUp(SLOW_SCOPE)
        warmUp(FAST_SCOPE)
        checkPeer(FAST_SCOPE, "21 * 2")
    }

    @Test
    fun coldInstanceStartWhilePeerHanging() = runBlocking {
        warmUp(SLOW_SCOPE)
        checkPeer("cold-" + System.nanoTime(), "6 * 7")
    }

    private suspend fun checkPeer(scope: String, code: String) = coroutineScope {
        val hanging = async(Dispatchers.Default) {
            JsSandbox.execute("console.log('entered'); while(true){}", timeoutMs = HANG_TIMEOUT_MS, scopeKey = SLOW_SCOPE)
        }
        awaitMarker(SLOW_SCOPE)
        val start = SystemClock.elapsedRealtime()
        val result = withTimeout(COLD_BUDGET_MS) {
            JsSandbox.execute(code, timeoutMs = FAST_JS_TIMEOUT_MS, scopeKey = scope).getOrThrow()
        }
        Log.i("JsPoolTest", "$scope elapsed=${SystemClock.elapsedRealtime() - start}ms error=${result.error}")
        assertNull(result.error)
        assertEquals("42", result.value.toString())
        assertTrue("快脚本必须在慢脚本超时前完成", hanging.isActive)
        assertTrue(hanging.await().getOrThrow().error?.contains("超时") == true)
        assertFalse(JsSandbox.isCircuitBrokenFor(scope))
        warmUp(SLOW_SCOPE)
    }

    @Test
    fun sameScopeReusesInstance() = runBlocking {
        val scope = "pool-reuse-scope"
        val first = JsSandbox.execute("window.reuseMarker = 42", scopeKey = scope).getOrThrow()
        assertNull(first.error)
        repeat(3) { warmUp("peer-$it") }
        val next = JsSandbox.execute("window.reuseMarker", scopeKey = scope).getOrThrow()
        assertNull(next.error)
        assertEquals("42", next.value.toString())
        val other = JsSandbox.execute("typeof window.reuseMarker", scopeKey = "peer-1").getOrThrow()
        assertEquals("\"undefined\"", other.value.toString())
    }

    @Test
    fun cancelledExecutionDiscardsItsPageAndLeavesPeerAlive() = runBlocking {
        val scope = "cancelled"
        val peer = JsSandbox.execute("window.peerMarker = 17", scopeKey = FAST_SCOPE).getOrThrow()
        assertNull(peer.error)
        val pending = async(Dispatchers.Default) {
            JsSandbox.execute(
                "window.leftover = 9; console.log('entered'); new Promise(function() {})",
                scopeKey = scope,
            )
        }
        awaitMarker(scope)
        pending.cancelAndJoin()
        assertTrue(pending.isCancelled)
        assertFalse(JsSandbox.isCircuitBrokenFor(scope))
        val fresh = JsSandbox.execute("typeof window.leftover", scopeKey = scope).getOrThrow()
        assertEquals("\"undefined\"", fresh.value.toString())
        val peerResult = JsSandbox.execute("window.peerMarker", scopeKey = FAST_SCOPE).getOrThrow()
        assertEquals("17", peerResult.value.toString())
    }

    @Test
    fun cancelledQueueDoesNotKillOwnerOrCountTowardsBreaker() = runBlocking {
        val owner = async(Dispatchers.Default) {
            JsSandbox.execute("console.log('entered'); new Promise(function() {})", scopeKey = SLOW_SCOPE)
        }
        awaitMarker(SLOW_SCOPE)
        repeat(2) {
            val queued = JsSandbox.execute("42", timeoutMs = 100L, scopeKey = SLOW_SCOPE)
            assertTrue(queued.getOrThrow().error?.contains("超时") == true)
        }
        assertTrue(owner.isActive)
        assertFalse(JsSandbox.isCircuitBrokenFor(SLOW_SCOPE))
        owner.cancelAndJoin()
        warmUp(SLOW_SCOPE)
    }

    @Test
    fun workerPreservesHostAndRejectsLocalRequestsWithoutNetwork() = runBlocking {
        val result = JsSandbox.execute(
            "Promise.resolve([host.getPluginId(), host.getConfig('size')])",
            scopeKey = "worker",
            pluginConfigJson = """{"size":42}""",
        ).getOrThrow()
        assertNull(result.error)
        assertEquals("""["worker","42"]""", result.value.toString())
        val next = JsSandbox.execute("host.getConfig('size')", scopeKey = "worker").getOrThrow()
        assertNull(next.error)
        assertEquals("null", next.value.toString())
        val empty = JsSandbox.execute(
            "Promise.resolve([host.getConfig('missing'), host.getConfig('constructor'), host.getConfig('present')])",
            scopeKey = "worker",
            pluginConfigJson = """{"present":null}""",
        ).getOrThrow()
        assertNull(empty.error)
        assertEquals("""[null,null,"null"]""", empty.value.toString())
        val denied = JsSandbox.execute(
            "fetch('file:///invalid').then(() => false, e => e.message.includes('only http/https'))",
            scopeKey = "worker",
        ).getOrThrow()
        assertNull(denied.error)
        assertEquals("true", denied.value.toString())
    }

    @Test
    fun consecutiveScriptTimeoutsTripOnlyTheFailingScope() = runBlocking {
        warmUp(SLOW_SCOPE)
        repeat(2) {
            val timedOut = JsSandbox.execute(
                "console.log('entered'); new Promise(function() {})",
                timeoutMs = FAST_JS_TIMEOUT_MS,
                scopeKey = SLOW_SCOPE,
            ).getOrThrow()
            assertTrue(timedOut.consoleLogs.any { line -> "entered" in line })
            assertTrue(timedOut.error?.contains("超时") == true)
        }
        assertTrue(JsSandbox.isCircuitBrokenFor(SLOW_SCOPE))
        assertTrue(JsSandbox.execute("1", scopeKey = SLOW_SCOPE).isFailure)
        assertFalse(JsSandbox.isCircuitBrokenFor(FAST_SCOPE))
        warmUp(FAST_SCOPE)
        JsSandbox.resetCircuitBreaker(SLOW_SCOPE)
        warmUp(SLOW_SCOPE)
    }

    @Test
    fun lateReplyFromCompletedCallCannotFinishItsSuccessor() = runBlocking {
        val scope = "delayed"
        val first = JsSandbox.execute("window.oldCall = window.__museExecToken; 1", scopeKey = scope)
        assertEquals("1", first.getOrThrow().value.toString())
        val result = JsSandbox.execute(
            """__museAsync.deliverAsyncResult(window.oldCall, '{"ok":true,"value":"17"}'); Promise.resolve(42)""",
            scopeKey = scope,
        ).getOrThrow()
        assertNull(result.error)
        assertEquals("42", result.value.toString())
    }

    @Test
    fun destroyInterruptsPendingCallsAndAllowsFreshUse() = runBlocking {
        val pending = async(Dispatchers.Default) {
            JsSandbox.execute("console.log('entered'); new Promise(function() {})", scopeKey = SLOW_SCOPE)
        }
        awaitMarker(SLOW_SCOPE)
        withContext(Dispatchers.Main) { JsSandbox.destroy() }
        withTimeout(FAST_JS_TIMEOUT_MS) { pending.join() }
        assertTrue(pending.isCancelled)
        warmUp(SLOW_SCOPE)
    }

    private suspend fun awaitMarker(scope: String) {
        withTimeout(FAST_JS_TIMEOUT_MS) {
            while (!JsSandbox.hasActiveLogForTest(scope, "entered")) delay(10L)
        }
    }

    private suspend fun warmUp(scopeKey: String) {
        val result = JsSandbox.execute("1", timeoutMs = 8_000L, scopeKey = scopeKey).getOrThrow()
        assertNull(result.error)
        assertEquals("1", result.value.toString())
    }

    private companion object {
        const val SLOW_SCOPE = "slow-plugin"
        const val FAST_SCOPE = "fast-plugin"
        const val HANG_TIMEOUT_MS = 8_000L
        const val FAST_JS_TIMEOUT_MS = 3_000L
        const val COLD_BUDGET_MS = 12_000L
    }
}
