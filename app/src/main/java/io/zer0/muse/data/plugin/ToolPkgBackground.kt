package io.zer0.muse.data.plugin

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal data class ToolPkgIdentity(val id: String, val signature: String)

internal class ToolPkgBackgroundSession(val identity: ToolPkgIdentity) : AbstractCoroutineContextElement(Key) {
    private data class Call(val id: String, val request: JsonObject, val reply: CompletableDeferred<JsonElement>)
    private val mailbox = Channel<Call>(8)
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JsonElement>>()

    suspend fun call(request: JsonObject): JsonElement {
        require(request.toString().length <= MAX_MESSAGE_CHARS) { "IPC payload too large" }
        val call = Call(UUID.randomUUID().toString(), request, CompletableDeferred())
        check(pending.size < MAX_PENDING) { "IPC mailbox is full" }
        pending[call.id] = call.reply
        try {
            check(mailbox.trySend(call).isSuccess) { "IPC mailbox is full or closed" }
            return withTimeoutOrNull(5_000) { call.reply.await() } ?: error("IPC call timed out")
        } finally {
            pending.remove(call.id)?.cancel()
        }
    }

    suspend fun next(): JsonObject = withTimeoutOrNull(ToolPkgTransfers.POLL_MS) {
        var call = mailbox.receive()
        while (!call.reply.isActive) call = mailbox.receive()
        JsonObject(call.request + ("id" to JsonPrimitive(call.id)))
    } ?: buildJsonObject { put("pending", true) }

    fun reply(args: JsonObject) {
        val id = requireNotNull(args.string("id"))
        val result = pending[id] ?: return
        val error = args.string("error")
        val value = args["value"] ?: JsonNull
        if (error != null) {
            result.completeExceptionally(IllegalStateException(error.take(250)))
        } else if (value.toString().length > MAX_MESSAGE_CHARS) {
            result.completeExceptionally(IllegalStateException("IPC result too large"))
        } else {
            result.complete(value)
        }
    }

    fun close() {
        mailbox.cancel()
        pending.values.forEach { it.completeExceptionally(IllegalStateException("IPC context stopped")) }
        pending.clear()
    }

    companion object Key : CoroutineContext.Key<ToolPkgBackgroundSession> {
        private const val MAX_PENDING = 9
        private const val MAX_MESSAGE_CHARS = 64 * 1024
    }
}
