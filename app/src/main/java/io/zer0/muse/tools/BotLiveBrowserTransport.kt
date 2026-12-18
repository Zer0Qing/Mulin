package io.zer0.muse.tools

import android.webkit.CookieManager
import io.zer0.common.Logger
import io.zer0.muse.ui.common.SsrfGuard
import okhttp3.Call
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

internal sealed interface BotLiveBrowserDocument {
    data class Html(val markup: String) : BotLiveBrowserDocument
    data object HumanRequired : BotLiveBrowserDocument
    data object Failed : BotLiveBrowserDocument
}

internal interface BotLiveBrowserTransport {
    fun document(url: HttpUrl, cookies: CookieManager?, flight: BotLiveBrowserFlight): BotLiveBrowserDocument
    fun verify(check: BotLiveBrowserAccountCheck, cookies: CookieManager, flight: BotLiveBrowserFlight): Boolean
}

internal class BotLiveBrowserFlight(private val eligible: () -> Boolean) {
    @Volatile private var cancelled = false
    private var call: Call? = null

    fun eligible(): Boolean = !cancelled && eligible.invoke()

    @Synchronized
    fun prepare(next: Call): Boolean {
        if (!eligible()) return false
        call = next
        return true
    }

    @Synchronized
    fun cancel() {
        cancelled = true
        call?.cancel()
    }
}

internal class BotLiveBrowserHttpsTransport : BotLiveBrowserTransport {
    private val client = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .dns { host ->
            Dns.SYSTEM.lookup(host).takeIf { addresses -> addresses.isNotEmpty() && addresses.none(SsrfGuard::isPrivateAddress) }
                ?: throw UnknownHostException("Unapproved task browser address")
        }
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    override fun document(url: HttpUrl, cookies: CookieManager?, flight: BotLiveBrowserFlight): BotLiveBrowserDocument =
        request<BotLiveBrowserDocument>(url, cookies, flight, BotLiveBrowserDocument.Failed) { response ->
            if (response.code in 300..399 || response.code == 401 || response.code == 403 || response.code == 429) {
                return@request BotLiveBrowserDocument.HumanRequired
            }
            val body = response.body
            val type = body.contentType()
            if (!response.isSuccessful || type == null || type.type != "text" || type.subtype != "html" ||
                response.header("Content-Disposition") != null
            ) {
                return@request BotLiveBrowserDocument.Failed
            }
            val source = body.source()
            if (source.request(MAX_HTML_BYTES + 1)) return@request BotLiveBrowserDocument.Failed
            BotLiveBrowserDocument.Html(source.readString(type.charset(Charsets.UTF_8) ?: Charsets.UTF_8))
        }

    override fun verify(check: BotLiveBrowserAccountCheck, cookies: CookieManager, flight: BotLiveBrowserFlight): Boolean =
        request(check.endpoint, cookies, flight, false) { response ->
            response.isSuccessful && response.headers.values(BotLiveBrowserAccountCheck.HEADER).singleOrNull() ==
                check.expectedMarker
        }

    private fun <T> request(url: HttpUrl, cookies: CookieManager?, flight: BotLiveBrowserFlight, failure: T, parse: (Response) -> T): T {
        if (!flight.eligible()) return failure
        val request = Request.Builder().url(url).header("Cache-Control", "no-store")
        cookies?.let { profileCookies ->
            val cookie = profileCookies.getCookie(url.toString())?.takeIf(String::isNotBlank) ?: return failure
            request.header("Cookie", cookie)
        }
        val call = client.newCall(request.build())
        if (!flight.prepare(call)) return failure
        return try {
            call.execute().use { response -> if (flight.eligible()) parse(response) else failure }
        } catch (_: IOException) {
            // Network errors may carry URLs or account data, so only the failure category is retained.
            Logger.w(msg = "Task browser HTTPS request ended before verification")
            failure
        }
    }

    private companion object {
        const val MAX_HTML_BYTES = 512L * 1024L
    }
}
