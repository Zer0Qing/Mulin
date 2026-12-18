package io.zer0.muse.schedule

import io.zer0.muse.runtime.RuntimeUrlPolicy
import io.zer0.muse.web.CompositeWebSearchService
import io.zer0.muse.web.SearchRateLimitException
import io.zer0.muse.web.SearchRateLimiter
import io.zer0.muse.web.WebSearchConfig
import io.zer0.muse.web.WebSearchMode
import io.zer0.muse.web.WebSearchProviderCatalog
import io.zer0.muse.web.WebSearchQueryAnalyzer
import io.zer0.muse.web.WebSearchResultPostProcessor
import io.zer0.muse.web.WebSearchService
import io.zer0.muse.web.buildSearchChain
import io.zer0.muse.web.createWebSearchClient
import io.zer0.muse.web.executeAsync
import io.zer0.muse.web.providerEntry
import io.zer0.muse.web.resolveProviderEndpoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.nio.charset.Charset
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal class Ui107WebSourceRemoved : IOException("Original publication was removed")

internal data class Ui107WebProvider(val name: String, val host: String)

internal class Ui107WebTransport(private val base: OkHttpClient = createWebSearchClient()) {
    fun provider(config: WebSearchConfig): Ui107WebProvider? {
        if (!ui107WebSearchEnabled(config)) return null
        val service = selectService(base, config) ?: return null
        if (service.name !in WebSearchProviderCatalog.chainKeys) return null
        val endpoint = resolveProviderEndpoint(config, service.name)
        val host = endpoint.toHttpUrlOrNull()?.takeIf { it.port == 443 && it.query == null }?.host ?: return null
        if (!RuntimeUrlPolicy.isPublicShape(endpoint)) return null
        return Ui107WebProvider(service.name, host)
    }

    suspend fun search(
        query: String,
        config: WebSearchConfig,
        provider: Ui107WebProvider,
        stillAllowed: () -> Boolean,
        excludeUrls: Set<String> = emptySet(),
        maxUrls: Int = 2,
    ): List<HttpUrl> {
        val client = oneRequestClient(provider.host, stillAllowed, provider.name)
        val service = selectService(client, config)?.takeIf { it.name == provider.name }
            ?: throw IOException("The approved search provider is unavailable")
        val dateRange = "past_week"
        val plan = WebSearchQueryAnalyzer.analyze(query, explicitDateRange = dateRange)
        val candidates = service.searchWithOptions(query, config.maxResults.coerceIn(1, 10), mapOf("date_range" to dateRange))
        if (!SearchRateLimiter.await(provider.name)) {
            throw SearchRateLimitException("Search provider quota", SearchRateLimiter.getRetryAfterMs(provider.name))
        }
        val result = WebSearchResultPostProcessor.process(candidates, plan, dateRange)
        if (!result.recallOk) return emptyList()
        return result.results.asSequence()
            .mapNotNull { Ui107WebEvidence.originalUrl(it.url) }
            .filterNot { it.toString() in excludeUrls }
            .distinct()
            .take(maxUrls.coerceIn(1, 6))
            .toList()
    }

    suspend fun read(url: HttpUrl, stillAllowed: () -> Boolean): String? = withContext(Dispatchers.IO) {
        if (Ui107WebEvidence.originalUrl(url.toString()) != url) return@withContext null
        val client = oneRequestClient(url.host, stillAllowed)
        val request = Request.Builder().url(url).header("Accept", "text/html, application/xhtml+xml").build()
        client.executeAsync(request).use { response ->
            if (response.code in setOf(404, 410)) throw Ui107WebSourceRemoved()
            if (!response.isSuccessful) throw IOException("Source returned HTTP " + response.code)
            val type = response.body.contentType()
            if (type?.subtype !in setOf("html", "xhtml+xml")) return@use null
            val body = response.body.source()
            if (body.request(MAX_PAGE_BYTES + 1)) return@use null
            val rawBytes = body.readByteArray()
            decodeHtmlBytes(rawBytes, type?.charset())
        }
    }

    private fun selectService(client: OkHttpClient, config: WebSearchConfig): WebSearchService? {
        val selected = WebSearchProviderCatalog.canonicalKey(config.providerName)
        if (selected == "Auto") {
            return buildSearchChain(client, config)
                .firstOrNull { config.providerEntry(it.name)?.enabled != false }
        }
        if (selected !in WebSearchProviderCatalog.chainKeys || config.providerEntry(selected)?.enabled == false ||
            WebSearchProviderCatalog.setupState(config, selected) != WebSearchProviderCatalog.ProviderSetupState.READY
        ) return null
        return CompositeWebSearchService.buildDelegate(client, config)
    }

