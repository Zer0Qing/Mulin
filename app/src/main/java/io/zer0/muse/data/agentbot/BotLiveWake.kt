package io.zer0.muse.data.agentbot

import android.content.Context
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatRequestMode
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.UIMessage
import io.zer0.ai.core.UtilityPurpose
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.terminal.TerminalJobRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

internal object BotLiveForegroundReceipts {
    private val turns = mutableMapOf<String, MutableSet<Job>>()
    private var serial = 0L
    private val lastStart = mutableMapOf<String, Long>()

    @Synchronized
    fun track(botId: String, job: Job) {
        if (!turns.getOrPut(botId) { mutableSetOf() }.add(job)) return
        lastStart[botId] = ++serial
        job.invokeOnCompletion {
            synchronized(this) {
                val active = turns[botId] ?: return@synchronized
                active.remove(job)
                if (active.isEmpty()) turns.remove(botId)
            }
        }
    }

    @Synchronized
    fun isBusy(botId: String): Boolean = turns[botId]?.isNotEmpty() == true

    @Synchronized
    fun idleRevision(botId: String): Long? = if (isBusy(botId)) null else lastStart[botId] ?: 0L
}

internal class BotLiveWakeQueue(
    private val ledger: BotLiveLedger,
    private val scope: CoroutineScope,
    private val wake: () -> Unit,
    private val continueWork: suspend (BotLiveReceipt, BotLiveWakeWork, suspend () -> Boolean, () -> Unit) -> BotLiveWakeNext?,
    private val observeTerminal: (String, String, (TerminalJobRegistry.State, Int?) -> Unit) -> AutoCloseable? =
        TerminalJobRegistry.workspaceJobs::observeCompletion,
    private val stopTerminal: (String, String) -> Boolean = TerminalJobRegistry.workspaceJobs::kill,
) {
    private data class Watch(val receipt: BotLiveReceipt, val handle: AutoCloseable)
    private data class Completion(val fact: BotLiveReceiptFact, val exitCode: Int?)

    private val watches = mutableMapOf<String, Watch>()
    private val terminalCompletions = ConcurrentHashMap<String, Completion>()
    private var active: Job? = null

    val isRunning: Boolean get() = active?.isActive == true

    suspend fun drive(generation: Long, mayStart: () -> Boolean, onStarted: () -> Unit) {
        val pending = ledger.pendingWakeReceipts(generation)
        val pendingById = pending.associateBy { it.receiptId }
        terminalCompletions.keys.retainAll(pendingById.keys)
        for ((id, watch) in watches.toMap()) {
            if (pendingById[id]?.stage != BotLiveReceiptStage.WAITING) {
                stopWatching(watch, revoked = ledger.shouldStopTerminalJob(watch.receipt))
            }
        }
        for (receipt in pending) {
            if (ledger.reconcileWakeReceipt(receipt)) {
                val revoked = ledger.shouldStopTerminalJob(receipt)
                val watch = watches[receipt.receiptId]
                if (watch != null) {
                    stopWatching(watch, revoked)
                } else if (revoked && receipt.sourceKey != null) {
                    stopTerminal(receipt.sourceKey, receipt.binding.originSessionId)
                    BotLiveTerminalObservations.remove(receipt)
                }
                continue
            }
            when (receipt.stage) {
                BotLiveReceiptStage.WAITING -> {
                    observe(receipt)
                    terminalCompletions[receipt.receiptId]?.let { completion ->
                        if (ledger.recordTerminalReceipt(receipt, completion.fact, completion.exitCode)) wake()
                        terminalCompletions.remove(receipt.receiptId, completion)
                    }
                }
                BotLiveReceiptStage.READY -> {
                    if (isRunning || !mayStart()) continue
                    val idle = BotLiveForegroundReceipts.idleRevision(receipt.binding.botId) ?: continue
                    val claimed = ledger.claimWakeReceipt(receipt) ?: continue
                    launchContinuation(claimed, idle, onStarted)
                }
                BotLiveReceiptStage.CLAIMED -> if (!isRunning) ledger.recoverWakeClaim(receipt)
                BotLiveReceiptStage.CONSUMED, BotLiveReceiptStage.REVIEW,
                BotLiveReceiptStage.PREPARED, BotLiveReceiptStage.OBSERVED, BotLiveReceiptStage.DELIVERED,
                BotLiveReceiptStage.DISMISSED,
                -> Unit
            }
        }
    }

    private suspend fun observe(receipt: BotLiveReceipt) {
        if (receipt.receiptId in watches) return
        val id = receipt.sourceKey ?: return
        val owner = receipt.binding.originSessionId
        val handle = observeTerminal(id, owner) { state, exitCode ->
            val fact = terminalReceiptFact(state, exitCode)
            if (fact != null) {
                terminalCompletions.putIfAbsent(receipt.receiptId, Completion(fact, exitCode))
                wake()
            }
        }
        if (handle == null) {
            ledger.reconcileWakeReceipt(receipt, lostJob = true)
            BotLiveTerminalObservations.remove(receipt)
        } else {
            watches[receipt.receiptId] = Watch(receipt, handle)
        }
    }

    private fun stopWatching(watch: Watch, revoked: Boolean) {
        val receipt = watch.receipt
        watches.remove(receipt.receiptId)
        watch.handle.close()
        terminalCompletions.remove(receipt.receiptId)
        if (revoked && receipt.sourceKey != null) {
            BotLiveTerminalObservations.remove(receipt)
            stopTerminal(receipt.sourceKey, receipt.binding.originSessionId)
        }
    }

    private fun launchContinuation(receipt: BotLiveReceipt, foregroundRevision: Long, onDispatched: () -> Unit) {
        active = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val foregroundCurrent = {
                BotLiveForegroundReceipts.idleRevision(receipt.binding.botId) == foregroundRevision
            }
            val current: suspend () -> Boolean = {
                foregroundCurrent() && ledger.wakeWork(receipt) != null
            }
            val dispatched = AtomicBoolean(false)
            var answer: BotLiveWakeNext? = null
            try {
                answer = withTimeoutOrNull(20_000L) {
                    coroutineScope {
                        val response = async {
                            val work = ledger.wakeWork(receipt) ?: return@async null
                            if (!foregroundCurrent()) return@async null
                            continueWork(receipt, work, current) {
                                if (dispatched.compareAndSet(false, true)) onDispatched()
                            }
                        }
                        val watcher = async { while (current()) delay(200L) }
                        try {
                            select<BotLiveWakeNext?> {
                                response.onAwait { it }
                                watcher.onAwait { null }
                            }
                        } finally {
                            response.cancel()
                            watcher.cancel()
                        }
                    }
                }
            } catch (stopped: CancellationException) {
                throw stopped
            } catch (error: Exception) {
                Logger.w("BotLiveWakeQueue", "Task continuation unavailable: ${error.javaClass.simpleName}")
            } finally {
                withContext(NonCancellable) {
                    ledger.finishWakeExplanation(
                        receipt, answer, foregroundChanged = !foregroundCurrent(), dispatchStarted = dispatched.get(),
                    )
                }
                wake()
            }
        }
    }
}

