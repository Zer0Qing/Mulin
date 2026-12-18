package io.zer0.ai.openai

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.zer0.ai.ChatService
import io.zer0.ai.ProviderConfigStore
import io.zer0.ai.core.ChatRequest
import io.zer0.ai.core.ChatRequestMode
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderSpecificConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.ToolCall
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import io.zer0.common.Logger
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList

class OpenAIProviderCustomTemplateTest {

    init {
        // JVM 单测没有 android.util.Log 实现,关闭全局日志避免触发 not-mocked 异常
        Logger.enabled = false
    }

    @Test
    fun customTemplateResponsePathAndHeaders() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val bodies = CopyOnWriteArrayList<String>()
        val customHeaders = CopyOnWriteArrayList<String>()
        server.createContext("/v1/chat/completions") { exchange ->
            bodies.add(exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8))
            customHeaders.add(exchange.requestHeaders.getFirst("X-Custom") ?: "")
            respond(
                exchange,
                200,
                """{"data":{"answer":"custom answer"}}""",
                "application/json",
            )
        }
        server.start()
        try {
            val provider = OpenAIProvider(
                ProviderConfig(
                    id = "custom",
                    displayName = "Custom",
                    type = ProviderType.OPENAI,
                    baseUrl = "http://127.0.0.1:${server.address.port}/v1",
                    apiKey = "key",
                    specific = ProviderSpecificConfig.Custom(
                        requestTemplate = """{"model":"{{model}}","stream":{{stream}},"input":"{{prompt}}","messages":{{messages}}}""",
                        responsePath = "$.data.answer",
                        customHeaders = mapOf("X-Custom" to "yes"),
                    ),
                ),
            )
            val completion = provider.completeText(
                ChatRequest(
                    messages = listOf(UIMessage(role = MessageRole.USER, content = "hi")),
                    model = Model(id = "custom-model", providerId = "custom"),
                    mode = ChatRequestMode.UTILITY,
                ),
            )
            assertEquals("custom answer", completion.text)
            val sent = bodies.first()
            assertTrue(sent.contains("\"model\":\"custom-model\""))
            assertTrue(sent.contains("\"stream\":false"))
            assertTrue(sent.contains("\"input\":\"hi\""))
            assertTrue(sent.contains("\"messages\""))
            assertEquals("yes", customHeaders.first())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun customStreamResponsePathExtractsDeltas() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/chat/completions") { exchange ->
            respond(
                exchange,
                200,
                "data: {\"delta\":{\"text\":\"hello \"}}\n\n" +
                    "data: {\"delta\":{\"text\":\"world from \"}}\n\n" +
                    "data: {\"delta\":{\"text\":\"custom stream\"}}\n\n" +
                    "data: [DONE]\n\n",
                "text/event-stream",
            )
        }
        server.start()
        try {
            val provider = OpenAIProvider(
                ProviderConfig(
                    id = "custom-stream",
                    displayName = "Custom Stream",
                    type = ProviderType.OPENAI,
                    baseUrl = "http://127.0.0.1:${server.address.port}/v1",
                    apiKey = "key",
                    specific = ProviderSpecificConfig.Custom(
                        requestTemplate = """{"model":"{{model}}","stream":{{stream}},"messages":{{messages}}}""",
                        streamResponsePath = "$.delta.text",
                    ),
                ),
            )
            val events = withTimeout(10_000) {
                provider.streamChat(
                    ChatRequest(
                        messages = listOf(UIMessage(role = MessageRole.USER, content = "hi")),
                        model = Model(id = "custom-model", providerId = "custom"),
                    ),
                ).toList()
            }
            val text = events.filterIsInstance<ChatStreamEvent.ContentDelta>()
                .joinToString("") { it.delta }
            assertEquals("hello world from custom stream", text)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun customChatCompletionsPathIsUsedForChatRequests() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requestPaths = CopyOnWriteArrayList<String>()
        server.createContext("/v1/custom/chat") { exchange ->
            requestPaths.add(exchange.requestURI.path)
            respond(
                exchange,
                200,
                """{"choices":[{"message":{"content":"custom path answer"}}]}""",
                "application/json",
            )
        }
        server.start()
        try {
            val provider = OpenAIProvider(
                ProviderConfig(
                    id = "custom-path",
                    displayName = "Custom Path",
                    type = ProviderType.OPENAI,
                    baseUrl = "http://127.0.0.1:${server.address.port}/v1",
                    apiKey = "key",
                    specific = ProviderSpecificConfig.Custom(
                        chatCompletionsPath = "/custom/chat",
                    ),
                ),
            )
            val completion = provider.completeText(
                ChatRequest(
                    messages = listOf(UIMessage(role = MessageRole.USER, content = "hi")),
                    model = Model(id = "custom-model", providerId = "custom-path"),
                    mode = ChatRequestMode.UTILITY,
                ),
            )
            assertEquals("custom path answer", completion.text)
            assertEquals(listOf("/v1/custom/chat"), requestPaths)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun chatHistoryOmitsEmptyToolCallsAndPreservesPairedCalls() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val bodies = CopyOnWriteArrayList<String>()
        server.createContext("/v1/chat/completions") { exchange ->
            bodies.add(exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8))
            respond(exchange, 200, """data: {"choices":[{"delta":{"content":"normal response after a tool call"}}]}""" +
                "\n\ndata: [DONE]\n\n", "text/event-stream")
        }
        server.start()
        try {
            val config = ProviderConfig(
                id = "history", displayName = "History", type = ProviderType.OPENAI,
                baseUrl = "http://127.0.0.1:${server.address.port}/v1", apiKey = "fixture",
            )
            val messages = listOf(
                UIMessage(role = MessageRole.USER, content = "hi"),
                UIMessage(role = MessageRole.ASSISTANT, content = "plain", toolCalls = emptyList()),
                UIMessage(role = MessageRole.USER, content = "run"),
                UIMessage(role = MessageRole.ASSISTANT, content = "", toolCalls = listOf(ToolCall("call_1", "echo", "{}"))),
                UIMessage(role = MessageRole.TOOL, content = "result", toolCallId = "call_1"),
            )
            withTimeout(10_000) {
                ChatService(FixedConfigStore(config)).streamChat(
                    messages = messages, model = Model(id = "history-model", providerId = config.id), providerConfig = config,
                ).toList()
            }
            val sent = AppJson.parseToJsonElement(bodies.first()).jsonObject.getValue("messages").jsonArray.map { it.jsonObject }
            assertTrue("tool_calls" !in sent.single { it["content"].toString() == "\"plain\"" })
            val calls = sent.mapNotNull { it["tool_calls"] }.single().jsonArray
            assertEquals("\"call_1\"", calls.single().jsonObject["id"].toString())
            assertEquals("\"call_1\"", sent.last()["tool_call_id"].toString())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun consecutivePlainRepliesOmitEmptyCallsEvenAfterCustomOverrides() {
        val history = List(14) { index ->
            val assistant = index % 2 == 0
            UIMessage(
                role = if (assistant) MessageRole.ASSISTANT else MessageRole.USER,
                content = "round-$index",
                toolCalls = if (assistant) emptyList() else null,
            )
        }
        val model = Model(id = "same-model", providerId = "history")
        val messages = AppJson.parseToJsonElement(
            """[{"role":"assistant","content":"plain","tool_calls":[],"extra":{"tool_calls":[]}},
               {"role":"assistant","content":"","tool_calls":[{"id":"a"}]},
               {"role":"tool","tool_call_id":"a","content":"ok"}]""",
        ).jsonArray
        val configurations = listOf(
            ProviderSpecificConfig.OpenAI(),
            ProviderSpecificConfig.Custom(requestTemplate = """{"messages":{{messages}}}"""),
            ProviderSpecificConfig.Custom(requestTemplate = """{"messages":$messages}"""),
            ProviderSpecificConfig.Custom(customBody = mapOf("messages" to messages)),
            ProviderSpecificConfig.OpenAI(customBody = mapOf("messages" to messages)),
        )
        configurations.forEachIndexed { index, specific ->
            val provider = OpenAIProvider(
                ProviderConfig(id = model.providerId, displayName = "History", type = ProviderType.OPENAI, specific = specific),
            )
            for (stream in listOf(false, true)) {
                val wire = provider.buildRequestBody(ChatRequest(messages = history, model = model), stream)
                val sent = AppJson.parseToJsonElement(wire).jsonObject.getValue("messages").jsonArray
                if (index < 2) {
                    assertEquals(14, sent.size)
                    assertEquals("\"round-12\"", sent[12].jsonObject["content"].toString())
                    assertTrue(sent.none { "tool_calls" in it.jsonObject })
                } else {
                    assertEquals(messages.first().jsonObject - "tool_calls", sent.first().jsonObject)
                    assertEquals(messages.drop(1), sent.drop(1))
                }
            }
        }
        assertTrue("tool_calls" in messages.first().jsonObject)
        assertEquals(emptyList<ToolCall>(), history[12].toolCalls)
    }

    @Test
    fun resumeFromTextAppendsAssistantMessage() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val bodies = CopyOnWriteArrayList<String>()
        server.createContext("/v1/chat/completions") { exchange ->
            bodies.add(exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8))
            respond(
                exchange,
                200,
                "data: {\"choices\":[{\"delta\":{\"content\":\"continues from here with enough text to avoid fallback\"}}]}\n\n" +
                    "data: [DONE]\n\n",
                "text/event-stream",
            )
        }
        server.start()
        try {
            val config = ProviderConfig(
                id = "resume",
                displayName = "Resume",
                type = ProviderType.OPENAI,
                baseUrl = "http://127.0.0.1:${server.address.port}/v1",
                apiKey = "key",
            )
            val service = ChatService(FixedConfigStore(config))
            val events = withTimeout(10_000) {
                service.streamChat(
                    messages = listOf(UIMessage(role = MessageRole.USER, content = "hi")),
                    model = Model(id = "resume-model", providerId = "resume"),
                    providerConfig = config,
                    resumeFromText = "partial answer",
                ).toList()
            }
            assertTrue(events.filterIsInstance<ChatStreamEvent.ContentDelta>().isNotEmpty())
            val body = bodies.first()
            assertTrue(body.contains("\"role\":\"assistant\""))
            assertTrue(body.contains("partial answer"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun emptyStreamingDoneDoesNotSendANonStreamingRequest() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requestBodies = CopyOnWriteArrayList<String>()
        server.createContext("/v1/chat/completions") { exchange ->
            val body = exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8)
            requestBodies.add(body)
            if (body.contains("\"stream\":true")) {
                respond(exchange, 200, "data: [DONE]\n\n", "text/event-stream")
            } else {
                respond(
                    exchange,
                    200,
                    """{"choices":[{"message":{"content":"fallback answer"},"finish_reason":"stop"}]}""",
                    "application/json",
                )
            }
        }
        server.start()
        try {
            val config = ProviderConfig(
                id = "empty-stream",
                displayName = "Empty Stream",
                type = ProviderType.OPENAI,
                baseUrl = "http://127.0.0.1:${server.address.port}/v1",
                apiKey = "key",
            )
            val service = ChatService(FixedConfigStore(config))
            val events = withTimeout(10_000) {
                service.streamChat(
                    messages = listOf(UIMessage(role = MessageRole.USER, content = "hello")),
                    model = Model(id = "empty-stream-model", providerId = "empty-stream"),
                    providerConfig = config,
                ).toList()
            }

            assertEquals(listOf(ChatStreamEvent.Done()), events)
            assertEquals(1, requestBodies.size)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun outputGuidanceAppliesToUtilityRequestsAndCanBeTurnedOff() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requestBodies = CopyOnWriteArrayList<String>()
        server.createContext("/v1/chat/completions") { exchange ->
            requestBodies.add(exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8))
            respond(
                exchange,
                200,
                """{"choices":[{"message":{"content":"{\"ok\":true}"},"finish_reason":"stop"}]}""",
                "application/json",
            )
        }
        server.start()
        try {
            val config = ProviderConfig(
                id = "guide-policy",
                displayName = "Guide",
                type = ProviderType.OPENAI,
                baseUrl = "http://127.0.0.1:${server.address.port}/v1",
                apiKey = "key",
                models = listOf(Model(id = "guide-model", providerId = "guide-policy")),
            )
            var guide = "Write naturally when the format allows it."
            val settings = object : ProviderConfigStore {
                override suspend fun get() = config
                override suspend fun getOutputGuidance() = guide
            }
            val service = ChatService(settings)
            val messages = listOf(
                UIMessage(role = MessageRole.SYSTEM, content = "Return only JSON."),
                UIMessage(role = MessageRole.USER, content = "Report success."),
            )
            assertEquals("""{"ok":true}""", service.completeText(messages).text)
            guide = ""
            service.completeText(messages)
            assertTrue(requestBodies[0].contains("Write naturally"))
            assertTrue(requestBodies[0].contains("Return only JSON."))
            assertTrue(requestBodies[1].contains("Return only JSON."))
            assertTrue(!requestBodies[1].contains("Write naturally"))
        } finally {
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

private class FixedConfigStore(
    private val config: ProviderConfig,
) : ProviderConfigStore {
    override suspend fun get(): ProviderConfig = config
}
