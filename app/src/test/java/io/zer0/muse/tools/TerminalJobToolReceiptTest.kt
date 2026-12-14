package io.zer0.muse.tools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.terminal.TerminalJobRegistry
import io.zer0.muse.workspace.WorkspaceSessionBindingStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TerminalJobToolReceiptTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val bindings = WorkspaceSessionBindingStore(context)
    private val owner = ToolExecutionContext(
        scope = "chat",
        spaceId = "space",
        assistantId = "bot",
        sessionId = "terminal-owner",
        taskId = "task",
        requestUserMessageId = "request",
        toolCallId = "call",
    )
    private val registry = TerminalJobTools.registryForTests()

    @After
    fun cleanup() {
        registry.resetForTests()
    }

    @Test
    fun launchPublishesAHostReceiptAndKeepsCommandLabelAndOutputOutOfToolResults() = runBlocking {
        val job = FakeProcess()
        val tools = register { _, output ->
            output("private-output")
            job
        }
        var published: TerminalJobRegistry.StartedJob? = null
        val outcome = tools.execute(
            "terminal_job_start",
            mapOf("command" to "echo private-command", "label" to "private-label"),
            owner.copy(onTerminalJobStarted = { published = it }),
        )
        assertFalse(outcome.isError)
        val sessionId = requireNotNull(owner.sessionId)
        val receipt = requireNotNull(TerminalJobTools.startedJob(outcome, sessionId))
        assertSame(receipt, published)
        assertEquals(sessionId, receipt.ownerSessionId)
        assertEquals(owner.spaceId, receipt.spaceId)
        assertEquals(owner.assistantId, receipt.assistantId)
        assertEquals(owner.taskId, receipt.taskId)
        assertEquals(owner.requestUserMessageId, receipt.requestUserMessageId)
        assertEquals(owner.toolCallId, receipt.toolCallId)
        assertEquals("private-output", registry.get(receipt.jobId, sessionId)?.tail)
        assertNull(TerminalJobTools.startedJob(outcome, "other-session"))
        assertNull(TerminalJobTools.startedJob(ToolOutcome.ok(outcome.content), sessionId))
        assertNull(TerminalJobTools.startedJob(outcome.copy(resultUnconfirmed = true), sessionId))

        val args = mapOf("job_id" to receipt.jobId)
        val status = tools.execute("terminal_job_status", args, owner)
        val list = tools.execute("terminal_job_list", emptyMap(), owner)
        val kill = tools.execute("terminal_job_kill", args, owner)
        listOf(outcome, status, list, kill).forEach { result ->
            assertFalse(result.isError)
            assertTrue(result.content.contains(receipt.jobId))
            assertFalse(result.content.contains("private-"))
            assertFalse(result.details.toString().contains("private-"))
        }
        assertTrue(tools.execute("terminal_job_status", args, owner.copy(sessionId = "other-session")).isError)
    }

    @Test
    fun jsonToolRouteDeliversTheReceiptBeforeReturningText() = runBlocking {
        val tools = register { _, _ -> FakeProcess() }
        var published: TerminalJobRegistry.StartedJob? = null
        val text = tools.executeFromJson(
            "terminal_job_start",
            """{"command":"echo private-command"}""",
            owner.copy(onTerminalJobStarted = { published = it }),
        )
        val receipt = requireNotNull(published)
        assertTrue(text.contains(receipt.jobId))
        assertFalse(text.contains("private-command"))
        assertEquals(owner.sessionId, receipt.ownerSessionId)
    }

    @Test
    fun aContextRefusalAndAWorkspaceRestrictionProduceNoReceiptOrLaunch() = runBlocking {
        val tools = register { _, _ -> error("unauthorized launch") }
        assertEquals(ToolRiskLevel.HIGH, tools.getToolRiskLevel("terminal_job_start"))
        val args = mapOf("command" to "echo ready")
        val stale = tools.execute(
            "terminal_job_start",
            args,
            owner.copy(mayExecute = { false }, onTerminalJobStarted = { error("unauthorized receipt") }),
        )
        assertTrue(stale.isError)
        assertTrue(stale.details.isEmpty())
        val scopedSession = "terminal-scoped-test"
        assertTrue(bindings.setAllowed(scopedSession, setOf("fixture")))
        try {
            val denied = tools.execute(
                "terminal_job_start",
                args,
                owner.copy(sessionId = scopedSession, onTerminalJobStarted = { error("out-of-scope receipt") }),
            )
            assertTrue(denied.isError)
            assertEquals(mapOf("errorType" to "workspace_directory_scope"), denied.details)
        } finally {
            bindings.clear(scopedSession)
        }
    }

    @Test
    fun launchFailureDoesNotPublishAReceiptOrDiscloseExceptionText() = runBlocking {
        val tools = register { _, _ -> throw IOException("private-launch-detail") }
        val outcome = tools.execute(
            "terminal_job_start",
            mapOf("command" to "echo ready"),
            owner.copy(onTerminalJobStarted = { error("failed start published a receipt") }),
        )
        assertTrue(outcome.isError)
        assertFalse(outcome.content.contains("private-launch-detail"))
        assertTrue(outcome.details.isEmpty())
        assertTrue(registry.list(requireNotNull(owner.sessionId)).isEmpty())
    }

    @Test
    fun cancellationBeforeDeliveringTheToolResultStopsTheJobAndMarksLoss() = runBlocking {
        val process = FakeProcess()
        val tools = register { _, _ -> process }
        var started: TerminalJobRegistry.StartedJob? = null
        val cancelled = try {
            tools.execute(
                "terminal_job_start",
                mapOf("command" to "echo ready"),
                owner.copy(onTerminalJobStarted = { receipt ->
                    started = receipt
                    throw CancellationException("host cancelled")
                }),
            )
            false
        } catch (_: CancellationException) {
            true
        }
        val receipt = requireNotNull(started)
        assertTrue(cancelled)
        assertTrue(process.stopped)
        val job = requireNotNull(registry.get(receipt.jobId, receipt.ownerSessionId))
        assertEquals(TerminalJobRegistry.State.LOST, job.state)
        assertNull(job.exitCode)
    }

    private fun register(launcher: TerminalJobRegistry.Launcher): ToolRegistry = ToolRegistry(context).also {
        TerminalJobTools.registerWithLauncher(it, context.filesDir, bindings, context, launcher)
    }

    private class FakeProcess : TerminalJobRegistry.Handle {
        private val done = CountDownLatch(1)
        var stopped = false
            private set

        override fun waitFor(): Int? {
            check(done.await(10, TimeUnit.SECONDS))
            return null
        }

        override fun kill() {
            stopped = true
            done.countDown()
        }
    }
}
