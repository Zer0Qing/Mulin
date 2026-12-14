package io.zer0.muse.ui.chat

import io.zer0.ai.core.CallReceipt
import io.zer0.common.Logger
import io.zer0.muse.ui.speech.VoiceConversationOrigin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal data class PendingCallReceipt(val origin: VoiceConversationOrigin, val receipt: CallReceipt)

internal class CallReceiptRetries {
    private val failed = MutableStateFlow<List<PendingCallReceipt>>(emptyList())
    val pending = failed.asStateFlow()

    fun forgetSession(sessionId: String) {
        failed.update { items -> items.filterNot { it.origin.sessionId == sessionId } }
    }

    fun take(item: PendingCallReceipt): Boolean {
        val items = failed.value
        return item in items && failed.compareAndSet(items, items - item)
    }

    suspend fun save(item: PendingCallReceipt, write: suspend () -> Boolean): Boolean {
        val saved = try {
            write()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w("LiveCall", "Receipt storage failed (${error.javaClass.simpleName})")
            false
        }
        failed.update { items ->
            val others = items.filterNot { it.receipt.callId == item.receipt.callId }
            if (saved) others else others + item
        }
        return saved
    }
}
