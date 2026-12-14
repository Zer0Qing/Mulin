package io.zer0.ai.core

import io.zer0.ai.ChatService
import io.zer0.ai.ProviderConfigStore
import io.zer0.ai.decorator.RateLimitDecorator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ConversationContextAuthorizationTest {
    @Test
    fun aColdServiceStreamChecksPermissionAtCollectionAndLeavesOtherRequestsAlone() = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getLoopbackAddress(), 0)
            val config = config(server.url("/v1").toString())
            val service = service(config)
            val allowed = AtomicBoolean(true)
            val stream = withContext(ConversationContextAuthorization(allowed::get) { true }) {
                service.streamChat(messages, model = model, providerConfig = config)
            }
            allowed.set(false)
            val events = withTimeout(5_000) { stream.toList() }
            assertTrue((events.single() as? ChatStreamEvent.Error)?.throwable is ConversationContextChangedException)
            assertEquals(0, server.requestCount)

            server.enqueue(completion())
            assertEquals(
                "ok",
                withTimeout(5_000) {
                    service.completeText(messages.takeLast(1), model = model, providerConfig = config).text
                },
            )
            val body = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)).body.readUtf8()
            assertFalse(SUMMARY in body)
        }
    }

    @Test
    fun completionAndNonStreamingModelsCheckSourcesAgainOnDispatch() = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getLoopbackAddress(), 0)
            val config = config(server.url("/v1").toString())
            val service = service(config)
            val sourceExists = AtomicBoolean(true)
            val auth = ConversationContextAuthorization({ true }) { sourceExists.get() }
            server.enqueue(completion())
            val first = withContext(auth) {
                withTimeout(5_000) { service.completeText(messages, model = model, providerConfig = config) }
            }
            assertEquals("ok", first.text)
            assertTrue(SUMMARY in requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)).body.readUtf8())

            val stream = withContext(auth) {
                service.streamChat(messages, model = model.copy(supportsStreaming = false), providerConfig = config)
            }
            sourceExists.set(false)
            val error = runCatching { withTimeout(5_000) { stream.toList() } }.exceptionOrNull()
            assertTrue(error is ConversationContextChangedException)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun queuedRequestsValidateAfterThePermitAndCancelledWaitersReleaseIt() = runBlocking {
        val occupied = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val delegate = BodyProbeProvider(beforeWrite = { request ->
            if (request.conversationContextAuthorization == null) {
                occupied.complete(Unit)
                release.await()
            }
        })
        val provider = RateLimitDecorator(delegate, requestLimitPerMinute = 0, maxConcurrentRequests = 1)
        val holder = launch { provider.completeText(request(null)) }
        withTimeout(5_000) { occupied.await() }
        var validations = 0
        val allowed = AtomicBoolean(true)
        val auth = ConversationContextAuthorization(allowed::get) {
            validations++
            true
        }
        val cancelled = launch(start = CoroutineStart.UNDISPATCHED) { provider.streamChat(request(auth)).toList() }
        withTimeout(5_000) { cancelled.cancelAndJoin() }
        val queued = async(start = CoroutineStart.UNDISPATCHED) { runCatching { provider.completeText(request(auth)) } }
        assertEquals(0, validations)
        allowed.set(false)
        release.complete(Unit)

        assertTrue(withTimeout(5_000) { queued.await() }.exceptionOrNull() is ConversationContextChangedException)
        holder.join()
        assertEquals(1, delegate.payloads.size)
        assertFalse(SUMMARY in delegate.payloads.single())
        assertEquals("ok", withTimeout(5_000) { provider.completeText(request(null)) }.text)
    }

    @Test
    fun aSecondBodyWriteCannotReuseTheFirstPermission() = runBlocking {
        val allowed = AtomicBoolean(true)
        val provider = BodyProbeProvider(retry = {
            allowed.set(false)
            true
        })
        val auth = ConversationContextAuthorization(allowed::get) { true }

        val events = provider.dispatchChatStream(request(auth)).toList()
        assertEquals(listOf(SUMMARY), provider.payloads)
        assertTrue((events.single() as? ChatStreamEvent.Error)?.throwable is ConversationContextChangedException)
        allowed.set(true)
        assertFalse(auth.isCurrent())
    }

    @Test
    fun watchdogFallbackDispatchesWithFreshSourceProof() = runBlocking {
        val current = AtomicBoolean(true)
        val delegate = BodyProbeProvider()
        val auth = ConversationContextAuthorization({ true }) { current.get() }
        val guarded = request(auth)
        val events = emptyFlow<ChatStreamEvent>().withFirstEventWatchdog(timeoutMs = 5_000, fallback = {
            current.set(false)
            delegate.dispatchChatCompletion(guarded.copy(singleAttempt = true))
        }).toList()
        assertTrue(events.first() is ChatStreamEvent.FallbackNotice)
        assertTrue((events.last() as? ChatStreamEvent.Error)?.throwable is ConversationContextChangedException)
        assertTrue(delegate.payloads.isEmpty())
    }

    @Test
    fun cancellingASuspendedProofDoesNotWaitForItOrWriteTheBody() = runBlocking {
        val checking = CompletableDeferred<Unit>()
        val auth = ConversationContextAuthorization({ true }) {
            checking.complete(Unit)
            awaitCancellation()
        }
        val delegate = BodyProbeProvider()
        val pending = launch { delegate.dispatchChatStream(request(auth)).toList() }
        withTimeout(5_000) {
            checking.await()
            pending.cancelAndJoin()
        }
        assertTrue(delegate.payloads.isEmpty())
    }

    @Test
    fun aWriteAfterAbortHasNoPayload() = runBlocking {
        val signal = AbortSignal()
        val delegate = BodyProbeProvider(beforeWrite = { signal.abort() })
        val request = request(ConversationContextAuthorization({ true }) { true }).copy(abortSignal = signal)
        val error = runCatching { delegate.dispatchChatCompletion(request) }.exceptionOrNull()
        assertTrue(error is java.io.InterruptedIOException)
        assertTrue(delegate.payloads.isEmpty())
    }

    private class BodyProbeProvider(
        private val beforeWrite: suspend (ChatRequest) -> Unit = {},
        private val retry: () -> Boolean = { false },
    ) : ProviderHttpSupport(config("http://localhost")) {
        override val id = "fixture"
        override val displayName = "Fixture"
        val payloads = mutableListOf<String>()

        override fun streamChat(request: ChatRequest): Flow<ChatStreamEvent> = flow {
            write(request)
            emit(ChatStreamEvent.Done())
        }

        override suspend fun completeText(request: ChatRequest): ChatCompletion {
            write(request)
            return ChatCompletion("ok")
        }

        private suspend fun write(request: ChatRequest) {
            val body = generationBody(request, request.messages.first().content.toRequestBody())
            beforeWrite(request)
            payloads += Buffer().also(body::writeTo).readUtf8()
            if (retry()) payloads += Buffer().also(body::writeTo).readUtf8()
        }
    }

    private companion object {
        const val SUMMARY = "synthetic checkpoint summary"
        val model = Model("fixture-model", providerId = "fixture", supportsStreaming = true)
        val messages = listOf(
            UIMessage(role = MessageRole.SYSTEM, content = SUMMARY),
            UIMessage(role = MessageRole.USER, content = "synthetic question"),
        )

        fun config(baseUrl: String) = ProviderConfig("fixture", "Fixture", ProviderType.OPENAI, baseUrl, "fixture")

        fun service(config: ProviderConfig) = ChatService(object : ProviderConfigStore {
            override suspend fun get() = config
            override suspend fun getAllProviders() = listOf(config)
        })

        fun request(auth: ConversationContextAuthorization?) = ChatRequest(
            messages = if (auth == null) messages.takeLast(1) else messages,
            model = model,
            conversationContextAuthorization = auth,
        )

        fun completion() = MockResponse().setHeader("Content-Type", "application/json")
            .setBody("""{"choices":[{"message":{"content":"ok"},"finish_reason":"stop"}]}""")
    }
}
