package io.zer0.muse.tools

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * 仅在主线程操作。先占位再挂起，建页、自检和执行期间都不能被淘汰。
 * 等待者每次醒来重新查表，不能继续持有已被淘汰的实例。
 */
internal class JsSandboxPool<T : Any>(
    private val capacity: Int,
    private val create: (String) -> T,
    private val dispose: (T) -> Unit,
) {
    private class Slot<T>(val value: T, var busy: Boolean = false)

    private val slots = linkedMapOf<String, Slot<T>>()
    private var generation = 0L
    private var changed = CompletableDeferred<Unit>()

    suspend fun <R> use(key: String, block: suspend (T) -> R): R {
        val start = generation
        while (true) {
            if (start != generation) throw CancellationException("JS sandbox closed")
            currentCoroutineContext().ensureActive()
            val slot = reserve(key)
            if (slot == null) {
                changed.await()
                continue
            }
            try {
                return block(slot.value)
            } finally {
                if (slots[key] === slot) {
                    slot.busy = false
                    slots.remove(key)
                    slots[key] = slot
                    val signal = changed
                    changed = CompletableDeferred()
                    signal.complete(Unit)
                }
            }
        }
    }

    private fun reserve(key: String): Slot<T>? {
        slots[key]?.let { slot ->
            if (slot.busy) return null
            slot.busy = true
            return slot
        }
        if (slots.size >= capacity) {
            val victim = slots.entries.firstOrNull { !it.value.busy } ?: return null
            slots.remove(victim.key)
            dispose(victim.value.value)
        }
        return Slot(create(key), busy = true).also { slots[key] = it }
    }

    fun clear() {
        generation++
        val old = slots.values.toList()
        slots.clear()
        val signal = changed
        changed = CompletableDeferred()
        signal.cancel(CancellationException("JS sandbox closed"))
        old.forEach { dispose(it.value) }
    }
}
