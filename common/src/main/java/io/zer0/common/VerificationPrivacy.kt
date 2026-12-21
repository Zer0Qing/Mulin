package io.zer0.common

import java.text.Normalizer
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Classify before truncation, serialization or splitting a title from its body. */
object VerificationPrivacy {
    const val HIDDEN = "[REDACTED]"
    const val USER_ONLY = "请在官方页面自行完成验证。请勿在聊天中发送验证码或密钥。"
    private const val MAX_CODE_DIGITS = 16
    private const val MAX_UNEVEN_CODE_DIGITS = 8

    private const val LABEL =
        """(?:验证码|驗證碼|校验码|校驗碼|动态码|動態碼|动态口令|一次性密码|登录码|授权码|安全码|認証コード|인증번호|""" +
            """(?<![\p{L}])código de verificación(?![\p{L}])|""" +
            """(?<![\p{L}])(?:[ts]?otp|passcode|your code(?=[ \t]+is\b)|one[ _-]?time[ _-]?(?:code|password|pin)|""" +
            """(?:verification|security|login|sign[ _-]?in|auth(?:entication)?|sms|confirmation)[ _-]?code)(?![\p{L}]))"""
    private const val FORWARD_SEPARATOR =
        """(?:[:=#]|为|是(?!(?:什么|什麼|否|哪|多少|如何|怎么|怎樣|怎样))|為|は|는|은|is\b|es\b|est\b|é\b|ist\b)"""
    private const val REVERSE_LEAD =
        """(?:(?:(?<![\p{L}])(?:is\b|es\b|est\b|é\b|ist\b)|は|는|은|是|為|为)""" +
            """(?:[ \t]{0,4}(?:your|su|tu|votre|dein|ihr|您的|你的))?[ \t]{0,6})"""

    private val challenge = Regex("(?i)$LABEL")
    private val titleSuffix = Regex("""(?:OTP|TOTP)(?=\s*(?:\n|$))""")
    private val hiddenChars = Regex("""\p{Cf}""")

    private val forwardHint = Regex(
        """(?i)(?<label>$LABEL)["']?[ \t]{0,16}$FORWARD_SEPARATOR[ \t\r\n]{0,16}["'「【(]?""",
    )
    private val looseNumeric = Regex(
        """(?i)(?<label>$LABEL)[ \t]{1,8}(?<token>[a-z0-9_+./@%=-]*\p{Nd}[a-z0-9_+./@%=-]*)""",
    )
    private val packedCode = Regex(
        """(?i)(?<label>$LABEL)(?<token>[a-z0-9_+./@%=-]*\p{Nd}[a-z0-9_+./@%=-]*)""",
    )
    private val spacedUpper = Regex(
        """(?i)(?<label>$LABEL)[ \t]{1,8}(?<token>(?-i:[A-Z]{4,12}))(?![A-Za-z])""",
    )
    private val reverseLeadEnd = Regex("""(?i)$REVERSE_LEAD$""")
    private val credentialHint = Regex(
        """(?i)(?:\b(?:api[ _-]?key|client[ _-]?secret|(?:access|refresh|id)[ _-]?token|password|passwd|secret[ _-]?key)\b|""" +
            """密钥|密鑰|密码|密碼|口令|令牌)["']?[ \t]{0,8}""" +
            """(?:[:=]|是(?!(?:什么|什麼|否|哪|多少|如何|怎么|怎樣|怎样))|为(?!什么|何)|is\b)""",
    )
    private val bearer = Regex("""(?i)\bbearer[ \t]+([a-z0-9._~+/-]{8,})""")
    private val skToken = Regex("""(?i)(?<![a-z0-9])sk-[a-z0-9_-]{20,}""")
    private val bare = Regex("""(?:[\p{Nd}A-Za-z][ -]?){3,11}[\p{Nd}A-Za-z]""")
    private val explicitFailureDescriptions = listOf(
        Regex("""(?i)(bearer[ \t]+)(?<value>authentication)([ \t]+failed)"""),
        Regex("""(?i)(api[ \t]+key[ \t]+为[ \t]*)(?<value>空)"""),
    )
    private val credentialFieldPrefix = Regex(
        """(?i)(?:\b(?:authorization|proxy[_-]?authorization|x[_-]?api[_-]?key|api[ _-]?key|""" +
            """x[_-]?goog[_-]?api[_-]?key|x[_-]?auth[_-]?token|x[_-]?subscription[_-]?token|""" +
            """x[_-]?amz[_-]?security[_-]?token|client[ _-]?secret|client[ _-]?id|refresh[ _-]?token|""" +
            """access[ _-]?token|id[ _-]?token|auth[ _-]?token|session[ _-]?token|secret[ _-]?key|""" +
            """private[ _-]?key|set[ _-]?cookie|cookie|password|passwd|credentials?|token|secret|key|""" +
            """signature|bearer)\b|密钥|密鑰|密码|密碼|口令|令牌)["']?""" +
            """(?:[ \t]*[:=：][ \t]*["']?|[ \t]+)$""",
    )
    private const val DIAGNOSTIC_CONTEXT_CHARS = 96
    private const val DIAGNOSTIC_BOUNDARIES = " \t\r\n，。；：！？、,.;:!?\"'()[]{}（）【】「」『』《》"
    private val automatic = Regex(
        """(?i)(?:重发|重新发送|获取|发送|代填|读取|自动填|索取|resend|send|enter|fill|fetch|read)[^。\n]{0,24}$LABEL""" +
            """|$LABEL[^。\n]{0,16}(?:重发|重新发送|代填|resend)""",
    )

