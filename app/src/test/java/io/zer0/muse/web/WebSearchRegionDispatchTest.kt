package io.zer0.muse.web

import io.zer0.common.AppJson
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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue

class WebSearchRegionDispatchTest {
    private val requests = ConcurrentLinkedQueue<Request>()
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        requests.add(request)
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("fixture")
            .body(
                """{"results":[{"title":"First","url":"https://example.invalid/first","content":"First excerpt"},{"title":"Second","url":"https://example.invalid/second","content":"Second excerpt"}]}""".toResponseBody(),
            )
            .build()
    }.build()

    @Test
    fun `persisted region reaches both automatic and selected searches`() = runTest {
        val config = WebSearchConfig(providerName = "SearXNG", providerEntries = listOf(instance(WebSearchRegion.ENGLISH)))
        val saved = AppJson.encodeToString(WebSearchConfig.serializer(), config)
        val decoded = AppJson.decodeFromString(WebSearchConfig.serializer(), saved)

        CompositeWebSearchService.buildDelegate(client, decoded).search("中文")
        buildSearchChain(client, decoded).first { it.name == "SearXNG" }.search("中文")

        assertEquals(listOf("en", "en"), requests.map { it.url.queryParameter("language") })
    }

    @Test
    fun `manual test keeps the typed query, region and returned result entries`() = runTest {
        val draft = WebSearchConfig(providerEntries = listOf(instance(WebSearchRegion.UNRESTRICTED)))
        val result = probeSearchProvider(client, draft, "SearXNG", apiKeyDraft = "", query = "时序图 + Android", maxResults = 2)

        assertTrue(result.ok)
        assertEquals(2, result.results)
        assertEquals(listOf("First", "Second"), result.hits.map { it.title })
        assertEquals("Second excerpt", result.hits.last().snippet)
        assertEquals("https://example.invalid/second", result.hits.last().url)
        assertEquals("时序图 + Android", requests.single().url.queryParameter("q"))
        assertEquals("all", requests.single().url.queryParameter("language"))
    }

    @Test
    fun `disabled service is never called and clearing region preserves legacy extras`() = runTest {
        val entry = instance(WebSearchRegion.ENGLISH).copy(enabled = false)
        val config = WebSearchConfig(providerEntries = listOf(entry))
        assertEquals(WebSearchProbeReason.NOT_USABLE, probeSearchProvider(client, config, "SearXNG", "").reason)
        assertTrue(requests.isEmpty())
        assertEquals(mapOf("engines" to "fixture"), WebSearchRegion.update(entry.extras, WebSearchRegion.DEFAULT))
    }

    @Test
    fun `regional API adapters send native language and market parameters`() = runTest {
        val entries = listOf("Brave", "Serper", "Bing").map { provider ->
            WebSearchProviderEntry(
                id = provider,
                type = provider,
                apiKeys = listOf("fixture"),
                extras = WebSearchRegion.update(emptyMap(), WebSearchRegion.ENGLISH),
            )
        }
        val config = WebSearchConfig(providerEntries = entries)
        entries.forEach { entry ->
            CompositeWebSearchService.buildDelegate(client, config.selectProvider(entry.type)).search("fixture")
        }
        val (brave, serper, bing) = requests.toList()
        assertEquals("en", brave.url.queryParameter("search_lang"))
        val body = Buffer()
        requireNotNull(serper.body).writeTo(body)
        val fields = AppJson.parseToJsonElement(body.readUtf8()).jsonObject
        assertEquals("us", fields.getValue("gl").jsonPrimitive.content)
        assertEquals("en", fields.getValue("hl").jsonPrimitive.content)
        assertEquals("en-US", bing.url.queryParameter("mkt"))
        assertEquals("en-US,en;q=0.9", bing.header("Accept-Language"))
    }

    private fun instance(region: WebSearchRegion) = WebSearchProviderEntry(
        id = "searxng-test",
        type = "SearXNG",
        customUrl = "https://example.invalid",
        extras = WebSearchRegion.update(mapOf("engines" to "fixture"), region),
    )
}
