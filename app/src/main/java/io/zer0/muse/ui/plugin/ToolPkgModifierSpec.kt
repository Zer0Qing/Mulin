package io.zer0.muse.ui.plugin

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

internal enum class ToolPkgAxes { Width, Height, Both }

internal enum class ToolPkgAlignment {
    Start,
    End,
    Left,
    Right,
    Top,
    Bottom,
    Center,
    CenterHorizontally,
    CenterVertically,
    TopStart,
    TopCenter,
    TopEnd,
    CenterStart,
    CenterEnd,
    BottomStart,
    BottomCenter,
    BottomEnd,
}

internal enum class ToolPkgInsets { Ime, StatusBars, NavigationBars, SystemBars, SafeDrawing }

internal data class ToolPkgCorners(val topStart: Float, val topEnd: Float, val bottomEnd: Float, val bottomStart: Float)

internal sealed interface ToolPkgShape {
    data object Circle : ToolPkgShape
    data class Corners(val values: ToolPkgCorners, val cut: Boolean, val absolute: Boolean) : ToolPkgShape
}

internal data class ToolPkgColor(val name: String, val alpha: Float?)

internal sealed interface ToolPkgPaint {
    data class Solid(val color: ToolPkgColor) : ToolPkgPaint
    data class Gradient(val stops: List<ToolPkgColor>) : ToolPkgPaint
}

internal sealed interface ToolPkgModifierOp {
    data class Fill(val axes: ToolPkgAxes, val fraction: Float) : ToolPkgModifierOp
    data class Size(val width: Float?, val height: Float?, val required: Boolean) : ToolPkgModifierOp
    data class Bounds(
        val minWidth: Float? = null,
        val maxWidth: Float? = null,
        val minHeight: Float? = null,
        val maxHeight: Float? = null,
        val required: Boolean,
    ) : ToolPkgModifierOp
    data class MinSize(val width: Float?, val height: Float?) : ToolPkgModifierOp
    data class Padding(val start: Float, val top: Float, val end: Float, val bottom: Float) : ToolPkgModifierOp
    data class Offset(val x: Float, val y: Float) : ToolPkgModifierOp
    data class Wrap(val axes: ToolPkgAxes, val align: ToolPkgAlignment, val unbounded: Boolean) : ToolPkgModifierOp
    data class AspectRatio(val ratio: Float) : ToolPkgModifierOp
    data class Alpha(val value: Float) : ToolPkgModifierOp
    data class Rotate(val degrees: Float) : ToolPkgModifierOp
    data class Scale(val value: Float) : ToolPkgModifierOp
    data class ZIndex(val value: Float) : ToolPkgModifierOp
    data class Background(val paint: ToolPkgPaint, val shape: ToolPkgShape?) : ToolPkgModifierOp
    data class Border(val width: Float, val paint: ToolPkgPaint, val shape: ToolPkgShape?) : ToolPkgModifierOp
    data class Clip(val shape: ToolPkgShape) : ToolPkgModifierOp
    data object ClipToBounds : ToolPkgModifierOp
    data class Shadow(val elevation: Float, val shape: ToolPkgShape?, val clip: Boolean) : ToolPkgModifierOp
    data class Click(val action: String) : ToolPkgModifierOp
    data class Insets(val type: ToolPkgInsets) : ToolPkgModifierOp
    data class Weight(val weight: Float, val fill: Boolean) : ToolPkgModifierOp
    data class Align(val alignment: ToolPkgAlignment) : ToolPkgModifierOp
    data object MatchParentSize : ToolPkgModifierOp
}

private const val MaxModifierCount = 24
private const val MaxDimension = 960f
private const val MaxPadding = 256f
private const val MaxElevation = 32f
private const val MaxZIndex = 8f
private const val MaxScale = 4f
private const val MaxRatio = 16f
private val ModifierClickToken = Regex("""0(?:\.[0-9]{1,4}){0,20}:modifier-click-(?:[0-9]|1[0-9]|2[0-3])""")

