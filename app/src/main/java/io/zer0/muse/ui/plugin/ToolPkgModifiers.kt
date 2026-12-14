package io.zer0.muse.ui.plugin

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.requiredSizeIn
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.AbsoluteCutCornerShape
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.serialization.json.JsonNull
import kotlin.math.abs
import kotlin.math.roundToInt

// Keeping both axes below this pixel limit leaves room for them in packed constraints.
private const val MaxViewportMeasurePx = 8190
private const val MinInteractiveAlpha = 0.05f
private const val MinInteractiveScale = 0.1f
private const val MaxTreeScale = 8f

private fun Float.localScale(value: Float): Float {
    val limit = MaxTreeScale / coerceAtLeast(1f)
    return value.coerceIn(-limit, limit)
}

internal data class ToolPkgVisualState(val alpha: Float = 1f, val scale: Float = 1f) {
    val interactive: Boolean get() = alpha >= MinInteractiveAlpha && scale >= MinInteractiveScale

    fun after(ops: List<ToolPkgModifierOp>): ToolPkgVisualState = ops.fold(this) { state, op ->
        when (op) {
            is ToolPkgModifierOp.Alpha -> state.copy(alpha = state.alpha * op.value)
            is ToolPkgModifierOp.Scale -> state.copy(scale = state.scale * abs(state.scale.localScale(op.value)))
            else -> state
        }
    }
}

@Composable
internal fun ToolPkgViewport(modifier: Modifier, content: @Composable () -> Unit) {
    val configuration = LocalViewConfiguration.current
    val exactTouchBounds = remember(configuration) {
        object : ViewConfiguration by configuration {
            // A guest can place small controls beside the approval controls.
            override val minimumTouchTargetSize = DpSize.Zero
        }
    }
    Box(
        modifier.fillMaxWidth().clipToBounds().layout { measurable, incoming ->
            val child = measurable.measure(
                incoming.copy(
                    maxWidth = incoming.maxWidth.coerceAtMost(MaxViewportMeasurePx).coerceAtLeast(incoming.minWidth),
                    maxHeight = incoming.maxHeight.coerceAtMost(MaxViewportMeasurePx).coerceAtLeast(incoming.minHeight),
                ),
            )
            layout(child.width, child.height) { child.placeRelative(0, 0) }
        },
    ) {
        CompositionLocalProvider(LocalViewConfiguration provides exactTouchBounds, content = content)
    }
}

internal sealed interface ToolPkgModifierParent {
    data object Unscoped : ToolPkgModifierParent
    data class InRow(val scope: RowScope) : ToolPkgModifierParent
    data class InColumn(val scope: ColumnScope) : ToolPkgModifierParent
    data class InBox(val scope: BoxScope) : ToolPkgModifierParent
}

