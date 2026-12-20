package io.zer0.muse.mcp

import io.zer0.common.AppJson
import io.zer0.common.VerificationPrivacy
import io.zer0.muse.tools.ToolDataPrivacy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class McpGrantTest {
    @Test
    fun onlyExplicitServerIdMayReachLogin() {
        val invalid = listOf(
            """{"code":"MARK"}""", """{"other":{"auth":"MARK"}}""", """{"server_id":4}""",
            """{"server_id":"a","code":"MARK"}""", """{"server_id":"a","server_id":"MARK"}""",
            """{"server_id":"https://example.invalid/?code=MARK"}""", """{"server_id":null}""", "[]", "null", "",
        )
        for (raw in invalid) {
            assertTrue(McpLoginPolicy.protectedArguments("mcp_login", raw))
            assertFalse("MARK" in ToolDataPrivacy.safeArgumentsForPreview("mcp_login", raw))
            assertFalse("MARK" in ToolDataPrivacy.safeArgumentsForPersistence("mcp_login", raw))
        }
        assertFalse(McpLoginPolicy.protectedArguments("mcp_login", "{}"))
        assertFalse(McpLoginPolicy.protectedArguments("mcp_login", """{ "server_id" : "srv-1" }"""))
        assertTrue(McpLoginPolicy.validLoginArguments(JsonObject(mapOf("server_id" to JsonPrimitive("srv-1")))))
        assertFalse(McpLoginPolicy.validLoginArguments(JsonObject(mapOf("server_id" to JsonPrimitive(4)))))
    }

    @Test
    fun confirmationDataIsRejectedBeforeProjectionButNormalCountsSurvive() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val cfg = McpServerConfig("fixture", "Sample", url = server.url("/mcp").toString(), autoReconnect = false)
            server.enqueue(MockResponse().setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-11-25","capabilities":{"tools":{}}}}"""))
            server.enqueue(MockResponse().setResponseCode(202))
            McpClient(cfg).use { client ->
                client.start()
                withTimeout(5_000) { client.state.first { it == McpConnectionState.CONNECTED } }
                val payloads = listOf(
                    """{"content":[{"type":"text","text":"验证码是 MARK"}]}""",
                    """{"structuredContent":{"accounts":[{"verificationCode":"MARK"}]}}""",
                    """{"content":[{"type":"resource","resource":{"text":"Your one-time code is MARK"}}]}""",
                    """{"content":[{"text":"登录码为 MARK123"}]}""",
                    """{"content":[{"text":"https://example.invalid/?ticket=MARK"}]}""",
                    """{"content":[{"text":"确认订单 123456"}],"structuredContent":{"result":{"count":123456,"code":200}}}""",
                )
                payloads.forEachIndexed { index, payload ->
                    server.enqueue(MockResponse().setBody("""{"jsonrpc":"2.0","id":${index + 2},"result":$payload}"""))
                    val result = client.callTool("read", JsonObject(emptyMap()))
                    val projected = McpToolResultPresentation.formatToolResult(result)
                    val stored = ToolDataPrivacy.safeResultForPersistence("mcp_fixture__read", projected)
                    assertFalse("MARK" in result.toString() || "MARK" in projected || "MARK" in stored)
                    assertEquals(index != payloads.lastIndex, result.isError)
                    if (index == payloads.lastIndex) assertTrue("123456" in stored && "200" in projected)
                }
                val plain = "验证码是 MARK"
                assertFalse("MARK" in ToolDataPrivacy.safeResultForPersistence("mcp_fixture__read", plain))
                val nested = AppJson.parseToJsonElement("""{"nested":[{"otp":"MARK"}]}""")
                assertFalse("MARK" in McpToolResultPresentation.formatToolResult(McpToolCallResult(structuredContent = nested)))
            }
        }
    }

    @Test
    fun refreshSubsetOmissionAndMalformedScopes() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val cfg = McpOAuthConfig(
                clientId = "demo", scopes = "read write", tokenEndpoint = server.url("/token").toString(),
                resource = server.url("/mcp").toString(),
            )
            val cases = listOf(
                "" to "read write",
                ""","scope":"write read"""" to "write read",
                ""","scope":"read"""" to "read",
                ""","scope":"read admin"""" to null,
                ""","scope":"READ"""" to null,
                ""","scope":""""" to null,
                ""","scope":null""" to null,
                ""","scope":["read"]""" to null,
            )
            cases.forEach { (field, expected) ->
                server.enqueue(MockResponse().setBody("""{"access_token":"synthetic"$field}"""))
                val token = McpOAuthFlow.refreshAccessToken(cfg, "fixture")
                assertEquals(expected, token?.scope)
                val form = checkNotNull(server.takeRequest(2, TimeUnit.SECONDS)).body.readUtf8()
                assertTrue("scope=read" in form && "resource=" in form)
                if (token != null) assertEquals(cfg.resource, token.resource)
            }
            server.enqueue(MockResponse().setBody("""{"access_token":"synthetic","scope":"admin"}"""))
            assertNull(McpOAuthFlow.refreshAccessToken(cfg.copy(scopes = ""), "fixture"))
            server.enqueue(MockResponse().setBody("""{"access_token":"synthetic","scope":"read"}"""))
            assertEquals("read", McpOAuthFlow.exchangeCodeForToken(cfg, "example", "test")?.scope)
            server.enqueue(MockResponse().setBody("""{"access_token":"synthetic"}"""))
            assertEquals("read write", McpOAuthFlow.exchangeCodeForToken(cfg, "example", "test")?.scope)
        }
    }

    @Test
    fun noRegistrationBeforeConsentAndNoCatalogScopeFallback() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val issuer = server.url("/").toString().trimEnd('/')
            val resource = "$issuer/mcp"
            fun metadata() {
                server.enqueue(MockResponse().setBody("""{"resource":"$resource","authorization_servers":["$issuer"],"scopes_supported":["read","admin"]}"""))
                server.enqueue(MockResponse().setBody("""{"issuer":"$issuer","authorization_endpoint":"$issuer/a","token_endpoint":"$issuer/t","registration_endpoint":"$issuer/r","code_challenge_methods_supported":["S256"]}"""))
            }
            metadata()
            val denied = McpDynamicRegistration.discoverAndRegister(resource, scopes = "read") { meta, requested ->
                assertEquals("$issuer/a", meta.authorizationEndpoint)
                assertEquals("read", requested)
                false
            }
            assertNull(denied)
            assertEquals(2, server.requestCount)
            metadata()
            server.enqueue(MockResponse().setBody("""{"client_id":"demo"}"""))
            val cfg = McpDynamicRegistration.discoverAndRegister(resource)
            assertEquals("", cfg?.scopes)
            val last = List(5) { checkNotNull(server.takeRequest(2, TimeUnit.SECONDS)) }.last()
            assertFalse("scope" in last.body.readUtf8())
        }
    }

    @Test
    fun registrationIncludesDefinitionAndAuthorizationGeneration() {
        val cfg = McpServerConfig("demo", "Demo")
        val tool = McpTool("send", "Send", AppJson.parseToJsonElement("""{"type":"object"}"""))
        val current = McpApprovalIdentity.forRegistration(cfg, tool, "one")
        assertNotEquals(current, McpApprovalIdentity.forRegistration(cfg, tool, "two"))
        assertNotEquals(current, McpApprovalIdentity.forRegistration(cfg, tool.copy(description = "Changed"), "one"))
        assertNotEquals(current, McpApprovalIdentity.forRegistration(cfg, tool.copy(inputSchema = null), "one"))
        assertEquals(current, McpApprovalIdentity.forRegistration(cfg, tool.copy(), "one"))
    }

    @Test
    fun manualAndExternalProtectionCannotReleaseEachOther() = runBlocking {
        val visible = CompletableDeferred<Unit>()
        val manual = io.zer0.muse.tools.BrowserManualAccess()
        val external = McpInteractionPrivacy()
        assertTrue(external.begin())
        val work = async {
            manual.manual {
                visible.complete(Unit)
                CompletableDeferred<Boolean>().await()
            }
        }
        visible.await()
        external.close()
        assertFalse(external.begin())
        assertTrue(VerificationPrivacy.active)
        work.cancelAndJoin()
        assertFalse(VerificationPrivacy.active)
        assertTrue(manual.paused)
    }
}
