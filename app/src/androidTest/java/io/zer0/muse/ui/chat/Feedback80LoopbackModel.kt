package io.zer0.muse.ui.chat

import io.zer0.ai.core.UsageTokens
import io.zer0.common.AppJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.Closeable
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal class Feedback80LoopbackModel(private val respond: (Int) -> Response) : Closeable {
    private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
    private val listener = Executors.newSingleThreadExecutor()
    private val recorded = CopyOnWriteArrayList<JsonObject>()
    val baseUrl = "http://127.0.0.1:${server.localPort}/v1"
    val requests: List<JsonObject> get() = recorded.toList()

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
                recorded.add(readRequest(DataInputStream(connection.getInputStream().buffered())))
                val reply = respond(recorded.lastIndex)
                val body = reply.body.encodeToByteArray()
                connection.getOutputStream().apply {
                    write(
                        (
                            "HTTP/1.1 ${reply.status}\r\nContent-Type: ${reply.contentType}\r\n" +
                                "Content-Length: ${body.size}\r\n${reply.headers}Connection: close\r\n\r\n"
                            ).encodeToByteArray(),
                    )
                    write(body)
                    flush()
                }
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
        val length = generateSequence(input::readLine).takeWhile(String::isNotEmpty)
            .single { it.substringBefore(':').equals("Content-Length", ignoreCase = true) }
            .substringAfter(':').trim().toInt()
        val body = ByteArray(length).also(input::readFully).decodeToString()
        return AppJson.parseToJsonElement(body).jsonObject
    }

    data class Response(
        val status: String,
        val body: String,
        val contentType: String = "application/json",
        val headers: String = "",
    ) {
        companion object {
            // A long cooldown ends the failed turn without waiting for automatic retries.
            val rateLimited = Response(
                "429 Too Many Requests",
                """{"error":{"message":"HTTP 429 fixture cooldown","type":"rate_limit_error"}}""",
                headers = "Retry-After: 120\r\n",
            )
            val unexpected = Response(
                "400 Bad Request",
                """{"error":{"message":"Unexpected fixture request","type":"invalid_request_error"}}""",
            )

            fun completion(message: String, finish: String) = Response(
                "200 OK",
                """{"choices":[{"message":$message,"finish_reason":${JsonPrimitive(finish)}}]}""",
            )

            fun textCompletion(text: String, usage: UsageTokens? = null): Response {
                val message = buildJsonObject {
                    put("role", "assistant")
                    put("content", text)
                }
                val completion = completion(message.toString(), "stop")
                if (usage == null) return completion
                val tokens = buildJsonObject {
                    put("prompt_tokens", usage.promptTokens)
                    put("completion_tokens", usage.completionTokens)
                    put("total_tokens", usage.promptTokens + usage.completionTokens)
                }
                return completion.copy(
                    body = JsonObject(
                        AppJson.parseToJsonElement(completion.body).jsonObject + ("usage" to tokens),
                    ).toString(),
                )
            }
        }
    }
}
