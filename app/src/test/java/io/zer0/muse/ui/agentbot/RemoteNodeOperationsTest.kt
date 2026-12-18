package io.zer0.muse.ui.agentbot

import io.mockk.coVerify
import io.mockk.mockk
import io.zer0.muse.computenode.ExecEvent
import io.zer0.muse.computenode.ExecStream
import io.zer0.muse.computenode.MuseNodeClient
import io.zer0.muse.data.computenode.ComputeNodeStatus
import io.zer0.muse.tools.RemoteEnvEnsureTool
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

@OptIn(ExperimentalCoroutinesApi::class)
class RemoteNodeOperationsTest {
    @Test
    fun onlyHealthyNodesFinishAndThePendingMessageIsCleared() {
        val busy = ComputeNodeSetupUiState(nodeId = "one", running = true, totalPercent = 100, message = "connecting")
        assertTrue(busy.ownsRunningNode("one"))
        assertFalse(busy.ownsRunningNode("two"))
        for (status in ComputeNodeStatus.entries + listOf(null)) {
            val state = busy.afterNodeHealth(status, "unreachable")
            assertFalse(state.running)
            assertFalse(state.ownsRunningNode("one"))
            assertEquals("", state.message)
            assertEquals(status == ComputeNodeStatus.ONLINE, state.finished)
            assertEquals(state.finished, state.totalPercent == 100)
            assertEquals(state.finished, state.error.isEmpty())
        }
    }

    @Test
    fun onlyCompletedSuccessfulListingsBecomeEntries() = runTest {
        val warning = ExecEvent.Output(ExecStream.STDERR, "missing\n", 0)
        val start = ExecEvent.Output(ExecStream.STDOUT, "file\ndir", 1)
        val end = ExecEvent.Output(ExecStream.STDOUT, "/\n", 2)
        val ok = ExecEvent.Exit(0, 3)
        assertNull(flowOf(warning, start, ExecEvent.Exit(1, 3)).directoryEntries())
        assertNull(flowOf(start).directoryEntries())
        assertEquals(emptyList<RemoteFileEntry>(), flowOf(ok).directoryEntries())
        assertEquals(
            listOf(RemoteFileEntry("dir", true), RemoteFileEntry("file", false)),
            flowOf(start, warning, end, ok).directoryEntries(),
        )
    }

    @Test
    fun lateCompletionCannotClearANewPanelsBusyState() = runTest {
        val requests = RemotePanelRequest()
        val stale = CompletableDeferred<Continuation<Unit>>()
        var oldWasCurrent = true
        requests.launch(this) {
            try {
                suspendCoroutine<Unit> { stale.complete(it) }
            } finally {
                oldWasCurrent = isCurrent()
            }
        }
        runCurrent()
        requests.cancel()
        val release = CompletableDeferred<Unit>()
        var newWasCurrent = false
        requests.launch(this) {
            release.await()
            newWasCurrent = isCurrent()
        }
        runCurrent()
        stale.await().resume(Unit)
        runCurrent()
        assertFalse(oldWasCurrent)
        release.complete(Unit)
        runCurrent()
        assertTrue(newWasCurrent)
    }

    @Test
    fun unsupportedSystemInstallNeverSubmitsOrPromisesApproval() = runTest {
        val client = mockk<MuseNodeClient>()
        val result = RemoteEnvEnsureTool(mockk(), client).execute(mapOf("ecosystem" to "apt", "packages" to "test"))
        assertTrue(result.isError)
        assertEquals("SYSTEM_INSTALL_UNAVAILABLE", result.details["code"])
        assertEquals(false, result.details["allowSystem"])
        coVerify(exactly = 0) { client.envEnsure(any(), any()) }
    }
}
