package io.zer0.muse.ui.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.Closeable
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

internal class Feedback82LoopbackModel(private val respond: (Int) -> Response) : Closeable {
    private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
    private val executor = Executors.newSingleThreadExecutor()
    private val recorded = CopyOnWriteArrayList<JsonObject>()
    private val finished = AtomicInteger()
    val baseUrl = "http://127.0.0.1:${server.localPort}/v1"
    val requests: List<JsonObject> get() = recorded.toList()
    val finishedResponses: Int get() = finished.get()

    private val listener = executor.submit {
        while (!server.isClosed) {
            val socket = try {
                server.accept()
            } catch (closed: SocketException) {
                if (server.isClosed) break
                throw closed
            }
            socket.use { connection ->
                connection.soTimeout = 5_000
                val request = readRequest(DataInputStream(connection.getInputStream().buffered()))
                recorded.add(request)
                val response = respond(recorded.lastIndex)
                val stream = request["stream"]?.jsonPrimitive?.booleanOrNull == true
                val body = response.body(stream).encodeToByteArray()
                val contentType = if (stream && response.status == "200 OK") "text/event-stream" else "application/json"
                try {
                    connection.getOutputStream().apply {
                        write(
                            (
                                "HTTP/1.1 ${response.status}\r\nContent-Type: $contentType\r\n" +
                                    "Content-Length: ${body.size}\r\n${response.headers}Connection: close\r\n\r\n"
                                ).encodeToByteArray(),
                        )
                        write(body)
                        flush()
                    }
                } catch (closed: SocketException) {
                    if (!response.allowPeerClose) throw closed
                    // The stop test deliberately closes the client before the synthetic completion arrives.
                }
                finished.incrementAndGet()
            }
        }
    }

    override fun close() {
        server.close()
        executor.shutdown()
        listener.get(10, TimeUnit.SECONDS)
    }

    @Suppress("DEPRECATION")
    private fun readRequest(input: DataInputStream): JsonObject {
        check(input.readLine()?.startsWith("POST /v1/chat/completions ") == true)
        val length = generateSequence(input::readLine).takeWhile(String::isNotEmpty)
            .single { it.substringBefore(':').equals("Content-Length", ignoreCase = true) }
            .substringAfter(':').trim().toInt()
        val body = ByteArray(length).also(input::readFully).decodeToString()
        return Json.parseToJsonElement(body).jsonObject
    }

    internal class Response private constructor(
        val status: String,
        val headers: String = "",
        val allowPeerClose: Boolean = false,
        val body: (stream: Boolean) -> String,
    ) {
        companion object {
            val rateLimited = Response("429 Too Many Requests", headers = "Retry-After: 120\r\n") {
                """{"error":{"message":"Fixture cooldown","type":"rate_limit_error"}}"""
            }
            val filtered = Response("200 OK") { stream ->
                if (stream) {
                    """data: {"choices":[{"index":0,"delta":{},"finish_reason":"content_filter"}]}""" + "\n\ndata: [DONE]\n\n"
                } else {
                    """{"choices":[{"index":0,"message":{"role":"assistant","content":""},"finish_reason":"content_filter"}]}"""
                }
            }
            val unexpected = Response("400 Bad Request") {
                """{"error":{"message":"Unexpected fixture request","type":"invalid_request_error"}}"""
            }

            fun completion(
                content: String? = null,
                reasoning: String? = null,
                emoji: String? = null,
                allowPeerClose: Boolean = false,
            ): Response = Response("200 OK", allowPeerClose = allowPeerClose) { stream ->
                val message = buildJsonObject {
                    put("role", "assistant")
                    content?.let { put("content", it) }
                    reasoning?.let { put("reasoning_content", it) }
                    if (emoji != null) {
                        val arguments = JsonPrimitive(buildJsonObject { put("emoji", emoji) }.toString())
                        val index = if (stream) "\"index\":0," else ""
                        put(
                            "tool_calls",
                            Json.parseToJsonElement(
                                """[{$index"id":"feedback82-reaction","type":"function","function":{"name":"react_message","arguments":$arguments}}]""",
                            ),
                        )
                    }
                }
                val finishReason = if (emoji == null) "stop" else "tool_calls"
                if (stream) {
                    """data: {"choices":[{"index":0,"delta":$message,"finish_reason":null}]}""" + "\n\n" +
                        """data: {"choices":[{"index":0,"delta":{},"finish_reason":"$finishReason"}]}""" +
                        "\n\ndata: [DONE]\n\n"
                } else {
                    """{"choices":[{"index":0,"message":$message,"finish_reason":"$finishReason"}]}"""
                }
            }
        }
    }
}
