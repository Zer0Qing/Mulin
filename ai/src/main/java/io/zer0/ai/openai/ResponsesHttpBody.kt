package io.zer0.ai.openai

import io.zer0.common.AppJson
import java.io.OutputStream
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToStream
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink

private val responsesJsonType = "application/json; charset=utf-8".toMediaType()

internal fun responsesHttpBody(payload: JsonObject, hasInlineImages: Boolean): RequestBody =
    if (hasInlineImages) InlineResponsesHttpBody(payload)
    else AppJson.encodeToString(JsonObject.serializer(), payload).toRequestBody(responsesJsonType)

@OptIn(ExperimentalSerializationApi::class)
private class InlineResponsesHttpBody(private val payload: JsonObject) : RequestBody() {
    // A known length allows the same JSON to pass through relays that require Content-Length.
    private val length by lazy {
        var count = 0L
        val counter = object : OutputStream() {
            override fun write(value: Int) {
                count++
            }

            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                count += length
            }
        }
        AppJson.encodeToStream(JsonObject.serializer(), payload, counter)
        count
    }

    override fun contentType() = responsesJsonType

    override fun contentLength() = length

    override fun writeTo(sink: BufferedSink) {
        AppJson.encodeToStream(JsonObject.serializer(), payload, sink.outputStream())
    }
}