@Composable
internal fun Modifier.applyToolPkgModifiers(
    ops: List<ToolPkgModifierOp>,
    parent: ToolPkgModifierParent,
    active: Boolean,
    interactive: Boolean,
    parentScale: Float,
    submit: ToolPkgAction,
): Modifier {
    val windowHeightPx = LocalWindowInfo.current.containerSize.height
    val (maxDimension, fillHeight) = with(LocalDensity.current) {
        MaxViewportMeasurePx.toDp() to
            (windowHeightPx.takeIf { it > 0 }?.coerceAtMost(MaxViewportMeasurePx) ?: MaxViewportMeasurePx).toDp()
    }
    var chain = this
    var scale = parentScale
    for (op in ops) {
        chain = when (op) {
            is ToolPkgModifierOp.Fill -> when (op.axes) {
                ToolPkgAxes.Width -> chain.fillMaxWidth(op.fraction)
                ToolPkgAxes.Height -> chain.heightIn(max = fillHeight).fillMaxHeight(op.fraction)
                ToolPkgAxes.Both -> chain.heightIn(max = fillHeight).fillMaxSize(op.fraction)
            }
            is ToolPkgModifierOp.Size -> chain.toolPkgSize(op, maxDimension)
            is ToolPkgModifierOp.Bounds -> chain.toolPkgBounds(op, maxDimension)
            is ToolPkgModifierOp.MinSize -> chain.defaultMinSize(op.width.boundedDp(maxDimension), op.height.boundedDp(maxDimension))
            is ToolPkgModifierOp.Padding -> chain.padding(op.start.dp, op.top.dp, op.end.dp, op.bottom.dp)
            is ToolPkgModifierOp.Offset -> chain.offset(op.x.dp, op.y.dp)
            is ToolPkgModifierOp.Wrap -> chain.toolPkgWrap(op)
            is ToolPkgModifierOp.AspectRatio -> chain.boundedAspectRatio(op.ratio)
            is ToolPkgModifierOp.Alpha -> chain.alpha(op.value)
            is ToolPkgModifierOp.Rotate -> chain.rotate(op.degrees)
            is ToolPkgModifierOp.Scale -> {
                val value = scale.localScale(op.value)
                scale *= abs(value)
                chain.scale(value)
            }
            is ToolPkgModifierOp.ZIndex -> chain.zIndex(op.value)
            is ToolPkgModifierOp.Background -> chain.toolPkgBackground(op)
            is ToolPkgModifierOp.Border -> chain.toolPkgBorder(op)
            is ToolPkgModifierOp.Clip -> chain.clip(op.shape.composeShape())
            ToolPkgModifierOp.ClipToBounds -> chain.clipToBounds()
            is ToolPkgModifierOp.Shadow -> chain.shadow(op.elevation.dp, op.shape.composeShape(), op.clip)
            is ToolPkgModifierOp.Click -> if (interactive) {
                chain.clickable(enabled = active) { submit(op.action, JsonNull, false) }
            } else {
                chain
            }
            is ToolPkgModifierOp.Insets -> when (op.type) {
                ToolPkgInsets.Ime -> chain.imePadding()
                ToolPkgInsets.StatusBars -> chain.statusBarsPadding()
                ToolPkgInsets.NavigationBars -> chain.navigationBarsPadding()
                ToolPkgInsets.SystemBars -> chain.systemBarsPadding()
                ToolPkgInsets.SafeDrawing -> chain.safeDrawingPadding()
            }
            is ToolPkgModifierOp.Weight -> when (parent) {
                is ToolPkgModifierParent.InRow -> with(parent.scope) { chain.weight(op.weight, op.fill) }
                is ToolPkgModifierParent.InColumn -> with(parent.scope) { chain.weight(op.weight, op.fill) }
                is ToolPkgModifierParent.InBox, ToolPkgModifierParent.Unscoped -> chain
            }
            is ToolPkgModifierOp.Align -> chain.toolPkgAlign(op.alignment, parent)
            ToolPkgModifierOp.MatchParentSize -> when (parent) {
                is ToolPkgModifierParent.InBox -> with(parent.scope) { chain.matchParentSize() }
                is ToolPkgModifierParent.InRow, is ToolPkgModifierParent.InColumn, ToolPkgModifierParent.Unscoped -> chain
            }
        }
    }
    return chain
}

private fun Float?.boundedDp(max: Dp): Dp = this?.dp?.coerceAtMost(max) ?: Dp.Unspecified

private fun Modifier.toolPkgSize(op: ToolPkgModifierOp.Size, max: Dp): Modifier {
    val width = op.width?.dp?.coerceAtMost(max)
    val height = op.height?.dp?.coerceAtMost(max)
    return if (op.required) {
        when {
            width != null && height != null -> requiredSize(width, height)
            width != null -> requiredWidth(width)
            height != null -> requiredHeight(height)
            else -> this
        }
    } else {
        when {
            width != null && height != null -> size(width, height)
            width != null -> width(width)
            height != null -> height(height)
            else -> this
        }
    }
}

private fun Modifier.toolPkgBounds(op: ToolPkgModifierOp.Bounds, max: Dp): Modifier {
    val minWidth = op.minWidth.boundedDp(max)
    val minHeight = op.minHeight.boundedDp(max)
    val maxWidth = op.maxWidth.boundedDp(max)
    val maxHeight = op.maxHeight.boundedDp(max)
    return if (op.required) {
        requiredSizeIn(minWidth, minHeight, maxWidth, maxHeight)
    } else {
        sizeIn(minWidth, minHeight, maxWidth, maxHeight)
    }
}

private fun Modifier.boundedAspectRatio(ratio: Float): Modifier = layout { measurable, constraints ->
    fun fitting(width: Int, height: Int): IntSize? =
        if (width > 0 && height > 0 && width in constraints.minWidth..constraints.maxWidth.coerceAtMost(MaxViewportMeasurePx) &&
            height in constraints.minHeight..constraints.maxHeight.coerceAtMost(MaxViewportMeasurePx)
        ) {
            IntSize(width, height)
        } else {
            null
        }

    val width = if (constraints.hasBoundedWidth) constraints.maxWidth else MaxViewportMeasurePx
    val height = if (constraints.hasBoundedHeight) constraints.maxHeight else MaxViewportMeasurePx
    val target = fitting(width, (width / ratio).roundToInt())
        ?: fitting((height * ratio).roundToInt(), height)
        ?: fitting(constraints.minWidth, (constraints.minWidth / ratio).roundToInt())
        ?: fitting((constraints.minHeight * ratio).roundToInt(), constraints.minHeight)
    // The parent retains its bounds when the requested ratio cannot fit.
    val child = measurable.measure(target?.let { Constraints.fixed(it.width, it.height) } ?: constraints)
    layout(child.width, child.height) { child.placeRelative(0, 0) }
}

