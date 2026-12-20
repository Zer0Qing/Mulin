package io.zer0.muse.ui.chat

import io.zer0.ai.core.CallReceipt
import io.zer0.common.Logger
import io.zer0.muse.ui.speech.VoiceConversationOrigin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal data class PendingCallReceipt(val origin: VoiceConversationOrigin, val receipt: CallReceipt)

internal class CallReceiptRetries(private val store: PendingCallReceiptStore? = null) {
    private val failed = MutableStateFlow<List<PendingCallReceipt>>(emptyList())
    val pending = failed.asStateFlow()

    fun discardFromMemory(sessionId: String) {
        failed.update { items -> items.filterNot { it.origin.sessionId == sessionId } }
    }

    fun forgetSession(sessionId: String) {
        discardFromMemory(sessionId)
        store?.forgetSession(sessionId)
    }

    fun take(item: PendingCallReceipt): Boolean {
        val items = failed.value
        return item in items && failed.compareAndSet(items, items - item)
    }

    fun dismiss(item: PendingCallReceipt) {
        failed.update { items -> items.filterNot { it.receipt.callId == item.receipt.callId } }
        store?.remove(item.receipt.callId)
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
        if (store != null) kotlinx.coroutines.withContext(io.zer0.common.AppDispatchers.io) {
            if (saved) store.remove(item.receipt.callId) else store.remember(item.origin, item.receipt)
        }
        failed.update { items ->
            val others = items.filterNot { it.receipt.callId == item.receipt.callId }
            if (saved) others else others + item
        }
        return saved
    }

    /**
     * 重开后把上次没写进会话的回执放回待重试列表。
     * 只换写入代次，不改回执内容；同一张卡已在内存里时不重复加入。
     */
    fun restorePending(sessionId: String, generation: Long, assistantId: String? = null): List<PendingCallReceipt> {
        val restored = store?.loadFor(sessionId, generation).orEmpty()
            .filter { assistantId == null || it.origin.assistantId == assistantId }
        if (restored.isEmpty()) return emptyList()
        failed.update { items ->
            val known = items.map { it.receipt.callId }.toSet()
            items + restored.filterNot { it.receipt.callId in known }
        }
        return restored
    }
}
