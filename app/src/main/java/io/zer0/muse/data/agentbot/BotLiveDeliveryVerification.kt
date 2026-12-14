package io.zer0.muse.data.agentbot

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.PushbackReader
import java.math.BigDecimal
import java.nio.charset.CodingErrorAction
import java.text.Normalizer
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeParseException
import java.util.Locale

internal class BotLiveDeliveryRejected(val reason: BotLiveDeliveryFailure) : IOException()

internal fun rejectBotLiveDelivery(reason: BotLiveDeliveryFailure): Nothing = throw BotLiveDeliveryRejected(reason)

internal fun botLiveDeliveryRegion(value: String): String = Normalizer.normalize(value.trim(), Normalizer.Form.NFC)

internal object BotLiveDeliveryVerification {
    const val PREVIEW_CHARACTERS = 128 * 1024
    private const val MAX_ROWS = 100_000
    private const val MAX_COLUMNS = 64
    private const val MAX_FIELD = 4096
    private const val MAX_JSON_DEPTH = 48
    private val monthPattern = Regex("""[0-9]{4}-[0-9]{2}""")
    private val datePattern = Regex("""[0-9]{4}-[0-9]{2}-[0-9]{2}""")
    private val amountPattern = Regex("""-?[0-9]{1,18}(?:\.[0-9]{1,6})?""")
    private val authenticationText = Regex(
        """(?i)^(?:please (?:sign|log) in|(?:sign|log)[ -]?in required|session expired|unauthorized|access denied|请(?:重新)?登录|登录已(?:失效|过期))(?:\b|[:：。]|$)""",
    )
    private val dateHeaders = setOf("date", "sales_date", "month", "日期", "销售日期", "月份", "销售月份")
    private val regionHeaders = setOf("region", "sales_region", "地区", "区域", "销售地区", "销售区域")
    private val amountHeaders = setOf("amount", "sales_amount", "金额", "销售金额")
    private val currencyHeaders = setOf("currency", "currency_code", "币种", "货币")

    fun verify(
        file: File,
        format: BotLiveDeliveryFormat,
        sales: BotLiveDeliverySalesScope?,
        checkActive: () -> Unit,
    ): BotLiveDeliverySales? {
        if (file.length() > format.maxBytes) rejectBotLiveDelivery(BotLiveDeliveryFailure.TOO_LARGE)
        if (file.length() == 0L) rejectBotLiveDelivery(BotLiveDeliveryFailure.EMPTY_FILE)
        checkSniffedContent(file)
        return openText(file).use { reader ->
            when (format) {
                BotLiveDeliveryFormat.CSV -> verifyTable(reader, ',', sales, checkActive)
                BotLiveDeliveryFormat.TSV -> verifyTable(reader, '\t', sales, checkActive)
                BotLiveDeliveryFormat.TEXT -> {
                    verifyText(reader.readText())
                    null
                }
                BotLiveDeliveryFormat.JSON -> {
                    verifyJson(reader.readText())
                    null
                }
            }
        }
    }

    fun preview(file: File, receipt: BotLiveDeliveryReceipt, offset: Int): BotLiveDeliveryPreview = openText(file).use { reader ->
        var skipped = 0L
        while (skipped < offset) {
            val count = reader.skip(offset - skipped)
            if (count == 0L) rejectBotLiveDelivery(BotLiveDeliveryFailure.INVALID_ACTION)
            skipped += count
        }
        val buffer = CharArray(PREVIEW_CHARACTERS + 1)
        var size = 0
        while (size < buffer.size) {
            val count = reader.read(buffer, size, buffer.size - size)
            if (count == -1) break
            size += count
        }
        val truncated = size > PREVIEW_CHARACTERS
        var end = minOf(size, PREVIEW_CHARACTERS)
        if (truncated && end > 0 && Character.isHighSurrogate(buffer[end - 1])) end--
        if (size != 0 && Character.isLowSurrogate(buffer[0])) rejectBotLiveDelivery(BotLiveDeliveryFailure.INVALID_ACTION)
        BotLiveDeliveryPreview(receipt, buffer.concatToString(0, end), (offset + end).takeIf { truncated })
    }

