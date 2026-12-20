package io.zer0.muse.tools

import io.zer0.common.AppJson
import io.zer0.common.VerificationPrivacy
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

/**
 * Boundary for values that are safe to retain in tool cards, audit tables, and recovery files.
 *
 * The in-memory tool loop still receives the original arguments/results. Only persistence and
 * diagnostics use this policy, so a current request keeps its protocol semantics while a later
 * history view does not become a secret store.
 */
internal object ToolDataPrivacy {
    private const val REDACTED = "[REDACTED]"

    private val sensitiveArgumentTools = setOf(
        "browser_type",
        "clipboard_write",
        "input_inject",
        "screen_input",
        "virtual_screen_input",
        "settings_put",
        "send_sms",
        "send_email",
    ) + MemoryActions.all

    private val sensitiveResultTools = setOf(
        "clipboard_read",
        "generate_password",
        "settings_get",
        "get_recent_notifications",
        "phone_context",
        "get_contacts_list",
        "calendar_today",
        "logcat_tail",
    ) + MemoryActions.all

    private val sensitiveKeyPattern = Regex(
        """(?i)(api[_-]?key|access[_-]?token|refresh[_-]?token|authorization|cookie|password|passwd|secret|""" +
            """private[_-]?key|jwt|pin|webhook|token|otp|passcode|verification[_-]?code|验证码)""",
    )
    private val sensitiveTextKeys = setOf("text", "content", "input", "body", "value")
    private val memoryFields =
        setOf("query", "keyword", "match", "tags", "rule", "source", "expected_rule", "source_quote", "seed", "category")

    internal fun isSensitiveFieldLabel(label: String): Boolean = sensitiveKeyPattern.matches(label.trim().replace(' ', '_'))

    private const val REJECTED = """{"invalid_mcp_arguments":true}"""

    internal fun rejectsArguments(name: String, raw: String): Boolean {
        if (raw == REJECTED || VerificationPrivacy.refuseTool(raw) ||
            io.zer0.muse.mcp.McpLoginPolicy.protectedArguments(name, raw)
        ) {
            return true
        }
        if (name == "notify" && parsedArguments(raw)?.let(::protectedNotification) == true) return true
        if ('\\' !in raw) return false
        val decoded = runCatching { AppJson.parseToJsonElement(raw) }.getOrNull()?.toString() ?: return true
        return VerificationPrivacy.refuseTool(decoded) || io.zer0.muse.mcp.McpLoginPolicy.protectedArguments(name, decoded)
    }

    internal fun forDispatch(call: io.zer0.ai.core.ToolCall): io.zer0.ai.core.ToolCall =
        if (rejectsArguments(call.name.trim(), call.arguments)) call.copy(arguments = REJECTED) else call

    fun safeArgumentsForPersistence(toolName: String, arguments: String): String {
        if (toolName == "notify") {
            val payload = parsedArguments(arguments)
            if (payload is JsonObject && protectedNotification(payload)) {
                val projected = JsonObject(payload.mapValues { (key, value) ->
                    if (key == "title" || key == "body") JsonPrimitive(REDACTED) else redactJson(toolName, value, key)
                })
                return VerificationPrivacy.readableDiagnostic(projected.toString())
            }
        }
        val protected = toolName.startsWith("mcp_") && rejectsArguments(toolName, arguments)
        if (arguments == REJECTED || protected || VerificationPrivacy.containsChallenge(arguments) ||
            io.zer0.muse.mcp.McpLoginPolicy.protectedArguments(toolName, arguments)
        ) {
            return REDACTED
        }
        val parsed = parsedArguments(arguments)
            ?: return "[REDACTED malformed arguments length=${arguments.length}]"
        return redactText(redactJson(toolName, parsed, parentKey = null).toString())
    }

    private fun parsedArguments(raw: String): JsonElement? =
        runCatching { AppJson.parseToJsonElement(raw) }.getOrNull()

    private fun protectedNotification(args: JsonElement): Boolean {
        val payload = args as? JsonObject ?: return false
        val title = (payload["title"] as? JsonPrimitive)?.content.orEmpty().trim()
        val body = (payload["body"] as? JsonPrimitive)?.content.orEmpty().trim()
        return NotifyTool.protectedContent(title, body)
    }

