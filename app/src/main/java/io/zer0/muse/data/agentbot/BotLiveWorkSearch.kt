package io.zer0.muse.data.agentbot

import io.zer0.muse.runtime.RuntimeUrlPolicy
import io.zer0.muse.tools.ToolDataPrivacy
import io.zer0.muse.web.BingProvider
import io.zer0.muse.web.BraveSearchProvider
import io.zer0.muse.web.SearchRateLimiter
import io.zer0.muse.web.WebSearchConfig
import io.zer0.muse.web.WebSearchMode
import io.zer0.muse.web.WebSearchProviderCatalog
import io.zer0.muse.web.WebSearchResult
import io.zer0.muse.web.providerEntry
import io.zer0.muse.web.resolveProviderKey
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.jsoup.Jsoup
import org.jsoup.safety.Safelist
import java.io.IOException

internal enum class BotLiveWorkSearchProvider(val label: String, val host: String) {
    BRAVE("Brave", "api.search.brave.com"),
    BING("Bing", "cn.bing.com"),
}

internal fun WebSearchConfig.botLiveWorkProvider(): BotLiveWorkSearchProvider? {
    if (!enabled || mode !in setOf(WebSearchMode.AUTO, WebSearchMode.LOCAL)) return null
    val selected = WebSearchProviderCatalog.canonicalKey(providerName)
    val brave = BotLiveWorkSearchProvider.BRAVE
    val bing = BotLiveWorkSearchProvider.BING
    return when {
        (selected == "Auto" || selected == brave.label) &&
            providerEntry(brave.label)?.enabled != false &&
            WebSearchProviderCatalog.setupState(this, brave.label) ==
            WebSearchProviderCatalog.ProviderSetupState.READY -> brave
        (selected == "Auto" || selected == bing.label) && providerEntry(bing.label)?.enabled != false -> bing
        else -> null
    }
}

internal class BotLiveWorkQuery private constructor(
    val provider: BotLiveWorkSearchProvider,
    val host: String,
    val keywords: String,
) {
    val scopedQuery: String get() = "site:$host $keywords"

    companion object {
        private val siteOperator = Regex("""(?i)\bsite\s*:""")
        private val hostname = Regex("""(?i)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z][a-z0-9-]{1,62}""")

        fun from(provider: BotLiveWorkSearchProvider, site: String, query: String): BotLiveWorkQuery? {
            val keywords = query.trim()
            if (keywords.length !in 1..280 || keywords.any(Char::isISOControl) ||
                siteOperator.containsMatchIn(keywords) || ToolDataPrivacy.redactText(keywords) != keywords
            ) {
                return null
            }
            val address = site.trim()
            val origin = if (address.contains("://")) address else "https://$address"
            val url = origin.toHttpUrlOrNull() ?: return null
            if (!RuntimeUrlPolicy.isPublicShape(origin) || url.port != 443 || !hostname.matches(url.host) ||
                url.encodedPath != "/" || url.query != null || url.fragment != null
            ) {
                return null
            }
            return BotLiveWorkQuery(provider, url.host, keywords)
        }
    }
}

internal data class BotLiveWorkSource(val title: String, val url: String, val excerpt: String)

internal data class BotLiveWorkResearch(
    val query: BotLiveWorkQuery,
    val queriedAt: Long,
    val sources: List<BotLiveWorkSource>,
)

internal fun botLiveWorkSources(query: BotLiveWorkQuery, found: List<WebSearchResult>): List<BotLiveWorkSource> =
    found.asSequence().mapNotNull { hit ->
        if (hit.source != query.provider.label || !RuntimeUrlPolicy.isPublicShape(hit.url)) return@mapNotNull null
        val link = hit.url.toHttpUrlOrNull() ?: return@mapNotNull null
        if (link.host != query.host || link.port != 443 ||
            link.queryParameterNames.any(ToolDataPrivacy::isSensitiveFieldLabel) ||
            ToolDataPrivacy.redactText(hit.url) != hit.url
        ) {
            return@mapNotNull null
        }
        val title = cleanSearchText(hit.title, 200)
        if (title.isBlank()) return@mapNotNull null
        BotLiveWorkSource(title, link.toString(), cleanSearchText(hit.snippet, 300))
    }.distinctBy(BotLiveWorkSource::url).take(5).toList()

private fun cleanSearchText(value: String, limit: Int): String = ToolDataPrivacy.redactText(
    Jsoup.clean(value.take(4_000), Safelist.none()).let { Jsoup.parseBodyFragment(it).text() },
).take(limit)

internal class BotLiveWorkSearch(private val client: OkHttpClient) {
    suspend fun search(query: BotLiveWorkQuery, config: WebSearchConfig, stillEnabled: () -> Boolean): BotLiveWorkResearch? {
        if (config.botLiveWorkProvider() != query.provider || !stillEnabled() ||
            !SearchRateLimiter.await(query.provider.label)
        ) {
            return null
        }
        val restricted = client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .cookieJar(CookieJar.NO_COOKIES)
            .addNetworkInterceptor { chain ->
                val request = chain.request()
                if (!stillEnabled() || !request.url.isHttps || request.url.host != query.provider.host ||
                    request.url.port != 443
                ) {
                    throw IOException("Task search authorization changed")
                }
                chain.proceed(request)
            }.build()
        val service = when (query.provider) {
            BotLiveWorkSearchProvider.BRAVE ->
                BraveSearchProvider(restricted, resolveProviderKey(config, query.provider.label))
            BotLiveWorkSearchProvider.BING -> BingProvider(restricted)
        }
        val queriedAt = System.currentTimeMillis()
        val sources = botLiveWorkSources(query, service.search(query.scopedQuery, config.maxResults.coerceIn(1, 5)))
        return BotLiveWorkResearch(query, queriedAt, sources)
    }
}
