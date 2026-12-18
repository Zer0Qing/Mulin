package io.zer0.muse.runtime

import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

internal object DownloadRouteProbe {
    private const val TAG = "DownloadRouteProbe"
    private const val SAMPLE_BYTES = 64L * 1024
    private const val MAX_PROBED_ROUTES = 4
    private const val MAX_CONCURRENT = 3
    private const val MAX_REDIRECTS = 5
    private const val PROBE_DEADLINE_MS = 3_500L
    private val publicDns = Dns { host ->
        val addresses = Dns.SYSTEM.lookup(host)
        if (addresses.isEmpty() || addresses.any { !it.isPublicArchiveAddress() }) {
            throw UnknownHostException("Download route is not public")
        }
        addresses
    }
    private val client by lazy {
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .dns(publicDns)
            .followRedirects(false)
            .retryOnConnectionFailure(false)
            .connectTimeout(1_500, TimeUnit.MILLISECONDS)
            .readTimeout(1_200, TimeUnit.MILLISECONDS)
            .callTimeout(PROBE_DEADLINE_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    suspend fun order(
        urls: List<String>,
        expectedBytes: Long,
        resumeSource: String? = null,
        measure: suspend (String, Long, Int) -> Long? = ::sample,
    ): List<String> = coroutineScope {
        val unique = urls.distinct()
        if (unique.size < 2 || expectedBytes <= 0L) return@coroutineScope unique
        if (resumeSource != null && resumeSource in unique) {
            return@coroutineScope listOf(resumeSource) + unique.filterNot { it == resumeSource }
        }
        val eligible = unique.filter { publicUrl(it) != null }.take(MAX_PROBED_ROUTES)
        if (eligible.size < 2) return@coroutineScope unique
        val permits = Semaphore(MAX_CONCURRENT)
        val started = System.nanoTime()
        val results = eligible.mapIndexed { index, url ->
            async {
                withTimeoutOrNull(PROBE_DEADLINE_MS) {
                    permits.withPermit {
                        measure(url, expectedBytes, index + 1)?.let { Sample(url, it) }
                    }
                }
            }
        }.awaitAll().filterNotNull().sortedBy { it.estimatedMillis }
        Logger.i(TAG, "Route comparison finished in ${elapsedMs(started)} ms, ${results.size}/${eligible.size} measured")
        val ranked = results.map { it.url }
        ranked + unique.filterNot { it in ranked }
    }

    private suspend fun sample(raw: String, expectedBytes: Long, route: Int): Long? {
        var url = publicUrl(raw) ?: return null
        val bytes = minOf(SAMPLE_BYTES, expectedBytes)
        val begin = System.nanoTime()
        repeat(MAX_REDIRECTS + 1) {
            val response = client.newCall(
                Request.Builder().url(url)
                    .header("Range", "bytes=0-${bytes - 1}")
                    .header("Accept-Encoding", "identity")
                    .build(),
            ).probeResponse(bytes, expectedBytes) ?: return null
            when (response) {
                is ProbeResponse.Redirect -> url = publicUrl(url.resolve(response.location)?.toString().orEmpty()) ?: return null
                is ProbeResponse.Body -> {
                    val firstByteMs = TimeUnit.NANOSECONDS.toMillis(response.firstByteAt - begin)
                    val sampleMs = response.transferMs.coerceAtLeast(1L)
                    val estimate = firstByteMs + (expectedBytes.toDouble() * sampleMs / bytes).toLong()
                    Logger.i(TAG, "Route $route: first byte ${firstByteMs} ms, ${bytes} B in ${sampleMs} ms, estimated ${estimate} ms")
                    return estimate
                }
            }
        }
        return null
    }

    private suspend fun Call.probeResponse(bytes: Long, total: Long): ProbeResponse? =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { cancel() }
            enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        Logger.i(TAG, "Route probe failed: ${e.javaClass.simpleName}")
                        continuation.resume(null)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use {
                            try {
                                readProbe(it, bytes, total)
                            } finally {
                                // Closing an unread response can drain more bytes to reuse the connection.
                                call.cancel()
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        continuation.cancel(cancelled)
                        return
                    } catch (error: IOException) {
                        Logger.i(TAG, "Route probe read failed: ${error.javaClass.simpleName}")
                        null
                    }
                    if (continuation.isActive) continuation.resume(result)
                }
            })
        }

    private fun readProbe(response: Response, bytes: Long, total: Long): ProbeResponse? {
        if (response.isRedirect) return response.header("Location")?.let { ProbeResponse.Redirect(it) }
        if (response.header("Content-Encoding")?.equals("identity", ignoreCase = true) == false) return null
        val body = response.body
        val isMatchingRange = response.code == 206 &&
            response.header("Content-Range")?.equals("bytes 0-${bytes - 1}/$total", ignoreCase = true) == true
        val smallCompleteResponse = response.code == 200 && total == bytes && body.contentLength() == total
        if (!isMatchingRange && !smallCompleteResponse) return null
        val input = body.byteStream()
        if (input.read() < 0) return null
        val firstByte = System.nanoTime()
        val buffer = ByteArray(8 * 1024)
        var left = bytes - 1
        while (left > 0) {
            val read = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (read < 0) return null
            left -= read
        }
        return ProbeResponse.Body(firstByte, elapsedMs(firstByte))
    }

    private fun publicUrl(raw: String): HttpUrl? {
        val url = raw.toHttpUrlOrNull() ?: return null
        return url.takeIf {
            it.isHttps && it.username.isEmpty() && it.password.isEmpty() && RuntimeUrlPolicy.isPublicShape(raw)
        }
    }

    private fun InetAddress.isPublicArchiveAddress(): Boolean =
        !isAnyLocalAddress && !isLoopbackAddress && !isLinkLocalAddress && !isSiteLocalAddress && !isMulticastAddress

    private fun elapsedMs(start: Long): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)

    private sealed interface ProbeResponse {
        data class Redirect(val location: String) : ProbeResponse
        data class Body(val firstByteAt: Long, val transferMs: Long) : ProbeResponse
    }

    private data class Sample(val url: String, val estimatedMillis: Long)
}