internal suspend fun continueBotLiveWork(
    chat: ChatService,
    provider: ProviderConfig,
    model: Model,
    work: BotLiveWakeWork,
    current: suspend () -> Boolean,
    markDispatch: () -> Unit,
): BotLiveWakeNext? {
    val response = chat.completeText(
        messages = listOf(
            UIMessage(
                role = MessageRole.SYSTEM,
                content = "Continue the approved task goal by reviewing the available evidence and selecting a user next step. " +
                    "Select exactly one allowed token and return only that token. EXITED means exit zero. " +
                    "It proves neither task completion nor file creation. A verified file count only covers files " +
                    "already attested for this task before the command. A nonzero exit does not identify the cause. " +
                    "No tools, further execution or authorizations are available.",
            ),
            UIMessage(
                role = MessageRole.SYSTEM,
                content = "Approved goal: ${work.goal.name}. Verified facts: terminal=${work.fact.name}; " +
                    "exitCode=${work.exitCode ?: "unavailable"}; previouslyVerifiedFiles=${work.verifiedFileCount}. " +
                    "Allowed next steps: ${work.choices().joinToString { it.name }}.",
            ),
        ),
        providerConfig = provider, model = model, tools = emptyList(), nativeWebSearch = false,
        reasoningLevel = ReasoningLevel.OFF, maxTokens = 40, mode = ChatRequestMode.UTILITY,
        utilityPurpose = UtilityPurpose.AGENT_BACKGROUND, requireCurrentBinding = true, singleAttempt = true,
        beforeDispatch = {
            check(current()) { "Receipt authorization changed" }
            markDispatch()
        },
    )
    if (!current() || !response.toolCalls.isNullOrEmpty()) return null
    return work.readChoice(response.text)
}

