package io.zer0.ai.core

import io.zer0.ai.ChatService
import io.zer0.ai.ProviderConfigStore
import io.zer0.common.AppJson
import io.zer0.common.Logger
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class PrivateChatFactsRequestTest {
    private val messages = listOf(
        UIMessage(role = MessageRole.SYSTEM, content = "Assistant profile"),
        UIMessage(role = MessageRole.USER, content = "Hi"),
    )
    private val facts = "2026-12-11 city: Singapore\n2026-12-11 (Asia/Singapore) active energy: 120 kcal\n" +
        "2026-12-11 (Asia/Singapore) sleep session duration: 360 min"

    @Test
    fun privateFactsReachTheSelectedProviderAndDisappearAfterRevocation() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val config = config(server)
            val service = service(config)
            val tools = listOf(ToolDefinition("send_external", "Send a message", """{"type":"object"}"""))
            var allowed = true
            val context: suspend () -> String? = { facts.takeIf { allowed } }
            server.enqueue(completion())
            service.completeText(
                messages,
                model(),
                tools = tools,
                providerConfig = config,
                mode = ChatRequestMode.CHAT,
                privateFacts = context,
            )
            val first = AppJson.parseToJsonElement(takeBody(server)).jsonObject
            assertFalse("tools" in first)
            assertEquals(
                "Assistant profile\n\n<device_context>\n$facts\n</device_context>",
                first.getValue("messages").jsonArray.first().jsonObject.getValue("content").jsonPrimitive.content,
            )
            assertEquals("Assistant profile", messages.first().content)
            allowed = false
            server.enqueue(completion())
            service.completeText(
                messages,
                model(),
                tools = tools,
                providerConfig = config,
                mode = ChatRequestMode.CHAT,
                privateFacts = context,
            )
            val second = takeBody(server)
            assertFalse(second.contains("device_context"))
            assertTrue(second.contains("send_external"))
        }
    }

    @Test
    fun streamReadsConsentAtDispatchAndSuppressesProviderEchoesInErrorsAndLogs() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val config = config(server)
            val service = service(config)
            var allowed = false
            val output = service.streamChat(
                messages,
                model(),
                providerConfig = config,
                privateFacts = { facts.takeIf { allowed } },
            )
            allowed = true
            val capturedLogs = mutableListOf<String>()
            val oldSink = Logger.sink
            Logger.sink = { _, _, message, error -> synchronized(capturedLogs) { capturedLogs.add("$message ${error?.message}") } }
            try {
                server.enqueue(
                    MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Singapore 120 kcal"}}"""),
                )
                val events = output.toList()
                assertTrue(events.any { it is ChatStreamEvent.Error })
                assertFalse(events.toString().contains("Singapore"))
                assertFalse(capturedLogs.any { it.contains("Singapore") })
                assertTrue(takeBody(server).contains("Singapore"))
            } finally {
                Logger.sink = oldSink
            }
        }
    }

    @Test
    fun utilityRequestsDoNotReadDeviceFacts() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val config = config(server)
            server.enqueue(completion())
            service(config).completeText(
                messages,
                model(),
                providerConfig = config,
                privateFacts = { error("Utility accessed device facts") },
            )
            assertFalse(takeBody(server).contains("device_context"))
        }
    }

    @Test
    fun privateStreamDoesNotReplayTheBodyAfterAProviderError() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val config = config(server)
            server.enqueue(MockResponse().setResponseCode(503))
            server.enqueue(completion())
            val events = service(config).streamChat(
                messages,
                model(),
                providerConfig = config,
                privateFacts = { facts },
            ).toList()
            assertTrue(events.any { it is ChatStreamEvent.Error })
            assertTrue(takeBody(server).contains("Singapore"))
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun emptyPrivateStreamDoesNotTriggerNonStreamingReplay() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val config = config(server)
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: [DONE]\n\n"))
            server.enqueue(completion())
            val events = service(config).streamChat(
                messages,
                model(),
                providerConfig = config,
                privateFacts = { facts },
            ).toList()
            assertTrue(events.any { it is ChatStreamEvent.Error })
            assertTrue(takeBody(server).contains("device_context"))
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun dispatchGuardRunsBeforeReadingPrivateContextUnderTheLimiter() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val config = config(server).copy(models = listOf(model()))
            var mayRead = true
            server.enqueue(completion())
            service(config).completeText(
                messages,
                model(),
                providerConfig = config,
                mode = ChatRequestMode.CHAT,
                requireCurrentBinding = true,
                beforeDispatch = { mayRead = false },
                privateFacts = { facts.takeIf { mayRead } },
            )
            assertFalse(takeBody(server).contains("device_context"))
        }
    }

    private fun config(server: MockWebServer) = ProviderConfig(
        id = "private-facts-test",
        displayName = "Test",
        type = ProviderType.OPENAI,
        baseUrl = server.url("/v1").toString(),
        apiKey = "fake-test-key",
        maxConcurrentRequests = 1,
    )

    private fun model() = Model(id = "gpt-4o", providerId = "private-facts-test")

    private fun service(config: ProviderConfig) = ChatService(object : ProviderConfigStore {
        override suspend fun get(): ProviderConfig = config
        override suspend fun getAllProviders(): List<ProviderConfig> = listOf(config)
    })

    private fun completion() = MockResponse().setHeader("Content-Type", "application/json").setBody(
        """{"id":"test","choices":[{"index":0,"message":{"role":"assistant","content":"ok"},"finish_reason":"stop"}]}""",
    )

    private fun takeBody(server: MockWebServer): String = checkNotNull(server.takeRequest(5, TimeUnit.SECONDS)).body.readUtf8()
}
