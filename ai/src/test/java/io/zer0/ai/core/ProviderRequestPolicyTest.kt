package io.zer0.ai.core

import io.zer0.ai.ChatService
import io.zer0.ai.ProviderConfigStore
import io.zer0.common.AppJson
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLHandshakeException

class ProviderRequestPolicyTest {
    private val input = listOf(UIMessage(role = MessageRole.USER, content = "Reply with OK"))
    private val model = Model("fixture-model", providerId = "request-policy-test")
    private val request = ChatRequest(input, model)

    @Test
    fun oldProviderJsonUsesLegacyDefaultsAndNewPolicyRoundTrips() {
        val old = """{"id":"fixture","displayName":"Fixture"}"""
        val config = AppJson.decodeFromString(ProviderConfig.serializer(), old)
        assertEquals(ProviderRequestPolicy(), config.requestPolicy)
        assertTrue(config.requestPolicy.streamReplies)
        val policy = ProviderRequestPolicy(timeoutSeconds = 75, retryCount = 0, initialRetryDelaySeconds = 3, streamReplies = false)
        val encoded = AppJson.encodeToString(ProviderConfig.serializer(), config.copy(requestPolicy = policy))
        assertEquals(policy, AppJson.decodeFromString(ProviderConfig.serializer(), encoded).requestPolicy)
        assertEquals(15, ProviderRequestPolicy(timeoutSeconds = -1).normalized().timeoutSeconds)
        assertEquals(5, ProviderRequestPolicy(retryCount = Int.MAX_VALUE).normalized().retryCount)
    }

    @Test
    fun timeoutChangesGenerationTransportWithoutChangingDefaultOrStreamingLifetime() {
        fun timeouts(policy: ProviderRequestPolicy, streaming: Boolean): List<Int> {
            val provider = object : ProviderHttpSupport(ProviderConfig("fixture", "Fixture", requestPolicy = policy)) {
                override val id = "fixture"
                override val displayName = "Fixture"
                override fun streamChat(request: ChatRequest) = emptyFlow<ChatStreamEvent>()
                fun timeouts() = generationClient(request, streaming).run {
                    listOf(connectTimeoutMillis, writeTimeoutMillis, readTimeoutMillis, callTimeoutMillis)
                }
            }
            return provider.timeouts()
        }

        assertEquals(listOf(30_000, 60_000, 300_000, 600_000), timeouts(ProviderRequestPolicy(), false))
        val custom = ProviderRequestPolicy(timeoutSeconds = 25)
        assertEquals(listOf(25_000, 25_000, 25_000, 25_000), timeouts(custom, false))
        assertEquals(listOf(25_000, 25_000, 25_000, 0), timeouts(custom, true))
    }

