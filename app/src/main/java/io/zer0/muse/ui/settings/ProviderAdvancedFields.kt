package io.zer0.muse.ui.settings

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

internal data class ProviderAdvancedFields(
    val headers: Map<String, String>,
    val body: Map<String, JsonElement>,
    val requestsPerMinute: Int?,
    val concurrentRequests: Int?,
    val invalidHeaderLine: Int?,
    val invalidBody: Boolean,
) {
    val isValid: Boolean
        get() = invalidHeaderLine == null && !invalidBody && requestsPerMinute != null && concurrentRequests != null
}

private val headerName = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")

internal fun parseProviderAdvancedFields(
    headers: String,
    body: String,
    requestsPerMinute: String,
    concurrentRequests: String,
): ProviderAdvancedFields {
    val parsedHeaders = linkedMapOf<String, String>()
    var invalidHeaderLine: Int? = null
    for ((index, rawLine) in headers.lineSequence().withIndex()) {
        val line = rawLine.trim()
        if (line.isBlank()) continue
        val separator = line.indexOf(':')
        val name = line.substringBefore(':').trim()
        val value = line.substringAfter(':', "").trim()
        if (separator < 0 || !headerName.matches(name) || value.any { it != '\t' && it !in ' '..'~' }) {
            invalidHeaderLine = index + 1
            break
        }
        parsedHeaders[name] = value
    }
    val parsedBody = if (body.isBlank()) {
        JsonObject(emptyMap())
    } else {
        try {
            Json.parseToJsonElement(body) as? JsonObject
        } catch (_: SerializationException) {
            // The caller shows a field error without printing the entered request body.
            null
        }
    }
    return ProviderAdvancedFields(
        headers = parsedHeaders,
        body = parsedBody.orEmpty(),
        requestsPerMinute = nonNegativeInt(requestsPerMinute),
        concurrentRequests = nonNegativeInt(concurrentRequests),
        invalidHeaderLine = invalidHeaderLine,
        invalidBody = parsedBody == null,
    )
}

private fun nonNegativeInt(raw: String): Int? = raw.trim().ifEmpty { "0" }.toIntOrNull()?.takeIf { it >= 0 }
