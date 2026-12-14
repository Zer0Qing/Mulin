package io.zer0.muse.doc

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.zer0.common.Result
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException

class CloudDocumentParserTest {

    private val parser = CloudDocumentParser(
        httpClient = OkHttpClient.Builder().build(),
        pollIntervalMs = 5,
        maxPollAttempts = 3,
    )

    @Test
    fun extractTaskIdFindsNestedTaskId() {
        assertEquals(
            "abc-123",
            parser.extractTaskId("""{"data":{"batchId":"abc-123","state":"pending"}}"""),
        )
    }

    @Test
    fun extractResultTextPrefersMarkdownFields() {
        val body = """{"code":0,"data":{"full_ocr":{"md_content":"# 公式\n\n${'$'}${'$'}E=mc^2${'$'}${'$'}"}}}"""
        val text = parser.extractResultText(body)
        assertTrue(text != null && text.contains("E=mc"))
    }

    @Test
    fun extractPlainTextBodyDirectly() {
        assertEquals("plain markdown text", parser.extractResultText("plain markdown text"))
    }

    @Test
    fun resolveUploadAndPollUrls() {
        assertEquals("https://x/api/file_parse", parser.resolveUploadUrl("https://x/api", true))
        assertEquals("https://x/api", parser.resolveUploadUrl("https://x/api", false))
        assertEquals(
            "https://x/api/get_task_results/t-1",
            parser.buildPollUrl("https://x/api/file_parse", "t-1", true),
        )
        assertEquals(
            "https://x/api/parse/t-1",
            parser.buildPollUrl("https://x/api/parse", "t-1", false),
        )
    }

