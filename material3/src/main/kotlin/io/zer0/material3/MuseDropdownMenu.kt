package io.zer0.material3

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

/** The host supplies a window exit transition without retaining a focusable popup during dismissal. */
val LocalMuseDropdownWindowEffect = staticCompositionLocalOf<@Composable () -> Unit> { {} }

private object DropdownTokens {
    val gap = 6.dp
    val windowMargin = 48.dp
    val horizontalMargin = 8.dp
    val verticalPadding = 8.dp
    val tonalElevation = 0.dp
    val minWidth = 184.dp
    val maxHeight = 304.dp
    val rowInset = 6.dp
    val contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
    val checkSize = 20.dp
    val shadow = 3.dp
    const val OUTLINE_ALPHA = 0.10f
    const val SELECTION_TINT = 0.04f
    const val SELECTION_OUTLINE = 0.08f
    const val ENTER_SCALE = 0.94f
    const val ENTER_MILLIS = 180
    const val SELECTION_MILLIS = 120
    val easeOut = CubicBezierEasing(0.33f, 1f, 0.68f, 1f)
}

private class DropdownOrigin {
    var coordinates: LayoutCoordinates? = null
    var releasingX: Float? = null
    var openingX: Float? = null
}

private val LocalDropdownOrigin = staticCompositionLocalOf<DropdownOrigin?> { null }

/** Place the trigger and menu here. Use the supplied open callback for click and semantic actions. */
@Composable
fun MuseDropdownAnchor(
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    propagateMinConstraints: Boolean = false,
    content: @Composable (open: () -> Unit) -> Unit,
) {
    val origin = remember { DropdownOrigin() }
    val anchor = modifier.onGloballyPositioned { origin.coordinates = it }
        .pointerInput(origin) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val x = origin.coordinates?.takeIf { it.isAttached }?.localToWindow(down.position)?.x
                if (waitForUpOrCancellation(pass = PointerEventPass.Initial) != null) {
                    // Only the trigger's click during this up event may claim the down position.
                    origin.releasingX = x
                    try {
                        awaitPointerEvent(PointerEventPass.Final)
                    } finally {
                        origin.releasingX = null
                    }
                }
            }
        }
    CompositionLocalProvider(LocalDropdownOrigin provides origin) {
        Box(modifier = anchor, propagateMinConstraints = propagateMinConstraints) {
            content {
                origin.openingX = origin.releasingX
                onOpen()
            }
        }
    }
}

/** A plain Box remains supported for menus opened without a pointer. */
@Composable
fun MuseDropdownMenu(expanded: Boolean, onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val scrollState = rememberScrollState()
    if (!expanded) return
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val gap = with(density) { DropdownTokens.gap.roundToPx() }
    val margin = with(density) { DropdownTokens.windowMargin.roundToPx() }
    val sideMargin = with(density) { DropdownTokens.horizontalMargin.roundToPx() }
    val windowWidth = LocalWindowInfo.current.containerSize.width
    val maxWidth = with(density) {
        if (windowWidth > sideMargin * 2) (windowWidth - sideMargin * 2).toDp() else Dp.Unspecified
    }
    val pressX = LocalDropdownOrigin.current?.openingX
    val pivot = remember { mutableStateOf(Offset.Zero) }
    val provider = remember(gap, margin, sideMargin, pressX) {
        DropdownPositionProvider(gap, margin, sideMargin, pressX) { pivot.value = it }
    }
    Popup(
        popupPositionProvider = provider,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true),
    ) {
        LocalMuseDropdownWindowEffect.current.invoke()
        val progress = remember { Animatable(DropdownTokens.ENTER_SCALE) }
        // The popup shares the Compose clock and its platform duration scale.
        val motion = rememberCoroutineScope().coroutineContext[MotionDurationScale]
        LaunchedEffect(progress) {
            progress.animateTo(1f, tween(DropdownTokens.ENTER_MILLIS, easing = DropdownTokens.easeOut))
        }
        Surface(
            modifier = Modifier.widthIn(max = maxWidth).widthIn(min = DropdownTokens.minWidth)
                .heightIn(max = DropdownTokens.maxHeight)
                .drawWithContent {
                    val zoom = if (motion?.scaleFactor == 0f) 1f else progress.value
                    // Drawing the scale keeps focus and pointer bounds at their laid-out positions.
                    scale(zoom, pivot = pivot.value) { this@drawWithContent.drawContent() }
                },
            shape = MaterialTheme.shapes.large,
            color = colors.surface,
            tonalElevation = DropdownTokens.tonalElevation,
            shadowElevation = DropdownTokens.shadow,
            border = BorderStroke(Dp.Hairline, colors.onSurface.copy(alpha = DropdownTokens.OUTLINE_ALPHA)),
        ) {
            Column(
                modifier = Modifier.width(IntrinsicSize.Max)
                    .verticalScroll(scrollState)
                    .padding(vertical = DropdownTokens.verticalPadding),
                content = content,
            )
        }
    }
}

