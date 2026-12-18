package io.zer0.muse.web.a2a

import io.zer0.common.AppJson
import io.zer0.muse.mcp.McpHttpSecurity
import io.zer0.muse.web.executeAsync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit

@Serializable
internal enum class A2aOutboundState {
    UNCONFIRMED, SUBMITTED, WORKING, INPUT_REQUIRED, AUTH_REQUIRED, COMPLETED, FAILED, CANCELED, REJECTED, UNKNOWN;

    val terminal: Boolean get() = this in setOf(COMPLETED, FAILED, CANCELED, REJECTED)
}

@Serializable
internal data class A2aOutboundArtifact(val key: String, val title: String, val text: String, val json: Boolean = false)

@Serializable
internal data class A2aOutboundResult(
    val taskId: String?,
    val contextId: String?,
    val state: A2aOutboundState,
    val artifacts: List<A2aOutboundArtifact> = emptyList(),
    val unavailableParts: Int = 0,
    val statusText: String = "",
)

internal class A2aOutboundException(
    val status: Int = 0,
    val rpcCode: Int? = null,
    message: String,
) : IOException(message)

internal class A2aOutboundClient(
    baseClient: OkHttpClient = OkHttpClient(),
) {
    private val base = baseClient.newBuilder()
        .apply {
            interceptors().clear()
            networkInterceptors().clear()
        }
        .callTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    suspend fun send(endpoint: String, token: String, messageId: String, prompt: String): A2aOutboundResult {
        require(prompt.isNotBlank() && prompt.length <= MAX_PROMPT_CHARS)
        val result = rpc(endpoint, token, "SendMessage", buildJsonObject {
            put("message", buildJsonObject {
                put("messageId", messageId)
                put("role", "ROLE_USER")
                put("parts", JsonArray(listOf(buildJsonObject { put("text", prompt) })))
            })
            put("configuration", buildJsonObject {
                put("returnImmediately", true)
                put("historyLength", 0)
                put("acceptedOutputModes", JsonArray(acceptedMedia.map(::JsonPrimitive)))
            })
        })
        val task = result["task"] as? JsonObject
        val message = result["message"] as? JsonObject
        if ((task == null) == (message == null)) throw invalidResponse()
        return if (task != null) decodeTask(task) else decodeMessage(checkNotNull(message))
    }

    suspend fun get(endpoint: String, token: String, id: String, originalMessage: String? = null): A2aOutboundResult {
        require(id.isNotBlank() && id.length <= 256 && id.none(Char::isISOControl))
        val result = rpc(endpoint, token, "GetTask", buildJsonObject {
            put("id", id)
            put("historyLength", if (originalMessage == null) 0 else 40)
        })
        if (originalMessage != null && !containsOriginalMessage(result, originalMessage)) {
            throw A2aOutboundException(message = "Task history does not identify the original submission")
        }
        return decodeTask(result).requireTaskId(id)
    }

    suspend fun cancel(endpoint: String, token: String, id: String): A2aOutboundResult =
        decodeTask(rpc(endpoint, token, "CancelTask", buildJsonObject { put("id", id) })).requireTaskId(id)

    private suspend fun rpc(endpoint: String, token: String, method: String, params: JsonObject): JsonObject =
        withContext(Dispatchers.IO) {
            val address = requireNotNull(address(endpoint))
            require(validToken(token))
            val requestId = UUID.randomUUID().toString()
            val body = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", requestId)
                put("method", method)
                put("params", params)
            }
            val request = Request.Builder().url(address)
                .header("Accept", "application/json, application/a2a+json")
                .header("A2A-Version", A2A_PROTOCOL_VERSION)
                .apply { if (token.isNotEmpty()) header("Authorization", "Bearer $token") }
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
            McpHttpSecurity.secureClient(base, address.toString()).executeAsync(request).use { response ->
                if (!response.isSuccessful) throw A2aOutboundException(status = response.code, message = "A2A HTTP ${response.code}")
                val source = response.body.source()
                if (source.request(MAX_RESPONSE_BYTES + 1)) throw invalidResponse()
                val envelope = AppJson.parseToJsonElement(source.readUtf8()) as? JsonObject ?: throw invalidResponse()
                if (envelope.stringField("jsonrpc") != "2.0" || envelope.stringField("id") != requestId) throw invalidResponse()
                if (envelope.hasValue("error")) {
                    val code = ((envelope["error"] as? JsonObject)?.get("code") as? JsonPrimitive)?.intOrNull
                    throw A2aOutboundException(rpcCode = code, message = "A2A RPC error")
                }
                envelope["result"] as? JsonObject ?: throw invalidResponse()
            }
        }

    private fun containsOriginalMessage(task: JsonObject, messageId: String): Boolean =
        (task["history"] as? JsonArray).orEmpty().any { value ->
            val message = value as? JsonObject
            message?.stringField("role") == "ROLE_USER" && message.stringField("messageId") == messageId
        }

    private fun A2aOutboundResult.requireTaskId(expected: String): A2aOutboundResult {
        if (taskId != expected) throw invalidResponse()
        return this
    }

    private fun decodeTask(task: JsonObject): A2aOutboundResult {
        val id = identifier(task, "id")
        val context = identifier(task, "contextId")
        val status = task["status"] as? JsonObject ?: throw invalidResponse()
        val state = when (status.stringField("state")) {
            "TASK_STATE_SUBMITTED" -> A2aOutboundState.SUBMITTED
            "TASK_STATE_WORKING" -> A2aOutboundState.WORKING
            "TASK_STATE_INPUT_REQUIRED" -> A2aOutboundState.INPUT_REQUIRED
            "TASK_STATE_AUTH_REQUIRED" -> A2aOutboundState.AUTH_REQUIRED
            "TASK_STATE_COMPLETED" -> A2aOutboundState.COMPLETED
            "TASK_STATE_FAILED" -> A2aOutboundState.FAILED
            "TASK_STATE_CANCELED" -> A2aOutboundState.CANCELED
            "TASK_STATE_REJECTED" -> A2aOutboundState.REJECTED
            else -> A2aOutboundState.UNKNOWN
        }
        val statusMessage = status["message"] as? JsonObject
        if (statusMessage != null && (statusMessage.optionalString("taskId")?.let { it != id } == true ||
                statusMessage.optionalString("contextId")?.let { it != context } == true)
        ) throw invalidResponse()
        val statusText = (statusMessage?.get("parts") as? JsonArray).orEmpty().mapNotNull {
            (it as? JsonObject)?.stringField("text")?.take(240)
        }.joinToString("\n").take(600)
        val output = ArtifactCollector()
        val entries = (task["artifacts"] as? JsonArray).orEmpty()
        for ((index, value) in entries.withIndex()) {
            val artifact = value as? JsonObject ?: throw invalidResponse()
            val remoteKey = artifact.stringField("artifactId").orEmpty().take(160)
            output.read("artifact:$index:$remoteKey", artifact.stringField("name").orEmpty(), artifact)
        }
        if (entries.isEmpty() && state == A2aOutboundState.COMPLETED && statusMessage?.stringField("role") == "ROLE_AGENT") {
            output.read("status", "", statusMessage)
        }
        return A2aOutboundResult(id, context, state, output.pieces, output.unavailable, statusText)
    }

    private fun decodeMessage(message: JsonObject): A2aOutboundResult {
        if (message.stringField("role") != "ROLE_AGENT") throw invalidResponse()
        identifier(message, "messageId")
        val output = ArtifactCollector()
        output.read("message", "", message)
        val context = message.optionalString("contextId")?.let { identifier(message, "contextId") }
        return A2aOutboundResult(null, context, A2aOutboundState.COMPLETED, output.pieces, output.unavailable)
    }

    private class ArtifactCollector {
        val pieces = mutableListOf<A2aOutboundArtifact>()
        var unavailable = 0
            private set
        private var used = 0

        fun read(key: String, title: String, container: JsonObject) {
            val parts = container["parts"] as? JsonArray ?: throw invalidResponse()
            for ((index, rawPart) in parts.withIndex()) {
                val part = rawPart as? JsonObject ?: throw invalidResponse()
                val piece = decodePart("$key:$index", title, part)
                if (piece == null || pieces.size >= 16 || used + piece.text.length > MAX_ARTIFACT_CHARS) {
                    unavailable++
                    continue
                }
                used += piece.text.length
                pieces += piece
            }
        }

        private fun decodePart(key: String, title: String, part: JsonObject): A2aOutboundArtifact? {
            val alternatives = listOf("text", "raw", "url", "data").filter(part::hasValue)
            if (alternatives.size != 1) throw invalidResponse()
            val media = part.stringField("mediaType")?.lowercase()
            val isJson = media == "application/json" || alternatives.single() == "data"
            val text = when (alternatives.single()) {
                "text" -> part.stringField("text")
                "data" -> part["data"]?.takeUnless { it == JsonNull }?.toString()
                "raw" -> decodeEmbeddedText(part, media)
                else -> null
            }
            val safeTitle = part.stringField("filename").orEmpty().ifBlank { title }
                .filterNot { it.isISOControl() }.take(120)
            if (text.isNullOrBlank() || text.length > MAX_ARTIFACT_CHARS) return null
            return A2aOutboundArtifact(key.take(300), safeTitle, text, json = isJson)
        }

        private fun decodeEmbeddedText(part: JsonObject, media: String?): String? {
            if (media !in acceptedMedia) return null
            val encoded = part.stringField("raw") ?: return null
            if (encoded.length > MAX_ARTIFACT_CHARS * 2) return null
            return try {
                Base64.getDecoder().decode(encoded).decodeToString(throwOnInvalidSequence = true)
            } catch (error: IllegalArgumentException) {
                null // The caller counts malformed attachments as unavailable.
            } catch (error: java.nio.charset.CharacterCodingException) {
                null // Binary bytes cannot be imported as an editable text artifact.
            }
        }
    }

    companion object {
        const val MAX_PROMPT_CHARS = 16 * 1024
        private const val MAX_RESPONSE_BYTES = 1024L * 1024
        private const val MAX_ARTIFACT_CHARS = 128 * 1024
        private val acceptedMedia = setOf("text/plain", "text/markdown", "application/json")

        internal fun address(value: String): HttpUrl? {
            val url = value.trim().takeIf { it.length <= 2048 }?.toHttpUrlOrNull() ?: return null
            if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) return null
            return url.takeIf { it.isHttps || it.host in setOf("127.0.0.1", "localhost", "::1") }
        }

        internal fun validToken(token: String): Boolean = token.length <= 4096 && token.all { it in '!'..'~' }

        private fun identifier(obj: JsonObject, field: String): String =
            obj.stringField(field)?.takeIf { it.length in 1..256 && it.none(Char::isISOControl) } ?: throw invalidResponse()

        private fun invalidResponse() = A2aOutboundException(message = "Invalid A2A response")
    }
}