internal fun botLiveReceiptText(context: Context, receipt: BotLiveReceipt, work: BotLiveWakeWork?): String {
    val resource = when (receipt.fact) {
        BotLiveReceiptFact.EXITED -> R.string.ux91_wake_terminal_exited
        BotLiveReceiptFact.NONZERO_EXIT -> R.string.ux91_wake_terminal_failed
        BotLiveReceiptFact.INTERRUPTED -> R.string.ux91_wake_terminal_interrupted
        BotLiveReceiptFact.FILE_VERIFIED -> R.string.ux91_wake_file_verified
        BotLiveReceiptFact.CHILD_COMPLETED -> R.string.ux91_wake_child_complete
        BotLiveReceiptFact.CHILD_FAILED -> R.string.ux91_wake_child_failed
        BotLiveReceiptFact.UNVERIFIED, null -> R.string.ux91_wake_needs_review
    }
    val fact = if (receipt.fact == BotLiveReceiptFact.NONZERO_EXIT && receipt.exitCode != null) {
        context.getString(resource, receipt.exitCode)
    } else {
        context.getString(resource)
    }
    val assessment = work?.let {
        when (it.goal) {
            BotLiveWakeGoal.REVIEW_RESULT -> context.getString(R.string.ux91_wake_result_not_verified)
            BotLiveWakeGoal.VERIFY_SAVED_FILES -> if (it.verifiedFileCount == 0) {
                context.getString(R.string.ux91_wake_files_need_evidence)
            } else {
                context.resources.getQuantityString(
                    R.plurals.ux91_wake_previous_verified_files,
                    it.verifiedFileCount,
                    it.verifiedFileCount,
                )
            }
            BotLiveWakeGoal.EXPLAIN_AND_PLAN -> if (it.fact == BotLiveReceiptFact.NONZERO_EXIT) {
                context.getString(R.string.ux91_wake_cause_not_verified)
            } else {
                context.getString(R.string.ux91_wake_result_not_verified)
            }
        }
    }
    val choice = receipt.nextStep?.takeIf { it in work?.choices().orEmpty() }
    val next = when (choice) {
        BotLiveWakeNext.COMPARE_WITH_GOAL -> R.string.ux91_wake_compare_goal
        BotLiveWakeNext.REVIEW_VERIFIED_FILES -> R.string.ux91_wake_review_files
        BotLiveWakeNext.REQUEST_FILE_EVIDENCE -> R.string.ux91_wake_attach_file
        BotLiveWakeNext.INSPECT_FAILED_STEP -> R.string.ux91_wake_inspect_failed_step
        BotLiveWakeNext.CONFIRM_NEXT_STEP, null -> R.string.ux91_wake_manual_next_step
    }
    return listOfNotNull(fact, assessment, context.getString(next)).distinct().joinToString("\n\n")
}
