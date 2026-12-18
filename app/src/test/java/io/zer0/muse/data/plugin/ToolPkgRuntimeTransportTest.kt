package io.zer0.muse.data.plugin

import io.zer0.muse.tools.script.SkillBridgeHttpClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ToolPkgRuntimeTransportTest {
    @Test fun httpPublishesWireChunksBeforeCompletionAndRetainsSplitUtf8() = kotlinx.coroutines.runBlocking {
        withServer { server, base ->
            val text = "a".repeat(4095) + "界" + "z".repeat(17)
            server.enqueue(MockResponse().setBody(text).throttleBody(4096, 400, TimeUnit.MILLISECONDS))
            val events = mutableListOf<String>()
            val first = CompletableDeferred<Unit>()
            val unblock = CompletableDeferred<Unit>()
            val response = async {
                localHttp().exchange(url(base)) { event ->
                    if (event.string("type") == "chunk") {
                        events.add(requireNotNull(event.string("chunk")))
                        first.complete(Unit)
                        unblock.await()
                    }
                }
            }
            withTimeout(5_000) { first.await() }
            try {
                assertFalse(response.isCompleted)
                assertTrue(events.first().all { it == 'a' })
            } finally {
                unblock.complete(Unit)
            }
            assertEquals(text, withTimeout(5_000) { response.await() }.string("content"))
            assertEquals(text, events.joinToString(""))
        }
    }

    @Test fun httpCancellationClosesStalledExchangeAndDoesNotPoisonNextRequest() = kotlinx.coroutines.runBlocking {
        withServer { server, base ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val response = async { localHttp().exchange(url(base)) }
            withContext(Dispatchers.IO) { requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)) }
            response.cancel()
            withTimeout(2_000) { response.join() }
            assertTrue(response.isCancelled)
            server.enqueue(MockResponse().setBody("ready"))
            assertEquals("ready", localHttp().exchange(url(base)).string("content"))
        }
    }

    @Test fun httpStreamsWhilePeerIsStillWaitingToWriteItsNextChunk() = kotlinx.coroutines.runBlocking {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5_000
            val first = CompletableDeferred<String>()
            val sendRest = CompletableDeferred<Unit>()
            coroutineScope {
                val peer = async(Dispatchers.IO) {
                    server.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val reader = socket.getInputStream().bufferedReader()
                        while (!reader.readLine().isNullOrEmpty()) continue
                        val output = socket.getOutputStream()
                        output.write("HTTP/1.1 200 OK\r\nContent-Length: 6\r\nConnection: close\r\n\r\nabc".encodeToByteArray())
                        output.flush()
                        withTimeout(5_000) { sendRest.await() }
                        output.write("def".encodeToByteArray())
                        output.flush()
                    }
                }
                val result = async {
                    localHttp().exchange(url("http://127.0.0.1:${server.localPort}/fixture")) { event ->
                        event.string("chunk")?.let { first.complete(it) }
                    }
                }
                try {
                    assertEquals("abc", withTimeout(3_000) { first.await() })
                } finally {
                    sendRest.complete(Unit)
                }
                assertEquals("abcdef", withTimeout(3_000) { result.await() }.string("content"))
                peer.await()
            }
        }
    }

    @Test fun socketTransfersTextAndBinaryAndUsesPinnedAddressPolicy() = kotlinx.coroutines.runBlocking {
        withServer { server, base ->
            server.enqueue(
                MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        webSocket.send(text.uppercase())
                    }
                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                        webSocket.send(bytes)
                    }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason)
                    }
                }),
            )
            val endpoint = url(base.replace("http:", "ws:"))
            val socket = ToolPkgSocket()
            try {
                assertTrue(runCatching { ToolPkgHttp().openWebSocket(endpoint, true, socket, socket::attach) }.isFailure)
                assertEquals(0, server.requestCount)
                localHttp().openWebSocket(endpoint, true, socket, socket::attach)
                assertEquals("open", next(socket).string("type"))
                assertTrue(socket.send(buildJsonObject { put("text", "hello") }))
                assertEquals("HELLO", next(socket).string("text"))
                assertTrue(socket.send(buildJsonObject { put("base64", "AAH/") }))
                assertEquals("AAH/", next(socket).string("base64"))
                assertTrue(socket.close(1000, "done"))
                val close = next(socket)
                assertEquals("close", close.string("type"))
                assertEquals(1000, close.int("code"))
                assertEquals("done", close.string("reason"))
            } finally {
                socket.dispose()
            }
        }
    }

    @Test fun transferRevocationCancelsProducerAndDropsItsBufferedEvent() = kotlinx.coroutines.runBlocking {
        val allowed = AtomicBoolean(true)
        val started = CompletableDeferred<Unit>()
        val cleaned = CompletableDeferred<Unit>()
        val transfers = ToolPkgTransfers(this)
        val id = requireNotNull(
            transfers.start({ check(allowed.get()) { "revoked" } }) { event ->
                try {
                    event(buildJsonObject { put("number", 1) })
                    started.complete(Unit)
                    awaitCancellation()
                } finally {
                    cleaned.complete(Unit)
                }
            }.string("id"),
        )
        withTimeout(2_000) { started.await() }
        allowed.set(false)
        assertEquals("revoked", runCatching { transfers.next(id) }.exceptionOrNull()?.message)
        withTimeout(2_000) { cleaned.await() }
        assertTrue(runCatching { transfers.next(id) }.isFailure)
    }

    @Test fun ipcMailboxRetiresPendingCallsAndRestartsWithAnEmptyQueue() = kotlinx.coroutines.runBlocking {
        val identity = ToolPkgIdentity("test", "fixture")
        val old = ToolPkgBackgroundSession(identity)
        val request = buildJsonObject {
            put("channel", "echo")
            put("payload", 7)
        }
        val inflight = async { runCatching { old.call(request) } }
        val oldMessage = withTimeout(2_000) { old.next() }
        assertEquals("echo", oldMessage.string("channel"))
        old.close()
        assertTrue(withTimeout(2_000) { inflight.await() }.isFailure)
        val next = ToolPkgBackgroundSession(identity)
        try {
            assertTrue(next.next().bool("pending"))
            val newCall = async { next.call(request) }
            val incoming = withTimeout(2_000) { next.next() }
            assertEquals(7, incoming.int("payload"))
            next.reply(
                buildJsonObject {
                    put("id", requireNotNull(incoming.string("id")))
                    put("value", 14)
                },
            )
            assertEquals(JsonPrimitive(14), withTimeout(2_000) { newCall.await() })
        } finally {
            next.close()
        }
    }

    private suspend fun next(socket: ToolPkgSocket) = withTimeout(5_000) {
        var event = socket.next()
        while (event.string("type") == "pending") event = socket.next()
        event
    }

    private suspend fun withServer(test: suspend (MockWebServer, String) -> Unit) {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            test(server, server.url("/fixture").newBuilder().host("127.0.0.1").toString())
        }
    }

    private fun url(value: String) = buildJsonObject { put("url", value) }
    private fun localHttp() = ToolPkgHttp(SkillBridgeHttpClient(addressAllowed = { it.isLoopbackAddress }))
}
