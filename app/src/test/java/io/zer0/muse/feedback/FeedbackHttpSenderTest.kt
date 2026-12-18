package io.zer0.muse.feedback

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.UnknownHostException
import java.util.UUID

class FeedbackHttpSenderTest {
    @Test
    fun onlyAValidMatchingJsonReceiptSucceeds() {
        val id = UUID.randomUUID().toString()
        val valid = """{"requestId":"$id","receiptId":"fb_fixture"}"""
        assertEquals(FeedbackSendResult.Sent("fb_fixture"), respond(id, 201, valid))
        assertEquals(FeedbackSendResult.Sent("fb_fixture"), respond(id, 200, valid))
        assertEquals(FeedbackSendResult.Uncertain, respond(id, 201, """{"receiptId":"fb_fixture"}"""))
        assertEquals(FeedbackSendResult.Uncertain, respond(id, 201, """{"requestId":"$id","receiptId":7}"""))
        assertEquals(FeedbackSendResult.Uncertain, respond(id, 201, """{"requestId":"$id","receiptId":" "}"""))
        assertEquals(FeedbackSendResult.Uncertain, respond(id, 201, """{"requestId":"other","receiptId":"fb_fixture"}"""))
        assertEquals(FeedbackSendResult.Uncertain, respond(id, 201, valid + " ".repeat(66_000)))
        assertEquals(FeedbackSendResult.Uncertain, respond(id, 201, "{"))
        assertEquals(FeedbackSendResult.Uncertain, respond(id, 201, valid, "text/html"))
        assertEquals(FeedbackSendResult.Uncertain, respond(id, 302, valid))
    }

    @Test
    fun mapsOfflineRateLimitedConflictingRejectedAndUnconfirmedResponses() = runBlocking {
        val id = UUID.randomUUID().toString()
        assertEquals(FeedbackSendResult.RateLimited, respond(id, 429, "{}"))
        assertEquals(FeedbackSendResult.Conflict, respond(id, 409, "{}"))
        assertEquals(FeedbackSendResult.Unavailable, respond(id, 404, "{}"))
        assertEquals(FeedbackSendResult.Unavailable, respond(id, 405, "{}"))
        assertEquals(FeedbackSendResult.Rejected, respond(id, 400, "{}"))
        assertEquals(FeedbackSendResult.TooLarge, respond(id, 413, "{}"))
        assertEquals(FeedbackSendResult.Uncertain, respond(id, 500, "{}"))
        val client = OkHttpClient.Builder().dns { throw UnknownHostException("synthetic offline") }.build()
        val sender = FeedbackHttpSender(client, "https://feedback-fixture.invalid", MemoryFiles())
        assertEquals(FeedbackSendResult.Offline, sender.send(submission(id)))
    }

    @Test
    fun onlyBuildTimeHttpsOriginsCanReceiveFeedback() {
        val id = UUID.randomUUID().toString()
        assertEquals(
            "https://feedback-fixture.invalid/api/v1/feedback",
            FeedbackHttpSender.trustedFeedbackEndpoint("https://feedback-fixture.invalid/")?.toString(),
        )
        listOf("", "http://localhost", "https://name@localhost", "https://localhost/path", "https://localhost/?x=1")
            .forEach { assertNull(FeedbackHttpSender.trustedFeedbackEndpoint(it)) }
        val disabled = FeedbackHttpSender(OkHttpClient(), "", MemoryFiles())
        assertEquals(FeedbackSendResult.Unavailable, runBlocking { disabled.send(submission(id)) })
    }

    private fun respond(id: String, code: Int, body: String, mediaType: String = "application/json"): FeedbackSendResult {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requestReachedServer = java.util.concurrent.atomic.AtomicBoolean()
        val redirectFollowed = java.util.concurrent.atomic.AtomicBoolean()
        server.createContext("/api/v1/feedback") { exchange ->
            exchange.use {
                it.requestBody.use { bodyStream -> bodyStream.readBytes() }
                requestReachedServer.set(true)
                it.responseHeaders.add("Content-Type", mediaType)
                if (code == 302) it.responseHeaders.add("Location", "/redirect")
                val bytes = body.encodeToByteArray()
                it.sendResponseHeaders(code, bytes.size.toLong())
                it.responseBody.use { stream -> stream.write(bytes) }
            }
        }
        server.createContext("/redirect") { exchange ->
            redirectFollowed.set(true)
            exchange.close()
        }
        server.start()
        try {
            val endpoint = "http://127.0.0.1:${server.address.port}/api/v1/feedback".toHttpUrl()
            val result = runBlocking { FeedbackHttpSender(OkHttpClient(), endpoint, MemoryFiles()).send(submission(id)) }
            assertTrue(requestReachedServer.get())
            assertFalse(redirectFollowed.get())
            return result
        } finally {
            server.stop(0)
        }
    }

    private fun submission(id: String) = FeedbackSubmission(
        FeedbackType.EXPERIENCE, id, FeedbackContent("synthetic 🧪", "", null),
    )
}