    fun safeArgumentsForPreview(toolName: String, arguments: String, maxChars: Int = 200): String =
        safeArgumentsForPersistence(toolName, arguments).take(maxChars)

    fun safeResultForPersistence(toolName: String, result: String): String {
        if (toolName.startsWith("mcp_") && io.zer0.muse.mcp.McpLoginPolicy.sensitiveResult(result)) return REDACTED
        if (toolName in sensitiveResultTools) {
            return "[tool result omitted from persisted history: ${result.length} chars]"
        }
        return redactText(result)
    }

    private fun redactJson(toolName: String, element: JsonElement, parentKey: String?): JsonElement = when (element) {
        is JsonObject -> buildJsonObject {
            element.forEach { (key, value) ->
                val normalized = key.lowercase().replace("-", "_")
                val redact = sensitiveKeyPattern.containsMatchIn(normalized) ||
                    (toolName in MemoryActions.all && normalized in memoryFields) ||
                    (toolName in sensitiveArgumentTools && normalized in sensitiveTextKeys)
                put(key, if (redact) JsonPrimitive(REDACTED) else redactJson(toolName, value, key))
            }
        }
        is JsonArray -> buildJsonArray {
            element.forEach { add(redactJson(toolName, it, parentKey)) }
        }
        is JsonPrimitive -> {
            if (toolName in sensitiveArgumentTools && parentKey != null &&
                parentKey.lowercase().replace("-", "_") in sensitiveTextKeys
            ) {
                JsonPrimitive(REDACTED)
            } else {
                element
            }
        }
        else -> element
    }

    private const val RESULT_CREDENTIAL_FIELDS =
        "(?:x[_-]?)?(?:api[_-]?key|(?:access|refresh|id)[_-]?token|client[_-]?secret|authorization|" +
            "cookie|password|passwd|secret|private[_-]?key|jwt|pin|webhook|token)"
    private val resultCredentialField = Regex("(?i)$RESULT_CREDENTIAL_FIELDS")
    private val quotedCredential = Regex(
        """(?i)("$RESULT_CREDENTIAL_FIELDS"\s*:\s*)(?:"(?:[^"\\]++|\\.)*+"|[0-9]+)""",
    )
    private val queryCredential = Regex("""(?i)([?&](?:$RESULT_CREDENTIAL_FIELDS)=)[^&#\s"'<>]+""")
    private val authorizationHeader = Regex(
        """(?im)(\b(?:proxy-)?authorization\s*[:=]\s*)(?:bearer|basic)\s+[^\s,;"']+""",
    )
    private val cookieHeader = Regex("""(?im)^(\s*(?:set-)?cookie\s*:\s*)[^\r\n]+""")

    internal fun redactText(text: String): String = VerificationPrivacy.readableDiagnostic(
        text,
        credentialField = resultCredentialField::matches,
        scrubText = ::redactTransportCredentials,
    )

    private fun redactTransportCredentials(text: String): String {
        var value = quotedCredential.replace(text) { "${it.groupValues[1]}\"$REDACTED\"" }
        value = authorizationHeader.replace(value) { "${it.groupValues[1]}$REDACTED" }
        value = cookieHeader.replace(value) { "${it.groupValues[1]}$REDACTED" }
        value = queryCredential.replace(value) { "${it.groupValues[1]}$REDACTED" }
        value = Regex(
            """(?i)(?<![\w#-])(api[\s_-]?key|access[\s_-]?token|refresh[\s_-]?token|authorization|cookie|password|passwd|secret|private[\s_-]?key|jwt|pin|webhook|token)(?:\s*[:=]\s*|[ \t]+)["']?[A-Za-z0-9._~+/=-]{6,}""",
        ).replace(value) { "${it.groupValues[1]}=$REDACTED" }
        value = Regex("""(?i)\b(?:sk|rk|pk|ak)-[A-Za-z0-9][A-Za-z0-9._-]{5,}\b""")
            .replace(value, REDACTED)
        value = Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]{8,}\b""")
            .replace(value, "Bearer $REDACTED")
        return value
    }
}
