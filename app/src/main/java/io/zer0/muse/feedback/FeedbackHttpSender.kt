package io.zer0.muse.feedback

import io.zer0.common.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import okio.BufferedSink
import okio.buffer
import okio.source
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.Proxy
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

class FeedbackHttpSender internal constructor(
    client: OkHttpClient,
    private val endpoint: HttpUrl?,
    private val attachments: FeedbackAttachmentRepository,
) : FeedbackSender {

    constructor(client: OkHttpClient, baseUrl: String, attachments: FeedbackAttachmentRepository) :
        this(client, trustedFeedbackEndpoint(baseUrl), attachments)

    private val client = client.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .proxy(Proxy.NO_PROXY)
        .authenticator(Authenticator.NONE)
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    override suspend fun send(submission: FeedbackSubmission): FeedbackSendResult = withContext(Dispatchers.IO) {
        val url = endpoint ?: return@withContext FeedbackSendResult.Unavailable
        val content = submission.content
        if (validateFeedbackContent(submission.type, content) != null) {
            return@withContext FeedbackSendResult.Rejected
        }
        if (content.attachments.count { it.kind == FeedbackAttachmentKind.SCREENSHOT } > FeedbackLimits.MAX_SCREENSHOTS ||
            content.attachments.count { it.kind == FeedbackAttachmentKind.DEBUG_LOG } > 1
        ) {
            return@withContext FeedbackSendResult.TooLarge
        }
        val metadataBytes = buildJsonObject {
            put("requestId", submission.requestId)
            put("type", submission.type.wireName)
            put("message", content.message)
            content.contact.takeIf { it.isNotBlank() }?.let { put("contact", it) }
            content.appVersion?.takeIf { it.isNotBlank() }?.let { put("appVersion", it) }
        }.toString().encodeToByteArray()
        val rawBytes = metadataBytes.size.toLong() + content.attachments.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        if (rawBytes > FeedbackLimits.MAX_TOTAL_REQUEST_BYTES) {
            return@withContext FeedbackSendResult.TooLarge
        }
        val body = buildBody(metadataBytes, content.attachments)
            ?: return@withContext FeedbackSendResult.MissingAttachment

        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "Mulin-Android-Feedback")
            .post(body)
            .build()
        execute(request, submission.requestId)
    }

    private suspend fun buildBody(metadata: ByteArray, files: List<FeedbackAttachment>): RequestBody? {
        if (files.isEmpty()) return metadata.toRequestBody(JSON_MEDIA_TYPE)
        val builder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("metadata", null, UnknownLengthRequestBody(JSON_MEDIA_TYPE, metadata))
        for (attachment in files) {
            when (attachment.kind) {
                FeedbackAttachmentKind.SCREENSHOT -> {
                    val mime = IMAGE_MEDIA_TYPES[attachment.mimeType] ?: return null
                    val bytes = readAttachment(attachment, FeedbackLimits.MAX_SCREENSHOT_BYTES) ?: return null
                    builder.addFormDataPart(
                        "screenshots",
                        attachment.fileName,
                        UnknownLengthRequestBody(mime, bytes),
                    )
                }
                FeedbackAttachmentKind.DEBUG_LOG -> {
                    val bytes = readAttachment(attachment, FeedbackLimits.MAX_DEBUG_LOG_BYTES) ?: return null
                    builder.addFormDataPart(
                        "debugLog",
                        "debug-log.txt",
                        UnknownLengthRequestBody(TEXT_MEDIA_TYPE, bytes),
                    )
                }
            }
        }
        val multipart = builder.build()
        val buffer = Buffer()
        multipart.writeTo(buffer)
        return SerializedRequestBody(multipart.contentType(), buffer.readByteArray())
    }

    private class UnknownLengthRequestBody(
        private val mediaType: MediaType,
        private val bytes: ByteArray,
    ) : RequestBody() {
        override fun contentType(): MediaType = mediaType

        override fun contentLength(): Long = -1L

        override fun writeTo(sink: BufferedSink) {
            sink.write(bytes)
        }
    }

    private class SerializedRequestBody(
        private val mediaType: MediaType,
        private val bytes: ByteArray,
    ) : RequestBody() {
        override fun contentType(): MediaType = mediaType

        override fun contentLength(): Long = bytes.size.toLong()

        override fun writeTo(sink: BufferedSink) {
            sink.write(bytes)
        }
    }

    private suspend fun readAttachment(attachment: FeedbackAttachment, limit: Long): ByteArray? {
        if (attachment.sizeBytes !in 1..limit) return null
        return try {
            val input = attachments.openInput(attachment) ?: return null
            input.source().buffer().use { source ->
                val bytes = source.readByteArray(attachment.sizeBytes)
                if (!source.exhausted() || feedbackSha256(bytes) != attachment.sha256) return null
                bytes
            }
        } catch (error: IOException) {
            Logger.w(TAG, "Feedback attachment could not be read: ${error.javaClass.simpleName}")
            null
        }
    }

    private fun parseReceipt(response: Response, expectedId: String): FeedbackSendResult {
        val mediaType = response.body.contentType()
        if (mediaType?.type != "application" || mediaType.subtype != "json") {
            return FeedbackSendResult.Uncertain
        }
        val body = response.peekBody(MAX_RECEIPT_BYTES + 1).bytes()
        if (body.size > MAX_RECEIPT_BYTES) return FeedbackSendResult.Uncertain
        val receipt = try {
            Json.parseToJsonElement(body.decodeToString(throwOnInvalidSequence = true)) as? JsonObject
        } catch (error: SerializationException) {
            Logger.w(TAG, "Feedback receipt contained invalid JSON")
            return FeedbackSendResult.Uncertain
        } catch (error: java.nio.charset.CharacterCodingException) {
            Logger.w(TAG, "Feedback receipt was not UTF-8")
            return FeedbackSendResult.Uncertain
        }
        val receiptId = receipt?.text("receiptId")
        if (receiptId.isNullOrBlank() || receiptId.any { it.isISOControl() } || receipt.text("requestId") != expectedId) {
            Logger.w(TAG, "Feedback response did not match the submitted request")
            return FeedbackSendResult.Uncertain
        }
        return FeedbackSendResult.Sent(receiptId)
    }

    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private suspend fun execute(request: Request, requestId: String): FeedbackSendResult =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    val result = when (e) {
                        is UnknownHostException, is ConnectException, is NoRouteToHostException ->
                            FeedbackSendResult.Offline
                        else -> FeedbackSendResult.Uncertain
                    }
                    continuation.resume(result)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use {
                            when (it.code) {
                                200, 201 -> parseReceipt(it, requestId)
                                409 -> FeedbackSendResult.Conflict
                                413 -> FeedbackSendResult.TooLarge
                                429 -> FeedbackSendResult.RateLimited
                                404, 405 -> {
                                    Logger.w(TAG, "Feedback HTTP status=${it.code}")
                                    FeedbackSendResult.Unavailable
                                }
                                in 400..499 -> FeedbackSendResult.Rejected
                                else -> FeedbackSendResult.Uncertain
                            }
                        }
                    } catch (error: IOException) {
                        Logger.w(TAG, "Feedback response could not be read: ${error.javaClass.simpleName}")
                        FeedbackSendResult.Uncertain
                    }
                    continuation.resume(result)
                }
            })
        }

    companion object {
        private const val TAG = "FeedbackHttp"
        private const val MAX_RECEIPT_BYTES = 64L * 1024L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val TEXT_MEDIA_TYPE = "text/plain; charset=utf-8".toMediaType()
        private val IMAGE_MEDIA_TYPES = listOf("image/png", "image/jpeg", "image/webp").associateWith { it.toMediaType() }

        internal fun trustedFeedbackEndpoint(baseUrl: String): HttpUrl? {
            val base = baseUrl.trim().toHttpUrlOrNull() ?: return null
            if (!base.isHttps || base.username.isNotEmpty() || base.password.isNotEmpty() ||
                base.query != null || base.fragment != null || base.encodedPath != "/"
            ) {
                return null
            }
            return base.newBuilder().addPathSegments("api/v1/feedback").build()
        }
    }
}

internal fun feedbackSha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