    private val codeChars = Regex("""[a-zA-Z0-9_+./@%=-]++""")
    private val credentialAscii = Regex("""[a-zA-Z0-9._~+/@%!$^&*?=-]++""")
    private val credentialOther = Regex("""[^\s"'${'$'}{}\[\],;，。；！？()（）]+""")
    private val year = Regex("""(?:19|20)\p{Nd}{2}[ \t]*(?:年|年度|year\b)""", RegexOption.IGNORE_CASE)

    private fun normalized(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC).replace(hiddenChars, "")

    fun privateNotification(text: String): Boolean {
        val source = normalized(text)
        return challenge.containsMatchIn(source) || titleSuffix.containsMatchIn(source) ||
            credentialHint.containsMatchIn(source) || bearer.containsMatchIn(source) || skToken.containsMatchIn(source)
    }

    fun containsChallenge(text: String): Boolean {
        val source = normalized(text)
        return challenge.containsMatchIn(source) && verificationSpans(source).isNotEmpty()
    }

    fun sensitive(text: String): Boolean {
        val source = normalized(text)
        return credentialSpans(source).isNotEmpty() || verificationSpans(source).isNotEmpty()
    }

    private fun isDigitGap(character: Char): Boolean = character == ' ' || character == '\t' || character == '-'

    private fun extendGroupsForward(source: String, firstEnd: Int, width: Int): Int {
        var cursor = firstEnd
        var total = width
        while (cursor < source.length && isDigitGap(source[cursor])) {
            var probe = cursor
            while (probe < source.length && isDigitGap(source[probe])) probe++
            if (probe - cursor > 2) break
            val groupStart = probe
            while (probe < source.length && source[probe].isDigit()) probe++
            val count = probe - groupStart
            if (total + count > MAX_CODE_DIGITS ||
                (count != width && total + count > MAX_UNEVEN_CODE_DIGITS) ||
                year.matchesAt(source, groupStart)
            ) {
                break
            }
            total += count
            cursor = probe
        }
        return cursor
    }

    private fun extendGroupsBackward(source: String, lastStart: Int, width: Int): Int {
        var cursor = lastStart
        var total = width
        while (cursor > 0 && isDigitGap(source[cursor - 1])) {
            var probe = cursor
            while (probe > 0 && isDigitGap(source[probe - 1])) probe--
            if (cursor - probe > 2) break
            val groupEnd = probe
            while (probe > 0 && source[probe - 1].isDigit()) probe--
            val count = groupEnd - probe
            if (total + count > MAX_CODE_DIGITS ||
                (count != width && total + count > MAX_UNEVEN_CODE_DIGITS)
            ) {
                break
            }
            total += count
            cursor = probe
        }
        return cursor
    }

    private fun Char.isAsciiCodeCharacter(): Boolean =
        this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9' || this in "_+./@%=-"

