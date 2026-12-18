package io.zer0.muse.data.plugin

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

/** One bounded mailbox per operation. The producer waits for the guest to consume a chunk. */
internal class ToolPkgTransfers(private val scope: CoroutineScope) {
    private enum class Kind { EVENT, DONE }
    private data class Item(val kind: Kind, val value: JsonObject)
    private class Transfer(val checkActive: suspend () -> Unit) {
        val events = Channel<Item>(1)
        lateinit var job: Job
    }

    private val transfers = mutableMapOf<String, Transfer>()

    fun start(checkActive: suspend () -> Unit, produce: suspend (suspend (JsonObject) -> Unit) -> JsonObject): JsonObject {
        check(transfers.size < MAX_TRANSFERS) { "Too many open plugin transfers" }
        val id = UUID.randomUUID().toString()
        val transfer = Transfer(checkActive)
        transfers[id] = transfer
        transfer.job = scope.launch {
            try {
                val result = produce { transfer.events.send(Item(Kind.EVENT, it)) }
                transfer.events.send(Item(Kind.DONE, result))
                transfer.events.close()
            } catch (cancelled: CancellationException) {
                transfer.events.close(cancelled)
                throw cancelled
            } catch (error: Exception) {
                transfer.events.close(error)
            }
        }
        return buildJsonObject { put("id", id) }
    }

    suspend fun next(id: String): JsonObject {
        val transfer = requireNotNull(transfers[id]) { "Unknown plugin transfer" }
        val received = try {
            transfer.checkActive()
            withTimeoutOrNull(POLL_MS) { transfer.events.receiveCatching() }.also { transfer.checkActive() }
        } catch (error: Exception) {
            cancel(id)
            throw error
        }
            ?: return buildJsonObject { put("type", "pending") }
        val item = received.getOrNull()
        if (item?.kind != Kind.EVENT) transfers.remove(id)
        if (item == null) {
            val reason = received.exceptionOrNull()?.message
            error(reason?.take(250) ?: "Plugin transfer ended before completion")
        }
        return buildJsonObject {
            put("type", if (item.kind == Kind.EVENT) "event" else "done")
            put("value", item.value)
        }
    }

    fun cancel(id: String): Boolean {
        val transfer = transfers.remove(id) ?: return false
        transfer.job.cancel()
        transfer.events.cancel()
        return true
    }

    fun close() = transfers.keys.toList().forEach(::cancel)

    companion object {
        private const val MAX_TRANSFERS = 4
        const val POLL_MS = 100L
    }
}
