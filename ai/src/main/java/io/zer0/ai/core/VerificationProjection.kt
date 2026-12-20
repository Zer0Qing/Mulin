package io.zer0.ai.core

import io.zer0.common.AppJson
import io.zer0.common.VerificationPrivacy
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Create a transport/export view. Never update a historical message or its branch identity. */
fun UIMessage.withoutVerificationValues(): UIMessage {
    val safe = VerificationPrivacy::readable
    val projected = copy(
        content = safe(content),
        reasoning = reasoning?.let(safe),
        mood = mood?.let(safe),
        reflection = reflection?.let(safe),
        quotedContent = quotedContent?.let(safe),
        translations = translations.mapValues { safe(it.value) },
        imageUrls = imageUrls.filterNot(VerificationPrivacy::sensitive),
        citationUrls = citationUrls.filterNot(VerificationPrivacy::sensitive),
        ragCitations = ragCitations.map { it.copy(docTitle = safe(it.docTitle), snippet = safe(it.snippet)) },
        attachments = attachments.map { it.copy(name = safe(it.name), extractedText = it.extractedText?.let(safe)) },
        reasoningReceiptJson = reasoningReceiptJson?.takeUnless(VerificationPrivacy::sensitive),
        toolCalls = toolCalls?.map { call ->
            call.copy(arguments = checkedArguments(call.arguments))
        },
        toolCallInfo = toolCallInfo?.let { it.copy(arguments = checkedArguments(it.arguments), result = safe(it.result)) },
        userBubbles = userBubbles.map { it.copy(content = safe(it.content)) },
        callReceipt = callReceipt?.let { receipt ->
            receipt.copy(
                turns = receipt.turns.map { it.copy(text = safe(it.text)) },
                outputs = receipt.outputs.map { it.copy(title = safe(it.title), items = it.items.map(safe)) },
                summary = receipt.summary?.let(safe),
            )
        },
    )
    return if (projected == this) this else projected
}

// Keep unrelated JSON fields and the shape of prior tool requests whenever the arguments are decodable.
private fun checkedArguments(raw: String): String {
    if (!VerificationPrivacy.sensitive(raw)) return raw
    val parsed = runCatching { AppJson.parseToJsonElement(raw) }.getOrNull() ?: return "{}"
    fun project(item: JsonElement): JsonElement = when (item) {
        is JsonObject -> JsonObject(item.mapValues { (key, value) ->
            if (value is JsonPrimitive && VerificationPrivacy.sensitive("$key=123456")) {
                JsonPrimitive(VerificationPrivacy.HIDDEN)
            } else {
                project(value)
            }
        })
        is JsonArray -> JsonArray(item.map { project(it) })
        is JsonPrimitive -> if (item.isString) JsonPrimitive(VerificationPrivacy.readable(item.content)) else item
    }
    return project(parsed).toString().takeUnless(VerificationPrivacy::sensitive) ?: "{}"
}
