package io.zer0.muse.ui.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.Closeable
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal class Feedback81LoopbackModel(private val responseAt: (Int) -> Response) : Closeable {
    private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
    private val listener = Executors.newSingleThreadExecutor()
    private val received = CopyOnWriteArrayList<JsonObject>()
    val baseUrl = "http://127.0.0.1:${server.localPort}/v1"
    val requests: List<JsonObject> get() = received.toList()

    private val serving = listener.submit {
        while (!server.isClosed) {
            val socket = try {
                server.accept()
            } catch (closed: SocketException) {
                if (server.isClosed) break
                throw closed
            }
            socket.use { connection ->
                connection.soTimeout = 5_000
                received.add(readRequest(DataInputStream(connection.getInputStream().buffered())))
                responseAt(received.lastIndex).writeTo(connection.getOutputStream())
            }
        }
    }

    override fun close() {
        server.close()
        listener.shutdown()
        serving.get(10, TimeUnit.SECONDS)
    }

    @Suppress("DEPRECATION")
    private fun readRequest(input: DataInputStream): JsonObject {
        check(input.readLine()?.startsWith("POST /v1/chat/completions ") == true)
        val contentLength = generateSequence(input::readLine).takeWhile(String::isNotEmpty)
            .single { it.substringBefore(':').equals("Content-Length", ignoreCase = true) }
            .substringAfter(':').trim().toInt()
        val body = ByteArray(contentLength).also(input::readFully).decodeToString()
        return Json.parseToJsonElement(body).jsonObject
    }

    class Response private constructor(
        private val status: String,
        private val first: String,
        private val contentType: String = "application/json",
        private val headers: String = "",
        private val rest: String = "",
        private val release: CountDownLatch? = null,
    ) {
        fun writeTo(output: OutputStream) {
            val firstBytes = first.encodeToByteArray()
            val restBytes = rest.encodeToByteArray()
            output.write(
                (
                    "HTTP/1.1 $status\r\nContent-Type: $contentType\r\n" +
                        "Content-Length: ${firstBytes.size + restBytes.size}\r\n" +
                        "${headers}Connection: close\r\n\r\n"
                    ).encodeToByteArray(),
            )
            output.write(firstBytes)
            output.flush()
            // Hold the terminal SSE frames so the test can observe the live reply.
            release?.let { check(it.await(40, TimeUnit.SECONDS)) { "The test did not release the live reply" } }
            output.write(restBytes)
            output.flush()
        }

        companion object {
            val rateLimited = Response(
                "429 Too Many Requests",
                """{"error":{"message":"Synthetic first-frame failure","type":"rate_limit_error"}}""",
                headers = "Retry-After: 120\r\n",
            )
            val emptyCompletion = completion("")
            val unexpected = Response(
                "400 Bad Request",
                """{"error":{"message":"Unexpected request to the test model"}}""",
            )

            fun completion(text: String) = Response(
                "200 OK",
                """{"choices":[{"message":{"role":"assistant","content":${JsonPrimitive(text)}},"finish_reason":"stop"}]}""",
            )

            fun stream(first: String, last: String = "", release: CountDownLatch? = null): Response {
                val opening = "data: " +
                    """{"choices":[{"index":0,"delta":{"role":"assistant","content":${JsonPrimitive(first)}}}]}""" +
                    "\n\n"
                val tail = "data: " +
                    """{"choices":[{"index":0,"delta":{"content":${JsonPrimitive(last)}}}]}""" +
                    "\n\ndata: " +
                    """{"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""" +
                    "\n\ndata: [DONE]\n\n"
                return Response("200 OK", opening, "text/event-stream", rest = tail, release = release)
            }
        }
    }
}
