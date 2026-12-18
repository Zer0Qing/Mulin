package io.zer0.muse.mcp

import io.zer0.common.AppJson
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class McpProtocolNegotiationTest {
    @Test
    fun preferredVersionAdmitsTwoReadOnlyCalls() = runBlocking {
        checkCalls("2025-11-25")
    }

    @Test
    fun supportedDowngradeUsesNegotiatedVersionForNotificationAndCalls() = runBlocking {
        checkCalls("2025-03-26")
    }

    @Test
    fun unsupportedOrMissingVersionStopsBeforeSendingInitialized() = runBlocking {
        for (version in listOf("2099-01-01", null)) {
            withFixture(version) { client, server ->
                awaitState(client, McpConnectionState.FAILED)
                assertTrue(client.protocolUnsupported)
                assertNull(client.negotiatedProtocolVersion)
                assertEquals("initialize", request(server).method)
                assertEquals(1, server.requestCount)
            }
        }
    }

    @Test
    fun refusedInitializedNotificationDoesNotReportAConnection() = runBlocking {
        withFixture("2025-11-25", ackCode = 400) { client, server ->
            awaitState(client, McpConnectionState.FAILED)
            assertFalse(client.protocolUnsupported)
            assertNull(client.negotiatedProtocolVersion)
            assertEquals("initialize", request(server).method)
            assertEquals("notifications/initialized", request(server).method)
            assertEquals(2, server.requestCount)
        }
    }

    private suspend fun checkCalls(version: String) = withFixture(version) { client, server ->
        awaitState(client, McpConnectionState.CONNECTED)
        assertEquals(version, client.negotiatedProtocolVersion)
        assertEquals(listOf("read_topic", "read_overview"), client.listTools().map { it.name })
        val args = buildJsonObject { put("section", "overview") }
        val first = client.callTool("read_topic", args)
        val second = client.callTool("read_overview", args)
        assertFalse(first.isError)
        assertFalse(second.isError)
        assertTrue(first.content.toString().contains("topic:overview"))
        assertTrue(second.content.toString().contains("overview:overview"))
        val initialize = request(server)
        assertEquals("initialize", initialize.method)
        assertNull(initialize.protocolHeader)
        assertNull(initialize.sessionHeader)
        assertEquals("2025-11-25", initialize.offeredVersion)
        val calls = List(4) { request(server) }
        assertEquals(listOf("notifications/initialized", "tools/list", "tools/call", "tools/call"), calls.map { it.method })
        assertTrue(calls.all { it.protocolHeader == version && it.sessionHeader == "probe-session" })
    }

    private suspend fun withFixture(
        version: String?,
        ackCode: Int = 202,
        verify: suspend (McpClient, MockWebServer) -> Unit,
    ) {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val body = AppJson.parseToJsonElement(request.body.clone().readUtf8()).jsonObject
                    val id = body["id"]
                    val method = body["method"]?.jsonPrimitive?.content
                    return when (method) {
                        "initialize" -> {
                            val protocolField = version?.let { """"protocolVersion":"$it",""" }.orEmpty()
                            reply(id.toString(), """{${protocolField}"capabilities":{"tools":{}},"serverInfo":{"name":"fixture","version":"1"}}""")
                                .addHeader("Mcp-Session-Id", "probe-session")
                        }
                        "notifications/initialized" -> MockResponse().setResponseCode(ackCode)
                        "tools/list" -> reply(
                            id.toString(),
                            """{"tools":[{"name":"read_topic","inputSchema":{"type":"object"}},{"name":"read_overview","inputSchema":{"type":"object"}}]}""",
                        )
                        "tools/call" -> {
                            val params = body["params"]?.jsonObject
                            val name = params?.get("name")?.jsonPrimitive?.content.orEmpty().removePrefix("read_")
                            val section = params?.get("arguments")?.jsonObject?.get("section")?.jsonPrimitive?.content.orEmpty()
                            reply(id.toString(), """{"content":[{"type":"text","text":"$name:$section"}]}""")
                        }
                        else -> MockResponse().setResponseCode(400)
                    }
                }
            }
            val client = McpClient(
                McpServerConfig(
                    id = "mcp-probe",
                    name = "Fixture",
                    url = server.url("/mcp").toString(),
                    autoReconnect = false,
                    headers = mapOf("MCP-Protocol-Version" to "overridden", "Mcp-Session-Id" to "overridden"),
                ),
            )
            client.use {
                it.start()
                verify(it, server)
            }
        }
    }

    private suspend fun awaitState(client: McpClient, expected: McpConnectionState) =
        withTimeout(5_000) { client.state.first { it == expected } }

    private fun reply(id: String, result: String): MockResponse = MockResponse()
        .setHeader("Content-Type", "application/json")
        .setBody("""{"jsonrpc":"2.0","id":$id,"result":$result}""")

    private data class Observed(
        val method: String,
        val protocolHeader: String?,
        val sessionHeader: String?,
        val offeredVersion: String?,
    )

    private fun request(server: MockWebServer): Observed {
        val request = checkNotNull(server.takeRequest(3, TimeUnit.SECONDS))
        val body = AppJson.parseToJsonElement(request.body.readUtf8()).jsonObject
        return Observed(
            method = checkNotNull(body["method"]).jsonPrimitive.content,
            protocolHeader = request.getHeader("MCP-Protocol-Version"),
            sessionHeader = request.getHeader("Mcp-Session-Id"),
            offeredVersion = body["params"]?.jsonObject?.get("protocolVersion")?.jsonPrimitive?.content,
        )
    }
}
