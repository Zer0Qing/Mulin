package io.zer0.muse.schedule

import io.zer0.muse.data.DiscoveryStory
import io.zer0.muse.runtime.RuntimeUrlPolicy
import io.zer0.muse.web.executeAsync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Public discovery sources for 今日拾光: fixed channels, Chinese Wikipedia random articles and
 * user-added HTTPS RSS/Atom feeds.
 *
 * Requests follow the same public-web rules as [Ui107WebTransport]: HTTPS on port 443, public DNS
 * answers only, no redirects, no cookies or URL credentials, bounded body size and short timeouts.
 * [allowed] is checked before a request and again while the connection is being established.
 * Failures are thrown so the caller can fall back per source.
 */
internal object DiscoverySources {
    private const val CULTURE_FEED = "https://www.chinanews.com.cn/rss/culture.xml"
    private const val HISTORY_FEED = "https://www.chinanews.com.cn/rss/dxw.xml"
    private const val TECH_FEED = "https://sspai.com/feed"
    private const val WIKI_API =
        "https://zh.wikipedia.org/w/api.php?action=query&format=json&formatversion=2&generator=random" +
            "&grnnamespace=0&grnlimit=10&prop=extracts%7Cinfo&exintro=1&explaintext=1&exlimit=max&inprop=url"
    private const val FEED_ACCEPT = "application/rss+xml, application/atom+xml, application/xml;q=0.9, text/xml;q=0.8, text/plain;q=0.5"
    private const val JSON_ACCEPT = "application/json"
    private const val MAX_BODY_BYTES = 768 * 1_024L
    private const val MAX_URL_LENGTH = 1_024
    private const val CONNECT_TIMEOUT_SECONDS = 5L
    private const val READ_TIMEOUT_SECONDS = 8L
    private const val CALL_TIMEOUT_SECONDS = 12L
    private val LOCAL_SUFFIXES = listOf(".localhost", ".local", ".internal", ".home.arpa")

    /**
     * @param source channel key (`culture`, `history`, `tech`, `wiki`) or a user-added HTTPS feed URL.
     * @param allowed re-evaluated before and during the request; a revoked authorization aborts it.
     */
    suspend fun fetch(source: String, allowed: () -> Boolean): List<DiscoveryStory> = withContext(Dispatchers.IO) {
        if (!allowed()) return@withContext emptyList()
        val now = System.currentTimeMillis()
        when (source) {
            "culture" -> feed(source, CULTURE_FEED, allowed, now)
            "history" -> feed(source, HISTORY_FEED, allowed, now)
            "tech" -> feed(source, TECH_FEED, allowed, now)
            "wiki" -> wiki(source, allowed)
            else -> if (validFeed(source)) feed(source, source, allowed, now) else emptyList()
        }
    }

    /** Offline check for a user-added feed address. */
    fun validFeed(url: String): Boolean = publicHttps(url)

    /** Offline check for an article link before it is kept or opened. */
    fun validArticle(url: String): Boolean = publicHttps(url)

    private suspend fun feed(source: String, url: String, allowed: () -> Boolean, now: Long): List<DiscoveryStory> {
        val body = download(url, FEED_ACCEPT, feed = true, allowed = allowed)
        return DiscoveryFeed.parseFeed(DiscoveryFeed.decodeXml(body), source, now)
    }

    private suspend fun wiki(source: String, allowed: () -> Boolean): List<DiscoveryStory> {
        val body = download(WIKI_API, JSON_ACCEPT, feed = false, allowed = allowed)
        return DiscoveryFeed.parseWiki(String(body, Charsets.UTF_8), source)
    }

