package io.zer0.muse.web.a2a

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.zer0.common.AppJson
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.agentbot.PublicationService
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CopyOnWriteArrayList

class A2aOutboundServiceTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val publication = mockk<PublicationService>()
    private val cipher = mockk<SecureKeyCipher>()
    private val origin = A2aDispatchScope("assistant-1", "session-1")
    private val requests = CopyOnWriteArrayList<Pair<RecordedRequest, JsonObject>>()

    @Before
    fun setUp() {
        server.start()
        coEvery { cipher.encrypt("fixture-bearer") } returns "stored-encrypted"
        coEvery { cipher.decryptOrNull("stored-encrypted") } returns "fixture-bearer"
        coEvery { publication.publishExternalResult(any(), any(), any(), any(), any()) } returns "saved-message"
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun delegatesQueriesAndSavesArtifactPartsToTheOriginalSessionOnce() = runBlocking {
        respond { body ->
            when (body.stringField("method")) {
                "SendMessage" -> success(body, """{"task":${task("TASK_STATE_SUBMITTED")}}""")
                else -> success(
                    body,
                    task(
                        "TASK_STATE_COMPLETED",
                        extra = ""","artifacts":[{"artifactId":"remote-note","name":"Notes","parts":[{"text":"Result"},{"data":{"rows":3}},{"url":"https://example.invalid/skip"}]}]""",
                    ),
                )
            }
        }
        val first = connect()
        val sent = first.send(origin, "Summarize the source")
        assertEquals(A2aOutboundState.SUBMITTED, sent.state)
        assertEquals("remote-task", sent.result?.taskId)
        assertEquals(sent.id, requests[0].second["params"]?.jsonObject?.get("message")?.jsonObject?.stringField("messageId"))
        assertTrue(folder.root.listFiles().orEmpty().none { it.readText().contains("fixture-bearer") })
        val reopened = service()
        val completed = reopened.refresh(origin, sent.id)
        assertEquals(2, completed.result?.artifacts?.size)
        assertEquals(1, completed.result?.unavailableParts)
        val saved = reopened.publish(origin, sent.id, "Agent reply", "Artifact", ProcessWriteGate.generation)
        assertEquals("saved-message", saved.publishedMessageId)
        assertEquals(saved, service().publish(origin, sent.id, "Agent reply", "Artifact", ProcessWriteGate.generation))
        coVerify(exactly = 1) {
            publication.publishExternalResult(
                "a2a-dispatch:${origin.key}:${sent.id}",
                PublicationService.PublicationScope("assistant-1", "session-1"),
                PublicationService.PublishedContent("Agent reply"),
                match { it.map { item -> item.content } == listOf("Result", """{"rows":3}""") && it.last().json },
                any(),
            )
        }
        assertEquals(listOf("SendMessage", "GetTask"), requests.map { it.second.stringField("method") })
        assertTrue(
            requests.all { (request, _) ->
                request.getHeader("A2A-Version") == "1.0" && request.getHeader("Authorization") == "Bearer fixture-bearer"
            },
        )
    }

    @Test
    fun explicitAuthRejectionsReleaseOnlyTheirOwnReceiptAndPermitRetry() = runBlocking {
        val statuses = listOf(503, 401, 403, 200).iterator()
        respond { body ->
            val status = statuses.next()
            if (status == 200) success(body, """{"task":${task("TASK_STATE_WORKING")}}""") else MockResponse().setResponseCode(status)
        }
        val sender = connect()
        assertTrue(runCatching { sender.send(origin, "prior") }.isFailure)
        val prior = sender.snapshot(origin).tasks.single()
        for (status in listOf(401, 403)) {
            val failure = runCatching { sender.send(origin, "retry") }.exceptionOrNull()
            assertEquals(status, (failure as? A2aOutboundException)?.status)
            assertEquals(listOf(prior), service().snapshot(origin).tasks)
        }
        assertEquals(A2aOutboundState.WORKING, sender.send(origin, "retry").state)
        assertEquals(2, service().snapshot(origin).tasks.size)
        assertEquals(4, requests.size)
    }

    @Test
    fun uncertainSendIsNeverReplayedAndRecoveryRequiresTheOriginalMessageId() = runBlocking {
        var attemptedMessageId = ""
        var verified = false
        respond { body ->
            when (body.stringField("method")) {
                "SendMessage" -> {
                    attemptedMessageId = checkNotNull(body["params"]?.jsonObject?.get("message")?.jsonObject?.stringField("messageId"))
                    MockResponse().setResponseCode(503)
                }
                else -> {
                    val linked = if (verified) attemptedMessageId else "another-message"
                    success(body, task("TASK_STATE_WORKING", extra = ""","history":[{"role":"ROLE_USER","messageId":"$linked"}]"""))
                }
            }
        }
        val first = connect()
        assertTrue(runCatching { first.send(origin, "Start one task") }.isFailure)
        val receipt = service().snapshot(origin).tasks.single()
        assertEquals(A2aOutboundState.UNCONFIRMED, receipt.state)
        assertTrue(runCatching { service().send(origin, "Start one task") }.isFailure)
        assertEquals(1, requests.count { it.second.stringField("method") == "SendMessage" })
        assertTrue(runCatching { service().refresh(origin, receipt.id, "remote-task") }.isFailure)
        assertNull(service().snapshot(origin).tasks.single().result)
        verified = true
        assertEquals(A2aOutboundState.WORKING, service().refresh(origin, receipt.id, "remote-task").state)
    }

    @Test
    fun cancellationAndCredentialChangesStayScopedToTheOriginalTask() = runBlocking {
        respond { body ->
            when (body.stringField("method")) {
                "SendMessage" -> success(body, """{"task":${task("TASK_STATE_WORKING")}}""")
                "CancelTask" -> success(body, task("TASK_STATE_WORKING"))
                else -> success(body, task("TASK_STATE_CANCELED"))
            }
        }
        val service = connect()
        val sent = service.send(origin, "Read status")
        assertEquals(A2aOutboundState.WORKING, service.cancel(origin, sent.id).state)
        assertEquals("remote-task", requests.last().second["params"]?.jsonObject?.stringField("id"))
        service.configure(origin, "New peer", server.url("/other").toString(), null)
        assertTrue(runCatching { service.refresh(origin, sent.id) }.isFailure)
        assertEquals(2, requests.size)
        assertTrue(service().snapshot(A2aDispatchScope("assistant-1", "other-session")).tasks.isEmpty())
    }

    @Test
    fun remoteRedirectOrMismatchedRpcIdNeverBecomesAReceipt() = runBlocking {
        var redirect = true
        respond { body ->
            if (redirect) {
                MockResponse().setResponseCode(307).setHeader("Location", server.url("/other"))
            } else {
                success(body, """{"task":${task("TASK_STATE_WORKING")}}""", id = "unrelated")
            }
        }
        val service = connect()
        assertTrue(runCatching { service.send(origin, "First") }.isFailure)
        assertEquals(1, requests.size)
        redirect = false
        assertTrue(runCatching { service.send(origin, "Second") }.isFailure)
        assertEquals(2, requests.size)
        assertTrue(service.snapshot(origin).tasks.all { it.state == A2aOutboundState.UNCONFIRMED })
        assertFalse(requests.any { it.first.path == "/other" })
    }

    @Test
    fun directMessageResponsesReturnSupportedArtifactsWithoutAQueryTaskId() = runBlocking {
        respond { body ->
            success(
                body,
                """{"message":{"role":"ROLE_AGENT","messageId":"direct-result","parts":[{"raw":"aGVsbG8=","mediaType":"text/plain","filename":"hello.txt"}]}}""",
            )
        }
        val result = connect().send(origin, "Give a greeting").result
        assertNotNull(result)
        val direct = checkNotNull(result)
        assertNull(direct.taskId)
        assertEquals(A2aOutboundState.COMPLETED, direct.state)
        assertEquals("hello", direct.artifacts.single().text)
        assertEquals("hello.txt", direct.artifacts.single().title)
    }

    private fun service() = A2aOutboundService(A2aOutboundClient(), publication, folder.root, cipher)

    private suspend fun connect() = service().also {
        it.configure(origin, "Fixture", server.url("/a2a").toString(), "fixture-bearer")
    }

    private fun respond(response: (JsonObject) -> MockResponse) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = AppJson.parseToJsonElement(request.body.clone().readUtf8()).jsonObject
                requests += request to body
                return response(body)
            }
        }
    }

    private fun success(body: JsonObject, result: String, id: String? = body.stringField("id")) =
        MockResponse().setBody("""{"jsonrpc":"2.0","id":"$id","result":$result}""")

    private fun task(state: String, extra: String = "") =
        """{"id":"remote-task","contextId":"remote-context","status":{"state":"$state"}$extra}"""
}
