package io.zer0.muse.terminal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class TerminalJobLaunchRollbackStaticFixTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val registry = TerminalJobRegistry(maxConcurrent = 1, scope = scope)
    private val binding = TerminalJobRegistry.Binding("session", "space", "bot", "task", "request", "call")

    @After
    fun closeScope() {
        scope.cancel()
    }

    @Test
    fun failedLaunchPropagatesAndReleasesTheRegisteredSlot() {
        val failures = listOf(IOException(), CancellationException(), AssertionError("synthetic launcher failure"))
        for (failure in failures) {
            var jobId: String? = null
            val thrown = assertThrows(failure.javaClass) {
                registry.submitWithReadiness("job", "command", binding) { _, append, reportReady ->
                    append("early output")
                    reportReady()
                    val job = registry.list(binding.ownerSessionId).single()
                    assertEquals("early output", job.tail)
                    jobId = job.id
                    throw failure
                }
            }
            assertSame(failure, thrown)
            val registeredJobId = requireNotNull(jobId)
            assertNull(registry.get(registeredJobId, binding.ownerSessionId))
            assertNull(registry.observeReadiness(registeredJobId, binding.ownerSessionId) { error("stale readiness") })
        }

        val launcher = TerminalJobRegistry.Launcher { _, _ ->
            object : TerminalJobRegistry.Handle {
                override fun waitFor(): Int = 0

                override fun kill() = Unit
            }
        }
        val accepted = registry.submitBound("job", "command", launcher, binding)
        check(accepted is TerminalJobRegistry.SubmitResult.Accepted)
        val receipt = requireNotNull(accepted.startedJob)
        assertEquals(binding.ownerSessionId, receipt.ownerSessionId)
    }
}