    private fun openText(file: File): PushbackReader {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val reader = PushbackReader(InputStreamReader(file.inputStream(), decoder).buffered(), 1)
        try {
            val first = reader.read()
            if (first >= 0 && first != '\uFEFF'.code) reader.unread(first)
            return reader
        } catch (failure: IOException) {
            reader.close()
            throw failure
        }
    }

    private fun checkSniffedContent(file: File) = openText(file).use { reader ->
        val opening = StringBuilder()
        var found = false
        while (opening.length < 512) {
            val char = reader.read().takeIf { it >= 0 }?.toChar() ?: break
            if (!found && char.isWhitespace()) continue
            found = true
            if (char == '\n' || char == '\r') break
            opening.append(char)
        }
        val text = opening.toString().trimStart('"')
        if (authenticationText.containsMatchIn(text) || htmlPrefix.containsMatchIn(text)) {
            rejectBotLiveDelivery(BotLiveDeliveryFailure.AUTHENTICATION_REQUIRED)
        }
        if (text.startsWith('<')) rejectBotLiveDelivery(BotLiveDeliveryFailure.INVALID_FORMAT)
    }

    private val htmlPrefix = Regex("""(?i)^<\s*(?:!doctype\s+html|!--|html\b|head\b|body\b|title\b|form\b|script\b)""")

    private fun verifyText(text: String) {
        if (text.isBlank() || text.any(::invalidControl)) rejectBotLiveDelivery(BotLiveDeliveryFailure.INVALID_FORMAT)
    }

    private fun verifyJson(text: String) {
        verifyText(text)
        var depth = 0
        var quoted = false
        var escaped = false
        for (char in text) {
            when {
                escaped -> escaped = false
                quoted && char == '\\' -> escaped = true
                char == '"' -> quoted = !quoted
                quoted -> Unit
                char == '{' || char == '[' -> if (++depth > MAX_JSON_DEPTH) {
                    rejectBotLiveDelivery(BotLiveDeliveryFailure.INVALID_FORMAT)
                }
                char == '}' || char == ']' -> if (--depth < 0) {
                    rejectBotLiveDelivery(BotLiveDeliveryFailure.INVALID_FORMAT)
                }
            }
        }
        if (depth != 0 || quoted) rejectBotLiveDelivery(BotLiveDeliveryFailure.INVALID_FORMAT)
        val payload = runCatching { Json.parseToJsonElement(text) }
            .getOrNull() ?: rejectBotLiveDelivery(BotLiveDeliveryFailure.INVALID_FORMAT)
        when (payload) {
            is JsonObject -> if (payload.keys.any { it.lowercase(Locale.ROOT) in loginResponseKeys }) {
                rejectBotLiveDelivery(BotLiveDeliveryFailure.AUTHENTICATION_REQUIRED)
            }
            is JsonArray -> Unit
            else -> rejectBotLiveDelivery(BotLiveDeliveryFailure.INVALID_FORMAT)
        }
    }

    private val loginResponseKeys = setOf("error", "errors", "login", "loginrequired", "login_required", "redirect")

    private fun verifyTable(
        reader: PushbackReader,
        separator: Char,
        sales: BotLiveDeliverySalesScope?,
        checkActive: () -> Unit,
    ): BotLiveDeliverySales? {
        val table = DelimitedReader(reader, separator)
        val headers = table.next()?.map { it.trim().lowercase(Locale.ROOT) }
            ?: rejectBotLiveDelivery(BotLiveDeliveryFailure.INVALID_FORMAT)
        if (headers.size < 2 || headers.any(String::isBlank) || headers.toSet().size != headers.size) {
            rejectBotLiveDelivery(BotLiveDeliveryFailure.INVALID_FORMAT)
        }
        val accumulator = sales?.let { SalesAccumulator(headers, it) }
        var rows = 0
        while (true) {
            checkActive()
            val values = table.next() ?: break
            if (values.size != headers.size || ++rows > MAX_ROWS) {
                rejectBotLiveDelivery(BotLiveDeliveryFailure.INVALID_FORMAT)
            }
            accumulator?.accept(values)
        }
        if (rows == 0) {
            rejectBotLiveDelivery(
                if (sales == null) BotLiveDeliveryFailure.INVALID_FORMAT else BotLiveDeliveryFailure.UNVERIFIED_SCOPE,
            )
        }
        return accumulator?.result(rows)
    }

