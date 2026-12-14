package io.zer0.muse.data.plugin

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.decodeBase64
import java.util.UUID

internal class ToolPkgSocket : WebSocketListener() {
    val id: String = UUID.randomUUID().toString()
    private val events = Channel<JsonObject>(8)
    private val socket = java.util.concurrent.atomic.AtomicReference<WebSocket>()
    private val disposed = java.util.concurrent.atomic.AtomicBoolean()

    fun attach(connection: WebSocket) {
        if (disposed.get()) {
            connection.cancel()
        } else {
            socket.set(connection)
            if (disposed.get()) socket.getAndSet(null)?.cancel()
        }
    }

    override fun onOpen(webSocket: WebSocket, response: Response) {
        attach(webSocket)
        enqueue(webSocket, buildJsonObject { put("type", "open") })
    }

    override fun onMessage(webSocket: WebSocket, text: String) {
        if (text.length > MAX_MESSAGE_BYTES || text.encodeToByteArray().size > MAX_MESSAGE_BYTES) {
            fail(webSocket, "WebSocket message too large")
            return
        }
        enqueue(
            webSocket,
            buildJsonObject {
                put("type", "message")
                put("text", text)
            },
        )
    }

    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
        if (bytes.size > MAX_MESSAGE_BYTES) {
            fail(webSocket, "WebSocket message too large")
            return
        }
        enqueue(
            webSocket,
            buildJsonObject {
                put("type", "message")
                put("base64", bytes.base64())
            },
        )
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        // Codes reserved for an empty close frame cannot be sent back on the wire.
        webSocket.close(if (code == 1005) 1000 else code, null)
    }

    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
        enqueue(
            webSocket,
            buildJsonObject {
                put("type", "close")
                put("code", code)
                put("reason", reason)
            },
        )
        events.close()
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        events.close(
            IllegalStateException(
                response?.let { "WebSocket handshake failed (HTTP ${it.code})" }
                    ?: "WebSocket connection interrupted",
            ),
        )
    }

    private fun enqueue(connection: WebSocket, event: JsonObject) {
        if (events.trySend(event).isFailure && !disposed.get()) fail(connection, "WebSocket receive queue is full")
    }

    private fun fail(connection: WebSocket, reason: String) {
        events.close(IllegalStateException(reason))
        connection.cancel()
    }

    suspend fun next(): JsonObject {
        val received = withTimeoutOrNull(ToolPkgTransfers.POLL_MS) { events.receiveCatching() }
        received?.exceptionOrNull()?.let { throw it }
        return received?.getOrNull() ?: buildJsonObject { put("type", if (received == null) "pending" else "closed") }
    }

    fun send(args: JsonObject): Boolean {
        val active = requireNotNull(socket.get()) { "WebSocket is not connected" }
        check(active.queueSize() <= MAX_QUEUE_BYTES) { "WebSocket send queue is full" }
        val binary = args.string("base64")
        return if (binary == null) {
            val text = requireNotNull(args.string("text"))
            require(text.length <= MAX_MESSAGE_BYTES && text.encodeToByteArray().size <= MAX_MESSAGE_BYTES)
            active.send(text)
        } else {
            require(binary.length <= MAX_MESSAGE_BYTES * 2)
            val bytes = requireNotNull(binary.decodeBase64())
            require(bytes.size <= MAX_MESSAGE_BYTES)
            active.send(bytes)
        }
    }

    fun close(code: Int, reason: String): Boolean = socket.get()?.close(code, reason) ?: false

    fun revoke(reason: String) {
        events.close(IllegalStateException(reason))
    }

    fun dispose() {
        events.cancel()
        stopConnection()
    }

    fun stopConnection() {
        disposed.set(true)
        socket.getAndSet(null)?.cancel()
    }

    companion object {
        private const val MAX_MESSAGE_BYTES = 64 * 1024
        private const val MAX_QUEUE_BYTES = 256L * 1024L
    }
}
