package io.zer0.muse.tools

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.security.MessageDigest

/** Tracks repeated failures per effective call to inform the model's next decision. */
internal class ToolRetryBudget {
    private val failedCalls = mutableSetOf<Pair<String, String>>()

    fun recordResult(toolName: String, arguments: String, success: Boolean): Boolean {
        if (success && failedCalls.isEmpty()) return false
        val canonicalArguments = runCatching { canonicalToolJson(Json.parseToJsonElement(arguments)).toString() }
            .getOrDefault(arguments)
        val argumentDigest = MessageDigest.getInstance("SHA-256").digest(canonicalArguments.toByteArray())
        val key = toolName to argumentDigest.toHexString()
        if (success) {
            failedCalls.remove(key)
            return false
        }
        return !failedCalls.add(key)
    }
}

internal fun canonicalToolJson(element: JsonElement): JsonElement = when (element) {
    is JsonObject -> JsonObject(element.toSortedMap().mapValues { (_, value) -> canonicalToolJson(value) })
    is JsonArray -> JsonArray(element.map(::canonicalToolJson))
    is JsonPrimitive -> element
}