    private class SalesAccumulator(headers: List<String>, private val scope: BotLiveDeliverySalesScope) {
        private val date = index(headers, dateHeaders)
        private val region = index(headers, regionHeaders)
        private val amount = index(headers, amountHeaders)
        private val currency = index(headers, currencyHeaders)
        private var total = BigDecimal.ZERO

        fun accept(values: List<String>) {
            val period = parseMonth(values[date].trim())
            val area = botLiveDeliveryRegion(values[region])
            val code = values[currency].trim()
            if (period == null || area.isEmpty() || code.isEmpty()) {
                rejectBotLiveDelivery(BotLiveDeliveryFailure.UNVERIFIED_SCOPE)
            }
            if (period != scope.month || area != scope.region || code != scope.currency) {
                rejectBotLiveDelivery(BotLiveDeliveryFailure.SCOPE_MISMATCH)
            }
            val decimal = values[amount].trim()
            if (!amountPattern.matches(decimal)) rejectBotLiveDelivery(BotLiveDeliveryFailure.INVALID_FORMAT)
            total = total.add(BigDecimal(decimal))
        }

        fun result(rows: Int) = BotLiveDeliverySales(
            scope.month.toString(),
            scope.region,
            scope.currency,
            rows,
            total.toPlainString(),
        )

        private fun index(headers: List<String>, aliases: Set<String>): Int = headers.indices.singleOrNull { headers[it] in aliases }
            ?: rejectBotLiveDelivery(BotLiveDeliveryFailure.UNVERIFIED_SCOPE)

        private fun parseMonth(value: String): YearMonth? = try {
            when {
                monthPattern.matches(value) -> YearMonth.parse(value)
                datePattern.matches(value) -> YearMonth.from(LocalDate.parse(value))
                else -> null
            }
        } catch (_: DateTimeParseException) {
            // A malformed date cannot prove the requested reporting period.
            null
        }
    }

    private class DelimitedReader(private val reader: PushbackReader, private val separator: Char) {
        private enum class State { START, FIELD, QUOTED, AFTER_QUOTE }

        fun next(): List<String>? {
            val row = mutableListOf<String>()
            val field = StringBuilder()
            var state = State.START
            while (true) {
                val read = reader.read()
                if (read == -1) {
                    if (state == State.QUOTED) rejectBotLiveDelivery(BotLiveDeliveryFailure.INVALID_FORMAT)
                    if (row.isEmpty() && state == State.START) return null
                    break
                }
                val char = read.toChar()
                if (invalidControl(char)) rejectBotLiveDelivery(BotLiveDeliveryFailure.INVALID_FORMAT)
                if (state != State.QUOTED) {
                    if (char == separator) {
                        if (row.size == MAX_COLUMNS - 1) rejectBotLiveDelivery(BotLiveDeliveryFailure.INVALID_FORMAT)
                        row.add(field.toString())
                        field.clear()
                        state = State.START
                        continue
                    }
                    if (char == '\r' || char == '\n') {
                        if (char == '\r') {
                            val next = reader.read()
                            if (next != -1 && next != '\n'.code) reader.unread(next)
                        }
                        break
                    }
                }
                state = readField(state, char, field)
            }
            row.add(field.toString())
            return row
        }

        private fun readField(state: State, char: Char, field: StringBuilder): State {
            val nextState = when (state) {
                State.START -> if (char == '"') State.QUOTED else State.FIELD
                State.FIELD -> if (char == '"') rejectBotLiveDelivery(BotLiveDeliveryFailure.INVALID_FORMAT) else State.FIELD
                State.QUOTED -> if (char == '"') State.AFTER_QUOTE else State.QUOTED
                State.AFTER_QUOTE -> if (char == '"') State.QUOTED else rejectBotLiveDelivery(BotLiveDeliveryFailure.INVALID_FORMAT)
            }
            if (char != '"' || state == State.AFTER_QUOTE) {
                if (field.length == MAX_FIELD) rejectBotLiveDelivery(BotLiveDeliveryFailure.INVALID_FORMAT)
                field.append(char)
            }
            return nextState
        }
    }

    private fun invalidControl(char: Char) = char.isISOControl() && char !in "\t\r\n"
}