internal class DropdownPositionProvider(
    private val gap: Int,
    private val margin: Int,
    private val sideMargin: Int = 0,
    private val pressX: Float? = null,
    private val onPivotChanged: (Offset) -> Unit,
) : PopupPositionProvider {

    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val maxX = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
        val maxY = (windowSize.height - popupContentSize.height).coerceAtLeast(0)
        val originX = pressX ?: (anchorBounds.left + anchorBounds.right) / 2f
        val midpoint = windowSize.width / 2f
        val alignRight = when {
            originX == midpoint && pressX == null -> layoutDirection == LayoutDirection.Rtl
            else -> originX >= midpoint
        }
        val preferredX = if (alignRight) anchorBounds.right - popupContentSize.width else anchorBounds.left
        val insetX = minOf(sideMargin, maxX / 2)
        val x = preferredX.coerceIn(insetX, maxX - insetX)
        val windowInset = minOf(margin, maxY / 2)
        val allowedY = windowInset..(maxY - windowInset)
        val below = anchorBounds.bottom + gap
        val above = anchorBounds.top - gap - popupContentSize.height
        val y = when {
            below in allowedY -> below
            above in allowedY -> above
            anchorBounds.center.y > windowSize.height / 2 -> above.coerceIn(allowedY)
            else -> below.coerceIn(allowedY)
        }
        val pivotX = (originX - x).coerceIn(0f, popupContentSize.width.toFloat())
        val pivotY = (anchorBounds.center.y - y).coerceIn(0, popupContentSize.height)
        onPivotChanged(Offset(pivotX, pivotY.toFloat()))
        return IntOffset(x, y)
    }
}

/** Use the same low-contrast surface and inset hairline for popup and inline choices. */
fun Modifier.museChoiceSurface(colors: ColorScheme, shape: Shape, selection: () -> Float): Modifier =
    clip(shape).drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        val fill = colors.primary.copy(alpha = DropdownTokens.SELECTION_TINT).compositeOver(colors.surface)
        val edge = colors.primary.copy(alpha = DropdownTokens.SELECTION_OUTLINE)
        val stroke = Stroke(width = 2f) // Clipping leaves one physical pixel inside the shape.
        onDrawBehind {
            val fraction = selection()
            if (fraction > 0f) {
                drawRect(fill, alpha = fraction)
                drawOutline(outline, edge, alpha = fraction, style = stroke)
            }
        }
    }

/** Reserve the check column for every choice so changing the selection never shifts the labels. */
@Composable
fun MuseDropdownOption(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    selected: Boolean? = null,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    // Opening may reveal the saved choice. Later state changes must leave the list under the user's finger.
    val initiallySelected = remember { selected == true }
    val focusSelection = if (initiallySelected) {
        val requester = remember { BringIntoViewRequester() }
        LaunchedEffect(requester) {
            withFrameNanos { }
            requester.bringIntoView()
        }
        Modifier.bringIntoViewRequester(requester)
    } else {
        Modifier
    }
    val selection = if (selected != null) {
        animateFloatAsState(
            targetValue = if (selected) 1f else 0f,
            animationSpec = tween(DropdownTokens.SELECTION_MILLIS, easing = DropdownTokens.easeOut),
            label = "dropdown selection",
        )
    } else {
        null
    }
    val row = modifier.then(focusSelection).padding(horizontal = DropdownTokens.rowInset)
        .museChoiceSurface(colors, MaterialTheme.shapes.medium) { selection?.value ?: 0f }
    DropdownMenuItem(
        text = text,
        onClick = onClick,
        enabled = enabled,
        modifier = if (selected == null) row else row.semantics { this.selected = selected },
        contentPadding = DropdownTokens.contentPadding,
        colors = MenuDefaults.itemColors(
            textColor = if (selected == true) colors.primary else colors.onSurface,
            trailingIconColor = colors.primary,
        ),
        trailingIcon = if (selected == null) {
            null
        } else {
            {
                Box(Modifier.size(DropdownTokens.checkSize)) {
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = null,
                        modifier = Modifier.drawWithContent {
                            val fraction = selection?.value ?: 0f
                            if (fraction > 0f) scale(fraction) { this@drawWithContent.drawContent() }
                        },
                    )
                }
            }
        },
    )
}
