package io.zer0.muse.tools

import io.zer0.muse.mcp.McpToolCallResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext

/**
 * Shared interpretation of a returned tool receipt.
 *
 * Only host-owned markers and recognized top-level receipt fields can change the meaning of a
 * result. Nested arbitrary payloads are treated as user content rather than metadata.
 */
internal object ToolResultSemantics {
    enum class Verdict { IGNORED, CONFIRMED, UNKNOWN, NOT_DISPATCHED }

    private val explicitUnknownPrefixes = listOf(
        ToolResultJudge.UNKNOWN_OUTCOME_PREFIX,
        "[超时]",
        "[中断]",
        "[取消]",
    )
    private val plainUnknown = Regex(
        """^\s*(?:HTTP(?:/\S+)?\s+429\b|429\s+Too\s+Many\s+Requests\b|""" +
            """(?:MCP tool )?(?:outcome|result)\s+(?:unknown|unconfirmed)\b|unconfirmed\b|unverified\b|unknown\b|""" +
            """结果未知|待核实|待核實|尚未确认|尚未確認|未确认|未確認|状态不明|狀態不明)""",
        RegexOption.IGNORE_CASE,
    )
    private val successStates = setOf(
        "ok", "success", "successful", "succeeded", "complete", "completed", "done", "confirmed", "verified",
        "sent", "applied", "executed", "200", "201", "204",
    )
    private val unknownStates = setOf(
        "unknown", "outcomeunknown", "resultunknown", "resultunconfirmed", "unconfirmed", "notconfirmed",
        "unverified", "uncertain", "indeterminate", "inconclusive", "needsverification", "verificationrequired",
        "verifyrequired", "conflict", "conflicting", "contradiction", "contradictory", "ambiguous", "ambiguity",
        "pending", "accepted", "submitted", "202", "inprogress", "incomplete", "partial", "timeout", "timedout", "cancelled", "canceled", "aborted",
        "interrupted", "error", "failed", "failure", "denied", "rejected", "blocked", "refused", "stale", "skipped",
        "notdispatched", "notsent", "unsent",
    )
    private val explicitUnknownStates = setOf(
        "unknown", "outcomeunknown", "resultunknown", "resultunconfirmed", "unconfirmed", "notconfirmed",
        "unverified", "uncertain", "indeterminate", "inconclusive", "needsverification", "verificationrequired",
        "verifyrequired", "conflict", "conflicting", "contradiction", "contradictory", "ambiguous", "ambiguity",
        "pending", "accepted", "submitted", "202", "inprogress", "incomplete", "partial", "timeout", "timedout", "cancelled", "canceled", "aborted",
        "interrupted", "notdispatched", "notsent", "unsent",
    )
    private val failureStates = setOf(
        "error", "failed", "failure", "denied", "rejected", "blocked", "refused", "stale", "skipped",
    )
    private val explicitErrorText = Regex(
        """unknown|unconfirmed|unverified|uncertain|indeterminate|inconclusive|pending|incomplete|timeout|timedout|conflict|ambiguous|结果未知|待核实|待核實|尚未确认|尚未確認|未确认|未確認|状态不明|狀態不明""",
        RegexOption.IGNORE_CASE,
    )
    private val statusKeys = setOf("status", "outcome", "state", "resultstatus", "resultstate", "completionstatus", "receiptstatus")
    private val positiveBooleanKeys = setOf("ok", "success", "successful", "succeeded", "complete", "completed", "done", "confirmed", "verified")
    private val unknownBooleanKeys = setOf(
        "unknown", "outcomeunknown", "resultunknown", "resultunconfirmed", "unconfirmed", "notconfirmed", "unverified",
        "uncertain", "indeterminate", "inconclusive", "needsverification", "verificationrequired", "verifyrequired",
        "conflict", "conflicting", "contradiction", "contradictory", "ambiguous", "ambiguity", "timedout", "timeout",
        "cancelled", "canceled", "aborted", "interrupted", "partial", "pending",
    )
    private val errorKeys = setOf("error", "errors", "iserror", "failed", "failure")
    private val dispatchedKeys = setOf("dispatched", "sent", "submitted")
    private val notDispatchedKeys = setOf("notdispatched", "notsent", "unsent")
    private val envelopeKeys = setOf("result", "receipt")
    private val falseWords = setOf("false", "0", "no", "n", "off", "null", "none", "nil", "")
    private val trueWords = setOf("true", "1", "yes", "y", "on", "ok", "success", "succeeded", "confirmed", "verified")

