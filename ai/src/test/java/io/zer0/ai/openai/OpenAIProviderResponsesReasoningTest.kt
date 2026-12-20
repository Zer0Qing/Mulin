package io.zer0.ai.openai

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.zer0.ai.core.ChatRequest
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderSpecificConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.Logger
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList

class OpenAIProviderResponsesReasoningTest {

    init {
        Logger.enabled = false
    }

    @Test
    fun `responses OFF omits reasoning config instead of requesting minimal effort`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val bodies = CopyOnWriteArrayList<String>()
        server.createContext("/v1/responses") { exchange ->
            bodies += exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8)
            respond(
                exchange,
                200,
                """{"output":[{"type":"message","content":[{"type":"output_text","text":"ok"}]}]}""",
            )
        }
        server.start()
        try {
            val provider = OpenAIProvider(
                ProviderConfig(
                    id = "responses-reasoning-test",
                    displayName = "Responses reasoning test",
                    type = ProviderType.OPENAI,
                    baseUrl = "http://127.0.0.1:${server.address.port}/v1",
                    apiKey = "key",
                    specific = ProviderSpecificConfig.OpenAI(useResponseApi = true),
                ),
            )

            provider.completeText(
                ChatRequest(
                    messages = listOf(UIMessage(role = MessageRole.USER, content = "hello")),
                    model = Model(id = "gpt-5", providerId = "responses-reasoning-test"),
                    reasoningLevel = ReasoningLevel.OFF,
                ),
            )

            val root = AppJson.parseToJsonElement(bodies.single()).jsonObject
            assertFalse("OFF must not serialize Responses reasoning config", root.containsKey("reasoning"))
            assertTrue("request should still be accepted", root["input"] != null)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `chat completions keeps explicit reasoning effort for enabled levels`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val bodies = CopyOnWriteArrayList<String>()
        server.createContext("/v1/chat/completions") { exchange ->
            bodies += exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8)
            respond(
                exchange,
                200,
                """{"choices":[{"message":{"content":"ok"}}]}""",
            )
        }
        server.start()
        try {
            val provider = OpenAIProvider(
                ProviderConfig(
                    id = "chat-reasoning-test",
                    displayName = "Chat reasoning test",
                    type = ProviderType.OPENAI,
                    baseUrl = "http://127.0.0.1:${server.address.port}/v1",
                    apiKey = "key",
                ),
            )

            provider.completeText(
                ChatRequest(
                    messages = listOf(UIMessage(role = MessageRole.USER, content = "hello")),
                    model = Model(id = "gpt-5", providerId = "chat-reasoning-test"),
                    reasoningLevel = ReasoningLevel.LOW,
                    temperature = 0.7f,
                ),
            )

            val root = AppJson.parseToJsonElement(bodies.single()).jsonObject
            assertEquals(JsonPrimitive(0.7f), root["temperature"])
            assertEquals("low", root["reasoning_effort"]?.toString()?.trim('"'))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `responses omits temperature for GPT six two Sol without disabling tools or reasoning`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val bodies = CopyOnWriteArrayList<String>()
        server.createContext("/v1/responses") { exchange ->
            bodies += exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8)
            respond(
                exchange,
                200,
                """{"output":[{"type":"message","content":[{"type":"output_text","text":"ok"}]}]}""",
            )
        }
        server.start()
        try {
            val provider = OpenAIProvider(
                ProviderConfig(
                    id = "responses-temperature-test",
                    displayName = "Responses temperature test",
                    type = ProviderType.OPENAI,
                    baseUrl = "http://127.0.0.1:${server.address.port}/v1",
                    apiKey = "key",
                    specific = ProviderSpecificConfig.OpenAI(useResponseApi = true),
                ),
            )
            val request = ChatRequest(
                messages = listOf(UIMessage(role = MessageRole.USER, content = "hello")),
                model = Model(id = "gpt-6.2-sol", providerId = "responses-temperature-test"),
                reasoningLevel = ReasoningLevel.LOW,
                temperature = 0.7f,
                nativeWebSearch = true,
            )

            provider.completeText(request)
            provider.completeText(request.copy(model = request.model.copy(id = "gpt-4.1")))

            assertEquals(2, bodies.size)
            val sol = AppJson.parseToJsonElement(bodies[0]).jsonObject
            val control = AppJson.parseToJsonElement(bodies[1]).jsonObject
            assertFalse("Sol must not serialize temperature at all", sol.containsKey("temperature"))
            assertEquals("\"low\"", sol["reasoning"]?.jsonObject?.get("effort")?.toString())
            assertTrue(sol["tools"]?.toString()?.contains("web_search_preview") == true)
            assertEquals(0.7, control["temperature"]?.toString()?.toDouble() ?: Double.NaN, 0.0001)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun ordinaryModelOverriddenToSolOmitsTemperature() = runBlocking {
        for (stream in listOf(false, true)) {
            val body = captureResponses("gpt-4.1", JsonPrimitive("GPT-6.2-Sol"), stream, customTemperature = true)
            assertEquals(JsonPrimitive("GPT-6.2-Sol"), body["model"])
            assertFalse(body.containsKey("temperature"))
        }
    }

    @Test
    fun solOverriddenToOrdinaryModelUsesTheOrdinaryTemperaturePolicy() = runBlocking {
        for (stream in listOf(false, true)) {
            for (custom in listOf(false, true)) {
                val direct = captureResponses("gpt-4.1", null, stream, custom)
                val overridden = captureResponses("gpt-6.2-sol", JsonPrimitive("gpt-4.1"), stream, custom)
                assertEquals(direct["model"], overridden["model"])
                assertEquals(JsonPrimitive(if (custom) 0.25f else 0.7f), direct["temperature"])
                assertEquals(direct["temperature"], overridden["temperature"])
            }
        }
    }

    @Test
    fun responsesPreservesOpaqueModelIdsAndCodexAndMalformedOverrides() = runBlocking {
        val sol = "[demo]gpt-6.2-sol"
        val stripped = captureResponses(sol, null, false)
        assertEquals(JsonPrimitive("gpt-6.2-sol"), stripped["model"])
        assertFalse(stripped.containsKey("temperature"))
        val opaque = captureResponses("gpt-4.1", JsonPrimitive(sol), false)
        assertEquals(JsonPrimitive(sol), opaque["model"])
        assertEquals(JsonPrimitive(0.7f), opaque["temperature"])
        val codex = captureResponses(sol, JsonPrimitive("gpt-4.1"), false, codex = true)
        assertEquals(JsonPrimitive(false), codex["store"])
        assertFalse(codex.containsKey("temperature"))
        for (invalid in listOf(JsonNull, JsonPrimitive(1), JsonPrimitive(" "), JsonObject(emptyMap()))) {
            val body = captureResponses(sol, invalid, false, customTemperature = true)
            assertEquals(invalid, body["model"])
            assertFalse(body.containsKey("temperature"))
        }
    }

    private suspend fun captureResponses(
        selected: String,
        overrideModel: JsonElement?,
        stream: Boolean,
        customTemperature: Boolean = false,
        codex: Boolean = false,
    ): JsonObject {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val bodies = CopyOnWriteArrayList<JsonObject>()
        val path = if (codex) "/codex/responses" else "/responses"
        server.createContext("/v1$path") { exchange ->
            bodies += AppJson.parseToJsonElement(exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8)).jsonObject
            val result = """{"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"ok"}]}]}"""
            if (stream || codex) {
                val event = """{"type":"response.completed","response":$result}"""
                respond(exchange, 200, "data: $event\n\ndata: [DONE]\n\n", "text/event-stream")
            } else {
                respond(exchange, 200, result)
            }
        }
        server.start()
        try {
            val config = ProviderSpecificConfig.OpenAI(
                useResponseApi = true,
                stripModelPrefix = "[demo]",
                responsesPath = path,
                customBody = buildMap {
                    if (overrideModel != null) put("model", overrideModel)
                    if (customTemperature) put("temperature", JsonPrimitive(0.25f))
                },
            )
            val provider = OpenAIProvider(
                ProviderConfig(
                    id = "fixture",
                    displayName = "Fixture",
                    type = ProviderType.OPENAI,
                    baseUrl = "http://127.0.0.1:${server.address.port}/v1",
                    apiKey = "key",
                    specific = config,
                ),
            )
            val request = ChatRequest(
                messages = listOf(UIMessage(role = MessageRole.USER, content = "hello")),
                model = Model(id = selected, providerId = "fixture"),
                temperature = 0.7f,
                singleAttempt = true,
            )
            if (stream || codex) {
                val events = withTimeout(10_000) { provider.streamChat(request).toList() }
                assertTrue(events.last() is ChatStreamEvent.Done)
            } else {
                provider.completeText(request)
            }
            return bodies.single().also { assertEquals(JsonPrimitive(stream || codex), it["stream"]) }
        } finally {
            server.stop(0)
        }
    }

    private fun respond(exchange: HttpExchange, code: Int, body: String, contentType: String = "application/json") {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", contentType)
        exchange.sendResponseHeaders(code, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
        exchange.close()
    }
}
