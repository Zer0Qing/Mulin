package io.zer0.muse.data.plugin

import io.zer0.ai.ChatService
import io.zer0.ai.ProviderConfigStore
import io.zer0.ai.ProviderRegistry
import io.zer0.ai.core.ChatRequest
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ToolDefinition
import io.zer0.ai.core.ToolPkgProviderReference
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class ToolPkgProviderRouteTest {
    private val ref = ToolPkgProviderReference("fixture.pkg", "test-signature", "registrar", "https://model.invalid/v1", "explicit-consent")
    private val routeId = ToolPkgProviderReference.routeId(ref.packageId, ref.publisherFingerprint, ref.registrationId)
    private val model = Model(id = "synthetic-model", name = "Model", providerId = routeId, userEdited = true)
    private val route = ProviderConfig(routeId, "Fixture", models = listOf(model), toolPkg = ref)
    private val history = listOf(UIMessage(role = MessageRole.USER, content = "synthetic prompt"))

    @Test fun ordinaryChatUsesSelectedProviderAndReportedUsage() = runBlocking {
        val store = object : ProviderConfigStore {
            override suspend fun get(): ProviderConfig? = error("A different route was consulted")
            override suspend fun getAllProviders(): List<ProviderConfig> = listOf(route)
            override suspend fun getPreferredModel(): Model = model
        }
        var calls = 0
        ProviderRegistry.installToolPkgFactory { config ->
            ToolPkgProviderAdapter(config, { selected, method, wireModel, request, stream, chunk ->
                calls++
                assertEquals(routeId, selected.id)
                assertEquals(ToolPkgProviderMethod.SEND, method)
                assertEquals(model.id, wireModel)
                assertEquals(history, request?.messages)
                assertTrue(stream)
                assertNull(request?.privateFacts)
                chunk(json("""{"chunk":"one ","usage":{"input":2,"attempt":1}}"""))
                chunk(json("""{"chunk":"two","usage":{"output":3,"attempt":1}}"""))
                chunk(json("""{"usage":{"input":4,"attempt":2}}"""))
                json("""{"text":"duplicate","usage":{"cachedInput":1,"output":5,"attempt":2}}""")
            })
        }.use {
            val events = ChatService(store).streamChat(history, sessionId = "fixture-chat").toList()
            assertEquals(listOf("one ", "two"), events.filterIsInstance<ChatStreamEvent.ContentDelta>().map { it.delta })
            val usage = events.filterIsInstance<ChatStreamEvent.UsageDelta>().last().usage
            assertEquals(6, usage.promptTokens)
            assertEquals(8, usage.completionTokens)
            assertEquals(1, usage.cachedTokens)
            assertTrue(events.last() is ChatStreamEvent.Done)
            assertEquals(1, calls)
        }
    }

    @Test fun cancellationAndRevocationStopTheActiveCallback() = runBlocking {
        for (revocation in listOf(true, false)) {
            val valid = AtomicBoolean(true)
            val started = CompletableDeferred<Unit>()
            val finished = CompletableDeferred<Unit>()
            val request = ChatRequest(history, model, sessionId = "fixture-chat")
            val adapter = ToolPkgProviderAdapter(route, { _, _, _, _, _, _ ->
                withToolPkgProviderLease({
                    if (!valid.get()) throw ToolPkgProviderFailure(ToolPkgProviderIssue.CONSENT)
                }) {
                    started.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        finished.complete(Unit)
                    }
                }
            })
            val events = mutableListOf<ChatStreamEvent>()
            val job = launch { adapter.streamChat(request).toList(events) }
            started.await()
            if (revocation) valid.set(false) else request.abortSignal.abort()
            job.join()
            assertTrue(finished.isCompleted)
            assertFalse(events.any { it is ChatStreamEvent.Done })
            if (revocation) {
                assertEquals(
                    ToolPkgProviderIssue.CONSENT,
                    (events.filterIsInstance<ChatStreamEvent.Error>().single().throwable as? ToolPkgProviderFailure)?.issue,
                )
            }
        }
    }

    @Test fun endpointGuardAppliesToBothTransports() {
        val endpoint = requireNotNull(ToolPkgProviderInvocation.endpoint(ref.endpoint))
        val invocation = ToolPkgProviderInvocation(ref.packageId, "synthetic", endpoint) { }
        for (method in listOf("toolpkg_http", "toolpkg_http_start")) {
            val allowed = invocation.restrict(method, buildJsonObject { put("url", "https://model.invalid/v1/models") })
            assertEquals(JsonPrimitive(false), allowed["followRedirects"])
            for (url in listOf(
                "http://model.invalid/v1/models",
                "https://other.invalid/v1/models",
                "https://model.invalid:1234/v1/models",
                "https://model.invalid/v10/models",
                "https://model.invalid/v1/%2f/models",
                "https://model.invalid/v1/../models",
            )) {
                assertTrue(runCatching { invocation.restrict(method, buildJsonObject { put("url", url) }) }.isFailure)
            }
        }
        assertTrue(runCatching { invocation.restrict("toolpkg_model", JsonObject(emptyMap())) }.isFailure)
        val fullEndpoint = requireNotNull(ToolPkgProviderInvocation.endpoint("https://model.invalid/v1/chat/completions"))
        val full = ToolPkgProviderInvocation(ref.packageId, "synthetic", fullEndpoint) { }
        val listing = buildJsonObject {
            put("url", "https://model.invalid/v1/models")
            put("method", "GET")
        }
        assertEquals(JsonPrimitive(false), full.restrict("toolpkg_http", listing)["followRedirects"])
        val siblingPost = JsonObject(listing + ("method" to JsonPrimitive("POST")))
        assertTrue(runCatching { full.restrict("toolpkg_http_start", siblingPost) }.isFailure)
    }

    @Test fun registrationIdentityAndCallbackPayloadAreScoped() {
        assertEquals(routeId, ToolPkgProviderReference.routeId(ref.packageId, ref.publisherFingerprint, "REGISTRAR"))
        assertNotEquals(routeId, ToolPkgProviderReference.routeId("other", ref.publisherFingerprint, ref.registrationId))
        assertNotEquals(routeId, ToolPkgProviderReference.routeId(ref.packageId, "other", ref.registrationId))
        val request = ChatRequest(history, model, tools = listOf(ToolDefinition("fixture", "synthetic", """{"type":"object"}""")))
        assertNull(providerEvent(route, "one", ToolPkgProviderMethod.SEND, "request-one", model.id, request, true)["availableTools"])
        val shared = route.copy(toolPkg = ref.copy(shareTools = true))
        val payload = providerEvent(shared, "one", ToolPkgProviderMethod.SEND, "request-two", model.id, request, true)
        assertEquals("request-two", payload.string("chatId"))
        assertEquals("one", (payload["config"] as? JsonObject)?.string("apiKey"))
        assertTrue(payload.containsKey("availableTools"))
        assertEquals(12, providerTokenEstimate(json("""{"tokens":"12"}""")))
        assertTrue(runCatching { providerTokenEstimate(JsonPrimitive(1.2)) }.isFailure)
        val usage = ToolPkgProviderUsage()
        usage.update(json("""{"usage":{"input":8,"output":3}}"""))
        assertEquals(0, usage.update(json("""{"usage":{"input":7}}"""))?.completionTokens)
    }

    @Test fun stalePreferredRouteNeverConsultsAnotherProvider() = runBlocking {
        val store = object : ProviderConfigStore {
            override suspend fun get(): ProviderConfig = error("A different route was consulted")
            override suspend fun getAllProviders(): List<ProviderConfig> = emptyList()
            override suspend fun getPreferredModel(): Model = model
        }
        val failure = runCatching { ChatService(store).streamChat(history, sessionId = "fixture-chat") }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertNotEquals("A different route was consulted", failure?.message)
    }

    private fun json(value: String) = AppJson.parseToJsonElement(value)
}
