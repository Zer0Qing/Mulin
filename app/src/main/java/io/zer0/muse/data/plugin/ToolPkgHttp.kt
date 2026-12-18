package io.zer0.muse.data.plugin

import io.zer0.muse.tools.script.SkillBridgeHttpClient
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.BufferedSink
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Reuse the bridge's DNS and connection validation on every redirect. */
internal class ToolPkgHttp(
    private val client: SkillBridgeHttpClient = SkillBridgeHttpClient(),
    private val checkLease: suspend () -> Unit = {},
) {
    private fun body(args: JsonObject, headers: Headers): RequestBody? {
        val parts = args["multipartParams"] as? JsonArray
        if (parts != null) {
            require(parts.size in 1..32)
            val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            for (part in parts) {
                require(part is JsonObject)
                val name = requireNotNull(part.string("name"))
                val value = part.string("value")
                val base64 = part.string("base64")
                require((value == null) != (base64 == null)) { "Expected one multipart value" }
                val mime = part.string("contentType")
                val filename = part.string("filename")
                if (base64 == null && mime == null && filename == null) {
                    form.addFormDataPart(name, requireNotNull(value))
                } else {
                    val bytes = if (base64 != null) Base64.getDecoder().decode(base64) else requireNotNull(value).encodeToByteArray()
                    form.addFormDataPart(name, filename, bytes.toRequestBody((mime ?: "application/octet-stream").toMediaType()))
                }
            }
            return form.build()
        }
        val text = args.string("body") ?: return null
        val mime = args.string("contentType") ?: args.string("content_type") ?: headers["Content-Type"] ?: "text/plain"
        val bytes = if (args.bool("base64Body")) Base64.getDecoder().decode(text) else text.encodeToByteArray()
        return bytes.toRequestBody(mime.toMediaType())
    }

    fun execute(args: JsonObject): JsonObject = runBlocking { exchange(args) }

    suspend fun exchange(args: JsonObject, onEvent: (suspend (JsonObject) -> Unit)? = null): JsonObject =
        withTimeoutOrNull(TOTAL_TIMEOUT_MS) { request(args) { readResponse(it, args, onEvent) } }
            ?: error("HTTP request timed out")

    suspend fun download(args: JsonObject, target: File, limit: Long): JsonObject = withTimeoutOrNull(TOTAL_TIMEOUT_MS) {
        val request = JsonObject(
            args.filterKeys { it != "body" && it != "multipartParams" } +
                ("method" to JsonPrimitive("GET")),
        )
        request(request) { response ->
            check(response.isSuccessful) { "Download failed: ${response.code}" }
            val size = runInterruptible(Dispatchers.IO) {
                require(response.body.contentLength() <= limit) { "Download is too large" }
                response.body.byteStream().use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(CHUNK_BYTES)
                        var total = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            require(total <= limit) { "Download is too large" }
                            output.write(buffer, 0, count)
                        }
                        total
                    }
                }
            }
            buildJsonObject {
                put("size", size)
                put("url", response.request.url.toString())
                put("statusCode", response.code)
            }
        }
    } ?: error("HTTP request timed out")

    private fun headers(args: JsonObject): Headers = Headers.Builder().apply {
        val fields = args["headers"] as? JsonObject ?: JsonObject(emptyMap())
        require(fields.size <= 64)
        fields.forEach { (name, raw) ->
            val lower = name.lowercase()
            require(
                lower !in managedHeaders && !lower.startsWith("sec-websocket-") &&
                    raw is JsonPrimitive && raw.content.length <= 8192,
            )
            set(name, raw.content)
        }
    }.build()

    suspend fun openWebSocket(args: JsonObject, allowCleartext: Boolean, listener: WebSocketListener, attach: (WebSocket) -> Unit) =
        runInterruptible(Dispatchers.IO) {
            val input = requireNotNull(args.string("url"))
            require(input.startsWith("wss://", true) || allowCleartext && input.startsWith("ws://", true)) {
                "WebSocket requires wss or an explicit local network grant"
            }
            val request = Request.Builder().url(input).headers(headers(args)).build()
            require(request.url.username.isEmpty() && request.url.password.isEmpty()) { "Credentials in URLs are unsupported" }
            attach(client.pinnedWebSocket(request, listener))
        }

    private suspend fun request(args: JsonObject, consume: suspend (Response) -> JsonObject): JsonObject {
        require(!args.bool("ignore_ssl") && !args.bool("ignoreSsl")) { "TLS verification is mandatory" }
        val method = (args.string("method") ?: "GET").uppercase()
        require(method in methods) { "Unsupported HTTP method" }
        var url = requireNotNull(args.string("url")).toHttpUrl()
        val headers = headers(args)
        val read = method in readOnly
        val payload = body(args, headers)
        require(!read || payload == null) { "Read requests cannot have a body" }
        require(payload == null || payload.contentLength() in 0..MAX_BYTES.toLong()) { "Request too large" }
        var canRetry = read && args["retryOnConnectionFailure"] == JsonPrimitive(true)
        // A one-shot body prevents automatic replay after responses such as 503 with Retry-After: 0.
        val requestBody = if (read) null else OneShotBody(payload ?: ByteArray(0).toRequestBody())
        repeat(6) {
            require(url.username.isEmpty() && url.password.isEmpty()) { "Credentials in URLs are unsupported" }
            val requestHeaders = if (payload is MultipartBody) headers.newBuilder().removeAll("Content-Type").build() else headers
            val request = Request.Builder().url(url).headers(requestHeaders).method(method, requestBody).build()
            checkLease()
            val addresses = runInterruptible(Dispatchers.IO) { client.validatedAddresses(request) }
            var hop = attempt(request, addresses.first(), args, consume)
            if (hop is Hop.ConnectionFailed && canRetry) {
                canRetry = false
                hop = attempt(request, addresses.getOrElse(1) { addresses.first() }, args, consume)
            }
            when (hop) {
                is Hop.Redirect -> url = hop.url
                is Hop.Final -> return hop.result
                is Hop.ConnectionFailed -> throw hop.error
            }
        }
        error("Too many redirects")
    }

    private suspend fun attempt(request: Request, address: InetAddress, args: JsonObject, consume: suspend (Response) -> JsonObject): Hop =
        coroutineScope {
            checkLease()
            val connectionFailure = ConnectFailure()
            val call = client.pinnedToolPkgCall(request, address, connectionFailure)
            val canceller = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            val acquired = AtomicReference<Response>()
            try {
                // Keep ownership even if cancellation races the return from execute().
                val response = try {
                    runInterruptible(Dispatchers.IO) { call.execute().also(acquired::set) }
                } catch (error: IOException) {
                    currentCoroutineContext().ensureActive()
                    if (!call.isCanceled() && connectionFailure.retryable) return@coroutineScope Hop.ConnectionFailed(error)
                    throw error
                }
                val url = request.url
                if (response.code in redirects && request.method in readOnly && args["followRedirects"] != JsonPrimitive(false) &&
                    args["follow_redirects"] != JsonPrimitive(false)
                ) {
                    val next = requireNotNull(response.header("Location")?.let(url::resolve)) { "Invalid redirect" }
                    require(!url.isHttps || next.isHttps) { "Refusing insecure redirect" }
                    if (url.host != next.host || url.port != next.port || url.scheme != next.scheme) {
                        require(request.headers.size == 0) { "Redirect would forward caller headers to another site" }
                    }
                    Hop.Redirect(next)
                } else {
                    Hop.Final(consume(response))
                }
            } finally {
                canceller.cancel()
                acquired.get()?.close()
            }
        }

    private class ConnectFailure : EventListener() {
        @Volatile
        private var secureConnectStarted = false

        @Volatile
        var retryable = false
            private set

        override fun secureConnectStart(call: Call) {
            secureConnectStarted = true
        }

        override fun connectFailed(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?, ioe: IOException) {
            retryable = !secureConnectStarted && (ioe is ConnectException || ioe is SocketTimeoutException)
        }
    }

    private class OneShotBody(private val body: RequestBody) : RequestBody() {
        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
        override fun isOneShot() = true
    }

    private sealed interface Hop {
        data class Redirect(val url: HttpUrl) : Hop
        data class Final(val result: JsonObject) : Hop
        data class ConnectionFailed(val error: IOException) : Hop
    }

    private suspend fun readResponse(response: Response, args: JsonObject, onEvent: (suspend (JsonObject) -> Unit)?): JsonObject {
        val url = response.request.url.toString()
        val mime = response.body.contentType()
        val charset = mime?.charset() ?: Charsets.UTF_8
        val binary = args.bool("binary") || args.bool("returnBase64") || args.string("responseType") in setOf("arraybuffer", "blob")
        val metadata = buildJsonObject {
            put("url", url)
            put("method", response.request.method)
            put("statusCode", response.code)
            put("statusMessage", response.message)
            put("contentType", mime?.toString().orEmpty())
            put(
                "headers",
                buildJsonObject {
                    response.headers.names().forEach { put(it, response.headers(it).joinToString(", ")) }
                },
            )
        }
        onEvent?.invoke(JsonObject(metadata + ("type" to JsonPrimitive("response_started"))))
        val output = ByteArrayOutputStream()
        val stream = response.body.byteStream()
        val block = ByteArray(CHUNK_BYTES)
        val input = ByteBuffer.allocate(CHUNK_BYTES * 2)
        val decoder = charset.newDecoder().onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        val chars = CharBuffer.allocate(CHUNK_BYTES * 4)
        var index = 0
        while (true) {
            val count = runInterruptible(Dispatchers.IO) { stream.read(block) }
            val ended = count < 0
            if (!ended) {
                require(output.size() + count <= MAX_BYTES) { "Payload too large" }
                output.write(block, 0, count)
            }
            if (onEvent != null) {
                val chunk = if (binary) {
                    if (ended) "" else Base64.getEncoder().encodeToString(block.copyOf(count))
                } else {
                    if (!ended) input.put(block, 0, count)
                    input.flip()
                    check(decoder.decode(input, chars, ended).isUnderflow)
                    if (ended) check(decoder.flush(chars).isUnderflow)
                    input.compact()
                    chars.flip()
                    chars.toString().also { chars.clear() }
                }
                if (chunk.isNotEmpty()) {
                    onEvent(
                        buildJsonObject {
                            require(index < MAX_CHUNKS) { "Response produced too many chunks" }
                            put("type", "chunk")
                            put("url", url)
                            put("chunk", chunk)
                            put("chunkIndex", index++)
                            put("receivedBytes", output.size())
                        },
                    )
                }
            }
            if (ended) break
        }
        val bytes = output.toByteArray()
        val encoded = Base64.getEncoder().encodeToString(bytes)
        return JsonObject(
            metadata + mapOf(
                "size" to JsonPrimitive(bytes.size),
                "content" to JsonPrimitive(if (binary) encoded else bytes.toString(charset)),
                "contentBase64" to JsonPrimitive(encoded),
            ),
        )
    }

    companion object {
        private val managedHeaders = setOf("host", "content-length", "transfer-encoding", "connection", "proxy-authorization", "upgrade")
        private val readOnly = setOf("GET", "HEAD")
        private val methods = readOnly + setOf("PUT", "POST", "PATCH", "DELETE", "OPTIONS")
        private val redirects = setOf(301, 302, 303, 307, 308)
        private const val MAX_BYTES = 1024 * 1024
        private const val CHUNK_BYTES = 4096
        private const val MAX_CHUNKS = 4096
        private const val TOTAL_TIMEOUT_MS = 20_000L

        fun from(args: JsonObject, local: Boolean, checkLease: suspend () -> Unit = {}): ToolPkgHttp {
            val base = io.zer0.ai.core.ProxyProvider.applyTo(okhttp3.OkHttpClient.Builder())
                .connectTimeout(timeout(args, "connectTimeout", "connect_timeout", 15000, 15000), TimeUnit.MILLISECONDS)
                .readTimeout(timeout(args, "readTimeout", "read_timeout", 15000, 20000), TimeUnit.MILLISECONDS)
                .writeTimeout((args.int("writeTimeout") ?: 15000).coerceIn(1, 20000).toLong(), TimeUnit.MILLISECONDS)
                .callTimeout(20, TimeUnit.SECONDS)
                .build()
            return ToolPkgHttp(
                if (local) {
                    SkillBridgeHttpClient(base, addressAllowed = {
                        !it.isAnyLocalAddress && !it.isLinkLocalAddress && !it.isMulticastAddress
                    })
                } else {
                    SkillBridgeHttpClient(base)
                },
                checkLease,
            )
        }

        private fun timeout(args: JsonObject, millis: String, seconds: String, default: Long, cap: Long): Long =
            (args.int(millis)?.toLong() ?: args.int(seconds)?.toLong()?.times(1000) ?: default).coerceIn(1, cap)
    }
}
