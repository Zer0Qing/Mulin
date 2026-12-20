package io.zer0.muse.mcp

import io.zer0.common.AppJson
import io.zer0.common.VerificationPrivacy
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response

internal enum class McpAccess { REGISTER, LOGIN, STEP_UP, REFUSED, MANUAL, LOCAL, EXTERNAL, RECHECK, UNKNOWN }

/** Parsed locally. Never serialize an elicitation URL, its query or a server-supplied message. */
internal class McpExternalPage(val id: String, val url: String, val authority: String)

internal object McpLoginPolicy {
    const val REDIRECT = "io.zer0.muse://oauth/callback"
    const val WAIT_MS = 180_000L
    const val UNKNOWN = "MCP tool outcome unknown. Verify external effects before retrying."
    private val scopeName = Regex("[A-Za-z0-9._:/-]{1,96}")
    private val secret = Regex(
        """(?i)(?:\bBearer\s+|(?:access[_-]?token|refresh[_-]?token|api[_-]?key|password|authorization|cookie|otp|passcode|code_verifier|client_secret|auth_code|authorization_code|verification_code|headers_json|token|验证码|授权码|密码)["'\s]*[:=]|https?://[^\s"]*[?#@]|<\s*(?:html|form|input)\b)""",
    )

    private val credentialKey = Regex(
        """(?i)(?:access[_-]?token|refresh[_-]?token|id[_-]?token|api[_-]?key|client[_-]?secret|authorization|cookie|""" +
            """password|otp|passcode|code_verifier|auth_code|authorization_code|verification_code|headers_json|token|验证码|授权码|密码)""",
    )
    private val serverId = Regex("[A-Za-z0-9_-]{1,64}")
    private val loginArguments = Regex("""\s*\{\s*(?:"server_id"\s*:\s*"[A-Za-z0-9_-]{1,64}"\s*)?\}\s*""")
    private val verification = Regex(
        """(?iu)(?:验证码|校验码|短信码|动态(?:口令|码)|授权码|一次性(?:密码|口令|代码)|密码|""" +
            """認証コード|確認コード|인증\s*코드|код\s+(?:подтверждения|доступа)|c[oó]digo\s+de\s+(?:verifica[cç][aã]o|verificación)|""" +
            """(?<![\p{L}\d])(?:[st]?otp|passcode|password|(?:one[\s_-]*time|verification|security|authentication|authorization|login|sign[\s_-]*in|""" +
            """confirm(?:ation)?|sms|mfa|2fa)[\s_-]*(?:password|pin|code)|auth[\s_-]*code)(?![\p{L}]))""",
    )

    fun validLoginArguments(args: JsonObject): Boolean {
        if (args.isEmpty()) return true
        val id = args["server_id"] as? JsonPrimitive ?: return false
        return args.size == 1 && id.isString && serverId.matches(id.content)
    }

    private fun flagged(value: String): Boolean =
        secret.containsMatchIn(value) || verification.containsMatchIn(value) || VerificationPrivacy.sensitive(value)

    fun sensitive(value: String): Boolean = sensitiveResult(value)

    fun sensitiveResult(value: String): Boolean = inspectText(value, 0)

    // Each embedded JSON string consumes one level. Ordinary prose is never reparsed.
    private fun inspectText(value: String, depth: Int): Boolean {
        if (flagged(value)) return true
        val text = value.trim()
        if (text.isEmpty() || text.first() !in "{[\"") return false
        if (depth > 12) return true
        val decoded = runCatching { AppJson.parseToJsonElement(text) }.getOrNull()
        if (decoded != null) return inspect(decoded, depth + 1)
        // The formatter joins separate content blocks with a newline, not a JSON array.
        if ('\n' in text) return text.lineSequence().any { inspectText(it, depth + 1) }
        return !text.startsWith("[MCP ") && text != "[REDACTED]"
    }

    private fun inspect(node: JsonElement, depth: Int): Boolean {
        if (depth > 12) return true
        return when (node) {
            is JsonObject -> node.any { (key, child) ->
                credentialKey.matches(key) || flagged(key) || inspect(child, depth + 1)
            }
            is JsonArray -> node.any { inspect(it, depth + 1) }
            is JsonPrimitive -> node.isString && inspectText(node.content, depth)
        }
    }