internal fun decodeToolPkgModifiers(element: JsonElement?): List<ToolPkgModifierOp> {
    val ops = element as? JsonArray ?: return emptyList()
    if (ops.size > MaxModifierCount) return emptyList()
    return ops.mapNotNull { decodeModifier(it as? JsonObject ?: return@mapNotNull null) }
}

private fun JsonElement?.bounded(min: Float, max: Float): Float? = (this as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull
    ?.takeIf(Double::isFinite)?.coerceIn(min.toDouble(), max.toDouble())?.toFloat()

private fun JsonElement?.dpValue(): Float? = bounded(0f, MaxDimension)
private fun JsonElement?.paddingValue(): Float? = bounded(0f, MaxPadding)
private fun JsonElement?.flag(): Boolean? = (this as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
private fun JsonElement?.text(limit: Int = 64): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.length <= limit }
private fun JsonElement?.specified(): Boolean = this != null && this != JsonNull

private fun decodeModifier(op: JsonObject): ToolPkgModifierOp? {
    val name = op["name"].text() ?: return null
    val args = (op["args"] as? JsonArray).orEmpty()
    if (args.size > 4 || (op["args"].specified() && op["args"] !is JsonArray)) return null
    val first = args.getOrNull(0)
    val second = args.getOrNull(1)
    val third = args.getOrNull(2)
    return when (name) {
        "fillMaxWidth" -> fill(ToolPkgAxes.Width, args)
        "fillMaxHeight" -> fill(ToolPkgAxes.Height, args)
        "fillMaxSize" -> fill(ToolPkgAxes.Both, args)
        "size", "requiredSize" -> size(ToolPkgAxes.Both, name == "requiredSize", args)
        "width", "requiredWidth" -> size(ToolPkgAxes.Width, name == "requiredWidth", args)
        "height", "requiredHeight" -> size(ToolPkgAxes.Height, name == "requiredHeight", args)
        "widthIn", "requiredWidthIn" -> bounds(ToolPkgAxes.Width, name == "requiredWidthIn", args)
        "heightIn", "requiredHeightIn" -> bounds(ToolPkgAxes.Height, name == "requiredHeightIn", args)
        "sizeIn", "requiredSizeIn" -> bounds(ToolPkgAxes.Both, name == "requiredSizeIn", args)
        "defaultMinSize" -> minSize(args)
        "padding" -> padding(args)
        "offset" -> offset(args)
        "wrapContentWidth" -> wrap(ToolPkgAxes.Width, args)
        "wrapContentHeight" -> wrap(ToolPkgAxes.Height, args)
        "wrapContentSize" -> wrap(ToolPkgAxes.Both, args)
        "aspectRatio" -> args.singleOrNull()?.bounded(0f, MaxRatio)?.takeIf { it > 0f }
            ?.let { ToolPkgModifierOp.AspectRatio(it.coerceAtLeast(1f / MaxRatio)) }
        "alpha" -> args.singleOrNull()?.bounded(0f, 1f)?.let { ToolPkgModifierOp.Alpha(it) }
        "rotate" -> args.singleOrNull()?.bounded(-360_000f, 360_000f)?.let { ToolPkgModifierOp.Rotate(it % 360f) }
        "scale" -> args.singleOrNull()?.bounded(-MaxScale, MaxScale)?.let { ToolPkgModifierOp.Scale(it) }
        "zIndex" -> args.singleOrNull()?.bounded(-MaxZIndex, MaxZIndex)?.let { ToolPkgModifierOp.ZIndex(it) }
        "background" -> first.paint()?.takeIf { args.size <= 2 && second.validShape() }
            ?.let { ToolPkgModifierOp.Background(it, second.shape()) }
        "border" -> ToolPkgModifierOp.Border(
            first.dpValue() ?: return null,
            second.paint() ?: return null,
            third.shape(),
        ).takeIf { args.size <= 3 && third.validShape() }
        "clip" -> args.singleOrNull()?.shape()?.let { ToolPkgModifierOp.Clip(it) }
        "clipToBounds" -> ToolPkgModifierOp.ClipToBounds.takeIf { args.isEmpty() }
        "shadow" -> shadow(args)
        "clickable" -> args.singleOrNull().text(128)?.takeIf(ModifierClickToken::matches)?.let { ToolPkgModifierOp.Click(it) }
        "imePadding" -> insets(ToolPkgInsets.Ime, args)
        "statusBarsPadding" -> insets(ToolPkgInsets.StatusBars, args)
        "navigationBarsPadding" -> insets(ToolPkgInsets.NavigationBars, args)
        "systemBarsPadding" -> insets(ToolPkgInsets.SystemBars, args)
        "safeDrawingPadding" -> insets(ToolPkgInsets.SafeDrawing, args)
        "weight" -> {
            val weight = first.bounded(0f, 32f)?.takeIf { it > 0f } ?: return null
            if (args.size > 2 || (second.specified() && second.flag() == null)) return null
            ToolPkgModifierOp.Weight(weight.coerceAtLeast(0.01f), second.flag() ?: true)
        }
        "align" -> args.singleOrNull().alignment()?.let { ToolPkgModifierOp.Align(it) }
        "matchParentSize" -> ToolPkgModifierOp.MatchParentSize.takeIf { args.isEmpty() }
        // Unknown operations cannot acquire a rendering capability through the serialized tree.
        else -> return null
    }
}

private fun fill(axes: ToolPkgAxes, args: List<JsonElement>): ToolPkgModifierOp.Fill? {
    if (args.size > 1) return null
    val value = args.firstOrNull()
    val fraction = if (value.specified()) value.bounded(0f, 1f) ?: return null else 1f
    return ToolPkgModifierOp.Fill(axes, fraction)
}

private fun size(axes: ToolPkgAxes, required: Boolean, args: List<JsonElement>): ToolPkgModifierOp.Size? {
    if (args.size !in 1..2 || (args.size == 2 && axes != ToolPkgAxes.Both)) return null
    val first = args[0].dpValue() ?: return null
    val second = if (args.size == 2) args[1].dpValue() ?: return null else first
    return when (axes) {
        ToolPkgAxes.Width -> ToolPkgModifierOp.Size(first, null, required)
        ToolPkgAxes.Height -> ToolPkgModifierOp.Size(null, first, required)
        ToolPkgAxes.Both -> ToolPkgModifierOp.Size(first, second, required)
    }
}

private fun bounds(axes: ToolPkgAxes, required: Boolean, args: List<JsonElement>): ToolPkgModifierOp.Bounds? {
    val options = args.firstOrNull() as? JsonObject
    val (minWidth, maxWidth, minHeight, maxHeight) = if (options != null) {
        if (args.size != 1) return null
        listOf(
            options["minWidth"].or(options["min"]),
            options["maxWidth"].or(options["max"]),
            options["minHeight"].or(options["min"]),
            options["maxHeight"].or(options["max"]),
        )
    } else {
        val min = args.getOrNull(0)
        val max = args.getOrNull(1)
        when (axes) {
            ToolPkgAxes.Width, ToolPkgAxes.Height -> {
                if (args.size > 2) return null
                listOf(min, max, min, max)
            }
            ToolPkgAxes.Both -> {
                if (args.size != 4 || args.any { !it.specified() }) return null
                listOf(min, args[2], max, args[3])
            }
        }
    }
    val inputs = listOf(minWidth, maxWidth, minHeight, maxHeight)
    if (inputs.any { it.specified() && it.dpValue() == null }) return null
    val width = minWidth.dpValue()
    val height = minHeight.dpValue()
    return ToolPkgModifierOp.Bounds(
        minWidth = width.takeUnless { axes == ToolPkgAxes.Height },
        maxWidth = maxWidth.dpValue()?.coerceAtLeast(width ?: 0f).takeUnless { axes == ToolPkgAxes.Height },
        minHeight = height.takeUnless { axes == ToolPkgAxes.Width },
        maxHeight = maxHeight.dpValue()?.coerceAtLeast(height ?: 0f).takeUnless { axes == ToolPkgAxes.Width },
        required = required,
    )
}

private fun JsonElement?.or(fallback: JsonElement?): JsonElement? = if (specified()) this else fallback

private fun minSize(args: List<JsonElement>): ToolPkgModifierOp.MinSize? {
    val options = args.firstOrNull() as? JsonObject
    if (options != null) {
        if (args.size != 1) return null
        val width = options["minWidth"].or(options["all"])
        val height = options["minHeight"].or(options["all"])
        if (listOf(width, height).any { it.specified() && it.dpValue() == null }) return null
        return ToolPkgModifierOp.MinSize(width.dpValue(), height.dpValue())
    }
    if (args.size !in 1..2) return null
    val width = args[0].dpValue() ?: return null
    val height = args.getOrNull(1)
    if (height.specified() && height.dpValue() == null) return null
    return ToolPkgModifierOp.MinSize(width, height.dpValue())
}

private fun padding(args: List<JsonElement>): ToolPkgModifierOp.Padding? {
    val options = args.firstOrNull() as? JsonObject
    val (start, top, end, bottom) = if (options != null) {
        if (args.size != 1) return null
        val horizontal = options["horizontal"].or(options["all"])
        val vertical = options["vertical"].or(options["all"])
        listOf(
            options["start"].or(horizontal),
            options["top"].or(vertical),
            options["end"].or(horizontal),
            options["bottom"].or(vertical),
        )
    } else {
        when (args.size) {
            1 -> List(4) { args[0] }
            2 -> listOf(args[0], args[1], args[0], args[1])
            4 -> args
            // There is no three-argument positional padding overload.
            else -> return null
        }
    }
    if (listOf(start, top, end, bottom).any { (options == null || it.specified()) && it.paddingValue() == null }) return null
    return ToolPkgModifierOp.Padding(
        start.paddingValue() ?: 0f,
        top.paddingValue() ?: 0f,
        end.paddingValue() ?: 0f,
        bottom.paddingValue() ?: 0f,
    )
}

private fun offset(args: List<JsonElement>): ToolPkgModifierOp.Offset? {
    val options = args.firstOrNull() as? JsonObject
    if (args.size !in 1..2 || (options != null && args.size != 1)) return null
    val x = if (options != null) options["x"] else args[0]
    val y = if (options != null) options["y"] else args.getOrNull(1)
    val from = -MaxDimension
    if ((options == null || x.specified()) && x.bounded(from, MaxDimension) == null ||
        y.specified() && y.bounded(from, MaxDimension) == null
    ) {
        return null
    }
    return ToolPkgModifierOp.Offset(x.bounded(from, MaxDimension) ?: 0f, y.bounded(from, MaxDimension) ?: 0f)
}

private fun wrap(axes: ToolPkgAxes, args: List<JsonElement>): ToolPkgModifierOp.Wrap? {
    val options = args.firstOrNull() as? JsonObject
    if (args.size > 2 || (options != null && args.size != 1)) return null
    val align = if (options != null) options["align"] else args.firstOrNull()
    val unbounded = if (options != null) options["unbounded"] else args.getOrNull(1)
    if (unbounded.specified() && unbounded.flag() == null) return null
    val alignment = if (align.specified()) align.alignment() ?: return null else ToolPkgAlignment.Center
    return ToolPkgModifierOp.Wrap(axes, alignment, unbounded.flag() ?: false)
}

private fun shadow(args: List<JsonElement>): ToolPkgModifierOp.Shadow? {
    val options = args.firstOrNull() as? JsonObject
    if (args.size > 3 || (options != null && args.size != 1)) return null
    val elevation = if (options != null) options["elevation"] else args.firstOrNull()
    val shape = if (options != null) options["shape"] else args.getOrNull(1)
    val clip = if (options != null) options["clip"] else args.getOrNull(2)
    val value = elevation.bounded(0f, MaxElevation) ?: return null
    if (!shape.validShape() || (clip.specified() && clip.flag() == null)) return null
    return ToolPkgModifierOp.Shadow(value, shape.shape(), clip.flag() ?: (value > 0f))
}

private fun insets(type: ToolPkgInsets, args: List<JsonElement>): ToolPkgModifierOp.Insets? =
    ToolPkgModifierOp.Insets(type).takeIf { args.isEmpty() }

private fun JsonElement?.alignment(): ToolPkgAlignment? {
    return when (text()?.lowercase()) {
        "start" -> ToolPkgAlignment.Start
        "end" -> ToolPkgAlignment.End
        "left" -> ToolPkgAlignment.Left
        "right" -> ToolPkgAlignment.Right
        "top" -> ToolPkgAlignment.Top
        "bottom" -> ToolPkgAlignment.Bottom
        "center" -> ToolPkgAlignment.Center
        "centerhorizontally" -> ToolPkgAlignment.CenterHorizontally
        "centervertically" -> ToolPkgAlignment.CenterVertically
        "topstart", "starttop" -> ToolPkgAlignment.TopStart
        "topcenter", "centertop" -> ToolPkgAlignment.TopCenter
        "topend", "endtop" -> ToolPkgAlignment.TopEnd
        "centerstart", "startcenter" -> ToolPkgAlignment.CenterStart
        "centerend", "endcenter" -> ToolPkgAlignment.CenterEnd
        "bottomstart", "startbottom" -> ToolPkgAlignment.BottomStart
        "bottomcenter", "centerbottom" -> ToolPkgAlignment.BottomCenter
        "bottomend", "endbottom" -> ToolPkgAlignment.BottomEnd
        // Alignment must resolve to a supported position before entering Compose.
        else -> return null
    }
}

private fun JsonElement?.validShape(): Boolean = !specified() || shape() != null

private fun JsonElement?.shape(): ToolPkgShape? {
    val options = this as? JsonObject ?: return null
    val type = if (options["type"].specified()) options["type"].text() ?: return null else "rounded"
    if (type == "circle" || type == "pill") return ToolPkgShape.Circle
    if (type != "rounded" && type != "cut") return null
    val cornerKeys = listOf("topStart", "topEnd", "bottomEnd", "bottomStart")
    val absoluteKeys = listOf("topLeft", "topRight", "bottomRight", "bottomLeft")
    val absolute = absoluteKeys.any { options[it].specified() } && cornerKeys.none { options[it].specified() }
    val fallback = options["cornerRadius"].or(options["radius"])
    val keys = if (absolute) absoluteKeys else cornerKeys
    val corners = keys.map { options[it].or(fallback) }
    if (corners.any { it.specified() && it.dpValue() == null }) return null
    val (topStart, topEnd, bottomEnd, bottomStart) = corners.map { it.dpValue() ?: 0f }
    return ToolPkgShape.Corners(ToolPkgCorners(topStart, topEnd, bottomEnd, bottomStart), type == "cut", absolute)
}

private fun JsonElement?.paint(): ToolPkgPaint? {
    val options = this as? JsonObject
    if (options?.get("type").text() != "verticalGradient") return color()?.let { ToolPkgPaint.Solid(it) }
    val stops = options?.get("colors") as? JsonArray ?: return null
    if (stops.size !in 2..16) return null
    return ToolPkgPaint.Gradient(stops.map { it.color() ?: return null })
}

private fun JsonElement?.color(): ToolPkgColor? {
    text()?.let { return ToolPkgColor(it, null) }
    val options = this as? JsonObject ?: return null
    val token = options["__colorToken"].text() ?: return null
    val alpha = options["alpha"]
    if (alpha.specified() && alpha.bounded(0f, 1f) == null) return null
    return ToolPkgColor(token, alpha.bounded(0f, 1f))
}
