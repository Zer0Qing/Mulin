package io.zer0.muse.conversation.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicBoolean

/** Runs one provider turn at a time. A completed reply and a recoverable draft use different writes. */
class TurnRunner(
    private val provider: ProviderPort,
    private val checkpointPort: CheckpointPort,
    dispatcher: CoroutineDispatcher,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val running = AtomicBoolean()

    @Volatile
    var failureMessage: String? = null
        private set

    @Volatile
    var terminalState: TerminalState? = null
        private set

    @Volatile
    var terminalCommits: Int = 0
        private set

    fun run(request: ProviderRequest): Job {
        check(running.compareAndSet(false, true)) { "A provider turn is already running" }
        failureMessage = null
        terminalState = null
        return scope.launch { runTurn(request) }.also { job ->
            job.invokeOnCompletion { cause ->
                if (cause is CancellationException && terminalState == null) {
                    failureMessage = cause.message ?: "Provider turn cancelled"
                    terminalState = TerminalState.Cancelled
                }
                running.set(false)
            }
        }
    }

    private suspend fun runTurn(request: ProviderRequest) {
        val draft = DraftStore()
        var sequence = 1L
        draft.apply(DraftEvent.Start(sequence, request.identity, System.currentTimeMillis()))
        fun snapshot(): CheckpointSnapshot {
            val parts = draft.snapshot().parts
            return CheckpointSnapshot(
                identity = request.identity,
                sequence = sequence + 1,
                text = parts.filter { it.kind == PartKind.Text }.joinToString("") { it.text },
                parts = parts,
            )
        }

        try {
            val received = collectTerminal(request, draft) { ++sequence }
            if (received == TerminalState.Completed) {
                commit(snapshot())
            } else {
                if (received == null) failureMessage = "Provider stream ended without a terminal event"
                terminalState = received ?: TerminalState.Interrupted
                saveDraft(snapshot())
            }
        } catch (cancelled: CancellationException) {
            failureMessage = cancelled.message ?: "Provider turn cancelled"
            terminalState = TerminalState.Cancelled
            try {
                withContext(NonCancellable) {
                    withTimeout(CANCELLED_CHECKPOINT_TIMEOUT_MILLIS) { saveDraft(snapshot()) }
                }
            } catch (writeCancelled: CancellationException) {
                cancelled.addSuppressed(writeCancelled)
            }
            throw cancelled
        } catch (error: Exception) {
            failureMessage = error.message ?: error.javaClass.simpleName
            terminalState = TerminalState.Failed
            saveDraft(snapshot())
        }
    }

    private suspend fun collectTerminal(request: ProviderRequest, draft: DraftStore, nextSequence: () -> Long): TerminalState? {
        var received: TerminalState? = null
        provider.stream(request).takeWhile { event ->
            val sequence = nextSequence()
            when (event) {
                is ProviderEvent.Content ->
                    draft.apply(DraftEvent.AppendText(sequence, request.identity, TEXT_PART, event.text))
                is ProviderEvent.Reasoning ->
                    draft.apply(DraftEvent.AppendReasoning(sequence, request.identity, REASONING_PART, event.text))
                is ProviderEvent.Completed -> received = TerminalState.Completed
                is ProviderEvent.Interrupted -> {
                    failureMessage = event.message
                    received = TerminalState.Interrupted
                }
                is ProviderEvent.Failed -> {
                    failureMessage = event.message
                    received = TerminalState.Failed
                }
                is ProviderEvent.ToolCall,
                is ProviderEvent.Image,
                is ProviderEvent.Fallback,
                is ProviderEvent.Usage,
                is ProviderEvent.Citation,
                -> Unit
            }
            received == null
        }.collect()
        return received
    }

    private suspend fun commit(snapshot: CheckpointSnapshot) {
        checkpointPort.commitTerminal(snapshot)
        terminalCommits++
        terminalState = TerminalState.Completed
    }

    private suspend fun saveDraft(snapshot: CheckpointSnapshot) {
        if (snapshot.parts.isEmpty()) return
        try {
            checkpointPort.writeCheckpoint(snapshot)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val detail = error.message ?: error.javaClass.simpleName
            failureMessage = listOfNotNull(failureMessage, "Could not save the draft: $detail").joinToString("\n")
        }
    }

    private companion object {
        const val TEXT_PART = "assistant:text"
        const val REASONING_PART = "assistant:reasoning"
        const val CANCELLED_CHECKPOINT_TIMEOUT_MILLIS = 2_000L
    }
}