    private suspend fun download(url: String, accept: String, feed: Boolean, allowed: () -> Boolean): ByteArray {
        if (!allowed()) throw IOException("Discovery source authorization changed")
        if (!RuntimeUrlPolicy.isPublicShape(url)) throw IOException("Discovery source is not a public HTTPS address")
        val parsed = url.toHttpUrlOrNull() ?: throw IOException("Discovery source is malformed")
        if (parsed.scheme != "https" || parsed.port != 443 || parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
            throw IOException("Discovery source is not a public HTTPS address")
        }
        val request = Request.Builder().url(parsed).header("Accept", accept)
            .header("User-Agent", "Mulin/Android (https://github.com/Zer0Qing/Mulin)")
            .build()
        requestClient(parsed.host, allowed).executeAsync(request).use { response ->
            if (response.code in 300..399) throw IOException("Discovery source redirected")
            if (!response.isSuccessful) throw IOException("Source returned HTTP " + response.code)
            val type = response.body.contentType()
            if (!acceptsContent(type?.type, type?.subtype, feed)) throw IOException("Unexpected discovery content type")
            val body = response.body.source()
            if (body.request(MAX_BODY_BYTES + 1)) throw IOException("Discovery source is too large")
            return body.readByteArray()
        }
    }

    private fun acceptsContent(type: String?, subtype: String?, feed: Boolean): Boolean {
        if (type == null || subtype == null) return true
        val mediaType = type.lowercase()
        val mediaSubtype = subtype.lowercase()
        return if (feed) {
            mediaSubtype.contains("xml") || mediaSubtype == "rss" || mediaSubtype == "atom" || mediaType == "text"
        } else {
            mediaSubtype == "json" || mediaSubtype == "javascript" || (mediaType == "text" && mediaSubtype == "plain")
        }
    }

    private fun publicHttps(raw: String): Boolean {
        if (raw.isEmpty() || raw.length > MAX_URL_LENGTH) return false
        if (raw.any { it.isWhitespace() || it.isISOControl() }) return false
        if (!RuntimeUrlPolicy.isPublicShape(raw)) return false
        val url = raw.toHttpUrlOrNull() ?: return false
        if (url.scheme != "https" || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return false
        val host = url.host.lowercase()
        if (host.isEmpty() || host.endsWith(".") || LOCAL_SUFFIXES.any { host.endsWith(it) }) return false
        val literal = literalAddress(host) ?: return true
        return ui107WebPublicAddress(literal)
    }

    /** Returns the address for a numeric host literal, or null when [host] is a regular name. */
    private fun literalAddress(host: String): InetAddress? {
        val value = host.removePrefix("[").removeSuffix("]")
        val ipv4 = value.split('.').let { parts -> parts.size == 4 && parts.all { it.length in 1..3 && it.all(Char::isDigit) } }
        if (!ipv4 && !value.contains(':')) return null
        // Numeric literals never trigger a DNS lookup; a malformed literal is rejected as loopback.
        return runCatching { InetAddress.getByName(value) }.getOrNull() ?: InetAddress.getLoopbackAddress()
    }

    private fun requestClient(host: String, allowed: () -> Boolean): OkHttpClient {
        val sent = AtomicBoolean()
        return OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES)
            .connectionPool(ConnectionPool(0, 1, TimeUnit.NANOSECONDS))
            .proxy(Proxy.NO_PROXY)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .dns { name ->
                if (name != host || !allowed()) throw UnknownHostException("Discovery source authorization changed")
                Dns.SYSTEM.lookup(name).also { addresses ->
                    if (addresses.isEmpty() || addresses.any { !ui107WebPublicAddress(it) }) {
                        throw UnknownHostException("The discovery source did not resolve to a public address")
                    }
                }
            }
            .addInterceptor { chain ->
                val request = chain.request()
                val url = request.url
                if (!allowed() || !RuntimeUrlPolicy.isPublicShape(url.toString()) || url.host != host ||
                    url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() ||
                    request.header("Authorization") != null || request.header("Cookie") != null
                ) throw IOException("Discovery source has no verified public route")
                chain.proceed(request)
            }
            .addNetworkInterceptor { chain ->
                val route = chain.connection()?.route()
                if (!allowed() || !sent.compareAndSet(false, true) || route?.proxy != Proxy.NO_PROXY ||
                    route?.socketAddress?.address?.let(::ui107WebPublicAddress) != true
                ) throw IOException("Discovery request blocked")
                chain.proceed(chain.request())
            }
            .build()
    }
}