    fun protectedArguments(name: String, raw: String): Boolean =
        if (name == "mcp_login") !loginArguments.matches(raw) else name.startsWith("mcp_") && sensitiveResult(raw)

    fun resource(raw: String): String? {
        val url = raw.toHttpUrlOrNull() ?: return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) return null
        if (raw.any { it <= ' ' || it == '\\' } || '@' in raw.substringAfter("://").substringBefore('/')) return null
        return url.toString()
    }

    fun sameOrigin(first: String, second: String): Boolean {
        val a = first.toHttpUrlOrNull() ?: return false
        val b = second.toHttpUrlOrNull() ?: return false
        return a.scheme == b.scheme && a.host == b.host && a.port == b.port
    }

    fun scopes(raw: String): String? {
        if (raw.isEmpty()) return ""
        val values = raw.split(' ')
        if (values.size > 24 || !values.all(scopeName::matches)) return null
        return values.distinct().joinToString(" ")
    }

    fun sameScopes(first: String, second: String): Boolean =
        scopes(first) != null && scopes(second) != null && first.split(' ').toSet() == second.split(' ').toSet()

    // Use the HTTP parser so quoted descriptions and a second auth scheme cannot inject scope.
    fun challenge(header: String?): Map<String?, String>? {
        if (header.isNullOrBlank() || header.length > 4096) return null
        if (header.count { it == '"' } % 2 != 0 || header.trimEnd().endsWith(',')) return null
        return runCatching {
            Response.Builder().request(Request.Builder().url("https://invalid.example/").build())
                .protocol(Protocol.HTTP_1_1).code(401).message("")
                .header("WWW-Authenticate", header).build().challenges()
                .singleOrNull { it.scheme.equals("Bearer", true) }?.authParams
                ?.takeUnless { null in it }
        }.getOrNull()
    }

    fun classify(config: McpServerConfig, code: Int, header: String?): McpAccess {
        if (config.transportType == McpTransportType.STDIO) return McpAccess.LOCAL
        val fields = challenge(header)
        val step = code == 403 && fields?.get("error") == "insufficient_scope" &&
            !fields["scope"]?.let(::scopes).isNullOrBlank()
        if (code != 401 && !step) return McpAccess.REFUSED
        if (config.feishuAuth.enabled || config.authToken.isNotBlank() ||
            config.headers.keys.any { it.contains(Regex("(?i)auth|key|token|cookie|secret")) } ||
            fields?.get("scope")?.let { scopes(it) == null } == true ||
            (!header.isNullOrBlank() && fields == null)
        ) return McpAccess.MANUAL
        return if (step) McpAccess.STEP_UP else McpAccess.LOGIN
    }

    fun pages(error: JsonObject): List<McpExternalPage>? {
        if (error["code"] != JsonPrimitive(-32042)) return null
        val items = (error["data"] as? JsonObject)?.get("elicitations") as? JsonArray ?: return null
        if (items.size !in 1..4) return null
        val pages = items.map { page(it as? JsonObject ?: return null) ?: return null }
        return pages.takeIf { it.distinctBy(McpExternalPage::id).size == it.size }
    }

    fun page(params: JsonObject): McpExternalPage? {
        fun string(key: String) = (params[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (string("mode") != "url" || string("message").isNullOrBlank()) return null
        val id = string("elicitationId")?.takeIf { it.matches(Regex("[a-zA-Z0-9._:-]{1,128}")) } ?: return null
        val raw = string("url") ?: return null
        if (raw.length > 4096 || !raw.startsWith("https://") || raw.any { it !in '!'..'~' || it == '\\' }) return null
        val url = raw.toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null ||
            '@' in raw.substringAfter("://").substringBefore('/') || url.host.endsWith('.') ||
            '.' !in url.host || url.host.split('.').any { it.startsWith("xn--") } || url.host.last().isDigit() || url.host.endsWith(".local") || url.host.endsWith(".localhost")
        ) return null
        return McpExternalPage(id, url.toString(), url.toUri().rawAuthority)
    }
}
