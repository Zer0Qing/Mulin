package io.zer0.muse.computenode

import io.zer0.common.AppJson
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.TimeUnit

class BotLiveNodeClientTest {
    private val node = RemoteComputeNodeEntity(nodeId = "test-pair")
    private val request = BotLiveNodeRequest(
        protocol = 1,
        epoch = id(),
        id = id(),
        command = BotLiveNodeCommand.PAUSE,
        grant = BotLiveNodeGrant(
            leaseId = id(),
            approvalId = id(),
            nodeId = node.nodeId,
            origin = "https://approved.test",
            expiresAt = 800_000,
            planVersion = 14,
            planControlSequence = 5,
            binding = BotLiveNodeBinding("task", "bot", "session", "message", "run", 4, "space", 3),
        ),
        sequence = 3,
        issuedAt = 700_000,
    )
    private val sent = BotLiveNodeEnvelope(AppJson.encodeToString(BotLiveNodeRequest.serializer(), request), "key", "signature")
    private val matching = BotLiveNodeReceipt(
        1, request.epoch, request.grant.leaseId, request.grant.approvalId, node.nodeId,
        request.id, request.id, 4, BotLiveNodePhase.PAUSED, 700_010, 0,
    )

    @Test
    fun legacyHealthCannotAuthorizeTaskBrowser() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"ok":true,"browserProfilesEnabled":true}"""))
            assertNull(client(server).botLiveEpoch(node))
            assertEquals("/health", server.takeRequest(2, TimeUnit.SECONDS)?.path)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun taskControlUsesPairedTransportAndMatchesReceiptIdentity() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(AppJson.encodeToString(BotLiveNodeReceipt.serializer(), matching)))
            val client = client(server)
            assertTrue(client.botLiveCommand(node, request, sent).acknowledges(request))
            val outgoing = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            assertEquals("/browser/task/v1", outgoing.path)
            assertEquals("Bearer synthetic-pair", outgoing.getHeader("Authorization"))
            val envelope = AppJson.decodeFromString(BotLiveNodeEnvelope.serializer(), outgoing.body.readUtf8())
            assertEquals(sent, envelope)

            for (wrong in listOf(
                matching.copy(epoch = id()),
                matching.copy(leaseId = id()),
                matching.copy(approvalId = id()),
                matching.copy(nodeId = "other-pair"),
                matching.copy(requestId = id()),
                matching.copy(sequence = 2),
            )) {
                server.enqueue(MockResponse().setBody(AppJson.encodeToString(BotLiveNodeReceipt.serializer(), wrong)))
                val failure = runCatching { client.botLiveCommand(node, request, sent) }.exceptionOrNull()
                assertEquals(MuseNodeError.INVALID_RESPONSE, (failure as? MuseNodeException)?.error)
            }
        }
    }

    @Test
    fun receiptWithADifferentCommandIdCannotConfirmPause() {
        assertFalse(matching.copy(lastCommandId = id()).acknowledges(request))
        assertFalse(matching.copy(sequence = 5).acknowledges(request))
        assertFalse(matching.copy(sequence = 3).acknowledges(request))
    }

    @Test
    fun modelOnlyGetsRootCheckAndRedactedSnapshot() {
        val origin = "https://approved.test"
        assertEquals(origin, botLiveNodeOrigin(" HTTPS://APPROVED.TEST/ "))
        assertTrue(allowedRead("browser_navigate", """{"url":"https://approved.test/"}""", origin, "call"))
        assertTrue(allowedRead("browser_snapshot", "{}", origin, "call"))
        assertFalse(allowedRead("browser_snapshot", """{"html":true}""", origin, "call"))
        assertFalse(allowedRead("browser_click", """{"selector":"#submit"}""", origin, "call"))
        for (url in listOf(
            "https://approved.test/login",
            "https://approved.test/?secret=1",
            "https://approved.test#secret",
            "https://approved.test:444",
            "https://approved.test@elsewhere.test",
            "http://approved.test",
            "https://127.0.0.1",
            "https://elsewhere.test",
        )) {
            assertFalse(allowedRead("browser_navigate", """{"url":"$url"}""", origin, "call"))
        }
    }

    private fun client(server: MockWebServer) = MuseNodeClient(
        OkHttpClient(),
        NodeEndpointOverride(server.url("/").toString().trimEnd('/'), "synthetic-pair"),
    )

    private fun id(): String = UUID.randomUUID().toString()
}
