package io.zer0.muse.terminal

import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.channels.Channel
import java.util.concurrent.atomic.AtomicBoolean

internal class TerminalInputQueue(capacity: Int = 32) {
    private val accepting = AtomicBoolean(true)
    private val entries = Channel<Input>(capacity, onUndeliveredElement = { it.written.complete(false) })

    val isAccepting: Boolean get() = accepting.get()

    fun offer(text: String): Deferred<Boolean>? {
        if (!isAccepting || text.length > MAX_INPUT_BYTES) return null
        val bytes = text.toByteArray()
        if (bytes.size > MAX_INPUT_BYTES) return null
        val input = Input(bytes)
        return input.written.takeIf { entries.trySend(input).isSuccess }
    }

    suspend fun consume(write: (ByteArray) -> Boolean) {
        for (entry in entries) {
            var delivered = false
            try {
                delivered = isAccepting && write(entry.bytes)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Logger.w("TerminalSession", "终端输入写入失败", error)
            } finally {
                entry.written.complete(delivered)
            }
        }
    }

    fun stop() {
        accepting.set(false)
        entries.cancel()
    }

    private data class Input(val bytes: ByteArray, val written: CompletableDeferred<Boolean> = CompletableDeferred())

    private companion object {
        const val MAX_INPUT_BYTES = 64 * 1024
    }
}
