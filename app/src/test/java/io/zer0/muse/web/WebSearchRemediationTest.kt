package io.zer0.muse.web

import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderSpecificConfig
import io.zer0.ai.core.ProviderType
import io.zer0.common.AppJson
import io.zer0.muse.data.agentbot.supportsForegroundNativeSearch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebSearchRemediationTest {
    private fun fakeClient(status: (Request) -> Int) = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(status(request)).message("fixture").body("{}".toResponseBody()).build()
    }.build()

    @Test
    fun singleProbeAndAutoUseSelectedProviderAndModel() = runTest {
        val requests = mutableListOf<Request>()
        val client = fakeClient {
            requests += it
            200
        }
        val baidu = WebSearchConfig(providerName = "Baidu", providerOrder = listOf("Baidu"), enabled = true)
        CompositeWebSearchService.buildDelegate(client, baidu).search("android")
        probeSearchProvider(client, baidu, "Baidu", "")
        buildSearchChain(client, baidu).first().search("android")
        assertEquals(List(3) { "www.baidu.com" }, requests.map { it.url.host })
        for (model in listOf(" custom-model ", "")) {
            requests.clear()
            val entry = WebSearchProviderEntry("Perplexity", "Perplexity", apiKeys = listOf("fixture"), model = model)
            val config = WebSearchConfig(providerName = entry.type, enabled = true).withProvider(entry)
            CompositeWebSearchService.buildDelegate(client, config).search("android")
            probeSearchProvider(client, config, entry.type, "")
            buildSearchChain(client, config).first().search("android")
            assertEquals(3, requests.size)
            requests.forEach { request ->
                val buffer = Buffer()
                requireNotNull(request.body).writeTo(buffer)
                val body = AppJson.parseToJsonElement(buffer.readUtf8()).jsonObject
                assertEquals(model.trim().ifBlank { "sonar-pro" }, body["model"]?.jsonPrimitive?.content)
            }
        }
    }

    @Test
    fun legacyKeyStaysWithOwnerAndDeletionSurvivesReload() = runTest {
        val original = WebSearchConfig.migrateToV3(WebSearchConfig(providerName = "Tavily", apiKey = "fixture"))
        val switched = original.selectProvider("Brave").decrypted()
        assertEquals("", resolveProviderKey(switched, "Brave"))
        assertEquals("fixture", resolveProviderKey(switched, "Tavily"))
        val entry = requireNotNull(original.providerEntry("Tavily"))
        val deleted = original.withProvider(entry.copy(apiKeys = emptyList())).decrypted()
        assertTrue(deleted.apiKey.isEmpty())
        assertEquals("", resolveProviderKey(deleted, "Tavily"))
        assertTrue("Tavily" !in deleted.apiKeys)
    }

    @Test
    fun migratedCustomRecordsRespectStableOrderAndRemoval() {
        val first = CustomSearchEngine("custom_1", "same", "https://one.invalid", "fixture")
        val second = first.copy(id = "custom_2", endpoint = "https://two.invalid")
        val config = WebSearchConfig.migrateToV3(
            WebSearchConfig(customEngines = listOf(first, second), providerOrder = listOf("custom:same")),
        )
        val client = fakeClient { error("unexpected request") }
        assertEquals(listOf(first.orderKey, second.orderKey), config.resolvedSearchOrder())
        assertEquals(listOf("same", "same", "Bing", "Baidu"), buildSearchChain(client, config).map { it.name })
        val reversed = config.copy(providerOrder = listOf(second.orderKey, first.orderKey))
        val changed = reversed.withCustomEngines(listOf(first, second.copy(name = "renamed")))
        assertEquals("renamed", buildSearchChain(client, changed).first().name)
        val removed = changed.withCustomEngines(listOf(first.copy(enabled = false)))
        assertEquals(listOf("Bing", "Baidu"), buildSearchChain(client, removed).map { it.name })
        assertTrue(removed.providerEntries.isEmpty())
        assertTrue(resolveProviderKey(config.copy(customEngines = emptyList()), "Custom API").isEmpty())
    }

    @Test
    fun automaticDiagnosticsSeparateFailedEmptyAndLimitedProviders() = runTest {
        val config = WebSearchConfig(enabled = true, apiKeys = mapOf("Tavily" to "fixture"))
        val client = fakeClient { if (it.url.host.contains("bing")) 503 else 200 }
        SearchRateLimiter.markRateLimited("Tavily", 60_000)
        try {
            val coordinator = WebSearchCoordinator(CompositeWebSearchService(client, config))
            val response = coordinator.search(WebSearchRequest("android"), "one")
            assertEquals(WebSearchStatus.FAILED, response.status)
            assertEquals(listOf("Tavily", "Bing", "Baidu"), response.attempts.map { it.provider })
            assertEquals(
                listOf(WebSearchAttemptStatus.RATE_LIMITED, WebSearchAttemptStatus.FAILED, WebSearchAttemptStatus.EMPTY),
                response.attempts.map { it.status },
            )
            assertEquals("HTTP 503", response.attempts[1].message)
        } finally {
            SearchRateLimiter.clear("Tavily")
        }
    }

    @Test
    fun disabledSearchAndMissingKeyMakeNoRequest() = runTest {
        var calls = 0
        val client = fakeClient {
            calls++
            200
        }
        val config = WebSearchConfig(providerName = "Baidu")
        val service = CompositeWebSearchService(client, config)
        service.search("android")
        service.updateConfig(config.copy(enabled = true, mode = WebSearchMode.OFF))
        service.search("android")
        assertEquals(WebSearchProbeReason.NOT_USABLE, probeSearchProvider(client, config, "Tavily", "").reason)
        assertEquals(0, calls)
        WebSearchMode.entries.forEach { mode ->
            assertFalse(config.copy(mode = mode).allowsNativeSearch)
            assertEquals(
                mode == WebSearchMode.AUTO || mode == WebSearchMode.NATIVE,
                config.copy(mode = mode, enabled = true).allowsNativeSearch,
            )
        }
    }

    @Test
    fun cancellationPropagatesAndTurnCleanupAllowsReuse() = runTest {
        var calls = 0
        val coordinator = WebSearchCoordinator(object : WebSearchService {
            override val name = "fixture"
            override suspend fun search(query: String, maxResults: Int): List<WebSearchResult> {
                if (++calls == 1) throw CancellationException("cancel")
                return emptyList()
            }
        })
        val request = WebSearchRequest("android")
        assertTrue(runCatching { coordinator.search(request, "turn") }.exceptionOrNull() is CancellationException)
        coordinator.clear("turn")
        assertEquals(WebSearchStatus.EMPTY, coordinator.search(request, "turn").status)
        repeat(2) { assertEquals(WebSearchStatus.EMPTY, coordinator.search(request, "default").status) }
        assertEquals(4, calls)
        kotlinx.coroutines.withContext(WebSearchTurn()) {
            assertEquals(WebSearchStatus.EMPTY, coordinator.search(request, "default").status)
            assertEquals(WebSearchStatus.DUPLICATE_QUERY, coordinator.search(request, "default").status)
        }
        kotlinx.coroutines.withContext(WebSearchTurn()) {
            assertEquals(WebSearchStatus.EMPTY, coordinator.search(request, "default").status)
        }
    }

    @Test
    fun nativeModesRequireCompatibleProtocol() {
        val plain =
            ProviderConfig(
                "fixture",
                "fixture",
                type = ProviderType.OPENAI,
                specific = ProviderSpecificConfig.OpenAI(useResponseApi = false),
            )
        val responses = plain.copy(specific = ProviderSpecificConfig.OpenAI(useResponseApi = true))
        assertFalse(supportsForegroundNativeSearch(plain))
        assertTrue(supportsForegroundNativeSearch(responses))
        assertTrue(supportsForegroundNativeSearch(plain.copy(type = ProviderType.OPENAI_RESPONSES)))
        assertTrue(supportsForegroundNativeSearch(plain.copy(type = ProviderType.GEMINI)))
        assertFalse(supportsForegroundNativeSearch(null))
    }
}
