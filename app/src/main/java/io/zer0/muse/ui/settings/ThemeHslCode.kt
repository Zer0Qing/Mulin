package io.zer0.muse.ui.settings

import kotlin.math.roundToInt

private val hslWhitespace = Regex("\\s+")
private val hslNumber = Regex("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)")

internal fun parseHslCode(value: String): FloatArray? {
    val text = value.trim()
    val body = if (text.startsWith("hsl(", ignoreCase = true) && text.endsWith(')')) {
        text.substring(4, text.lastIndex).trim()
    } else {
        text
    }
    val parts = if (',' in body) body.split(',').map(String::trim) else body.split(hslWhitespace)
    if (parts.size != 3) return null
    val hue = parseHslNumber(parts[0])?.takeIf { it in 0f..360f } ?: return null
    val saturation = parseHslProportion(parts[1]) ?: return null
    val lightness = parseHslProportion(parts[2]) ?: return null
    return floatArrayOf(hue, saturation, lightness)
}

private fun parseHslProportion(text: String): Float? {
    val value = parseHslNumber(text.removeSuffix("%"))?.takeIf { it in 0f..100f } ?: return null
    return if (text.endsWith('%') || value > 1f) value / 100f else value
}

private fun parseHslNumber(text: String): Float? =
    text.takeIf(hslNumber::matches)?.toFloatOrNull()?.takeIf(Float::isFinite)

internal fun formatHslCode(hue: Float, saturation: Float, lightness: Float): String =
    "hsl(${hue.roundToInt()} ${(saturation * 100).roundToInt()}% ${(lightness * 100).roundToInt()}%)"
