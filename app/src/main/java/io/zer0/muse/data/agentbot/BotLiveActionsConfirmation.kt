package io.zer0.muse.data.agentbot

import io.zer0.muse.tools.BotLiveBrowserPhase
import io.zer0.muse.tools.BotLiveBrowserState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.time.YearMonth

internal class BotLiveActionPage(private val state: StateFlow<BotLiveBrowserState>, private val generation: Long) {
    fun current(): Boolean = state.value.let {
        it.phase == BotLiveBrowserPhase.AUTOMATIC && it.hasPreview && it.pageGeneration == generation
    }
}

internal class BotLivePendingAction(
    private val ledger: BotLiveLedger,
    val permit: BotLivePermit,
    val receipt: BotLiveActionReceipt,
    val origin: String,
    val month: YearMonth,
    val region: String,
    val page: BotLiveActionPage,
) {
    val response = CompletableDeferred<Boolean>()

    fun matches(binding: BotLiveBinding, expectedVersion: Long, expectedSequence: Long): Boolean =
        permit.binding == binding && permit.stateVersion == expectedVersion && permit.controlSequence == expectedSequence &&
            receipt.stateVersion == expectedVersion && receipt.controlSequence == expectedSequence

    suspend fun approve(binding: BotLiveBinding, expectedVersion: Long, expectedSequence: Long): Boolean {
        if (!matches(binding, expectedVersion, expectedSequence) || !isWaiting()) return false
        if (!ledger.authorizeAction(binding, receipt.actionId, receipt.actionDigest, receipt.confirmationId)) return false
        return isWaiting() && response.complete(true)
    }

    suspend fun decline(binding: BotLiveBinding, expectedVersion: Long, expectedSequence: Long): Boolean {
        if (!matches(binding, expectedVersion, expectedSequence) || !isWaiting()) return false
        ledger.enqueueUiCommand(binding, BotLiveCommandKind.PAUSE, receipt.confirmationId, expectedVersion) ?: return false
        response.complete(false)
        return true
    }

    private suspend fun isWaiting(): Boolean = !response.isCompleted && BotLiveActionConfirmations.contains(this) &&
        page.current() && BotLiveFeatures.enabled(permit.binding.botId) && BotLiveFeatures.web(permit.binding.botId) &&
        ledger.canExecute(permit) && page.current()
}

internal object BotLiveActionConfirmations {
    private val pending = MutableStateFlow<Map<BotLiveBinding, BotLivePendingAction>>(emptyMap())

    fun observe(binding: BotLiveBinding) = pending.map { it[binding] }.distinctUntilChanged()

    fun contains(action: BotLivePendingAction): Boolean = pending.value[action.permit.binding] === action

    fun offer(action: BotLivePendingAction): Boolean {
        val binding = action.permit.binding
        while (true) {
            val current = pending.value
            if (binding in current) return false
            if (pending.compareAndSet(current, current + (binding to action))) return true
        }
    }

    fun remove(action: BotLivePendingAction) {
        val binding = action.permit.binding
        while (true) {
            val current = pending.value
            if (current[binding] !== action) return
            if (pending.compareAndSet(current, current - binding)) return
        }
    }
}
