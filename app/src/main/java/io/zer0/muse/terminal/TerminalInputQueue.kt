package io.zer0.muse.terminal

import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.channels.Channel
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 会话内有序输入队列：一条输入进入 transport 后不再重试。
 *
 * 每条输入可以带一个所有者（观察者标识）。观察者离开或切换时调用 [revoke] 撤销其尚未
 * 写入 transport 的排队输入，结果记为 [TerminalWriteResult.NOT_WRITTEN]，之后也不会重发。
 */
internal class TerminalInputQueue(capacity: Int = 32) {
    private val accepting = AtomicBoolean(true)
    private val lock = Any()
    private val pending = LinkedHashSet<Input>()
    private val entries = Channel<Input>(capacity, onUndeliveredElement = {
        it.finish(TerminalWriteResult.NOT_WRITTEN)
    })

    val isAccepting: Boolean get() = accepting.get()

    fun offer(text: String): Deferred<TerminalWriteResult>? = offer(text, null)

    fun offer(text: String, owner: Any?): Deferred<TerminalWriteResult>? {
        if (!isAccepting || text.length > MAX_INPUT_BYTES) return null
        val bytes = text.toByteArray()
        if (bytes.size > MAX_INPUT_BYTES) return null
        val input = Input(bytes, owner, CompletableDeferred())
        val accepted = synchronized(lock) {
            if (!isAccepting) {
                false
            } else if (entries.trySend(input).isFailure) {
                false
            } else {
                pending += input
                true
            }
        }
        return if (accepted) input.receipt else null
    }

    /** 撤销某位所有者尚未开始写入的输入；已经交给 transport 的输入保持其结果，不重试。 */
    fun revoke(owner: Any?) {
        synchronized(lock) {
            val iterator = pending.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.owner == owner) {
                    entry.revoked = true
                    entry.finish(TerminalWriteResult.NOT_WRITTEN)
                    iterator.remove()
                }
            }
        }
    }

    suspend fun consume(write: (ByteArray) -> TerminalWriteResult) {
        consume(accept = { true }, write = { _, bytes -> write(bytes) })
    }

    suspend fun consume(
        accept: (Any?) -> Boolean,
        write: (Any?, ByteArray) -> TerminalWriteResult,
    ) {
        for (entry in entries) {
            val allowed = synchronized(lock) {
                pending.remove(entry)
                isAccepting && !entry.revoked && accept(entry.owner)
            }
            var result = TerminalWriteResult.NOT_WRITTEN
            try {
                if (allowed) {
                    result = TerminalWriteResult.UNCONFIRMED
                    result = write(entry.owner, entry.bytes)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Logger.w("TerminalSession", "终端输入写入失败", error)
            } finally {
                entry.finish(result)
            }
        }
    }

    fun stop() {
        accepting.set(false)
        entries.cancel()
        synchronized(lock) { pending.clear() }
    }

    private class Input(
        val bytes: ByteArray,
        val owner: Any?,
        val receipt: CompletableDeferred<TerminalWriteResult>,
    ) {
        @Volatile
        var revoked: Boolean = false

        fun finish(result: TerminalWriteResult) {
            receipt.complete(result)
        }
    }

    private companion object {
        const val MAX_INPUT_BYTES = 64 * 1024
    }
}
