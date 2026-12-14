package io.zer0.muse.channel

import io.zer0.common.AppJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Response
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

internal class ChannelHttpFailure(val status: Int, val retryAfterMillis: Long?, body: String = "") :
    IllegalStateException("HTTP $status" + if (body.isBlank()) "" else ": $body")

internal fun channelHttpFailure(response: Response, body: String = "", includeBody: Boolean = false): ChannelHttpFailure =
    ChannelHttpFailure(
        response.code,
        parseChannelRetryAfter(response.header("Retry-After")),
        if (includeBody) channelErrorCode(body) else "",
    )

private fun channelErrorCode(body: String): String = runCatching {
    val response = AppJson.parseToJsonElement(body) as? JsonObject
    val value = (response?.get("code") as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
    if (value != null) "code=$value" else ""
}.getOrDefault("")

internal fun parseChannelRetryAfter(raw: String?, nowMillis: Long = System.currentTimeMillis()): Long? {
    val value = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
    return value.toLongOrNull()?.coerceIn(0L, 86_400L)?.times(1_000L) ?: runCatching {
        (ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - nowMillis)
            .coerceIn(0L, 86_400_000L)
    }.getOrNull()
}
