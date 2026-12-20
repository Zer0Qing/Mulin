package io.zer0.muse.mcp

import android.app.Application
import android.content.Context
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.common.AppJson
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.tools.FindToolsTool
import io.zer0.muse.tools.TaskActionPolicy
import io.zer0.muse.tools.RouteTable
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolExecutionContext
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRouteExecutionGuard
import io.zer0.muse.tools.ToolRouteSnapshot
import io.zer0.muse.tools.ToolSchemaRules
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class McpFirstCallTest {
    @get:Rule
    val storage = TemporaryFolder()

    @Test
    fun `saved service loads a tool and only the selected assistant can discover it`() = verifyFirstCall(requiresAuth = false)

    @Test
    fun `OAuth challenge callback and assistant binding reach the first remote call`() = verifyFirstCall(requiresAuth = true)

    private fun verifyFirstCall(requiresAuth: Boolean) = runBlocking {
        val filesDir = storage.newFolder("files")
        val historyDir = storage.newFolder("run-history")
        val releaseList = CountDownLatch(1)
        val remoteCalls = AtomicInteger()
        val overrideResult = AtomicReference<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val origin = "http://127.0.0.1:" + server.address.port
        server.createContext("/resource-metadata") { exchange ->
            reply(exchange, 200, """{"resource":"$origin/mcp","authorization_servers":["$origin"]}""")
        }
        server.createContext("/.well-known/oauth-authorization-server") { exchange ->
            reply(
                exchange,
                200,
                """{"issuer":"$origin","authorization_endpoint":"$origin/authorize","token_endpoint":"$origin/token","registration_endpoint":"$origin/register","code_challenge_methods_supported":["S256"]}""",
            )
        }
        server.createContext("/register") { exchange -> reply(exchange, 201, """{"client_id":"fixture-client"}""") }
        server.createContext("/token") { exchange ->
            val request = exchange.requestBody.bufferedReader().use { it.readText() }
            if ("code=fixture-code" in request && "code_verifier=" in request) {
                reply(exchange, 200, """{"access_token":"fixture-token","token_type":"Bearer","expires_in":3600}""")
            } else {
                reply(exchange, 400, """{"error":"invalid_request"}""")
            }
        }
        server.createContext("/mcp") { exchange ->
            if (requiresAuth && exchange.requestHeaders.getFirst("Authorization") != "Bearer fixture-token") {
                exchange.responseHeaders.add(
                    "WWW-Authenticate",
                    """Bearer resource_metadata="$origin/resource-metadata", scope="tools:read"""",
                )
                reply(exchange, 401, """{"error":"authorization_required"}""")
                return@createContext
            }
            val request = AppJson.parseToJsonElement(
                exchange.requestBody.bufferedReader().use { it.readText() },
            ).jsonObject
            val id = request["id"]
            val payload = when (request["method"]?.jsonPrimitive?.content) {
                "initialize" -> """{"protocolVersion":"2025-03-26","capabilities":{"tools":{}},"serverInfo":{"name":"fixture","version":"1"}}"""
                "tools/list" -> {
                    check(releaseList.await(8, TimeUnit.SECONDS))
                    """{"tools":[{"name":"echo","description":"Echo a message","inputSchema":{"type":"object","properties":{"message":{"type":"string"}}}}]}"""
                }
                "tools/call" -> {
                    remoteCalls.incrementAndGet()
                    val args = request["params"]?.jsonObject?.get("arguments")
                    val message = args?.jsonObject?.get("message")
                    overrideResult.get() ?: if (message is kotlinx.serialization.json.JsonPrimitive && message.isString) {
                        """{"content":[{"type":"text","text":$message}]}"""
                    } else {
                        """{"structuredContent":{"echo":$message}}"""
                    }
                }
                else -> null
            }
            exchange.responseHeaders.add("Content-Type", "application/json")
            if (payload == null) {
                exchange.sendResponseHeaders(202, -1)
                exchange.close()
            } else {
                val bytes = """{"jsonrpc":"2.0","id":$id,"result":$payload}""".toByteArray()
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        }
        val configs = MutableStateFlow<List<McpServerConfig>>(emptyList())
        var token: McpTokenInfo? = null
        val settings = mockk<SettingsRepository> {
            every { mcpServersFlow } returns configs
            every { mcpServerSnapshot } returns configs
            every { currentSpaceIdFlow } returns MutableStateFlow("fixture-space")
            every { chatPreferencesFlow } returns MutableStateFlow(io.zer0.muse.data.ChatPreferences())
            coEvery { canProtectMcpToken() } returns true
            coEvery { saveCurrentMcpToken(any(), any(), any(), any()) } coAnswers {
                val current = arg<() -> Boolean>(3)
                if (!current()) false else {
                    token = secondArg()
                    true
                }
            }
            coEvery { saveMcpServers(any(), any()) } answers {
                check(configs.value == secondArg<List<McpServerConfig>>())
                val saved = firstArg<List<McpServerConfig>>()
                if (saved.none { it.id == "fixture" }) token = null
                configs.value = saved
            }
            coEvery { saveMcpToken(any(), any()) } answers {
                token = secondArg()
                true
            }
            coEvery { getMcpToken(any()) } answers { token }
            coEvery { clearMcpToken(any()) } answers { token = null }
        }
        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns context
        every { context.filesDir } returns filesDir
        every { context.noBackupFilesDir } returns historyDir
        val default = AssistantEntity(id = "default", name = "Default")
        var selected = AssistantEntity(id = "selected", name = "Selected", toolIdsJson = """["builtin_probe"]""")
        val assistants = mockk<AssistantRepository> {
            coEvery { withMcpBindingsTransaction(any()) } coAnswers { firstArg<suspend () -> Unit>().invoke() }
            coEvery { getAll() } answers { listOf(default, selected) }
            coEvery { getById("selected") } answers { selected }
            every { parseMcpServerIds(any()) } answers {
                AppJson.decodeFromString<List<String>>(firstArg<AssistantEntity>().mcpServerIdsJson)
            }
            every { serializeStringList(any()) } answers {
                AppJson.encodeToString(firstArg<List<String>>())
            }
            coEvery { updateMcpServerIds("selected", any()) } answers {
                selected = selected.copy(mcpServerIdsJson = secondArg())
            }
            coEvery { removeMcpServerBinding("fixture") } answers {
                selected = selected.copy(mcpServerIdsJson = "[]")
            }
        }
        val policies = MutableStateFlow<Map<String, ToolApprovalPolicy>>(emptyMap())
        val localPolicies = mockk<io.zer0.muse.tools.AssistantToolPolicyStore> {
            every { observe(any()) } returns MutableStateFlow(emptyMap())
        }
        val toolConfig = mockk<ToolConfigStore> {
            every { policiesFlow } returns policies
            every { assistantPolicies } returns localPolicies
        }
        val tools = ToolRegistry(context, mockk(relaxed = true))
        val registry = McpRegistry(tools, settings, context, assistants, toolConfig)
        val config = McpServerConfig(
            id = "fixture",
            name = "Fixture",
            url = "$origin/mcp",
            autoReconnect = false,
        )
        try {
            server.start()
            assertTrue(registry.addServer(config))
            if (requiresAuth) {
                withTimeout(5_000) {
                    registry.serverStatuses.first { it[config.id]?.connection == McpConnectionState.NEEDS_AUTH }
                }
                val authUrl = checkNotNull(registry.authorize(config.id) { endpoint, scope -> endpoint == "$origin/authorize" && scope == "tools:read" }).toHttpUrl()
                assertEquals("fixture-client", authUrl.queryParameter("client_id"))
                assertEquals("tools:read", authUrl.queryParameter("scope"))
                val state = checkNotNull(authUrl.queryParameter("state"))
                assertFalse(registry.completeOAuthCallback("io.zer0.muse://oauth/callback?state=wrong&code=fixture-code"))
                assertTrue(registry.completeOAuthCallback("io.zer0.muse://oauth/callback?state=$state&code=fixture-code"))
            }
            withTimeout(5_000) {
                registry.serverStatuses.first { it[config.id]?.connection == McpConnectionState.CONNECTED }
            }
            assertEquals(null, registry.serverStatuses.value[config.id]?.tools)
            releaseList.countDown()
            assertTrue(registry.awaitToolsForServers(setOf(config.id)))
            registry.setAssistantBindings(config.id, setOf(selected.id))
            assertEquals(
                McpRegistry.QueryResult.Failure.DISCONNECTED,
                registry.getPrompt(config.id, "example", emptyMap(), config.copy(url = "$origin/old")),
            )
            val toolName = "mcp_fixture__echo"
            val definitions = tools.listToolsAsToolDefinitions()
            assertFalse(ToolSchemaRules.selectLocalTools(definitions, ToolSchemaRules.criteriaFor(default)).any { it.name == toolName })
            assertFalse(ToolSchemaRules.selectLocalTools(definitions, ToolSchemaRules.criteriaFor(selected)).any { it.name == toolName })
            val access = registry.trialAccess(config.id, selected, emptySet())
            assertEquals(McpRegistry.TrialAccess.NeedsTools(setOf(toolName)), access)
            policies.value = mapOf(toolName to ToolApprovalPolicy.ALWAYS_DENY)
            assertEquals(McpRegistry.TrialAccess.Unavailable, registry.trialAccess(config.id, selected, policies.value.keys))
            assertFalse(registry.canOpenAssistantTrial(config.id, selected.id))
            assertEquals(setOf("builtin_probe"), ToolSchemaRules.criteriaFor(selected).configuredToolIds)
            policies.value = emptyMap()
            assertFalse(registry.canOpenAssistantTrial(config.id, selected.id))
            assertEquals(setOf("builtin_probe"), ToolSchemaRules.criteriaFor(selected).configuredToolIds)
            selected = selected.copy(toolIdsJson = AppJson.encodeToString(listOf("builtin_probe", toolName)))
            assertTrue(registry.canOpenAssistantTrial(config.id, selected.id))
            assertEquals(setOf("builtin_probe", toolName), ToolSchemaRules.criteriaFor(selected).configuredToolIds)
            assertTrue(ToolSchemaRules.selectLocalTools(definitions, ToolSchemaRules.criteriaFor(selected)).any { it.name == toolName })
            val defaultContext = ToolExecutionContext(
                scope = "main", spaceId = "fixture-space", assistantId = default.id, sessionId = "default-fixture",
            )
            val selectedContext = ToolExecutionContext(
                scope = selected.id, spaceId = "fixture-space", assistantId = selected.id, sessionId = "selected-fixture",
                messageId = "answer", toolCallId = "fixture-call", requestUserMessageId = "turn", mayExecute = { true },
            )
            fun assemble(assistant: AssistantEntity, execution: ToolExecutionContext): ToolRouteSnapshot {
                val registered = tools.captureDefinitions()
                val criteria = ToolSchemaRules.criteriaFor(assistant)
                val localDefinitions = ToolSchemaRules.selectLocalTools(registered.definitions, criteria)
                val snapshot = RouteTable.snapshot(localDefinitions, emptyList(), registered.registrations)
                tools.setVisibleTools(execution.sessionId, snapshot.routes.keys, criteria, snapshot)
                return snapshot
            }

            val defaultRoute = assemble(default, defaultContext)
            val firstRoute = assemble(selected, selectedContext)
            val query = mapOf("query" to "echo")
            assertFalse(FindToolsTool.execute(query, tools, defaultContext).contains(toolName))
            assertTrue(FindToolsTool.execute(query, tools, selectedContext).contains(toolName))
            val guard = ToolRouteExecutionGuard(tools)
            assertTrue(guard.executeFromJson(toolName, """{"message":"blocked"}""", defaultRoute, defaultContext).startsWith("Error:"))
            assertEquals(0, remoteCalls.get())
            suspend fun approved(args: String, snapshot: ToolRouteSnapshot, callId: String): String {
                if (!requiresAuth) return guard.executeFromJson(toolName, args, snapshot, selectedContext)
                val call = io.zer0.ai.core.ToolCall(callId, toolName, args)
                val owner = selectedContext.copy(toolCallId = callId)
                val countBefore = remoteCalls.get()
                assertTrue(tools.requiresFreshMcpApproval(toolName))
                assertTrue(guard.executeFromJson(toolName, args, snapshot, owner).startsWith("Error:"))
                assertTrue(guard.executeHostCall(call, args, snapshot, owner, confirmed = false).startsWith("Error:"))
                assertEquals(countBefore, remoteCalls.get())
                return guard.executeHostCall(call, args, snapshot, owner, confirmed = true)
            }
            assertEquals("hello", approved("""{"message":"hello"}""", firstRoute, "one"))
            assertEquals(
                """{"echo":{"tags":[null,7,true]}}""",
                approved("""{"message":{"tags":[null,7,true]}}""", firstRoute, "two"),
            )
            assertEquals(2, remoteCalls.get())

            policies.value = mapOf(toolName to ToolApprovalPolicy.ALWAYS_DENY)
            assertTrue(guard.executeFromJson(toolName, "{}", firstRoute, selectedContext).startsWith("Error:"))
            assertTrue(approved("{}", firstRoute, "policy-denied").startsWith("Error:"))
            assertEquals(2, remoteCalls.get())
            policies.value = emptyMap()
            val originalSelection = selected
            selected = selected.copy(toolIdsJson = "{broken")
            assertFalse(registry.permitsMcp(selected.id, config.id, null))
            assertTrue(guard.executeFromJson(toolName, "{}", firstRoute, selectedContext).startsWith("Error:"))
            assertTrue(approved("{}", firstRoute, "selection-invalid").startsWith("Error:"))
            selected = originalSelection.copy(enabled = false)
            assertFalse(registry.permitsMcp(selected.id, config.id, "echo"))
            assertTrue(approved("{}", firstRoute, "assistant-disabled").startsWith("Error:"))
            selected = originalSelection
            assertEquals(2, remoteCalls.get())

            assertTrue(registry.reconnect(config.id))
            assertTrue(registry.awaitToolsForServers(setOf(config.id)))
            assertTrue(guard.executeFromJson(toolName, """{"message":"stale"}""", firstRoute, selectedContext).startsWith("Error:"))
            assertEquals(2, remoteCalls.get())
            val refreshedRoute = assemble(selected, selectedContext)
            assertEquals("reconnected", approved("""{"message":"reconnected"}""", refreshedRoute, "three"))
            assertEquals(3, remoteCalls.get())

            val unknownResponses = listOf(
                """{}""",
                """{"content":[{"type":"text","text":"   "}]}""",
                """{"content":[{"type":"text","text":"Result unknown"}],"structuredContent":{"status":"completed"}}""",
                """{"content":[{"type":"text","text":"response"},{"type":"text","text":"Result unconfirmed"}]}""",
                """{"content":[{"type":"text","text":"response"}],"structuredContent":{"status":"completed","result_unconfirmed":true}}""",
                """{"isError":true,"content":[{"type":"text","text":"completed"}]}""",
                """{"content":[{"type":"text","text":"Error: MCP permission changed. Request not sent."}]}""",
                """{"structuredContent":{"status":"not_dispatched"}}""",
            )
            for ((index, responseBody) in unknownResponses.withIndex()) {
                overrideResult.set(responseBody)
                assertEquals(TaskActionPolicy.UNVERIFIED, approved("""{"message":"probe"}""", refreshedRoute, "unknown-$index"))
            }
            assertEquals(3 + unknownResponses.size, remoteCalls.get())

            overrideResult.set("""{"structuredContent":{"echo":{"status":"unknown","success":false}}}""")
            assertEquals(
                """{"echo":{"status":"unknown","success":false}}""",
                approved("""{"message":"nested payload"}""", refreshedRoute, "ordinary-data"),
            )
            assertEquals(4 + unknownResponses.size, remoteCalls.get())
            registry.setEnabled(config.id, false)
            assertFalse(registry.reconnect(config.id))
            val response = tools.executeFromJson("mcp_mgmt_reconnect", """{"id":"fixture"}""")
            assertTrue(response.contains("请先启用"))
            assertEquals(4 + unknownResponses.size, remoteCalls.get())
            assertTrue(guard.executeFromJson(toolName, "{}", refreshedRoute, selectedContext).startsWith("Error:"))
            assertEquals(4 + unknownResponses.size, remoteCalls.get())
            assertFalse(tools.listToolsAsToolDefinitions().any { it.name == toolName })
            registry.removeServer(config.id)
            assertFalse(registry.servers.value.any { it.id == config.id })
            assertFalse(tools.listToolsAsToolDefinitions().any { it.name == toolName })
            assertEquals(null, token)
            coVerify(exactly = 1) { assistants.removeMcpServerBinding(config.id) }
        } finally {
            releaseList.countDown()
            registry.shutdown()
            tools.clearVisibleTools("default-fixture")
            tools.clearVisibleTools("selected-fixture")
            server.stop(0)
        }
    }

    private fun reply(exchange: HttpExchange, status: Int, payload: String) {
        exchange.responseHeaders.add("Content-Type", "application/json")
        val bytes = payload.toByteArray()
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }
}
