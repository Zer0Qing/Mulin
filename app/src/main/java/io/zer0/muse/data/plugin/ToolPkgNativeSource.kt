package io.zer0.muse.data.plugin

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Recognizes the supported direct-call syntax at import. The signed runtime authorizes each operation. */
internal class ToolPkgNativeSource(
    private val packageId: String,
    private val subpackages: List<ToolPkgSubpackage>,
    private val hasMain: Boolean,
) {
    private val pluginId = ToolPkgBundle.pluginId(packageId)
    private val ownedTools = ToolPkgSubpackages(subpackages)

    fun check(module: String, source: String): String {
        if (bridgeNames.none(source::contains) && "\\u" !in source) return source
        val lexer = Lexer(source)
        var previous = Token(Kind.END, "")
        var beforePrevious = previous
        while (true) {
            val token = lexer.next()
            if (token.kind == Kind.END) return lexer.featureSource()
            if (token.kind == Kind.STRING && previous.isPunctuation("[") && beforePrevious.text in globalObjects &&
                decodeString(token.text) == "NativeInterface"
            ) {
                reject(module)
            }
            if (token.kind == Kind.IDENTIFIER || token.kind == Kind.ESCAPED_IDENTIFIER) {
                when (token.text) {
                    "NativeInterface" -> {
                        val method = if (lexer.take(".")) lexer.next() else null
                        if (token.kind != Kind.IDENTIFIER || previous.isPunctuation(".") || previous.text == "new" ||
                            method?.kind != Kind.IDENTIFIER ||
                            !checkCall(method.text, lexer)
                        ) {
                            reject(module, method?.text)
                        }
                        beforePrevious = previous
                        previous = Token(Kind.PUNCTUATION, ")")
                        continue
                    }
                    in rawBridges -> if (lexer.peek().isPunctuation(".") || lexer.peek().isPunctuation("[")) {
                        reject(module)
                    }
                }
            }
            beforePrevious = previous
            previous = token
        }
    }

    private fun checkCall(method: String, lexer: Lexer): Boolean {
        if (!lexer.take("(")) return false
        val count = when (method) {
            "callTool", "callToolAsync", "callToolAsyncStreaming" -> {
                val callbackCount = when (method) {
                    "callTool" -> 0
                    "callToolAsync" -> 1
                    else -> 2
                }
                val callbacks = mutableSetOf<String>()
                repeat(callbackCount) {
                    val id = lexer.string() ?: return false
                    if (!callbackId.matches(id) || !callbacks.add(id) || !lexer.take(",")) return false
                }
                val type = lexer.string()?.takeIf { it.length <= 128 }?.trim() ?: return false
                if (!lexer.take(",")) return false
                val name = lexer.string()?.trim() ?: return false
                if (!toolName.matches(name) || !lexer.take(",")) return false
                val args = lexer.jsonObject() ?: return false
                val local = localTool(type, name)
                val calculator = type in defaultTypes && name in calculatorNames && !local && calculation(args)
                if (!calculator && (callbackCount == 0 || !local)) return false
                0
            }
            "getPluginConfigDir" -> {
                if (lexer.string()?.trim() !in setOf(packageId, pluginId)) return false
                0
            }
            "reportError" -> {
                if (lexer.string() == null || !lexer.take(",") || lexer.string() == null || !lexer.take(",")) return false
                val sign = if (lexer.take("-")) "-" else ""
                val line = lexer.next()
                if (line.kind != Kind.NUMBER || (sign + line.text).toIntOrNull() == null || !lexer.take(",")) return false
                1
            }
            "logInfo", "logError" -> 1
            "logDebug" -> 2
            "registerImageFromBase64", "registerImageFromPath" -> {
                // Only literal values and direct variables can reach the scoped image decoder.
                val arity = if (method == "registerImageFromBase64") 2 else 1
                repeat(arity) { index ->
                    if (index > 0 && !lexer.take(",")) return false
                    val token = lexer.next()
                    if (token.kind != Kind.STRING &&
                        (token.kind != Kind.IDENTIFIER || token.text in bridgeNames || token.text in globalObjects)
                    ) {
                        return false
                    }
                }
                0
            }
            in registrations -> {
                if (!hasMain) return false
                val definition = lexer.jsonObject() ?: return false
                val id = definition.stringValue("id")
                if (id.isNullOrBlank() || id.length > 128) return false
                val target = if (method == "registerToolPkgToolboxUiModule") {
                    !definition.stringValue("screen").isNullOrBlank()
                } else {
                    exportName.matches(definition.stringValue("function").orEmpty())
                }
                if (!target) return false
                0
            }
            else -> return false
        }
        repeat(count) { index ->
            if ((index > 0 && !lexer.take(",")) || lexer.string() == null) return false
        }
        lexer.take(",")
        return lexer.take(")")
    }

    private fun localTool(type: String, name: String): Boolean {
        if (type in defaultTypes) {
            return subpackages.any { sub -> sub.tools.any { it.alias == name } } ||
                subpackages.sumOf { sub -> sub.tools.count { it.name == name } } == 1
        }
        if (type == packageId) return subpackages.any { sub -> sub.tools.any { it.alias == name } }
        return ownedTools.resolve(type, name) != null
    }

    private fun calculation(args: JsonObject): Boolean {
        val expression = args.stringValue("expression")
        return args.size == 1 && !expression.isNullOrBlank() && expression.length <= 512
    }

    private fun reject(module: String, method: String? = null): Nothing =
        ToolPkgFeatures.unsupported("native bridge ($module)" + if (method == null) "" else ": $method")

    private enum class Kind { IDENTIFIER, ESCAPED_IDENTIFIER, STRING, NUMBER, PUNCTUATION, OTHER, END }

    private data class Token(val kind: Kind, val text: String) {
        fun isPunctuation(value: String) = kind == Kind.PUNCTUATION && text == value
    }

    private class Lexer(private val source: String) {
        private var index = 0
        private var held: Token? = null
        private var last: Token? = null
        private val templateBraces = mutableListOf<Int>()
        private var featureText: StringBuilder? = null

        fun featureSource() = featureText?.toString() ?: source

        fun peek(): Token = held ?: read().also { held = it }

        fun next(): Token = peek().also { held = null }

        fun take(value: String): Boolean {
            if (!peek().isPunctuation(value)) return false
            next()
            return true
        }

        fun string(): String? = next().takeIf { it.kind == Kind.STRING }?.text?.let(::decodeString)

        fun jsonObject(): JsonObject? {
            if (peek().kind == Kind.STRING) {
                val value = string()?.takeIf { it.length <= maxJsonChars } ?: return null
                return try {
                    Json.parseToJsonElement(value) as? JsonObject
                } catch (_: SerializationException) {
                    // Malformed JSON is rejected as a native argument, without logging package data.
                    null
                }
            }
            val start = index
            if (next() != Token(Kind.IDENTIFIER, "JSON") || !take(".") ||
                next() != Token(Kind.IDENTIFIER, "stringify") || !take("(")
            ) {
                return null
            }
            val value = literal(0) as? JsonObject ?: return null
            return value.takeIf { take(")") && index - start <= maxJsonChars }
        }

        private fun literal(depth: Int): JsonElement? {
            if (depth > 32) return null
            val token = next()
            return when (token.kind) {
                Kind.STRING -> decodeString(token.text)?.let(::JsonPrimitive)
                Kind.NUMBER -> number(token.text)
                Kind.IDENTIFIER -> when (token.text) {
                    "true" -> JsonPrimitive(true)
                    "false" -> JsonPrimitive(false)
                    "null" -> JsonNull
                    else -> null // Identifiers other than JSON keywords are expressions, which are not accepted here.
                }
                Kind.PUNCTUATION -> when (token.text) {
                    "-" -> next().takeIf { it.kind == Kind.NUMBER }?.let { number("-" + it.text) }
                    "{" -> {
                        val fields = linkedMapOf<String, JsonElement>()
                        if (!sequence("}") {
                                val key = next()
                                val name = when (key.kind) {
                                    Kind.IDENTIFIER -> key.text
                                    Kind.STRING -> decodeString(key.text)
                                    else -> null // Computed keys cannot be resolved safely during import.
                                }
                                if (name == null || name == "__proto__" || name in fields || !take(":")) {
                                    false
                                } else {
                                    literal(depth + 1)?.let { fields[name] = it } != null
                                }
                            }
                        ) {
                            return null
                        }
                        JsonObject(fields)
                    }
                    "[" -> {
                        val items = mutableListOf<JsonElement>()
                        if (!sequence("]") { literal(depth + 1)?.let(items::add) == true }) return null
                        JsonArray(items)
                    }
                    else -> null // Punctuation outside the supported JSON literal grammar is rejected.
                }
                Kind.ESCAPED_IDENTIFIER, Kind.OTHER, Kind.END -> null
            }
        }

        private inline fun sequence(end: String, element: () -> Boolean): Boolean {
            while (!take(end)) {
                if (!element()) return false
                if (!take(",")) return take(end)
            }
            return true
        }

        private fun number(text: String): JsonPrimitive? =
            text.takeIf(jsonNumber::matches)?.toDoubleOrNull()?.takeIf(Double::isFinite)?.let(::JsonPrimitive)

        private fun read(): Token {
            skipTrivia()
            val start = index
            val current = source.getOrNull(index++) ?: return Token(Kind.END, "")
            val token = when {
                current == '\'' || current == '"' -> {
                    skipQuoted(current)
                    maskNativeText(start, index)
                    Token(Kind.STRING, source.substring(start, index))
                }
                current == '`' -> template(start)
                current == '}' && templateBraces.lastOrNull() == 0 -> {
                    templateBraces.removeAt(templateBraces.lastIndex)
                    template(start)
                }
                current == '/' && allowsRegex() -> {
                    if (skipRegex()) Token(Kind.OTHER, "") else Token(Kind.PUNCTUATION, "/")
                }
                current in "+-" && source.getOrNull(index) == current -> {
                    index++
                    Token(Kind.PUNCTUATION, source.substring(start, index))
                }
                current.isJavaIdentifierStart() || current == '\\' && source.getOrNull(index) == 'u' -> identifier(start)
                current in '0'..'9' -> {
                    val match = jsonNumber.matchAt(source, start)
                    if (match != null) index = match.range.last + 1
                    Token(Kind.NUMBER, source.substring(start, index))
                }
                else -> {
                    if (templateBraces.isNotEmpty()) {
                        when (current) {
                            '{' -> templateBraces[templateBraces.lastIndex]++
                            '}' -> templateBraces[templateBraces.lastIndex]--
                        }
                    }
                    Token(Kind.PUNCTUATION, current.toString())
                }
            }
            last = token
            return token
        }

        private fun identifier(start: Int): Token {
            var decoded: StringBuilder? = null
            index = start
            while (index < source.length) {
                val ch = source[index]
                if (ch.isJavaIdentifierPart()) {
                    decoded?.append(ch)
                    index++
                } else if (source.startsWith("\\u", index)) {
                    val escape = unicodeEscape(source, index + 2) ?: break
                    val text = decoded ?: StringBuilder(source.substring(start, index)).also { decoded = it }
                    text.appendCodePoint(escape.first)
                    index = escape.second
                } else {
                    break
                }
            }
            if (index == start) index++
            return if (decoded == null) {
                Token(Kind.IDENTIFIER, source.substring(start, index))
            } else {
                Token(Kind.ESCAPED_IDENTIFIER, decoded.toString())
            }
        }

        private fun skipTrivia() {
            while (index < source.length) {
                val start = index
                when {
                    source[index].isWhitespace() || source[index] == '\uFEFF' -> {
                        index++
                        continue
                    }
                    source.startsWith("//", index) -> while (index < source.length && !lineEnd(source[index])) index++
                    source.startsWith("/*", index) -> {
                        val end = source.indexOf("*/", index + 2)
                        index = if (end < 0) source.length else end + 2
                    }
                    else -> return
                }
                maskNativeText(start, index)
            }
        }

        private fun skipQuoted(quote: Char) {
            while (index < source.length) {
                when (val ch = source[index++]) {
                    quote -> return
                    '\\' -> if (index < source.length && source[index++] == '\r' && source.getOrNull(index) == '\n') index++
                    else -> if (lineEnd(ch)) return
                }
            }
        }

        private fun template(start: Int): Token {
            while (index < source.length) {
                when (source[index++]) {
                    '`' -> break
                    '\\' -> if (index < source.length) index++
                    '$' -> if (source.getOrNull(index) == '{') {
                        maskNativeText(start, index - 1)
                        index++
                        templateBraces += 0
                        return Token(Kind.PUNCTUATION, "{")
                    }
                }
            }
            maskNativeText(start, index)
            return Token(Kind.OTHER, "")
        }

        private fun allowsRegex(): Boolean = last?.let {
            it.kind == Kind.PUNCTUATION && it.text in regexPrefixes ||
                it.kind == Kind.IDENTIFIER && it.text in regexKeywords
        } ?: true

        private fun skipRegex(): Boolean {
            val start = index - 1
            var inClass = false
            while (index < source.length && !lineEnd(source[index])) {
                when (source[index++]) {
                    '\\' -> if (index < source.length && !lineEnd(source[index])) index++
                    '[' -> inClass = true
                    ']' -> inClass = false
                    '/' -> if (!inClass) {
                        while (source.getOrNull(index)?.isJavaIdentifierPart() == true) index++
                        maskNativeText(start, index)
                        return true
                    }
                }
            }
            index = start + 1
            return false
        }

        private fun maskNativeText(start: Int, end: Int) {
            // Capability discovery still reads textual patterns. Ignore examples of native calls in prose.
            val text = source.substring(start, end)
            if ("NativeInterface" !in text) return
            for (match in nativeExample.findAll(text)) {
                val output = featureText ?: StringBuilder(source).also { featureText = it }
                for (offset in match.range) if (!lineEnd(text[offset])) output.setCharAt(start + offset, ' ')
            }
        }
    }

    private companion object {
        const val maxJsonChars = 256 * 1024
        val rawBridges = setOf("Packages", "Kotlin", "Android")
        val globalObjects = setOf("globalThis", "window", "self", "this")
        val bridgeNames = rawBridges + "NativeInterface"
        val defaultTypes = setOf("", "default")
        val calculatorNames = setOf("calculate", "calculator")
        val callbackId = Regex("[a-zA-Z0-9_$-]{1,128}")
        val toolName = Regex("[a-zA-Z_][a-zA-Z0-9_-]{0,63}")
        val exportName = Regex("[a-zA-Z_$][a-zA-Z0-9_$]{0,127}")
        val jsonNumber = Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")
        val nativeExample = Regex("""\bNativeInterface\s*(?:\.\s*([a-zA-Z0-9_$]+)|\[\s*['"][a-zA-Z0-9_$]+['"]\s*])""")
        val regexPrefixes = setOf("(", "[", "{", "=", ":", ",", ";", "!", "?", "+", "-", "*", "/", "%", "&", "|", "^", "~", ">", "<")
        val regexKeywords = setOf("return", "throw", "case", "yield", "await", "typeof", "void", "delete")
        val registrations = setOf(
            "registerToolPkgToolboxUiModule", "registerToolPkgAppLifecycleHook", "registerToolPkgMessageProcessingPlugin",
            "registerToolPkgXmlRenderPlugin", "registerToolPkgInputMenuTogglePlugin", "registerToolPkgChatInputHook",
            "registerToolPkgChatMessageHook", "registerToolPkgChatMessageMenuItem", "registerToolPkgChatRuntimeHook",
            "registerToolPkgToolLifecycleHook",
        )

        fun JsonObject.stringValue(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

        fun lineEnd(ch: Char) = ch == '\n' || ch == '\r' || ch == '\u2028' || ch == '\u2029'

        fun unicodeEscape(source: String, start: Int): Pair<Int, Int>? {
            val braced = source.getOrNull(start) == '{'
            val first = if (braced) start + 1 else start
            val end = if (braced) source.indexOf('}', first).takeIf { it - first in 1..6 } ?: return null else start + 4
            if (end > source.length) return null
            val digits = source.substring(first, end)
            if (!digits.all { it.digitToIntOrNull(16) != null }) return null
            val point = digits.toInt(16).takeIf { it <= 0x10ffff } ?: return null
            return point to if (braced) end + 1 else end
        }

        fun decodeString(raw: String): String? {
            val quote = raw.first()
            if (raw.length < 2 || raw.last() != quote) return null
            val value = StringBuilder()
            var index = 1
            while (index < raw.lastIndex) {
                val ch = raw[index++]
                if (ch != '\\') {
                    if (ch == quote || lineEnd(ch)) return null
                    value.append(ch)
                    continue
                }
                if (index == raw.lastIndex) return null
                when (val escaped = raw[index++]) {
                    '\n', '\u2028', '\u2029' -> continue
                    '\r' -> if (raw.getOrNull(index) == '\n') index++
                    'n' -> value.append('\n')
                    'r' -> value.append('\r')
                    't' -> value.append('\t')
                    'b' -> value.append('\b')
                    'f' -> value.append('\u000c')
                    'v' -> value.append('\u000b')
                    'x' -> {
                        if (index + 2 > raw.lastIndex) return null
                        val digits = raw.substring(index, index + 2)
                        if (!digits.all { it.digitToIntOrNull(16) != null }) return null
                        value.append(digits.toInt(16).toChar())
                        index += 2
                    }
                    'u' -> {
                        val (point, end) = unicodeEscape(raw, index) ?: return null
                        value.appendCodePoint(point)
                        index = end
                    }
                    in '0'..'9' -> return null
                    else -> value.append(escaped)
                }
            }
            return value.toString()
        }
    }
}