    internal fun postExecution(result: String, structured: Boolean): Verdict {
        val text = result.trim()
        if (text.isEmpty()) return Verdict.UNKNOWN
        val afterError = stripErrorPrefix(text)
        if (explicitHostUnknown(afterError) || plainUnknown.containsMatchIn(afterError)) return Verdict.UNKNOWN
        if (!structured || !looksStructured(text)) {
            return if (ToolResultJudge.isSuccess(text)) Verdict.IGNORED else Verdict.UNKNOWN
        }
        val element = runCatching { Json.parseToJsonElement(text) }.getOrNull() ?: return Verdict.UNKNOWN
        return classifyRoot(element)
    }

    fun providerReceipt(metadata: JsonElement?): Verdict =
        if (metadata is JsonObject) classifyObject(metadata, 0) else Verdict.IGNORED

    fun localReceipt(details: Map<String, Any?>): Verdict {
        val fields = details.mapNotNull { (key, value) ->
            val field = when (value) {
                is Boolean -> JsonPrimitive(value)
                is Number -> JsonPrimitive(value)
                is String -> JsonPrimitive(value)
                else -> return@mapNotNull null
            }
            key to field
        }.toMap()
        return if (fields.isEmpty()) Verdict.IGNORED else providerReceipt(JsonObject(fields))
    }

    internal class Capture(val toolName: String) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Capture>

