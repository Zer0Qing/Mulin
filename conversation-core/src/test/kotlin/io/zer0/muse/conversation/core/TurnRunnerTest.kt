package io.zer0.muse.conversation.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class TurnRunnerTest {
    @Test
    fun `first completion commits once and stops collecting late events`() = runTest {
        val port = RecordingCheckpointPort()
        val runner = TurnRunner(
            provider = ProviderPort {
                flowOf(
                    ProviderEvent.Content(1, "hello"),
                    ProviderEvent.Completed(2, "stop"),
                    ProviderEvent.Content(3, "late"),
                    ProviderEvent.Completed(4, "stop"),
                )
            },
            checkpointPort = port,
            dispatcher = StandardTestDispatcher(testScheduler),
        )

        runner.run(request()).join()

        assertEquals("hello", port.terminals.single().text)
        assertEquals(TerminalState.Completed, runner.terminalState)
        assertEquals(1, runner.terminalCommits)
    }

    @Test
    fun `provider failure keeps the draft and never commits it as a reply`() = runTest {
        val port = RecordingCheckpointPort()
        val runner = TurnRunner(
            provider = ProviderPort { flowOf(ProviderEvent.Content(1, "partial"), ProviderEvent.Failed(2, "network")) },
            checkpointPort = port,
            dispatcher = StandardTestDispatcher(testScheduler),
        )

        runner.run(request()).join()

        assertEquals("partial", port.drafts.single().text)
        assertEquals("network", runner.failureMessage)
        assertEquals(TerminalState.Failed, runner.terminalState)
        assertTrue(port.terminals.isEmpty())
    }

    @Test
    fun `EOF keeps a reasoning draft and needs an explicit terminal`() = runTest {
        val port = RecordingCheckpointPort()
        val runner = TurnRunner(
            provider = ProviderPort { flowOf(ProviderEvent.Reasoning(1, "draft")) },
            checkpointPort = port,
            dispatcher = StandardTestDispatcher(testScheduler),
        )

        runner.run(request()).join()

        assertEquals("draft", port.drafts.single().parts.single().text)
        assertEquals(TerminalState.Interrupted, runner.terminalState)
        assertEquals(0, runner.terminalCommits)
        assertTrue(port.terminals.isEmpty())
    }

    @Test
    fun `transport and terminal write failures never count as committed replies`() = runTest {
        val port = RecordingCheckpointPort(commitError = IOException("disk"))
        val runner = TurnRunner(
            provider = ProviderPort { request ->
                flow {
                    emit(ProviderEvent.Content(1, request.identity.turnId))
                    if (request.identity.turnId == "transport") throw IOException("connection")
                    emit(ProviderEvent.Completed(2, null))
                }
            },
            checkpointPort = port,
            dispatcher = StandardTestDispatcher(testScheduler),
        )

        runner.run(request("transport")).join()
        assertEquals("connection", runner.failureMessage)
        runner.run(request("storage")).join()
        assertEquals("disk", runner.failureMessage)

        assertEquals(listOf("transport", "storage"), port.drafts.map { it.text })
        assertEquals(TerminalState.Failed, runner.terminalState)
        assertEquals(0, runner.terminalCommits)
        assertTrue(port.terminals.isEmpty())
    }

    @Test
    fun `cancellation preserves the draft and a later run starts independently`() = runTest {
        val port = RecordingCheckpointPort()
        val first = request("first")
        val next = request("next")
        val runner = TurnRunner(
            provider = ProviderPort { request ->
                flow {
                    if (request == first) {
                        emit(ProviderEvent.Content(1, "stopped"))
                        awaitCancellation()
                    }
                    emit(ProviderEvent.Completed(1, null))
                }
            },
            checkpointPort = port,
            dispatcher = StandardTestDispatcher(testScheduler),
        )

        val running = runner.run(first)
        runCurrent()
        assertThrows(IllegalStateException::class.java) { runner.run(next) }
        running.cancel()
        advanceUntilIdle()

        assertTrue(running.isCancelled)
        assertEquals(TerminalState.Cancelled, runner.terminalState)
        assertEquals(first.identity, port.drafts.single().identity)
        assertEquals("stopped", port.drafts.single().text)
        assertTrue(port.terminals.isEmpty())

        runner.run(next).join()
        assertEquals(next.identity, port.terminals.single().identity)
        assertEquals("", port.terminals.single().text)
        assertEquals(TerminalState.Completed, runner.terminalState)
        assertNull(runner.failureMessage)
        assertEquals(1, runner.terminalCommits)
    }

    private fun request(id: String = "turn-1") = ProviderRequest(
        identity = RunIdentity(
            sessionId = "session-1",
            incarnation = 1,
            turnId = id,
            generationId = "generation-$id",
            streamId = "stream-$id",
            selectionSetId = "selection-1",
        ),
        selectionSetId = "selection-1",
        messages = emptyList(),
        tools = emptyList(),
    )

    private class RecordingCheckpointPort(private val commitError: IOException? = null) : CheckpointPort {
        val drafts = mutableListOf<CheckpointSnapshot>()
        val terminals = mutableListOf<CheckpointSnapshot>()

        override suspend fun writeCheckpoint(snapshot: CheckpointSnapshot) {
            drafts += snapshot
        }

        override suspend fun commitTerminal(snapshot: CheckpointSnapshot) {
            commitError?.let { throw it }
            terminals += snapshot
        }
    }
}
