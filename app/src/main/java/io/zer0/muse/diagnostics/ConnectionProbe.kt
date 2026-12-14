package io.zer0.muse.diagnostics

import io.zer0.ai.core.ProxyProvider
import io.zer0.common.Logger
import io.zer0.muse.data.ProxyConfig
import java.io.IOException
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal const val CONNECTION_PROBE_ACTION = "test_network_connection"

internal object ConnectionProbe {
    private const val URL = "https://www.gstatic.com/generate_204"
    const val HOST = "www.gstatic.com"
    private const val TAG = "ConnectionProbe"

    enum class Route { DIRECT, HTTP, SOCKS5 }
    enum class Status { PASSED, INVALID_CONFIG, AUTH_REQUIRED, DNS_FAILED, TIMED_OUT, HTTP_ERROR, CONNECTION_FAILED }
    data class Result(val route: Route, val status: Status, val httpStatus: Int? = null)

    fun route(config: ProxyConfig): Route {
        val descriptor = config.toProxyDescriptor()
        return when {
            !config.enabled || descriptor.shouldBypass(HOST) -> Route.DIRECT
            config.type.equals("SOCKS5", ignoreCase = true) || config.type.equals("SOCKS", ignoreCase = true) -> Route.SOCKS5
            else -> Route.HTTP
        }
    }

    suspend fun run(config: ProxyConfig): Result {
        val route = route(config)
        val descriptor = config.toProxyDescriptor()
        if (route != Route.DIRECT && !descriptor.isUsable) return Result(route, Status.INVALID_CONFIG)
        val call = client(descriptor, route).newCall(Request.Builder().url(URL).head().build())
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (!continuation.isActive) return
                    val result = when {
                        e is SocketTimeoutException -> Status.TIMED_OUT
                        e is UnknownHostException -> Status.DNS_FAILED
                        route == Route.HTTP && e.message == "Failed to authenticate with proxy" -> Status.AUTH_REQUIRED
                        else -> Status.CONNECTION_FAILED
                    }
                    Logger.w(TAG, "Connection test failed: " + result.name)
                    continuation.resume(Result(route, result))
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        val status = when (it.code) {
                            204 -> Status.PASSED
                            407 -> Status.AUTH_REQUIRED
                            else -> Status.HTTP_ERROR
                        }
                        if (continuation.isActive) continuation.resume(Result(route, status, it.code))
                    }
                }
            })
        }
    }

    private fun client(descriptor: ProxyProvider.Descriptor, route: Route): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .proxy(if (route == Route.DIRECT) Proxy.NO_PROXY else descriptor.toJavaProxy())
        .proxyAuthenticator(
            if (route == Route.HTTP && descriptor.username.isNotBlank() && descriptor.password.isNotBlank()) {
                Authenticator { _, response ->
                    if (response.request.header("Proxy-Authorization") != null) return@Authenticator null
                    response.request.newBuilder()
                        .header("Proxy-Authorization", Credentials.basic(descriptor.username, descriptor.password))
                        .build()
                }
            } else {
                Authenticator.NONE
            },
        )
        .build()
}
