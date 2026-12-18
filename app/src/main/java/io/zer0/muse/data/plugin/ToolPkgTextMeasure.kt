package io.zer0.muse.data.plugin

import android.content.Context
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.put
import kotlin.math.roundToInt

internal object ToolPkgTextMeasure {
    fun measure(context: Context, request: JsonObject): JsonObject {
        val text = requireNotNull(request.string("text")).take(16_000)
        fun number(key: String, default: Float, max: Float) =
            (request[key] as? JsonPrimitive)?.floatOrNull?.takeIf(Float::isFinite)?.coerceIn(0f, max) ?: default
        val metrics = context.resources.displayMetrics
        val maxWidth = number("maxWidth", 8_192f, 8_192f)
        val maxHeight = number("maxHeight", 8_192f, 8_192f)
        val minWidth = number("minWidth", 0f, maxWidth)
        val minHeight = number("minHeight", 0f, maxHeight)
        val font = number("fontSize", 14f, 512f).takeIf { it > 0f } ?: 14f
        val maxLines = (request.int("maxLines") ?: 1_024).coerceIn(1, 1_024)
        val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, font, metrics)
            textLocales = context.resources.configuration.locales
        }
        val widthPx = (maxWidth * metrics.density).roundToInt().coerceAtLeast(1)
        val builder = StaticLayout.Builder.obtain(text, 0, text.length, paint, widthPx)
            .setIncludePad(false)
            .setMaxLines(maxLines)
        if (request.string("overflow") == "ellipsis") builder.setEllipsize(TextUtils.TruncateAt.END)
        val layout = builder.build()
        val lines = minOf(layout.lineCount, maxLines)
        val width = (0 until lines).maxOfOrNull { layout.getLineMax(it) } ?: 0f
        val height = if (lines > 0) layout.getLineBottom(lines - 1) else 0
        return buildJsonObject {
            put("width", (width / metrics.density).coerceIn(minWidth, maxWidth))
            put("height", (height / metrics.density).coerceIn(minHeight, maxHeight))
        }
    }
}