        var provider: Verdict? = null
        var outcome: Verdict? = null
    }

    suspend fun recordProviderReceipt(toolName: String, metadata: JsonElement?) {
        currentCoroutineContext()[Capture]?.takeIf { it.toolName == toolName }?.provider = providerReceipt(metadata)
    }

    /** Host-owned preflight proof. Provider text and JSON are never mapped to this verdict. */
    suspend fun recordNotDispatched(toolName: String) {
        currentCoroutineContext()[Capture]?.takeIf { it.toolName == toolName }?.provider = Verdict.NOT_DISPATCHED
    }

    /** Called with the decoded response of the current MCP request, before presentation. */
    suspend fun recordMcpReceipt(toolName: String, result: McpToolCallResult) {
        val capture = currentCoroutineContext()[Capture]?.takeIf { it.toolName == toolName } ?: return
        capture.provider = mcpReceipt(result)
    }

    private fun mcpReceipt(result: McpToolCallResult): Verdict {
        if (result.isError) return Verdict.UNKNOWN
        val structured = result.structuredContent
        if (structured != null && classifyRoot(structured) == Verdict.UNKNOWN) return Verdict.UNKNOWN
        var hasPayload = when (structured) {
            null, JsonNull -> false
            is JsonPrimitive -> structured.content.isNotBlank()
            else -> true
        }
        for (entry in result.content) {
            val block = entry as? JsonObject ?: continue
            when (block.textField("type")) {
                "text" -> {
                    val text = block.textField("text")?.takeIf(String::isNotBlank) ?: continue
                    if (postExecution(text, structured = true) == Verdict.UNKNOWN) return Verdict.UNKNOWN
                    hasPayload = true
                }
                "image", "audio" -> if (block.textField("mimeType")?.isNotBlank() == true &&
                    block.textField("data")?.isNotBlank() == true
                ) hasPayload = true
                "resource_link" -> if (block.textField("uri")?.isNotBlank() == true) hasPayload = true
                "resource" -> if ((block["resource"] as? JsonObject)?.textField("uri")?.isNotBlank() == true) {
                    hasPayload = true
                }
            }
        }
        // The matched, non-error RPC response supplies the receipt. Its payload is evidence of
        // returned data, while a display placeholder cannot establish that the tool returned data.
        return if (hasPayload) Verdict.CONFIRMED else Verdict.UNKNOWN
    }

    private fun JsonObject.textField(name: String): String? =
        (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

    fun explicitlyUnknown(result: String, structured: Boolean): Boolean {
        val text = result.trim()
        if (text.isEmpty()) return structured
        val afterError = stripErrorPrefix(text)
        if (explicitHostUnknown(afterError) || plainUnknown.containsMatchIn(afterError)) return true
        if (!structured || !looksStructured(text)) return false
        val element = runCatching { Json.parseToJsonElement(text) }.getOrNull() ?: return false
        return explicitUnknownIn(element, 0)
    }

    private fun stripErrorPrefix(text: String): String =
        if (text.startsWith("Error:", ignoreCase = true)) text.substringAfter(':').trimStart() else text

    private fun explicitHostUnknown(text: String): Boolean =
        explicitUnknownPrefixes.any { text.startsWith(it) }

    private fun looksStructured(text: String): Boolean =
        text.startsWith("{") || text.startsWith("[")

    private fun classifyRoot(element: JsonElement): Verdict = when (element) {
        is JsonObject -> classifyObject(element, 0)
        is JsonArray -> {
            if (element.isEmpty()) {
                Verdict.UNKNOWN
            } else {
                val verdicts = element.map { if (it is JsonObject) classifyObject(it, 0) else Verdict.IGNORED }
                when {
                    verdicts.any { it == Verdict.UNKNOWN } -> Verdict.UNKNOWN
                    verdicts.any { it == Verdict.CONFIRMED } -> Verdict.CONFIRMED
                    else -> Verdict.IGNORED
                }
            }
        }
        else -> Verdict.IGNORED
    }

    private fun explicitUnknownIn(element: JsonElement, depth: Int): Boolean = when (element) {
        is JsonObject -> {
            if (element.isEmpty()) return true
            var positive = false
            var negative = false
            var explicit = false
            for ((rawKey, field) in element) {
                val key = normalize(rawKey)
                when {
                    key in statusKeys -> when (statusKind(field)) {
                        Verdict.CONFIRMED -> positive = true
                        Verdict.UNKNOWN -> explicit = true
                        else -> if (statusWord(field) in failureStates) negative = true
                    }
                    key in positiveBooleanKeys -> when (flagValue(field)) {
                        true -> positive = true
                        false -> negative = true
                        null -> Unit
                    }
                    key in unknownBooleanKeys -> if (flagValue(field) == true) explicit = true
                    key in errorKeys -> if (hasError(field)) {
                        if (errorMatchesExplicit(field)) explicit = true else negative = true
                    }
                    key in envelopeKeys && depth < 3 ->
                        if (explicitUnknownIn(field, depth + 1)) explicit = true
                }
            }
            explicit || positive && negative
        }
        is JsonArray -> element.isEmpty() || element.any { explicitUnknownIn(it, depth) }
        else -> false
    }

    private fun statusKind(value: JsonElement): Verdict {
        if (value !is JsonPrimitive || !value.isString) return Verdict.IGNORED
        val word = normalizeValue(value.content)
        return when {
            word in successStates -> Verdict.CONFIRMED
            word in explicitUnknownStates -> Verdict.UNKNOWN
            else -> Verdict.IGNORED
        }
    }

    private fun statusWord(value: JsonElement): String =
        if (value is JsonPrimitive && value.isString) normalizeValue(value.content) else ""

    private fun flagValue(value: JsonElement): Boolean? {
        if (value !is JsonPrimitive) return null
        return when {
            value.booleanOrNull != null -> value.booleanOrNull
            value.isString -> when (normalizeValue(value.content)) {
                in trueWords -> true
                in falseWords -> false
                else -> null
            }
            else -> value.content.toIntOrNull()?.let { it != 0 }
        }
    }

    private fun hasError(value: JsonElement): Boolean = when (value) {
        is JsonNull -> false
        is JsonPrimitive -> when {
            value.isString -> normalizeValue(value.content) !in falseWords
            value.booleanOrNull == false -> false
            value.content.trim() in setOf("0", "0.0") -> false
            else -> true
        }
        else -> true
    }

    private fun errorMatchesExplicit(value: JsonElement): Boolean {
        val text = when (value) {
            is JsonPrimitive -> value.content
            else -> value.toString()
        }
        return explicitErrorText.containsMatchIn(text)
    }

    private fun classifyObject(value: JsonObject, depth: Int): Verdict {
        if (value.isEmpty()) return Verdict.UNKNOWN
        var confirmed = false
        var unknown = false
        for ((rawKey, field) in value) {
            val key = normalize(rawKey)
            val verdict = when {
                key in statusKeys -> classifyStatus(field)
                key in positiveBooleanKeys -> classifyPositiveFlag(field)
                key in unknownBooleanKeys -> classifyUnknownFlag(field)
                key in errorKeys -> classifyError(field)
                key in dispatchedKeys -> if (flagValue(field) == false) Verdict.UNKNOWN else Verdict.IGNORED
                key in notDispatchedKeys -> classifyNotDispatched(field)
                key in envelopeKeys && depth < 3 -> classifyEnvelope(field, depth + 1)
                else -> Verdict.IGNORED
            }
            if (verdict == Verdict.UNKNOWN) unknown = true
            if (verdict == Verdict.CONFIRMED) confirmed = true
        }
        return when {
            unknown -> Verdict.UNKNOWN
            confirmed -> Verdict.CONFIRMED
            else -> Verdict.IGNORED
        }
    }

    private fun classifyEnvelope(value: JsonElement, depth: Int): Verdict = when (value) {
        is JsonObject -> classifyObject(value, depth)
        is JsonArray -> {
            if (value.isEmpty()) {
                Verdict.UNKNOWN
            } else {
                val verdicts = value.map { if (it is JsonObject) classifyObject(it, depth) else Verdict.IGNORED }
                when {
                    verdicts.any { it == Verdict.UNKNOWN } -> Verdict.UNKNOWN
                    verdicts.any { it == Verdict.CONFIRMED } -> Verdict.CONFIRMED
                    else -> Verdict.IGNORED
                }
            }
        }
        else -> Verdict.IGNORED
    }

    private fun classifyStatus(value: JsonElement): Verdict = when (value) {
        is JsonNull -> Verdict.IGNORED
        is JsonPrimitive -> when {
            value.isString -> classifyStateWord(value.content)
            value.booleanOrNull != null -> if (value.booleanOrNull == true) Verdict.CONFIRMED else Verdict.UNKNOWN
            else -> value.content.toIntOrNull()?.let { code ->
                when (code) {
                    200, 201, 204 -> Verdict.CONFIRMED
                    in 400..599, 0, 202 -> Verdict.UNKNOWN
                    else -> Verdict.IGNORED
                }
            } ?: Verdict.IGNORED
        }
        else -> Verdict.IGNORED
    }

    private fun classifyStateWord(raw: String): Verdict {
        val word = normalizeValue(raw)
        return when {
            word in successStates -> Verdict.CONFIRMED
            word in unknownStates -> Verdict.UNKNOWN
            else -> Verdict.IGNORED
        }
    }

    private fun classifyPositiveFlag(value: JsonElement): Verdict = when (value) {
        is JsonNull -> Verdict.IGNORED
        is JsonPrimitive -> when {
            value.isString -> when (normalizeValue(value.content)) {
                in trueWords -> Verdict.CONFIRMED
                in falseWords -> Verdict.UNKNOWN
                else -> Verdict.UNKNOWN
            }
            value.booleanOrNull == true -> Verdict.CONFIRMED
            value.booleanOrNull == false -> Verdict.UNKNOWN
            else -> if (value.content == "1") Verdict.CONFIRMED else Verdict.UNKNOWN
        }
        else -> Verdict.IGNORED
    }

    private fun classifyUnknownFlag(value: JsonElement): Verdict = when (value) {
        is JsonNull -> Verdict.IGNORED
        is JsonPrimitive -> when {
            value.isString -> if (normalizeValue(value.content) in falseWords) Verdict.IGNORED else Verdict.UNKNOWN
            value.booleanOrNull == true -> Verdict.UNKNOWN
            value.booleanOrNull == false -> Verdict.IGNORED
            else -> if (value.content.toIntOrNull() == 0) Verdict.IGNORED else Verdict.UNKNOWN
        }
        else -> Verdict.UNKNOWN
    }

    private fun classifyError(value: JsonElement): Verdict = when (value) {
        is JsonNull -> Verdict.IGNORED
        is JsonPrimitive -> when {
            value.isString -> if (normalizeValue(value.content) in falseWords) Verdict.IGNORED else Verdict.UNKNOWN
            value.booleanOrNull == false -> Verdict.IGNORED
            value.booleanOrNull == true -> Verdict.UNKNOWN
            value.content.trim() in setOf("0", "0.0") -> Verdict.IGNORED
            else -> Verdict.UNKNOWN
        }
        else -> Verdict.UNKNOWN
    }

    private fun classifyNotDispatched(value: JsonElement): Verdict = when (value) {
        is JsonNull -> Verdict.IGNORED
        is JsonPrimitive -> when {
            value.booleanOrNull == false -> Verdict.IGNORED
            value.booleanOrNull == true -> Verdict.UNKNOWN
            value.isString && normalizeValue(value.content) in falseWords -> Verdict.IGNORED
            value.isString && normalizeValue(value.content) in trueWords -> Verdict.UNKNOWN
            else -> Verdict.IGNORED
        }
        else -> Verdict.IGNORED
    }

    private fun normalize(raw: String): String =
        raw.lowercase().filter(Char::isLetterOrDigit)

    private fun normalizeValue(raw: String): String =
        raw.trim().lowercase().filter { it.isLetterOrDigit() || it == '-' || it == '_' }
            .replace("-", "")
            .replace("_", "")
}
