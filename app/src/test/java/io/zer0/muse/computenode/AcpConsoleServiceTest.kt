package io.zer0.muse.computenode

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.zer0.muse.data.agentbot.PublicationService
import io.zer0.muse.data.computenode.RemoteComputeNodeDao
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

class AcpConsoleServiceTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val node = RemoteComputeNodeEntity(nodeId = "pair", host = "example.invalid", encryptedNodeToken = "cipher")
    private val scope = AcpConversationScope(node, "bot", "original-chat")
    private val nodes = mockk<RemoteComputeNodeDao>()
    private val publication = mockk<PublicationService>()
    private val failedFirstPrompt = AtomicBoolean(false)
    private val deferResult = AtomicBoolean(false)
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private lateinit var server: MockWebServer
    private lateinit var client: MuseNodeClient

    @Before
    fun setUp() {
        coEvery { nodes.getById(node.nodeId) } returns node
        coEvery { publication.publishIdempotent(any(), any(), any()) } answers {
            PublicationService.PublicationResult(firstArg(), listOf("written-message"), created = true)
        }
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val path = checkNotNull(request.requestUrl).pathSegments
                return when {
                    path.size == 3 -> {
                        val state = if (request.method == "DELETE") "closed" else "ready"
                        MockResponse().setBody("""{"id":"${path[2]}","state":"$state","agent":"fixture"}""")
                    }
                    path.size == 6 -> turnResponse(path[4], "cancelled")
                    request.method == "PUT" && failedFirstPrompt.compareAndSet(true, false) ->
                        MockResponse().setResponseCode(503).setBody("""{"code":"RETRY"}""")
                    request.method == "PUT" && deferResult.get() -> turnResponse(path[4], "running")
                    else -> turnResponse(path[4], "completed")
                }
            }
        }
        server.start()
        client = MuseNodeClient(OkHttpClient(), NodeEndpointOverride(server.url("/").toString(), "fixture-token"))
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun interruptedSubmissionRestoresItsExactTurnAndPublishesToTheOriginalChat() = runBlocking {
        val initial = service()
        val session = initial.open(scope)
        failedFirstPrompt.set(true)
        val failure = runCatching { initial.submit(scope, "Write a summary") }.exceptionOrNull()
        assertTrue(failure is MuseNodeException)
        val pending = checkNotNull(initial.local(scope)?.turn)
        assertNull(initial.local(scope)?.result)
        val reopened = service()
        val completed = reopened.submit(scope, "Write a summary")
        assertEquals(pending.id, completed.id)
        assertEquals(AcpTurnState.COMPLETED, completed.state)
        assertEquals(2, requests.count { it.path == "/acp/sessions/${session.id}/turns/${pending.id}" })
        val generation = io.zer0.common.ProcessWriteGate.generation
        assertTrue(reopened.publish(scope, generation))
        assertTrue(service().local(scope)?.savedToChat == true)
        coVerify(exactly = 1) {
            publication.publishIdempotent(
                "acp:${scope.key}:${session.id}:${completed.id}",
                PublicationService.PublicationScope("bot", "original-chat"),
                PublicationService.PublishedContent("verified answer"),
            )
        }
        assertNull(service().local(AcpConversationScope(node, "bot", "another-chat")))
    }

    @Test
    fun cancellationTargetsOnlyThePendingTurnAndKeepsTheSessionForFollowUps() = runBlocking {
        val service = service()
        val session = service.open(scope)
        deferResult.set(true)
        val running = service.submit(scope, "Prepare outline")
        assertEquals(AcpTurnState.RUNNING, running.state)
        val cancelled = checkNotNull(service.cancel(scope))
        assertEquals(running.id, cancelled.id)
        assertEquals(AcpTurnState.CANCELLED, cancelled.state)
        assertEquals("/acp/sessions/${session.id}/turns/${running.id}/cancel", requests.last().path)
        assertFalse(service.publish(scope, io.zer0.common.ProcessWriteGate.generation))
        deferResult.set(false)
        val later = service.submit(scope, "Review outline")
        assertNotEquals(running.id, later.id)
        assertEquals("/acp/sessions/${session.id}/turns/${later.id}", requests.last().path)
        assertTrue(requests.all { it.getHeader("Authorization") == "Bearer fixture-token" })
        assertEquals(AcpSessionState.CLOSED, service.end(scope).state)
        assertTrue(service.local(scope)?.ended == true)
    }

    @Test
    fun neverConnectsUsingAChangedPairing() = runBlocking {
        coEvery { nodes.getById(node.nodeId) } returns node.copy(tlsFingerprint = "replacement")
        val failure = runCatching { service().open(scope) }.exceptionOrNull() as? MuseNodeException
        assertEquals("ACP_PAIRING_CHANGED", failure?.serverCode)
        assertTrue(requests.isEmpty())
    }

    private fun turnResponse(id: String, state: String): MockResponse =
        MockResponse().setBody("""{"id":"$id","state":"$state","text":"verified answer"}""")

    private fun service() = AcpConsoleService(nodes, client, publication, folder.root)
}