    @Test
    fun uploadAndPollMineruFlow() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val authHeaders = CopyOnWriteArrayList<String>()
        server.createContext("/file_parse") { exchange ->
            authHeaders.add(exchange.requestHeaders.getFirst("Authorization") ?: "")
            respond(
                exchange,
                200,
                """{"task_id":"abc-123"}""",
                "application/json",
            )
        }
        server.createContext("/get_task_results/abc-123") { exchange ->
            respond(
                exchange,
                200,
                """{"state":"done","data":{"full_ocr":{"md_content":"# 公式\n\n${'$'}${'$'}E=mc^2${'$'}${'$'}"}}}""",
                "application/json",
            )
        }
        server.start()
        try {
            val result = parser.parse(
                bytes = "pdf-bytes".toByteArray(),
                fileName = "paper.pdf",
                endpoint = "http://127.0.0.1:${server.address.port}/file_parse",
                token = "token-123",
                mineruMode = true,
            )
            assertTrue(result.isSuccess)
            assertTrue(result.getOrNull()!!.contains("E=mc"))
            assertEquals("Bearer token-123", authHeaders.firstOrNull())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun uploadReturnsErrorOnHttpFailure() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/file_parse") { exchange ->
            respond(exchange, 500, "boom", "text/plain")
        }
        server.start()
        try {
            val result = parser.parse(
                bytes = "pdf-bytes".toByteArray(),
                fileName = "paper.pdf",
                endpoint = "http://127.0.0.1:${server.address.port}/file_parse",
                mineruMode = true,
            )
            assertTrue(result is Result.Error)
            assertTrue((result as Result.Error).message.contains("HTTP 500"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun pollTimesOutWhenTaskNeverFinishes() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/file_parse") { exchange ->
            respond(exchange, 200, """{"task_id":"t-1"}""", "application/json")
        }
        server.createContext("/get_task_results/t-1") { exchange ->
            respond(exchange, 200, """{"status":"running"}""", "application/json")
        }
        server.start()
        try {
            val result = parser.parse(
                bytes = "pdf-bytes".toByteArray(),
                fileName = "paper.pdf",
                endpoint = "http://127.0.0.1:${server.address.port}/file_parse",
                mineruMode = true,
            )
            assertTrue(result is Result.Error)
            assertTrue((result as Result.Error).message.contains("超时"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun resumesKnownTaskWithOneUpload() {
        val requests = CopyOnWriteArrayList<String>()
        val attempts = AtomicInteger()
        withParserServer { exchange ->
            requests.add("${exchange.requestMethod} ${exchange.requestURI.path}")
            when {
                exchange.requestMethod == "POST" -> respond(exchange, 200, """{"task_id":"fixture"}""", "application/json")
                attempts.incrementAndGet() == 1 -> exchange.close()
                attempts.get() == 2 -> respond(exchange, 200, """{"status":"running","markdown":"partial"}""", "application/json")
                else -> respond(exchange, 200, """{"status":"done","markdown":"full text"}""", "application/json")
            }
        }.let { assertEquals("full text", it.getOrNull()) }
        assertEquals(listOf("POST /parse", "GET /parse/fixture", "GET /parse/fixture", "GET /parse/fixture"), requests)
    }

    @Test
    fun exhaustsPollBudgetEvenWithImmediateRetryHeader() {
        val uploads = AtomicInteger()
        val attempts = AtomicInteger()
        val result = withParserServer { exchange ->
            if (exchange.requestMethod == "POST") {
                uploads.incrementAndGet()
                respond(exchange, 200, """{"task_id":"fixture"}""", "application/json")
            } else {
                attempts.incrementAndGet()
                exchange.responseHeaders.add("Retry-After", "0")
                respond(exchange, 503, "busy", "text/plain")
            }
        }
        assertTrue(result is Result.Error && result.message.contains("超时"))
        assertEquals(1, uploads.get())
        assertEquals(3, attempts.get())
    }

    @Test
    fun deniedPollStopsImmediately() {
        val attempts = AtomicInteger()
        val result = withParserServer { exchange ->
            if (exchange.requestMethod == "POST") {
                respond(exchange, 200, """{"task_id":"fixture"}""", "application/json")
            } else {
                attempts.incrementAndGet()
                respond(exchange, 403, "denied", "text/plain")
            }
        }
        assertTrue(result is Result.Error && result.message.contains("HTTP 403"))
        assertEquals(1, attempts.get())
    }

    @Test
    fun uploadWithoutAcknowledgementIsNotReplayed() {
        val uploads = AtomicInteger()
        val result = withParserServer { exchange ->
            uploads.incrementAndGet()
            exchange.responseHeaders.add("Retry-After", "0")
            respond(exchange, 503, "busy", "text/plain")
        }
        assertTrue(result is Result.Error && result.message.contains("HTTP 503"))
        assertEquals(1, uploads.get())
    }

    @Test
    fun failedTaskWithPartialTextDoesNotSucceed() {
        val attempts = AtomicInteger()
        val result = withParserServer { exchange ->
            if (exchange.requestMethod == "POST") {
                respond(exchange, 200, """{"task_id":"fixture"}""", "application/json")
            } else {
                attempts.incrementAndGet()
                respond(exchange, 200, """{"status":"failed","markdown":"partial","error":"failed fixture"}""", "application/json")
            }
        }
        assertTrue(result is Result.Error && result.message.contains("failed fixture"))
        assertEquals(1, attempts.get())
    }

    @Test
    fun interruptedCallerDoesNotStartUpload() {
        val uploads = AtomicInteger()
        val result = runCatching {
            withParserServer(beforeParse = { Thread.currentThread().interrupt() }) { exchange ->
                uploads.incrementAndGet()
                respond(exchange, 200, "finished text", "text/plain")
            }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(0, uploads.get())
    }

    private fun withParserServer(beforeParse: (() -> Unit)? = null, reply: (HttpExchange) -> Unit): Result<String> {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/parse") { exchange ->
            exchange.requestBody.use { it.readBytes() }
            reply(exchange)
        }
        server.start()
        try {
            beforeParse?.invoke()
            return parser.parse("fixture".toByteArray(), "fixture.pdf", "http://127.0.0.1:${server.address.port}/parse")
        } finally {
            if (beforeParse != null) Thread.interrupted()
            server.stop(0)
        }
    }

    private fun respond(exchange: HttpExchange, code: Int, body: String, contentType: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", contentType)
        exchange.sendResponseHeaders(code, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
        exchange.close()
    }
}
