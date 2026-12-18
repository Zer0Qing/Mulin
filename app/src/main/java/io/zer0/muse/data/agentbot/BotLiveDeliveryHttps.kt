package io.zer0.muse.data.agentbot

import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

internal object BotLiveDeliveryHttps {
    private val client by lazy {
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .protocols(listOf(Protocol.HTTP_1_1))
            .dns(
                Dns { host ->
                    // The address list checked here is the list the client will dial.
                    val addresses = Dns.SYSTEM.lookup(host).filterIsInstance<Inet4Address>()
                    if (addresses.isEmpty() || addresses.any { !isPublicAddress(it) }) {
                        throw UnknownHostException("Only public IPv4 routes are allowed")
                    }
                    addresses
                },
            )
            .cookieJar(CookieJar.NO_COOKIES)
            .authenticator(Authenticator.NONE)
            .proxyAuthenticator(Authenticator.NONE)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .addNetworkInterceptor { chain ->
                val response = chain.proceed(chain.request())
                // A server cannot request a new attempt after the approved request was dispatched.
                if (response.code == 503) response.newBuilder().removeHeader("Retry-After").build() else response
            }
            .callTimeout(90, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    fun approvedUrl(source: BotLiveDeliverySource.PublicHttps): HttpUrl? {
        if (!source.page.valid() || source.url.length > 2048) return null
        val uri = runCatching { URI(source.url) }.getOrNull() ?: return null
        if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
        if (botWebsiteOrigin(source.url, allowPageParameters = false)?.url != source.page.origin) return null
        val url = source.url.toHttpUrlOrNull() ?: return null
        return url.takeIf { url.toString() == source.url && url.encodedPath != "/" }
    }

    fun begin(source: BotLiveDeliverySource.PublicHttps): BotLiveDeliveryTransfer {
        val url = approvedUrl(source) ?: rejectBotLiveDelivery(BotLiveDeliveryFailure.SOURCE_REJECTED)
        val request = Request.Builder().url(url).get().header("Accept-Encoding", "identity").build()
        return HttpsTransfer(client.newCall(request))
    }

    internal fun isPublicAddress(address: InetAddress): Boolean {
        if (address !is Inet4Address || address.isAnyLocalAddress || address.isLoopbackAddress ||
            address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress
        ) {
            return false
        }
        val bytes = address.address
        val first = bytes[0].toInt() and 255
        val second = bytes[1].toInt() and 255
        val third = bytes[2].toInt() and 255
        return when {
            first == 0 || first >= 224 -> false
            first == 100 && second in 64..127 -> false
            first == 192 && second == 0 && third in setOf(0, 2) -> false
            first == 192 && second == 88 && third == 99 -> false
            first == 198 && second in setOf(18, 19) -> false
            first == 198 && second == 51 && third == 100 -> false
            first == 203 && second == 0 && third == 113 -> false
            else -> true
        }
    }

    private class HttpsTransfer(private val call: Call) : BotLiveDeliveryTransfer, Callback {
        private val completed = CompletableFuture<Response>()

        init {
            call.enqueue(this)
        }

        override fun onFailure(call: Call, e: IOException) {
            completed.completeExceptionally(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (!completed.complete(response)) response.close()
        }

        override fun open(): BotLiveDeliveryBody {
            val response = try {
                completed.get()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException()
            } catch (failure: ExecutionException) {
                if (failure.cause is SocketTimeoutException) rejectBotLiveDelivery(BotLiveDeliveryFailure.TIMED_OUT)
                throw InterruptedIOException()
            }
            try {
                if (response.code == 401 || response.code == 403) {
                    rejectBotLiveDelivery(BotLiveDeliveryFailure.AUTHENTICATION_REQUIRED)
                }
                val declaredType = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
                if (declaredType == "text/html" || declaredType == "application/xhtml+xml") {
                    rejectBotLiveDelivery(BotLiveDeliveryFailure.AUTHENTICATION_REQUIRED)
                }
                if (response.code != 200 || response.request.url != call.request().url ||
                    response.header("Content-Range") != null ||
                    response.header("Content-Encoding")?.lowercase()?.let { it != "identity" } == true ||
                    response.header("Transfer-Encoding") != null
                ) {
                    rejectBotLiveDelivery(BotLiveDeliveryFailure.SOURCE_REJECTED)
                }
                val length = response.headers.values("Content-Length").singleOrNull()?.toLongOrNull()
                    ?: rejectBotLiveDelivery(BotLiveDeliveryFailure.INTERRUPTED)
                val body = response.body
                return BotLiveDeliveryBody(body.byteStream(), length)
            } catch (failure: Exception) {
                response.close()
                throw failure
            }
        }

        override fun cancel() {
            call.cancel()
            if (!completed.completeExceptionally(InterruptedIOException())) completed.thenAccept(Response::close)
        }
    }
}
