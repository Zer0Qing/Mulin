package io.zer0.muse.terminal

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class Qa91TerminalReceiptDeviceTest {
    @Test
    fun nonzeroExitReplaysOnceToItsOwnerAndRejectsForeignSessions() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val registry = TerminalJobRegistry(scope = scope)
        val handle = HeldJob(17)
        try {
            val id = submit(registry, handle)
            assertNull(registry.observeCompletion(id, "another-session") { _, _ -> error("Foreign callback") })
            val firstReceipt = Receipt()
            checkNotNull(registry.observeCompletion(id, OWNER, firstReceipt::record)).use {
                handle.release()
                firstReceipt.assertTerminal(TerminalJobRegistry.State.FAILED, 17)
            }
            val replay = Receipt()
            checkNotNull(registry.observeCompletion(id, OWNER, replay::record)).use {
                replay.assertTerminal(TerminalJobRegistry.State.FAILED, 17)
            }
            assertEquals(1, firstReceipt.count.get())
            assertFalse(registry.kill(id, OWNER))
        } finally {
            handle.release()
            scope.cancel()
        }
    }

    @Test
    fun cancellationDeliversKilledAndClosedObserverDoesNotWake() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val registry = TerminalJobRegistry(scope = scope)
        val handle = HeldJob(0)
        try {
            val id = submit(registry, handle)
            val detached = Receipt()
            checkNotNull(registry.observeCompletion(id, OWNER, detached::record)).close()
            val receipt = Receipt()
            checkNotNull(registry.observeCompletion(id, OWNER, receipt::record)).use {
                assertFalse(registry.kill(id, "another-session"))
                assertTrue(registry.kill(id, OWNER))
                receipt.assertTerminal(TerminalJobRegistry.State.KILLED, null)
            }
            assertEquals(0, detached.count.get())
            val replay = Receipt()
            checkNotNull(registry.observeCompletion(id, OWNER, replay::record)).use {
                replay.assertTerminal(TerminalJobRegistry.State.KILLED, null)
            }
            assertEquals(1, receipt.count.get())
        } finally {
            handle.release()
            scope.cancel()
        }
    }

    private fun submit(registry: TerminalJobRegistry, handle: HeldJob): String {
        val binding = TerminalJobRegistry.Binding(OWNER, "qa91-space", "qa91-bot", "qa91-task", "qa91-input", "qa91-call")
        val result = registry.submitBound("Synthetic receipt", "fixture-input", { _, _ -> handle }, binding)
        check(result is TerminalJobRegistry.SubmitResult.Accepted)
        val receipt = checkNotNull(result.startedJob)
        assertTrue(registry.ownsStartedJob(receipt, OWNER))
        assertEquals(binding.taskId, receipt.taskId)
        assertEquals(binding.toolCallId, receipt.toolCallId)
        return receipt.jobId
    }

    private class HeldJob(private val exit: Int) : TerminalJobRegistry.Handle {
        private val released = CountDownLatch(1)
        override fun waitFor(): Int {
            check(released.await(15, TimeUnit.SECONDS))
            return exit
        }

        override fun kill() = release()
        fun release() = released.countDown()
    }

    private class Receipt {
        val count = AtomicInteger()
        private val delivered = CountDownLatch(1)
        private var result: Pair<TerminalJobRegistry.State, Int?>? = null

        fun record(state: TerminalJobRegistry.State, exit: Int?) {
            result = state to exit
            count.incrementAndGet()
            delivered.countDown()
        }

        fun assertTerminal(expectedState: TerminalJobRegistry.State, expectedExit: Int?) {
            assertTrue("No terminal receipt arrived", delivered.await(10, TimeUnit.SECONDS))
            assertEquals(expectedState to expectedExit, result)
            assertEquals(1, count.get())
        }
    }

    private companion object {
        const val OWNER = "qa91-terminal-owner"
    }
}