    @Test
    fun backoffGrowsAndHonorsRateLimitAndRetryBudget() {
        val policy = ProviderRequestPolicy(retryCount = 5, initialRetryDelaySeconds = 3)
        val network = IOException("socket")
        assertEquals(listOf(3_000L, 6_000L, 12_000L, 24_000L, 30_000L), (0L..4L).map {
            policy.retryDelayMillis(network, it)
        })
        assertNull(policy.retryDelayMillis(network, 5))
        fun rateLimit(seconds: Int) = ProviderException(ProviderError.RateLimit(retryAfterSec = seconds, displayMessage = "429"))
        assertEquals(7_000L, policy.retryDelayMillis(rateLimit(7), 0))
        assertNull(policy.retryDelayMillis(rateLimit(31), 0))
        assertNull(policy.retryDelayMillis(SSLHandshakeException("certificate"), 0))
        assertNull(policy.retryDelayMillis(ProviderException(ProviderError.AuthError(displayMessage = "401")), 0))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun streamRetriesBeforeOutputOnlyAndCancellationStopsBackoff() = runTest {
        val policy = ProviderRequestPolicy(retryCount = 3, initialRetryDelaySeconds = 2)
        val error = ChatStreamEvent.Error("connection lost", IOException("connection lost"))
        var attempts = 0
        var validations = 0
        val events = policy.streamWithRetry(request, { validations++ }) { attempt ->
            assertTrue(attempt.singleAttempt)
            attempts++
            if (attempts == 1) flowOf(error) else flowOf(ChatStreamEvent.ContentDelta("partial"), error)
        }.toList()

        assertEquals(2, attempts)
        assertEquals(1, validations)
        assertEquals(2_000L, currentTime)
        assertEquals(listOf(ChatStreamEvent.ContentDelta("partial"), error), events)

        val second = async {
            policy.streamWithRetry(request, { validations++ }) {
                attempts++
                flowOf(error)
            }.toList()
        }
        runCurrent()
        advanceTimeBy(500)
        second.cancel()
        runCurrent()
        assertTrue(second.isCancelled)
        assertEquals(3, attempts)
        assertEquals(1, validations)
    }

    @Test
    fun policyDoesNotRepeatToolResultsNativeSearchOrBufferedPartialOutput() = runTest {
        val policy = ProviderRequestPolicy(retryCount = 3)
        var attempts = 0
        val failure = ProviderPartialResponseException(ProviderError.Network("partial"))
        val observed = runCatching {
            policy.completeWithRetry(request, { error("A partial reply must not be repeated") }) {
                attempts++
                throw failure
            }
        }.exceptionOrNull()
        assertEquals(failure, observed)
        assertEquals(1, attempts)
        assertFalse(request.copy(nativeWebSearch = true).allowsProviderPolicyReplay())
        val withToolResult = request.copy(messages = input + UIMessage(
            role = MessageRole.TOOL, content = "Fixture effect completed", toolCallId = "tool-call",
        ))
        assertFalse(withToolResult.allowsProviderPolicyReplay())
        assertFalse(request.copy(singleAttempt = true).allowsProviderPolicyReplay())
    }

    @Test
    fun nonStreamingChoiceSendsOneShotBodiesAndRetriesHttpFailure() = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getLoopbackAddress(), 0)
            server.enqueue(MockResponse().setResponseCode(503).setBody("{}"))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(
                """{"choices":[{"message":{"content":"OK"},"finish_reason":"stop"}]}""",
            ))
            val config = fixtureConfig(server, ProviderRequestPolicy(retryCount = 1, streamReplies = false))
            val service = ChatService(store { config })
            var dispatches = 0
            val events = withTimeout(8_000) {
                service.streamChat(input, model, beforeDispatch = { dispatches++ }).toList()
            }
            assertEquals(listOf(ChatStreamEvent.ContentDelta("OK"), ChatStreamEvent.Done("stop")), events)
            assertEquals(2, dispatches)
            assertEquals(2, server.requestCount)
            repeat(2) {
                val wire = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS)).body.readUtf8()
                assertTrue(Regex(""""stream"\s*:\s*false""").containsMatchIn(wire))
            }
        }
    }

    @Test
    fun retryRechecksPolicyAfterBackoffAndSkipsRevokedProvider() = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getLoopbackAddress(), 0)
            server.enqueue(MockResponse().setResponseCode(503).setBody("{}"))
            val config = fixtureConfig(server, ProviderRequestPolicy(retryCount = 1))
            val current = AtomicReference(config)
            val service = ChatService(store { current.get() })
            val events = withTimeout(8_000) {
                service.streamChat(input, model, beforeDispatch = { current.set(config.copy(enabled = false)) }).toList()
            }
            assertTrue(events.last() is ChatStreamEvent.Error)
            assertEquals(1, server.requestCount)
        }
    }

    private fun fixtureConfig(server: MockWebServer, policy: ProviderRequestPolicy) = ProviderConfig(
        id = model.providerId,
        displayName = "Fixture",
        baseUrl = server.url("/v1").toString(),
        apiKey = "fixture-key",
        models = listOf(model),
        requestPolicy = policy,
    )

    private fun store(current: () -> ProviderConfig): ProviderConfigStore = object : ProviderConfigStore {
        override suspend fun get(): ProviderConfig = current()
        override suspend fun getAllProviders(): List<ProviderConfig> = listOf(current())
    }
}