    private fun oneRequestClient(host: String, stillAllowed: () -> Boolean, provider: String? = null): OkHttpClient {
        val sent = AtomicBoolean()
        return base.newBuilder()
            .cookieJar(CookieJar.NO_COOKIES)
            .connectionPool(ConnectionPool(0, 1, TimeUnit.NANOSECONDS))
            .proxy(Proxy.NO_PROXY)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .callTimeout(15, TimeUnit.SECONDS)
            .dns { name ->
                if (name != host || !stillAllowed()) throw UnknownHostException("Public update authorization changed")
                Dns.SYSTEM.lookup(name).also { addresses ->
                    if (addresses.isEmpty() || addresses.any { !ui107WebPublicAddress(it) }) {
                        throw UnknownHostException("The source did not resolve to a public address")
                    }
                }
            }
            .addInterceptor { chain ->
                val url = chain.request().url
                val directlyRouted = base.proxy == Proxy.NO_PROXY || (base.proxy == null &&
                    base.proxySelector?.select(url.toUri())?.all { it == Proxy.NO_PROXY } == true)
                if (!stillAllowed() || !RuntimeUrlPolicy.isPublicShape(url.toString()) ||
                    url.host != host || url.port != 443 || !directlyRouted
                ) throw IOException("Public update has no verified direct route")
                chain.proceed(chain.request())
            }
            .addNetworkInterceptor { chain ->
                val route = chain.connection()?.route()
                if (!stillAllowed() || !sent.compareAndSet(false, true) || route?.proxy != Proxy.NO_PROXY ||
                    route?.socketAddress?.address?.let(::ui107WebPublicAddress) != true
                ) throw IOException("Public update request blocked")
                chain.proceed(chain.request()).also { response ->
                    if (provider != null && response.code in setOf(402, 429)) {
                        SearchRateLimiter.markRateLimited(provider, SearchRateLimiter.extractRetryAfterMs(response))
                    }
                }
            }
            .build()
    }

    companion object {
        private const val MAX_PAGE_BYTES = 768 * 1_024L

        fun available(provider: Ui107WebProvider): Boolean =
            SearchRateLimiter.await("Auto") && SearchRateLimiter.await(provider.name)
    }
}

internal fun ui107WebSearchEnabled(config: WebSearchConfig): Boolean =
    config.enabled && config.mode in setOf(WebSearchMode.AUTO, WebSearchMode.LOCAL) &&
        config.maxSearchesPerTurn > 0 && config.maxResults > 0

internal fun ui107WebPublicAddress(address: InetAddress): Boolean {
    if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
        address.isSiteLocalAddress || address.isMulticastAddress
    ) return false
    val bytes = address.address
    val first = bytes[0].toInt() and 0xff
    val second = bytes[1].toInt() and 0xff
    return when (address) {
        is Inet4Address -> first in 1..223 && !(first == 100 && second in 64..127) &&
            !(first == 198 && second in 18..19)
        is Inet6Address -> first and 0xe0 == 0x20
        else -> false
    }
}

private val META_CHARSET_REGEX = Regex(
    """(?i)<meta[^>]+charset\s*=\s*["']?\s*([a-z0-9._-]+)""",
)

internal fun decodeHtmlBytes(bytes: ByteArray, headerCharset: Charset?): String {
    val resolved = normalizeHtmlCharset(headerCharset)
        ?: detectMetaCharset(bytes)
        ?: Charsets.UTF_8
    return String(bytes, resolved)
}

private fun normalizeHtmlCharset(charset: Charset?): Charset? {
    val name = charset?.name()?.lowercase(Locale.ROOT) ?: return null
    return when (name) {
        "gb2312", "gbk", "x-gbk", "ms936", "cp936" -> runCatching { Charset.forName("GB18030") }.getOrDefault(charset)
        else -> charset
    }
}

private fun detectMetaCharset(bytes: ByteArray): Charset? {
    val head = String(bytes, 0, minOf(bytes.size, 4_096), Charsets.ISO_8859_1)
    val rawName = META_CHARSET_REGEX.find(head)?.groupValues?.getOrNull(1)?.trim() ?: return null
    val parsed = runCatching { Charset.forName(rawName) }.getOrNull() ?: return null
    return normalizeHtmlCharset(parsed)
}
