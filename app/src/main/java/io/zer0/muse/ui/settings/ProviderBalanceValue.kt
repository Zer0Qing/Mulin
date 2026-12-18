package io.zer0.muse.ui.settings

import java.math.BigDecimal
import java.math.RoundingMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val BALANCE_VALUE_LIMIT = BigDecimal("1E30")
private val BALANCE_DIVISOR_MIN = BigDecimal("1E-30")
private const val BALANCE_INPUT_LIMIT = 64
private const val BALANCE_DIVIDE_SCALE = 12
private val BALANCE_SUBTRACTION = Regex("""\s+-\s+""")

/** 余额查询使用的首个可用 Key：跳过不能放进请求头的条目，其余按池内顺序固定取首个。 */
internal fun firstUsableBalanceKey(pool: List<String>): String =
    pool.firstOrNull(::isUsableBalanceKey) ?: pool.firstOrNull().orEmpty()

internal fun isUsableBalanceKey(key: String): Boolean =
    key.isNotEmpty() && key.all { it.code in 0x21..0x7E && it != ',' }

/**
 * 解析余额路径表达式并返回展示文本。
 *
 * 支持点路径、数字下标（`data.0.value` 与 `data[0].value`）、`a - b` 和 `a / N`；
 * 除数必须为有限正数，操作数必须是数字；任何异常都返回 null 交给调用方显示路径错误。
 * 仅做本地 JSON 读取与数值运算，不执行任何脚本。
 *
 * @param formatPlainNumbers 为 true 时，普通路径上的数字也格式化为两位小数；
 *   为 false 时保留原始文本以兼容既有路径提取语义。
 */
internal fun evaluateBalanceExpression(json: String, expression: String, formatPlainNumbers: Boolean): String? {
    val expr = expression.trim()
    if (expr.isEmpty()) return null
    val root = runCatching { Json.parseToJsonElement(json) }.getOrNull() ?: return null

    val subtractions = BALANCE_SUBTRACTION.findAll(expr).toList()
    if (subtractions.size > 1) return null
    if (subtractions.size == 1) {
        val match = subtractions.single()
        val left = numericOperand(root, expr.substring(0, match.range.first)) ?: return null
        val right = numericOperand(root, expr.substring(match.range.last + 1)) ?: return null
        val difference = runCatching { left.subtract(right) }.getOrNull() ?: return null
        return formatBalanceNumber(difference)
    }

    val direct = lookupBalancePath(root, expr)
    if (direct != null) return displayBalanceElement(direct, formatPlainNumbers)
    if ('/' !in expr) return null
    val quotient = numericOperand(root, expr) ?: return null
    return formatBalanceNumber(quotient)
}

internal fun formatBalanceValue(json: String, expression: String): String? =
    evaluateBalanceExpression(json, expression, formatPlainNumbers = true)

internal fun extractBalancePath(json: String, path: String): String? =
    evaluateBalanceExpression(json, path, formatPlainNumbers = false)

private fun displayBalanceElement(element: JsonElement, formatPlainNumbers: Boolean): String? {
    if (element is JsonNull) return null
    if (element is JsonPrimitive) {
        if (formatPlainNumbers) {
            parseBalanceNumber(element.content)?.let { return formatBalanceNumber(it) }
            // 布尔值、非数字字符串等不能当余额展示，交给调用方显示路径错误。
            return null
        }
        return element.content
    }
    return element.toString()
}

private sealed interface BalancePathPart {
    data class Key(val name: String) : BalancePathPart
    data class Index(val index: Int) : BalancePathPart
}

private fun lookupBalancePath(root: JsonElement, path: String): JsonElement? {
    val parts = parseBalancePath(path) ?: return null
    var current: JsonElement = root
    for (part in parts) {
        val node = current
        current = when (part) {
            is BalancePathPart.Key -> when (node) {
                is JsonObject -> node[part.name] ?: return null
                is JsonArray -> {
                    val index = part.name.toIntOrNull() ?: return null
                    if (index < 0) return null
                    node.getOrNull(index) ?: return null
                }
                else -> return null
            }
            is BalancePathPart.Index -> {
                val array = node as? JsonArray ?: return null
                array.getOrNull(part.index) ?: return null
            }
        }
    }
    return current
}

private fun parseBalancePath(path: String): List<BalancePathPart>? {
    val trimmed = path.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed == "$") return emptyList()
    val body = trimmed.removePrefix("$").removePrefix(".")
    if (body.isEmpty()) return null
    val parts = mutableListOf<BalancePathPart>()
    for (rawPart in body.split('.')) {
        if (rawPart.isEmpty()) return null
        val bracketStart = rawPart.indexOf('[')
        val key = if (bracketStart >= 0) rawPart.substring(0, bracketStart) else rawPart
        if (key.isNotEmpty()) {
            if ('[' in key || ']' in key) return null
            parts.add(BalancePathPart.Key(key))
        } else if (bracketStart != 0) {
            return null
        }
        var rest = if (bracketStart >= 0) rawPart.substring(bracketStart) else ""
        while (rest.isNotEmpty()) {
            if (!rest.startsWith("[")) return null
            val close = rest.indexOf(']')
            if (close <= 1) return null
            val digits = rest.substring(1, close)
            if (digits.length > 9 || !digits.all { it.isDigit() }) return null
            parts.add(BalancePathPart.Index(digits.toInt()))
            rest = rest.substring(close + 1)
        }
    }
    return parts
}

private fun numericOperand(root: JsonElement, expression: String): BigDecimal? {
    val expr = expression.trim()
    if (expr.isEmpty()) return null
    lookupBalancePath(root, expr)?.let { return numericValueOf(it) }
    if ('/' !in expr) return null
    val slash = expr.lastIndexOf('/')
    val dividend = lookupBalancePath(root, expr.substring(0, slash))?.let(::numericValueOf) ?: return null
    val divisor = parseBalanceNumber(expr.substring(slash + 1)) ?: return null
    if (divisor.signum() <= 0 || divisor < BALANCE_DIVISOR_MIN) return null
    val quotient = runCatching {
        dividend.divide(divisor, BALANCE_DIVIDE_SCALE, RoundingMode.HALF_UP)
    }.getOrNull() ?: return null
    return quotient.takeIf { it.abs() <= BALANCE_VALUE_LIMIT }
}

private fun numericValueOf(element: JsonElement): BigDecimal? {
    val primitive = element as? JsonPrimitive ?: return null
    if (primitive is JsonNull) return null
    return parseBalanceNumber(primitive.content)
}

private fun parseBalanceNumber(text: String): BigDecimal? {
    val trimmed = text.trim()
    if (trimmed.isEmpty() || trimmed.length > BALANCE_INPUT_LIMIT) return null
    val value = trimmed.toBigDecimalOrNull() ?: return null
    return value.takeIf { it.abs() <= BALANCE_VALUE_LIMIT }
}

private fun formatBalanceNumber(value: BigDecimal): String? {
    if (value.abs() > BALANCE_VALUE_LIMIT) return null
    return runCatching {
        val rounded = value.setScale(2, RoundingMode.HALF_UP)
        if (rounded.signum() == 0) "0.00" else rounded.toPlainString()
    }.getOrNull()
}