    private fun codeRange(source: String, start: Int, minimum: Int): IntRange? {
        if (start >= source.length || !source[start].isAsciiCodeCharacter()) return null
        val tokenEnd = codeChars.matchAt(source, start)?.range?.last?.plus(1) ?: return null
        val token = source.substring(start, tokenEnd)
        val allDigits = token.all(Char::isDigit)
        if (allDigits) {
            val end = extendGroupsForward(source, tokenEnd, token.length)
            val count = source.substring(start, end).count(Char::isDigit)
            if (count < minimum) return null
            if (count == 4 && year.matchesAt(source, start)) return null
            return start until end
        }
        val containsDigit = token.any(Char::isDigit)
        val upper = token.all { !it.isLetter() || it.isUpperCase() }
        if (token.length < minimum || (!containsDigit && !upper)) return null
        if (token.lowercase() in setOf("expired", "invalid", "required", "missing", "unknown", "null", "none")) return null
        return start until tokenEnd
    }

    private fun reverseCode(source: String, boundary: Int, lead: Boolean): IntRange? {
        var end = boundary
        while (end > 0 && source[end - 1] in " \t\"':-") end--
        if (end == 0) return null
        var start = end
        while (start > 0 && source[start - 1].isAsciiCodeCharacter()) start--
        if (start == end) return null
        var tokenStart = start
        var tokenEnd = end
        var firstWidth = 0
        val token = source.substring(start, end)
        val allDigits = token.all(Char::isDigit)
        if (allDigits) {
            while (tokenEnd < source.length && source[tokenEnd].isDigit()) tokenEnd++
            firstWidth = tokenEnd - tokenStart
            tokenStart = extendGroupsBackward(source, tokenStart, firstWidth)
            val count = source.substring(tokenStart, end).count(Char::isDigit)
            return if (count >= if (lead) 3 else 4) tokenStart until boundary else null
        }
        if (token.length < if (lead) 3 else 4) return null
        val upper = token.all { !it.isLetter() || it.isUpperCase() }
        if (!token.any(Char::isDigit) && !upper) return null
        if (token.lowercase() in setOf("expired", "invalid", "required", "missing", "unknown", "null", "none")) return null
        return tokenStart until boundary
    }

    private fun forwardCode(source: String, start: Int, minimum: Int, loose: Boolean): IntRange? {
        if (start >= source.length) return null
        if (source[start].isDigit()) {
            val range = codeRange(source, start, minimum) ?: return null
            val token = source.substring(range.first, range.last + 1)
            if (loose && token.all(Char::isDigit) && token.length == 4 && year.matchesAt(source, range.first)) {
                return null
            }
            return range
        }
        if (source[start].isLetter()) return codeRange(source, start, minimum)
        return null
    }

    private fun startsContinuationAfterLabel(source: String, end: Int): Boolean {
        var index = end
        while (index < source.length && source[index] in " \t") index++
        if (index >= source.length) return false
        if (year.matchesAt(source, index)) return false
        return source[index] == ':' || source[index] == '=' || source[index] == '#' ||
            source[index].isLetterOrDigit()
    }

    private fun verificationSpans(source: String): List<IntRange> {
        val spans = mutableListOf<IntRange>()
        for (match in forwardHint.findAll(source)) {
            val code = forwardCode(source, match.range.last + 1, 3, loose = false) ?: continue
            spans += match.range.first..code.last
        }
        for (match in packedCode.findAll(source)) {
            val group = match.groups["token"] ?: continue
            if (group.range.first != match.groups["label"]!!.range.last + 1) continue
            val code = forwardCode(source, group.range.first, 3, loose = false) ?: continue
            spans += match.range.first..code.last
        }
        for (match in looseNumeric.findAll(source)) {
            val group = match.groups["token"] ?: continue
            val code = forwardCode(source, group.range.first, 4, loose = true) ?: continue
            spans += match.range.first..code.last
        }
        for (match in spacedUpper.findAll(source)) {
            val token = match.groups["token"] ?: continue
            val code = forwardCode(source, token.range.first, 4, loose = false) ?: continue
            spans += match.range.first..code.last
        }
        for (label in challenge.findAll(source)) {
            if (label.range.first >= source.length) continue
            if (startsContinuationAfterLabel(source, label.range.last + 1)) continue
            val lead = if (label.range.first > 0) reverseLeadEnd.find(source.substring(0, label.range.first)) else null
            val boundary = lead?.range?.first ?: label.range.first
            if (lead == null && boundary > 0 && source[boundary - 1] !in " \t\r\n") continue
            val code = reverseCode(source, boundary, lead != null) ?: continue
            spans += code.first..label.range.last
        }
        return merged(spans)
    }

