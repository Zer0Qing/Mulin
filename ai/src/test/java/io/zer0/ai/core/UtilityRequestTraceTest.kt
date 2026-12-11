package io.zer0.ai.core

import io.zer0.ai.ChatService
import io.zer0.ai.ProviderConfigStore
import io.zer0.common.Logger
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UtilityRequestTraceTest {
    @Test
    fun countsOnlyDispatchedUtilityCallsAndUsesClosedLabels() = runBlocking {
        MockWebServer().use { server ->
            val config = ProviderConfig(
                id = "utility-trace-fixture",
                displayName = "Fixture",
                baseUrl = server.url("/v1").toString(),
                apiKey = "fixture-key",
                maxConcurrentRequests = 1,
            )
            val service = ChatService(object : ProviderConfigStore {
                override suspend fun get() = config
                override suspend fun getAllProviders() = listOf(config)
            })
            val model = Model(id = "fixture-model", providerId = config.id)
            val messages = listOf(UIMessage(role = MessageRole.USER, content = "fixture prompt"))
            val previous = Logger.sink
            val trace = mutableListOf<String>()
            Logger.sink = { _, tag, message, _ -> if (tag == "UtilityRequest") trace.add(message) }
            try {
                val blocked = runCatching {
                    service.completeText(
                        messages,
                        model,
                        beforeDispatch = { error("revoked fixture") },
                        utilityPurpose = UtilityPurpose.MEMORY,
                    )
                }
                assertTrue(blocked.isFailure)
                assertEquals(0, server.requestCount)
                repeat(3) {
                    server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(
                        """{"id":"fixture","choices":[{"index":0,"message":{"role":"assistant","content":"fixture reply"},""" +
                            """"finish_reason":"stop"}]}""",
                    ))
                }
                withContext(UtilityRequestOrigin(UtilityPurpose.MEMORY_EDGE, UtilityTrigger.EDGE_BATCH)) {
                    assertEquals("fixture reply", service.completeText(messages, model).text)
                    assertEquals(
                        "fixture reply",
                        service.completeText(messages, model, utilityTrigger = UtilityTrigger.TRANSPORT_RETRY).text,
                    )
                }
                service.completeText(messages, model, mode = ChatRequestMode.CHAT)
                assertEquals(3, server.requestCount)
                assertEquals(2, trace.size)
                val counterPattern = Regex("""purpose=MEMORY_EDGE trigger=(EDGE_BATCH|TRANSPORT_RETRY) stream=false count=(\d+)""")
                val first = checkNotNull(counterPattern.matchEntire(trace[0]))
                val second = checkNotNull(counterPattern.matchEntire(trace[1]))
                assertEquals("EDGE_BATCH", first.groupValues[1])
                assertEquals("TRANSPORT_RETRY", second.groupValues[1])
                assertEquals(first.groupValues[2].toLong() + 1, second.groupValues[2].toLong())
            } finally {
                Logger.sink = previous
            }
        }
    }
}
