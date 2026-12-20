package io.zer0.muse.mcp

import io.zer0.common.AppJson
import io.zer0.muse.tools.BrowserManualAccess
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class McpLoginTest {
    private val remote = McpServerConfig(id = "fixture", name = "Fixture")
    private val empty = JsonObject(emptyMap())
    private val challenge = """Bearer error="insufficient_scope", scope="files:read files:write""""
    private val page = """{"mode":"url","message":"Connect","elicitationId":"one","url":"https://link.example/path?session=synthetic"}"""

    @Test
    fun classifyOnlyExplicitBearerScope() {
        assertEquals(McpAccess.LOGIN, McpLoginPolicy.classify(remote, 401, null))
        assertEquals(McpAccess.STEP_UP, McpLoginPolicy.classify(remote, 403, challenge))
        assertEquals(McpAccess.REFUSED, McpLoginPolicy.classify(remote, 403, challenge.replace("Bearer", "Basic")))
        assertEquals(McpAccess.REFUSED, McpLoginPolicy.classify(remote, 403, """Bearer error="insufficient_scope""""))
        assertEquals(McpAccess.REFUSED, McpLoginPolicy.classify(remote, 403, """Bearer error="access_denied", scope="write""""))
        assertEquals(McpAccess.MANUAL, McpLoginPolicy.classify(remote.copy(headers = mapOf("X-Api-Key" to "")), 401, null))
        assertEquals(McpAccess.MANUAL, McpLoginPolicy.classify(remote.copy(feishuAuth = McpFeishuAuthConfig(true)), 401, null))
        assertEquals(McpAccess.LOCAL, McpLoginPolicy.classify(remote.copy(transportType = McpTransportType.STDIO), 401, null))
        assertNull(McpLoginPolicy.scopes("read\nwrite"))
        assertFalse(McpLoginPolicy.sameScopes("read write", "read"))
    }

    @Test
    fun credentialFieldsNeverBelongInApprovalPreviewOrHistory() {
        val unsafe = listOf(
            """{"headers_json":"synthetic"}""",
            """{"authorization_code":"synthetic"}""",
            """{"token":"synthetic"}""",
            """{"destination":"https://example.org/start?otp=synthetic"}""",
        )
        unsafe.forEach { assertTrue(McpLoginPolicy.protectedArguments("mcp_fixture__send", it)) }
        assertFalse(McpLoginPolicy.protectedArguments("mcp_fixture__send", """{"subject":"meeting"}"""))
    }

    @Test
    fun rejectAmbiguousCallbacksAndIssuerMixUp() {
        val config = McpOAuthConfig(issuer = "https://issuer.example", requireIssuer = true)
        val uri = config.redirectUri + "?code=sample&state=state"
        assertFalse(McpOAuthFlow.matchesIssuer(uri, config))
        assertFalse(McpOAuthFlow.matchesIssuer("$uri&iss=https://wrong.example", config))
        assertTrue(McpOAuthFlow.matchesIssuer("$uri&iss=${config.issuer}", config))
        assertNull(McpOAuthFlow.parseRedirectCallback("$uri#part", config.redirectUri))
        assertNull(McpOAuthFlow.parseRedirectCallback("$uri&%73tate=new", config.redirectUri))
        assertNull(McpOAuthFlow.parseRedirectCallback("$uri&code=new", config.redirectUri))
        assertNull(McpOAuthFlow.parseRedirectCallback(uri.replace("callback", "callback/"), config.redirectUri))
    }

    @Test
    fun invalidResourceIssuerAndMissingS256FailClosed() = runBlocking {
        for (fault in listOf("resource", "issuer", "pkce")) {
            MockWebServer().use { server ->
                server.start()
                val issuer = server.url("/accounts").toString()
                val endpoint = server.url("/mcp").toString()
                val resource = if (fault == "resource") "$endpoint/other" else endpoint
                val claimed = if (fault == "issuer") "$issuer/other" else issuer
                val method = if (fault == "pkce") "plain" else "S256"
                server.enqueue(MockResponse().setBody("""{"resource":"$resource","authorization_servers":["$issuer"]}"""))
                server.enqueue(
                    MockResponse().setBody(
                        """{"issuer":"$claimed","authorization_endpoint":"$issuer/auth","token_endpoint":"$issuer/token","code_challenge_methods_supported":["$method"]}""",
                    ),
                )
                assertNull(McpDynamicRegistration.discoverMetadata(endpoint))
                assertEquals("/.well-known/oauth-protected-resource/mcp", server.takeRequest().path)
                if (fault != "resource") assertEquals("/.well-known/oauth-authorization-server/accounts", server.takeRequest().path)
            }
        }
    }

    @Test
    fun rejectSpoofedExternalPagesAndDuplicateIds() {
        val params = AppJson.parseToJsonElement(page).jsonObject
        assertEquals("link.example", McpLoginPolicy.page(params)?.authority)
        listOf("http://link.example", "https://link.example@other.example/", "https://127.0.0.1", "intent://login", "https://link.example/#x").forEach {
            assertNull(McpLoginPolicy.page(JsonObject(params + ("url" to JsonPrimitive(it)))))
        }
        val duplicate = """{"code":-32042,"data":{"elicitations":[$page,$page]}}"""
        assertNull(McpLoginPolicy.pages(AppJson.parseToJsonElement(duplicate).jsonObject))
    }

    @Test
    fun completionRequiresLiveOwnerEpochAndMatchingId() = runBlocking {
        val exchange = McpUrlExchange()
        val signal = CompletableDeferred<CompletableDeferred<Unit>>()
        val owner = Job()
        var generation = 1L
        exchange.attach(1, owner, { _, completed ->
            val event = checkNotNull(completed)
            signal.complete(event)
            event.await()
            true
        }, generation)
        exchange.attach(2, owner, null, generation)
        assertNull(exchange.owner(null))
        val target = checkNotNull(McpLoginPolicy.page(AppJson.parseToJsonElement(page).jsonObject))
        val request = async { exchange.open(1, target, { generation }, true) }
        val observed = withTimeout(2_000) { signal.await() }
        exchange.notifyComplete(JsonObject(mapOf("elicitationId" to JsonPrimitive("other"))))
        assertFalse(observed.isCompleted)
        generation++
        exchange.notifyComplete(JsonObject(mapOf("elicitationId" to JsonPrimitive("one"))))
        assertFalse(request.await())
        exchange.disconnect()
        assertFalse(exchange.open(1, target, { generation }, false))
        owner.cancel()
    }

    @Test
    fun manualPageDrainsAutomationRejectsConcurrencyAndRetainsPauseOnCancel() = runBlocking {
        val access = BrowserManualAccess()
        val running = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val tool = launch { access.automate({ error("unexpected block") }) { running.complete(Unit); release.await() } }
        running.await()
        val visible = CompletableDeferred<Unit>()
        val user = launch { access.manual { visible.complete(Unit); CompletableDeferred<Boolean>().await() } }
        yield()
        assertFalse(visible.isCompleted)
        assertFalse(access.automate({ false }) { true })
        release.complete(Unit)
        tool.join()
        visible.await()
        repeat(4) { assertFalse(access.automate({ false }) { true }) }
        user.cancelAndJoin()
        assertFalse(access.automate({ false }) { true })
        access.manual { true }
        assertTrue(access.automate({ false }) { true })
    }

    @Test
    fun sessionAndAssistantMustMatchAndLateConsentCannotOpenBrowser() = runBlocking {
        var opens = 0
        val surface = McpLoginSurface({ opens++; true }, "session", "assistant") { true }
        McpLoginSurface.surfaces.updateForTest(surface) {
            val wrong = McpLoginOwner("session", "other", "turn", "space") { true }
            assertFalse(McpLoginPrompt(wrong, remote, McpAccess.LOGIN).await())
            var active = true
            val owner = McpLoginOwner("session", "assistant", "turn", "space") { active }
            val prompt = McpLoginPrompt(owner, remote, McpAccess.LOGIN, "https://login.example/")
            val job = async { prompt.await() }
            McpLoginSurface.queue.first { prompt in it }
            active = false
            prompt.approve()
            assertFalse(job.await())
            val late = McpLoginPrompt(owner, remote, McpAccess.LOGIN, "https://login.example/")
            active = true
            val interrupted = launch { late.await() }
            McpLoginSurface.queue.first { late in it }
            interrupted.cancelAndJoin()
            late.approve()
            assertEquals(0, opens)
        }
    }

    private suspend fun kotlinx.coroutines.flow.MutableStateFlow<List<McpLoginSurface>>.updateForTest(
        surface: McpLoginSurface,
        run: suspend () -> Unit,
    ) {
        val previous = value
        value = listOf(surface)
        try {
            withTimeout(3_000) { run() }
        } finally {
            value = previous
        }
    }

    @Test
    fun noReplayAfterHttpRejectionAndNoRemoteBodyInResult() = runBlocking {
        for (code in listOf(401, 403)) {
            withServer { client, server ->
                server.enqueue(MockResponse().setResponseCode(code).setHeader("WWW-Authenticate", challenge).setBody("synthetic-secret"))
                val result = client.callTool("send", empty)
                assertTrue(result.isError)
                assertFalse(result.toString().contains("synthetic-secret"))
                assertEquals(if (code == 401) McpAccess.LOGIN else McpAccess.STEP_UP, client.access)
                assertEquals(3, server.requestCount)
            }
        }
    }

    @Test
    fun urlRequiredWaitsForUserAndRechecksWithoutReplayingWrite() = runBlocking {
        withServer { client, server ->
            val body = """{"jsonrpc":"2.0","id":2,"error":{"code":-32042,"message":"synthetic","data":{"elicitations":[$page]}}}"""
            server.enqueue(MockResponse().setBody(body))
            server.enqueue(MockResponse().setBody("""{"jsonrpc":"2.0","id":3,"result":{"tools":[{"name":"send"}]}}"""))
            var prompted = 0
            val result = client.callInteractive("send", empty) { target, notification ->
                assertEquals("link.example", target.authority)
                assertTrue(notification != null)
                prompted++
                true
            }
            assertEquals(1, prompted)
            assertTrue(result.isError)
            assertFalse(result.toString().contains("synthetic"))
            assertEquals(4, server.requestCount)
            val methods = List(4) { server.takeRequest(1, TimeUnit.SECONDS)?.body?.readUtf8().orEmpty() }
            assertTrue(methods.first().contains("\"elicitation\":{\"url\":{}"))
            assertEquals(1, methods.count { it.contains("tools/call") })
            assertTrue(methods.last().contains("tools/list"))
        }
    }

    @Test
    fun remoteErrorsHtmlAndCredentialsStayOutOfResults() = runBlocking {
        withServer { client, server ->
            val payloads = listOf(
                """"error":{"code":-1,"message":"synthetic"}""",
                """"result":{"isError":true,"content":[{"text":"synthetic"}]}""",
                """"result":{"content":[{"text":"<html>synthetic"}]}""",
                """"result":{"content":[{"text":"Bearer synthetic"}]}""",
                """"result":{"structuredContent":{"password":"synthetic"}}""",
                """"result":{"content":[{"text":"https://example.org/?code=synthetic"}]}""",
            )
            payloads.forEachIndexed { index, payload ->
                server.enqueue(MockResponse().setBody("""{"jsonrpc":"2.0","id":${index + 2},$payload}"""))
                val result = client.callTool("read", empty)
                assertTrue(result.isError)
                assertFalse(result.toString().contains("synthetic"))
            }
        }
    }

    @Test
    fun disconnectCancelsPendingExternalPageAndRejectsLateSignal() = runBlocking {
        val exchange = McpUrlExchange()
        val observed = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val job = Job()
        exchange.attach(9L, job, { _, _ ->
            observed.complete(Unit)
            try {
                CompletableDeferred<Boolean>().await()
            } finally {
                stopped.complete(Unit)
            }
        }, 4L)
        val target = checkNotNull(McpLoginPolicy.page(AppJson.parseToJsonElement(page).jsonObject))
        val pending = async { exchange.open(9L, target, { 4L }, true) }
        withTimeout(2_000) { observed.await() }
        exchange.disconnect()
        exchange.notifyComplete(JsonObject(mapOf("elicitationId" to JsonPrimitive("one"))))
        assertFalse(withTimeout(2_000) { pending.await() })
        assertTrue(stopped.isCompleted)
        job.cancel()
    }

    @Test
    fun reverseStreamRequiresConsentAndRespondsWithOriginalStringId() = runBlocking {
        for (accept in listOf(false, true)) {
            withServer { client, server ->
                val request = """{"jsonrpc":"2.0","id":"challenge","method":"elicitation/create","params":$page}"""
                val response = """{"jsonrpc":"2.0","id":2,"result":{"content":[{"type":"text","text":"done"}]}}"""
                val first = "data: $request\n\n"
                val body = first + "data: $response\n\n"
                server.enqueue(
                    MockResponse().setHeader("Content-Type", "text/event-stream")
                        .setBody(body).throttleBody(first.toByteArray().size.toLong(), 1, TimeUnit.SECONDS),
                )
                server.enqueue(MockResponse().setResponseCode(202))
                val result = client.callInteractive("read", empty) { target, _ ->
                    assertEquals("link.example", target.authority)
                    accept
                }
                assertFalse(result.isError)
                val calls = List(4) { server.takeRequest(2, TimeUnit.SECONDS)?.body?.readUtf8().orEmpty() }
                val answer = AppJson.parseToJsonElement(calls.last()).jsonObject
                assertEquals(JsonPrimitive("challenge"), answer["id"])
                assertEquals(JsonPrimitive(if (accept) "accept" else "decline"), answer["result"]?.jsonObject?.get("action"))
                assertFalse(calls.last().contains("synthetic"))
            }
        }
    }

    private suspend fun withServer(block: suspend (McpClient, MockWebServer) -> Unit) {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-11-25","capabilities":{"tools":{}}}}"""))
            server.enqueue(MockResponse().setResponseCode(202))
            McpClient(remote.copy(url = server.url("/mcp").toString(), autoReconnect = false)).use { client ->
                client.start()
                withTimeout(5_000L) { client.state.first { it == McpConnectionState.CONNECTED } }
                block(client, server)
            }
        }
    }
}