    private fun credentialEnd(source: String, start: Int): Int? {
        var index = start
        while (index < source.length && source[index] in " \t") index++
        if (index >= source.length) return null
        val opening = source[index]
        if (opening == '"' || opening == '\'') {
            var probe = index + 1
            var escaped = false
            while (probe < source.length) {
                val character = source[probe]
                if (character == opening && !escaped) return probe + 1
                if (character == '\n' || character == '\r') return probe
                escaped = character == '\\' && !escaped
                if (character != '\\') escaped = false
                probe++
            }
            return source.length
        }
        val ascii = credentialAscii.matchAt(source, index)?.range?.last?.plus(1)
        if (ascii != null) {
            val token = source.substring(index, ascii)
            if (token.lowercase() in setOf("expired", "invalid", "required", "missing", "unknown", "null", "none")) {
                return null
            }
            return ascii
        }
        return credentialOther.matchAt(source, index)?.range?.last?.plus(1)
    }

    private fun hasDiagnosticBoundaries(source: String, start: Int, end: Int): Boolean {
        val before = start == 0 || source[start - 1].isWhitespace() ||
            source[start - 1] in DIAGNOSTIC_BOUNDARIES
        val after = end >= source.length || source[end].isWhitespace() ||
            source[end] in DIAGNOSTIC_BOUNDARIES
        return before && after
    }

    private fun hasCredentialFieldPrefix(source: String, start: Int): Boolean {
        if (start <= 0) return false
        val from = maxOf(0, start - DIAGNOSTIC_CONTEXT_CHARS)
        return credentialFieldPrefix.containsMatchIn(source.substring(from, start))
    }

    private fun isExplicitFailureDescription(source: String, span: IntRange): Boolean {
        val windowStart = maxOf(0, span.first - DIAGNOSTIC_CONTEXT_CHARS)
        val windowEnd = minOf(source.length, span.last + 1 + DIAGNOSTIC_CONTEXT_CHARS)
        val window = source.substring(windowStart, windowEnd)
        val relativeSpan = (span.first - windowStart)..(span.last - windowStart)
        for (pattern in explicitFailureDescriptions) {
            val match = pattern.findAll(window).firstOrNull { it.groups["value"]?.range == relativeSpan } ?: continue
            val start = windowStart + match.range.first
            val end = windowStart + match.range.last + 1
            if (hasDiagnosticBoundaries(source, start, end) && !hasCredentialFieldPrefix(source, start)) {
                return true
            }
        }
        return false
    }

    private fun credentialSpans(
        source: String,
        valuesOnly: Boolean = false,
        preserveExplicitFailureDescriptions: Boolean = false,
    ): List<IntRange> {
        val spans = mutableListOf<IntRange>()
        for (match in credentialHint.findAll(source)) {
            val end = credentialEnd(source, match.range.last + 1) ?: continue
            if (valuesOnly) {
                var start = match.range.last + 1
                while (start < end && source[start] in " \t") start++
                if (start == end) continue
                val opening = source[start]
                val quoted = opening == '"' || opening == '\''
                val valueStart = if (quoted) start + 1 else start
                val valueEnd = if (quoted && end > valueStart && source[end - 1] == opening) end - 1 else end
                if (valueStart < valueEnd) spans += valueStart until valueEnd
            } else {
                spans += match.range.first until end
            }
        }
        for (match in bearer.findAll(source)) {
            spans += if (valuesOnly) match.groups[1]?.range ?: match.range else match.range
        }
        for (match in skToken.findAll(source)) {
            spans += match.range.first until match.range.last + 1
        }
        val combined = merged(spans)
        if (!valuesOnly || !preserveExplicitFailureDescriptions) return combined
        return combined.filterNot { isExplicitFailureDescription(source, it) }
    }

    private fun merged(spans: List<IntRange>): List<IntRange> {
        if (spans.isEmpty()) return emptyList()
        val sorted = spans.sortedWith(compareBy<IntRange> { it.first }.thenBy { it.last })
        val result = mutableListOf<IntRange>()
        for (span in sorted) {
            val last = result.lastOrNull()
            if (last != null && span.first <= last.last + 1) {
                result[result.lastIndex] = last.first..maxOf(last.last, span.last)
            } else {
                result += span
            }
        }
        return result
    }

