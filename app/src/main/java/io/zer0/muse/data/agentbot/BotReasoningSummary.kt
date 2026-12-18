package io.zer0.muse.data.agentbot

import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.data.ReplyReasoningReceipt
import io.zer0.muse.transformer.InternalMarkupSanitizer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal object BotReasoningSummary {
    private const val SUMMARY = "agentPublicReasoningSummary"

    fun clean(text: String): String = InternalMarkupSanitizer.stripForDisplay(text)

    // The request receipt is extensible and already follows the reply through publication and restore.
    fun encode(receipt: ReplyReasoningReceipt?, summary: String): String? {
        if (summary.isBlank()) return receipt?.encode()
        val request = receipt?.let { AppJson.encodeToJsonElement(ReplyReasoningReceipt.serializer(), it) as? JsonObject }
        return JsonObject(request.orEmpty() + (SUMMARY to JsonPrimitive(summary))).toString()
    }

    fun read(raw: String?): String = (decode(raw)?.get(SUMMARY) as? JsonPrimitive)
        ?.takeIf { it.isString }?.content?.let(::clean).orEmpty()

    fun requestReceipt(raw: String): String? {
        val entry = decode(raw)
        return raw.takeUnless { entry?.keys == setOf(SUMMARY) }
    }

    private fun decode(raw: String?): JsonObject? = raw?.let {
        try {
            AppJson.parseToJsonElement(it) as? JsonObject
        } catch (_: SerializationException) {
            Logger.w("BotReasoningSummary", "Invalid reply metadata cannot establish summary visibility")
            null
        }
    }
}
