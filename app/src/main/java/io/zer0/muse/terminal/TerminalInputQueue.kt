package io.zer0.muse.terminal

import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.channels.Channel
import java.util.concurrent.atomic.AtomicBoolean

internal class TerminalInputQueue(capacity: Int = 32) {
    private val accepting = AtomicBoolean(true)
    private val entries = Channel<Input>(capacity, onUndeliveredElement = {
        it.receipt.complete(TerminalWriteResult.NOT_WRITTEN)
    })

    val isAccepting: Boolean get() = accepting.get()

    fun offer(text: String): Deferred<TerminalWriteResult>? {
        if (!isAccepting || text.length > MAX_INPUT_BYTES) return null
        val bytes = text.toByteArray()
        if (bytes.size > MAX_INPUT_BYTES) return null
        val input = Input(bytes)
        return input.receipt.takeIf { entries.trySend(input).isSuccess }
    }

    suspend fun consume(write: (ByteArray) -> TerminalWriteResult) {
        for (entry in entries) {
            var result = TerminalWriteResult.NOT_WRITTEN
            try {
                if (isAccepting) {
                    result = TerminalWriteResult.UNCONFIRMED
                    result = write(entry.bytes)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Logger.w("TerminalSession", "终端输入写入失败", error)
            } finally {
                entry.receipt.complete(result)
            }
        }
    }

    fun stop() {
        accepting.set(false)
        entries.cancel()
    }

    private data class Input(
        val bytes: ByteArray,
        val receipt: CompletableDeferred<TerminalWriteResult> = CompletableDeferred(),
    )

    private companion object {
        const val MAX_INPUT_BYTES = 64 * 1024
    }
}