private fun Modifier.toolPkgWrap(op: ToolPkgModifierOp.Wrap): Modifier {
    if (op.unbounded) return boundedOverflowWrap(op)
    return when (op.axes) {
        ToolPkgAxes.Width -> op.align.horizontal()?.let { wrapContentWidth(it) } ?: this
        ToolPkgAxes.Height -> op.align.vertical()?.let { wrapContentHeight(it) } ?: this
        ToolPkgAxes.Both -> op.align.box()?.let { wrapContentSize(it) } ?: this
    }
}

private fun Modifier.boundedOverflowWrap(op: ToolPkgModifierOp.Wrap): Modifier {
    val wrapWidth = op.axes != ToolPkgAxes.Height
    val wrapHeight = op.axes != ToolPkgAxes.Width
    val alignment = when (op.axes) {
        ToolPkgAxes.Width -> op.align.horizontal()?.let { horizontal ->
            Alignment { size, space, direction -> IntOffset(horizontal.align(size.width, space.width, direction), 0) }
        }
        ToolPkgAxes.Height -> op.align.vertical()?.let { vertical ->
            Alignment { size, space, _ -> IntOffset(0, vertical.align(size.height, space.height)) }
        }
        ToolPkgAxes.Both -> op.align.box()
    } ?: return this
    return layout { measurable, constraints ->
        // Overflow measurement still has a finite cap, including inside a scrolling parent.
        val child = measurable.measure(
            Constraints.fitPrioritizingWidth(
                minWidth = if (wrapWidth) 0 else constraints.minWidth,
                maxWidth = if (wrapWidth) MaxViewportMeasurePx else constraints.maxWidth,
                minHeight = if (wrapHeight) 0 else constraints.minHeight,
                maxHeight = if (wrapHeight) MaxViewportMeasurePx else constraints.maxHeight,
            ),
        )
        val width = constraints.constrainWidth(child.width)
        val height = constraints.constrainHeight(child.height)
        val position = alignment.align(IntSize(child.width, child.height), IntSize(width, height), layoutDirection)
        layout(width, height) { child.place(position) }
    }
}

private fun Modifier.toolPkgAlign(alignment: ToolPkgAlignment, parent: ToolPkgModifierParent): Modifier = when (parent) {
    is ToolPkgModifierParent.InRow -> with(parent.scope) { alignment.vertical()?.let { align(it) } ?: this@toolPkgAlign }
    is ToolPkgModifierParent.InColumn -> with(parent.scope) { alignment.horizontal()?.let { align(it) } ?: this@toolPkgAlign }
    is ToolPkgModifierParent.InBox -> with(parent.scope) { alignment.box()?.let { align(it) } ?: this@toolPkgAlign }
    ToolPkgModifierParent.Unscoped -> this
}

private fun ToolPkgAlignment.horizontal(): Alignment.Horizontal? {
    return when (this) {
        ToolPkgAlignment.Start -> Alignment.Start
        ToolPkgAlignment.End -> Alignment.End
        ToolPkgAlignment.Left -> AbsoluteAlignment.Left
        ToolPkgAlignment.Right -> AbsoluteAlignment.Right
        ToolPkgAlignment.Center, ToolPkgAlignment.CenterHorizontally -> Alignment.CenterHorizontally
        ToolPkgAlignment.Top, ToolPkgAlignment.Bottom, ToolPkgAlignment.CenterVertically,
        ToolPkgAlignment.TopStart, ToolPkgAlignment.TopCenter, ToolPkgAlignment.TopEnd,
        ToolPkgAlignment.CenterStart, ToolPkgAlignment.CenterEnd,
        ToolPkgAlignment.BottomStart, ToolPkgAlignment.BottomCenter, ToolPkgAlignment.BottomEnd,
        -> return null
    }
}

private fun ToolPkgAlignment.vertical(): Alignment.Vertical? {
    return when (this) {
        ToolPkgAlignment.Top, ToolPkgAlignment.Start -> Alignment.Top
        ToolPkgAlignment.Bottom, ToolPkgAlignment.End -> Alignment.Bottom
        ToolPkgAlignment.Center, ToolPkgAlignment.CenterVertically -> Alignment.CenterVertically
        ToolPkgAlignment.Left, ToolPkgAlignment.Right, ToolPkgAlignment.CenterHorizontally,
        ToolPkgAlignment.TopStart, ToolPkgAlignment.TopCenter, ToolPkgAlignment.TopEnd,
        ToolPkgAlignment.CenterStart, ToolPkgAlignment.CenterEnd,
        ToolPkgAlignment.BottomStart, ToolPkgAlignment.BottomCenter, ToolPkgAlignment.BottomEnd,
        -> return null
    }
}

