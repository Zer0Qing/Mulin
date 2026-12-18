package io.zer0.muse.data.agentbot

import io.zer0.muse.terminal.TerminalJobOutcome
import io.zer0.muse.terminal.TerminalJobRegistry
import io.zer0.muse.terminal.classifyTerminalJobOutcome
import io.zer0.muse.tools.BotLiveYield
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal const val BOT_LIVE_TERMINAL_START = "terminal_job_start"

internal class BotLiveTerminalCall(
    private val ledger: BotLiveLedger,
    private val receipt: BotLiveReceipt,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<BotLiveTerminalCall>

    var accepted = false
        private set

    suspend fun submitted(job: TerminalJobRegistry.StartedJob) {
        val binding = receipt.binding
        val owner = binding.originSessionId
        if (job.ownerSessionId != owner || job.spaceId != binding.spaceId || job.assistantId != binding.botId ||
            job.taskId != binding.taskId || job.requestUserMessageId != binding.requestMessageId ||
            job.toolCallId != receipt.callId || !TerminalJobRegistry.workspaceJobs.ownsStartedJob(job, owner)
        ) {
            throw BotLiveYield("terminal_owner_changed")
        }
        withContext(NonCancellable) {
            val bound = ledger.bindTerminalReceipt(receipt, job.jobId)
            if (bound == null) {
                TerminalJobRegistry.workspaceJobs.kill(job.jobId, owner)
                throw BotLiveYield("terminal_receipt_unverified")
            }
            accepted = true
            BotLiveTerminalObservations.bind(bound, ledger)
        }
    }
}

internal suspend fun recordBotLiveTerminalSubmission(job: TerminalJobRegistry.StartedJob) {
    currentCoroutineContext()[BotLiveTerminalCall]?.submitted(job)
}

internal suspend fun recordBotLiveTerminalObservation(owner: String, snapshot: TerminalJobRegistry.Snapshot) {
    val fact = terminalReceiptFact(snapshot.state, snapshot.exitCode) ?: return
    BotLiveTerminalObservations.foregroundObserved(owner, snapshot.id, fact, snapshot.exitCode)
}

internal object BotLiveTerminalObservations {
    private data class Observation(val receipt: BotLiveReceipt, val ledger: BotLiveLedger)

    private val observations = ConcurrentHashMap<Pair<String, String>, Observation>()

    fun bind(receipt: BotLiveReceipt, ledger: BotLiveLedger) {
        val id = receipt.sourceKey ?: return
        observations[receipt.binding.originSessionId to id] = Observation(receipt, ledger)
    }

    fun remove(receipt: BotLiveReceipt) {
        val id = receipt.sourceKey ?: return
        val key = receipt.binding.originSessionId to id
        observations.computeIfPresent(key) { _, current -> current.takeUnless { it.receipt.receiptId == receipt.receiptId } }
    }

    suspend fun foregroundObserved(owner: String, id: String, fact: BotLiveReceiptFact, exitCode: Int?) {
        val observed = observations[owner to id] ?: return
        if (observed.ledger.recordTerminalReceipt(observed.receipt, fact, exitCode, foreground = true)) {
            remove(observed.receipt)
        }
    }
}

internal fun terminalReceiptFact(state: TerminalJobRegistry.State, exitCode: Int?): BotLiveReceiptFact? =
    when (classifyTerminalJobOutcome(state, exitCode)) {
        null -> null
        TerminalJobOutcome.EXITED_OK -> BotLiveReceiptFact.EXITED
        TerminalJobOutcome.EXITED_NONZERO -> BotLiveReceiptFact.NONZERO_EXIT
        TerminalJobOutcome.STOPPED_BY_USER -> BotLiveReceiptFact.INTERRUPTED
        TerminalJobOutcome.RESULT_UNKNOWN_LOST -> BotLiveReceiptFact.UNVERIFIED
    }

/** An interrupted observation does not prove that a user stopped a process. */
internal fun terminalStepStatus(fact: BotLiveReceiptFact?, exitCode: Int?): String = when (fact) {
    BotLiveReceiptFact.EXITED -> if (exitCode == 0) StepExecutionStatus.SUCCEEDED else BotTaskStatus.UNKNOWN
    BotLiveReceiptFact.NONZERO_EXIT ->
        if (exitCode != null && exitCode != 0) StepExecutionStatus.FAILED else BotTaskStatus.UNKNOWN
    BotLiveReceiptFact.INTERRUPTED -> StepExecutionStatus.CANCELLED
    BotLiveReceiptFact.UNVERIFIED, BotLiveReceiptFact.FILE_VERIFIED, BotLiveReceiptFact.CHILD_COMPLETED,
    BotLiveReceiptFact.CHILD_FAILED, null,
    -> BotTaskStatus.UNKNOWN
}