    private fun originalIndex(original: String, source: String, index: Int): Int {
        if (original == source || index == 0) return index.coerceIn(0, original.length)
        if (index == source.length) return original.length
        var low = 0
        var high = original.length
        while (low < high) {
            val mid = (low + high) ushr 1
            if (normalized(original.substring(0, mid)).length < index) low = mid + 1 else high = mid
        }
        return low
    }

    private fun redactOnce(text: String): String {
        val source = normalized(text)
        val spans = merged(credentialSpans(source) + verificationSpans(source))
        return replaceSpans(text, source, spans, HIDDEN)
    }

    private fun replaceSpans(text: String, source: String, spans: List<IntRange>, marker: String): String {
        if (spans.isEmpty()) return text
        val result = StringBuilder(text.length)
        var cursor = 0
        for (span in spans) {
            val start = originalIndex(text, source, span.first)
            val end = originalIndex(text, source, span.last + 1)
            result.append(text, cursor, start)
            result.append(marker)
            cursor = end
        }
        result.append(text, cursor, text.length)
        return result.toString()
    }

    /** Replace only verified spans so surrounding text and line endings remain byte-for-byte intact. */
    fun readable(text: String): String {
        if (!sensitive(text)) return text
        var result = text
        repeat(4) {
            val next = redactOnce(result)
            if (next == result) return if (sensitive(next)) HIDDEN else next
            result = next
            if (!sensitive(result)) return result
        }
        return HIDDEN
    }

    fun forOutput(text: String): String = if (sensitive(text)) HIDDEN else text

    /** Mask text in decoded JSON leaves so credential rules cannot consume keys or delimiters. */
    fun readableDiagnostic(
        text: String,
        credentialField: (String) -> Boolean = { false },
        credentialMarker: String = HIDDEN,
        scrubText: (String) -> String = { it },
        preserveExplicitFailureDescriptions: Boolean = false,
    ): String {
        fun diagnosticText(input: String): String {
            val source = normalized(input)
            val withoutCodes = replaceSpans(input, source, verificationSpans(source), HIDDEN)
            val scrubbed = scrubText(withoutCodes)
            val normalizedScrubbed = normalized(scrubbed)
            val spans = credentialSpans(
                normalizedScrubbed,
                valuesOnly = true,
                preserveExplicitFailureDescriptions = preserveExplicitFailureDescriptions,
            )
            return replaceSpans(scrubbed, normalizedScrubbed, spans, credentialMarker)
        }

        fun project(value: JsonElement): JsonElement = when (value) {
            is JsonObject -> JsonObject(value.mapValues { (key, child) ->
                val label = normalized(key)
                if (child is JsonPrimitive && child != JsonNull) {
                    when {
                        challenge.matches(label) -> JsonPrimitive(HIDDEN)
                        credentialField(label) || credentialHint.matches("$label=") -> JsonPrimitive(credentialMarker)
                        else -> project(child)
                    }
                } else {
                    project(child)
                }
            })
            is JsonArray -> JsonArray(value.map(::project))
            is JsonPrimitive -> if (value.isString) JsonPrimitive(diagnosticText(value.content)) else value
        }

        val first = text.firstOrNull { !it.isWhitespace() }
        if (first != '{' && first != '[') return diagnosticText(text)
        val parsed = runCatching { Json.parseToJsonElement(text) }.getOrNull() ?: return diagnosticText(text)
        val safe = project(parsed)
        return if (safe == parsed) text else safe.toString()
    }

    fun refuseInput(text: String): Boolean = sensitive(text) ||
        (active && bare.matches(text.trim()) && text.any(Char::isDigit))

    fun refuseTool(text: String): Boolean {
        val source = normalized(text)
        return sensitive(source) || (challenge.containsMatchIn(source) && automatic.containsMatchIn(source))
    }

    // A stale completion must never release a concurrent handoff.
    private var holds = 0
    @Volatile private var epoch = 0L
    val active: Boolean get() = epoch % 2L != 0L
    val generation: Long get() = epoch

    @Synchronized
    fun enter(): AutoCloseable {
        if (holds++ == 0) epoch++
        val closed = AtomicBoolean()
        return AutoCloseable {
            if (closed.compareAndSet(false, true)) synchronized(this) {
                if (--holds == 0) epoch++
            }
        }
    }
}