private fun ToolPkgAlignment.box(): Alignment? {
    return when (this) {
        ToolPkgAlignment.TopStart -> Alignment.TopStart
        ToolPkgAlignment.TopCenter -> Alignment.TopCenter
        ToolPkgAlignment.TopEnd -> Alignment.TopEnd
        ToolPkgAlignment.CenterStart -> Alignment.CenterStart
        ToolPkgAlignment.Center -> Alignment.Center
        ToolPkgAlignment.CenterEnd -> Alignment.CenterEnd
        ToolPkgAlignment.BottomStart -> Alignment.BottomStart
        ToolPkgAlignment.BottomCenter -> Alignment.BottomCenter
        ToolPkgAlignment.BottomEnd -> Alignment.BottomEnd
        ToolPkgAlignment.Start, ToolPkgAlignment.End, ToolPkgAlignment.Left, ToolPkgAlignment.Right,
        ToolPkgAlignment.Top, ToolPkgAlignment.Bottom, ToolPkgAlignment.CenterHorizontally,
        ToolPkgAlignment.CenterVertically,
        -> return null
    }
}

private fun ToolPkgShape?.composeShape(): Shape = when (this) {
    null -> RectangleShape
    ToolPkgShape.Circle -> CircleShape
    is ToolPkgShape.Corners -> {
        val (topStart, topEnd, bottomEnd, bottomStart) = values
        when {
            cut && absolute -> AbsoluteCutCornerShape(topStart.dp, topEnd.dp, bottomEnd.dp, bottomStart.dp)
            cut -> CutCornerShape(topStart.dp, topEnd.dp, bottomEnd.dp, bottomStart.dp)
            absolute -> AbsoluteRoundedCornerShape(topStart.dp, topEnd.dp, bottomEnd.dp, bottomStart.dp)
            else -> RoundedCornerShape(topStart.dp, topEnd.dp, bottomEnd.dp, bottomStart.dp)
        }
    }
}

@Composable
private fun Modifier.toolPkgBackground(op: ToolPkgModifierOp.Background): Modifier {
    val shape = op.shape.composeShape()
    return when (val paint = op.paint) {
        is ToolPkgPaint.Solid -> paint.color.composeColor().let { if (it == Color.Unspecified) this else background(it, shape) }
        is ToolPkgPaint.Gradient -> paint.composeBrush()?.let { background(it, shape) } ?: this
    }
}

@Composable
private fun Modifier.toolPkgBorder(op: ToolPkgModifierOp.Border): Modifier {
    val shape = op.shape.composeShape()
    return when (val paint = op.paint) {
        is ToolPkgPaint.Solid -> paint.color.composeColor().let { if (it == Color.Unspecified) this else border(op.width.dp, it, shape) }
        is ToolPkgPaint.Gradient -> paint.composeBrush()?.let { border(op.width.dp, it, shape) } ?: this
    }
}

@Composable
private fun ToolPkgPaint.Gradient.composeBrush(): Brush? {
    val colors = stops.map { it.composeColor() }
    if (Color.Unspecified in colors) return null
    return Brush.verticalGradient(colors)
}

@Composable
private fun ToolPkgColor.composeColor(): Color {
    val palette = MaterialTheme.colorScheme
    val color = when (name) {
        "transparent" -> Color.Transparent
        "background" -> palette.background
        "onBackground" -> palette.onBackground
        "outline" -> palette.outline
        "surfaceTint" -> palette.surfaceTint
        "surfaceBright" -> palette.surfaceBright
        "surfaceDim" -> palette.surfaceDim
        "surfaceContainerLowest" -> palette.surfaceContainerLowest
        "surfaceContainerLow" -> palette.surfaceContainerLow
        "surfaceContainerHigh" -> palette.surfaceContainerHigh
        "surfaceContainerHighest" -> palette.surfaceContainerHighest
        "onSecondary" -> palette.onSecondary
        "secondaryContainer" -> palette.secondaryContainer
        "onSecondaryContainer" -> palette.onSecondaryContainer
        "tertiary" -> palette.tertiary
        "onTertiary" -> palette.onTertiary
        "tertiaryContainer" -> palette.tertiaryContainer
        "onTertiaryContainer" -> palette.onTertiaryContainer
        "onError" -> palette.onError
        "errorContainer" -> palette.errorContainer
        "onErrorContainer" -> palette.onErrorContainer
        "inverseSurface" -> palette.inverseSurface
        "inverseOnSurface" -> palette.inverseOnSurface
        "inversePrimary" -> palette.inversePrimary
        "scrim" -> palette.scrim
        else -> pluginColor(name, Color.Unspecified)
    }
    val opacity = alpha
    return if (opacity != null && color != Color.Unspecified) color.copy(alpha = opacity) else color
}
