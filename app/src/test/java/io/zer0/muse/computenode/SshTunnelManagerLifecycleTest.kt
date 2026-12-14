package io.zer0.muse.computenode

import com.jcraft.jsch.JSchException
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
class SshTunnelManagerLifecycleTest {
    @Test
    fun closeWhileConnectingRejectsWaiterAndDisposesLateConnectionOnce() = runBlocking {
        val gate = BlockingStep()
        val supervisor = SupervisorJob()
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { dispatcher ->
            lateinit var originalState: StateFlow<SshTunnelState>
            val stateAtDisconnect = AtomicReference<SshTunnelState>()
            val old = FakeTunnel(31) { stateAtDisconnect.set(originalState.value) }
            val manager = SshTunnelManager(CoroutineScope(supervisor), cipher, dispatcher) {
                gate.pauseHere()
                old
            }
            try {
                originalState = manager.ensureTunnel(node)
                val waiter = async(start = CoroutineStart.UNDISPATCHED) {
                    runCatching { manager.awaitLocalPort(node) }
                }
                withTimeout(3_000) { gate.entered.await() }

                manager.close(node.nodeId)
                manager.close(node.nodeId)
                assertNull(manager.state(node.nodeId))
                assertEquals(SshTunnelState.Idle, originalState.value)
                assertTrue(withTimeout(3_000) { waiter.await() }.exceptionOrNull() is SshBootstrapException)

                gate.release()
                withTimeout(3_000) { old.disconnected.await() }
                assertEquals(SshTunnelState.Idle, stateAtDisconnect.get())
                assertEquals(0, old.forwardCalls.get())
                assertEquals(1, old.disconnectCalls.get())
            } finally {
                gate.release()
                manager.close()
                withTimeout(3_000) { supervisor.cancelAndJoin() }
            }
        }
    }

    @Test
    fun replacementRejectsAnOldWaiterEvenWhenOldPortForwardFinishesLate() = runBlocking {
        val gate = BlockingStep()
        val supervisor = SupervisorJob()
        Executors.newFixedThreadPool(2).asCoroutineDispatcher().use { dispatcher ->
            val calls = AtomicInteger()
            lateinit var originalState: StateFlow<SshTunnelState>
            val stateAtDisconnect = AtomicReference<SshTunnelState>()
            val old = FakeTunnel(31, onForward = gate::pauseHere) {
                stateAtDisconnect.set(originalState.value)
            }
            val next = FakeTunnel(32)
            val manager = SshTunnelManager(CoroutineScope(supervisor), cipher, dispatcher) {
                if (calls.incrementAndGet() == 1) old else next
            }
            try {
                originalState = manager.ensureTunnel(node)
                val waiter = async(start = CoroutineStart.UNDISPATCHED) {
                    runCatching { manager.awaitLocalPort(node) }
                }
                withTimeout(3_000) { gate.entered.await() }

                val newPort = node.daemonPort + 1
                assertEquals(32, manager.awaitLocalPort(node, remotePort = newPort, timeoutMs = 3_000))
                assertTrue(withTimeout(3_000) { waiter.await() }.exceptionOrNull() is SshBootstrapException)

                gate.release()
                withTimeout(3_000) { old.disconnected.await() }
                assertEquals(SshTunnelState.Idle, stateAtDisconnect.get())
                assertEquals(SshTunnelState.Active(32, newPort), manager.state(node.nodeId)?.value)
                assertEquals(1, old.disconnectCalls.get())
                assertEquals(0, next.disconnectCalls.get())
                manager.close(node.nodeId)
                manager.close(node.nodeId)
                withTimeout(3_000) { next.disconnected.await() }
                assertEquals(1, next.disconnectCalls.get())
            } finally {
                gate.release()
                manager.close()
                withTimeout(3_000) { supervisor.cancelAndJoin() }
            }
        }
    }

    @Test
    fun healthyHandleIsReusedAndUnexpectedDisconnectReconnects() = runTest {
        val original = FakeTunnel(31)
        val replacement = FakeTunnel(32)
        val attempts = listOf(original, replacement).iterator()
        val manager = SshTunnelManager(backgroundScope, cipher, StandardTestDispatcher(testScheduler)) {
            attempts.next()
        }
        val state = manager.ensureTunnel(node)
        runCurrent()
        assertEquals(31, manager.awaitLocalPort(node))
        assertSame(state, manager.ensureTunnel(node))

        original.connected = false
        advanceTimeBy(5_000)
        runCurrent()
        assertTrue(state.value is SshTunnelState.Reconnecting)
        assertEquals(1, original.disconnectCalls.get())
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(32, manager.awaitLocalPort(node))

        manager.close(node.nodeId)
        manager.close(node.nodeId)
        runCurrent()
        assertEquals(1, replacement.disconnectCalls.get())
        assertEquals(SshTunnelState.Idle, state.value)
    }

    @Test
    fun authenticationFailureRemainsTerminalAndDoesNotRetry() = runTest {
        val attempts = AtomicInteger()
        val manager = SshTunnelManager(backgroundScope, cipher, StandardTestDispatcher(testScheduler)) {
            attempts.incrementAndGet()
            throw JSchException("Auth fail")
        }
        val waiter = async { runCatching { manager.awaitLocalPort(node) } }
        runCurrent()
        assertTrue(waiter.await().exceptionOrNull() is SshBootstrapException)
        assertTrue(manager.state(node.nodeId)?.value is SshTunnelState.Failed)
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(1, attempts.get())
    }

    private class BlockingStep {
        val entered = CompletableDeferred<Unit>()
        private val latch = CountDownLatch(1)

        fun pauseHere() {
            entered.complete(Unit)
            check(latch.await(10, TimeUnit.SECONDS)) { "test did not release the blocked step" }
        }

        fun release() = latch.countDown()
    }

    private class FakeTunnel(
        private val port: Int,
        private val onForward: () -> Unit = {},
        private val onDisconnect: () -> Unit = {},
    ) : SshTunnelConnection {
        @Volatile
        var connected = true
        val disconnected = CompletableDeferred<Unit>()
        val forwardCalls = AtomicInteger()
        val disconnectCalls = AtomicInteger()

        override val isConnected get() = connected

        override fun forward(remotePort: Int): Int {
            forwardCalls.incrementAndGet()
            onForward()
            return port
        }

        override fun disconnect() {
            connected = false
            disconnectCalls.incrementAndGet()
            onDisconnect()
            disconnected.complete(Unit)
        }
    }

    private companion object {
        val node = RemoteComputeNodeEntity(
            nodeId = "fixture",
            host = "fixture.invalid",
            username = "fixture",
            encryptedCredential = "fixture",
            tlsFingerprint = SshHostKeyFingerprint.fromRawKey(byteArrayOf(1, 2, 3)),
        )
        val cipher = object : SecureKeyCipher {
            override suspend fun encrypt(plain: String): String = plain
            override suspend fun decrypt(stored: String): String = stored
        }
    }
}
