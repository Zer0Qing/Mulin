package io.zer0.muse.ui.common.form

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.zer0.muse.R
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal data class JumpRailAnchor(val index: Int, val key: String, val replacementKey: String = key)

internal class JumpRailAnchors(val rows: List<JumpRailAnchor>) {
    private val byKey = rows.associateBy(JumpRailAnchor::key)
    private val byReplacement = rows.asReversed().associateBy(JumpRailAnchor::replacementKey)

    fun find(key: String): JumpRailAnchor? = byKey[key]
    fun resolve(anchor: JumpRailAnchor): JumpRailAnchor? = find(anchor.key) ?: byReplacement[anchor.replacementKey]
}

private data class RailPlacement(val origin: Offset = Offset.Zero, val rootSize: IntSize = IntSize.Zero)

private data class RailBounds(val left: Float, val right: Float, val top: Float, val bottom: Float) {
    fun contains(position: Offset) = position.x >= left && position.x < right && position.y in top..bottom
}

/**
 * Attach to the LazyColumn itself so the list and its children stay on the pointer dispatch path.
 * The edge width comes from existing message margins. Drawing never affects list measurement.
 */
@Composable
internal fun Modifier.museJumpRail(
    listState: LazyListState,
    sessionId: String?,
    contentPadding: PaddingValues,
    edgeWidth: Dp,
    anchors: () -> JumpRailAnchors,
    onNavigationChanged: (Boolean) -> Unit,
    isCurrentSession: () -> Boolean = { true },
): Modifier {
    if (sessionId.isNullOrBlank()) return this
    val scrollable by remember(listState) {
        derivedStateOf { listState.canScrollBackward || listState.canScrollForward }
    }
    if (!scrollable) return this

    return key(listState, sessionId) {
        val scope = rememberCoroutineScope()
        val navigationChanged by rememberUpdatedState(onNavigationChanged)
        val currentAnchors by rememberUpdatedState(anchors)
        val sessionIsCurrent by rememberUpdatedState(isCurrentSession)
        val haptic by rememberUpdatedState(LocalHapticFeedback.current)
        val layoutDirection by rememberUpdatedState(LocalLayoutDirection.current)
        val systemBars by rememberUpdatedState(
            WindowInsets.statusBars.union(WindowInsets.navigationBars).union(WindowInsets.displayCutout),
        )
        var placement by remember { mutableStateOf(RailPlacement()) }
        val viewport by rememberUpdatedState(contentPadding)
        val gutter by rememberUpdatedState(edgeWidth)
        fun Density.railBounds(width: Float, height: Float): RailBounds {
            val origin = placement.origin
            val root = placement.rootSize
            val rtl = layoutDirection == LayoutDirection.Rtl
            val safeLeft = systemBars.getLeft(this, layoutDirection) - origin.x
            val safeRight = root.width - systemBars.getRight(this, layoutDirection) - origin.x
            val safeBottom = root.height - systemBars.getBottom(this) - origin.y
            return RailBounds(
                left = if (rtl) maxOf(0f, safeLeft) else width - gutter.toPx(),
                right = if (rtl) gutter.toPx() else minOf(width, safeRight),
                top = maxOf(viewport.calculateTopPadding().toPx(), systemBars.getTop(this) - origin.y),
                bottom = minOf(height - viewport.calculateBottomPadding().toPx(), safeBottom),
            )
        }

        val interaction = remember { JumpRailInteraction() }
        fun beginNavigation() {
            interaction.settle?.cancel()
            interaction.seek?.cancel()
            interaction.navigating = true
            navigationChanged(true)
        }
        fun finishNavigation(keepLastSeek: Boolean) {
            interaction.dragging = false
            if (!keepLastSeek) interaction.seek?.cancel()
            val lastSeek = interaction.seek
            interaction.settle = scope.launch {
                lastSeek?.join()
                interaction.navigating = false
                navigationChanged(false)
            }
        }
        DisposableEffect(interaction) {
            onDispose {
                if (interaction.navigating) navigationChanged(false)
            }
        }

        fun jumpToEdge(top: Boolean): Boolean {
            if (!sessionIsCurrent() || listState.layoutInfo.totalItemsCount == 0) return false
            beginNavigation()
            interaction.seek = scope.launch {
                if (sessionIsCurrent()) listState.seekRailEdge(first = top != listState.layoutInfo.reverseLayout)
            }
            finishNavigation(keepLastSeek = true)
            return true
        }

        val jumpTop = stringResource(R.string.chat_jump_to_top_cd)
        val jumpBottom = stringResource(R.string.chat_jump_to_bottom_cd)
        val reducedMotion = MuseMotion.isReducedMotion()
        val fadeSpec = MuseMotion.tween<Float>(MuseAnimation.CONTENT_EXIT_MS)
        val transition = updateTransition(interaction.dragging, label = "jumpRail")
        val alpha by transition.animateFloat(
            transitionSpec = { if (targetState || reducedMotion) snap() else fadeSpec },
            label = "thumbAlpha",
        ) { dragging -> if (dragging) 1f else 0f }
        val thumbColor = MaterialTheme.colorScheme.onSurfaceVariant

        this
            .onGloballyPositioned { coordinates ->
                placement = RailPlacement(coordinates.positionInRoot(), coordinates.findRootCoordinates().size)
            }
            .semantics {
                customActions = listOf(
                    CustomAccessibilityAction(jumpTop) { jumpToEdge(top = true) },
                    CustomAccessibilityAction(jumpBottom) { jumpToEdge(top = false) },
                )
            }
            .drawWithContent {
                drawContent()
                if (alpha <= 0f) return@drawWithContent
                val bounds = railBounds(size.width, size.height)
                val width = MuseSpacing.xs.toPx()
                val inset = MuseSpacing.xxs.toPx()
                val x = if (layoutDirection == LayoutDirection.Rtl) bounds.left + inset else bounds.right - inset - width
                val height = minOf(MuseIconSizes.touchTarget.toPx(), bounds.bottom - bounds.top)
                if (x < bounds.left || x + width > bounds.right || height <= 0f) return@drawWithContent
                val y = (interaction.thumbY - height / 2f).coerceIn(bounds.top, bounds.bottom - height)
                drawRoundRect(
                    color = thumbColor,
                    topLeft = Offset(x, y),
                    size = Size(width, height),
                    cornerRadius = CornerRadius(width / 2f),
                    alpha = alpha,
                )
            }
            .pointerInput(interaction) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val bounds = railBounds(size.width.toFloat(), size.height.toFloat())
                    if (down.type != PointerType.Touch || !bounds.contains(down.position)) return@awaitEachGesture
                    val held = awaitRailHold(down, bounds) ?: return@awaitEachGesture
                    if (!sessionIsCurrent()) return@awaitEachGesture
                    val drag = listState.captureRailDrag(currentAnchors(), bounds) ?: return@awaitEachGesture
                    beginNavigation()
                    if (listState.isScrollInProgress) {
                        interaction.seek = scope.launch { listState.stopScroll(MutatePriority.UserInput) }
                    }
                    interaction.thumbY = held.position.y
                    interaction.dragging = true
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    var released = false
                    try {
                        released = dragAlongRail(held, bounds, drag, isValid = {
                            sessionIsCurrent() && railBounds(size.width.toFloat(), size.height.toFloat()) == bounds
                        }) { y, fraction ->
                            interaction.thumbY = y
                            interaction.seek?.cancel()
                            interaction.seek = scope.launch {
                                if (sessionIsCurrent()) drag.seek(listState, fraction, currentAnchors())
                            }
                        }
                    } finally {
                        finishNavigation(keepLastSeek = released)
                    }
                }
            }
    }
}

private class JumpRailInteraction {
    var thumbY by mutableStateOf(0f)
    var dragging by mutableStateOf(false)
    var navigating = false
    var seek: Job? = null
    var settle: Job? = null
}

private suspend fun AwaitPointerEventScope.awaitRailHold(down: PointerInputChange, bounds: RailBounds): PointerInputChange? {
    var latest = down
    val cancelled = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Final)
            val change = event.changes.singleOrNull { it.id == down.id } ?: break
            if (change.isConsumed || !change.pressed || !bounds.contains(change.position) ||
                (change.position - down.position).getDistance() > viewConfiguration.touchSlop ||
                event.changes.any { it.id != down.id && it.pressed }
            ) {
                break
            }
            latest = change
        }
        true
    }
    return latest.takeIf { cancelled == null }
}

private suspend fun AwaitPointerEventScope.dragAlongRail(
    held: PointerInputChange,
    bounds: RailBounds,
    drag: JumpRailDrag,
    isValid: () -> Boolean,
    onMove: (Float, Float) -> Unit,
): Boolean {
    // The thumb reaches the endpoints when its leading edge reaches the viewport boundary.
    val thumbInset = minOf(MuseIconSizes.touchTarget.toPx() / 2f, (bounds.bottom - bounds.top) / 4f)
    val startY = held.position.y
    val top = minOf(bounds.top + thumbInset, startY)
    val bottom = maxOf(bounds.bottom - thumbInset, startY)
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val change = event.changes.singleOrNull { it.id == held.id } ?: return false
        if (!isValid() || event.changes.any { it.id != held.id && it.pressed }) return false
        val consumed = change.isConsumed
        change.consume()
        if (!change.pressed) return !consumed
        if (change.position.y == change.previousPosition.y) continue
        val y = change.position.y
        onMove(y, jumpRailFraction(y, startY, top, bottom, drag.startFraction, drag.reverseLayout))
    }
}

internal fun jumpRailFraction(
    fingerY: Float,
    startY: Float,
    top: Float,
    bottom: Float,
    startFraction: Float,
    reverseLayout: Boolean,
): Float {
    val physicalStart = if (reverseLayout) 1f - startFraction else startFraction
    // Anchor the press to the current scroll position while keeping both ends reachable.
    val physical = if (fingerY < startY) {
        physicalStart * ((fingerY - top) / (startY - top).coerceAtLeast(1f)).coerceIn(0f, 1f)
    } else {
        val travel = ((fingerY - startY) / (bottom - startY).coerceAtLeast(1f)).coerceIn(0f, 1f)
        physicalStart + (1f - physicalStart) * travel
    }
    return if (reverseLayout) 1f - physical else physical
}

private class JumpRailDrag(
    val startFraction: Float,
    val reverseLayout: Boolean,
    private val rows: List<JumpRailAnchor>,
    private val model: LinearScrollModel,
    private val range: Float,
) {
    suspend fun seek(listState: LazyListState, fraction: Float, current: JumpRailAnchors) {
        if (fraction <= 0f || fraction >= 1f) {
            listState.seekRailEdge(first = fraction <= 0f)
            return
        }
        val target = fraction * range
        val slot = model.indexAtOffset(target)
        val anchor = current.resolve(rows[slot]) ?: return
        if (anchor.index !in 0 until listState.layoutInfo.totalItemsCount) return
        val estimatedSize = model.offsetPx(slot + 1) - model.offsetPx(slot)
        val withinRow = ((target - model.offsetPx(slot)) / estimatedSize.coerceAtLeast(1f)).coerceIn(0f, 1f)
        val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == anchor.key && it.index == anchor.index }
        if (item == null || withinRow == 0f) listState.scrollToItem(anchor.index)
        if (withinRow > 0f) {
            val measured = item ?: listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == anchor.key && it.index == anchor.index }
            val size = measured?.size?.takeIf { it > 1 } ?: return
            val offset = (withinRow * size).roundToInt().coerceIn(0, size - 1)
            listState.scrollToItem(anchor.index, offset)
        }
    }
}

private fun LazyListState.captureRailDrag(anchors: JumpRailAnchors, bounds: RailBounds): JumpRailDrag? {
    val layout = layoutInfo
    val rows = anchors.rows
    if (rows.isEmpty() || (!canScrollForward && !canScrollBackward) || bounds.bottom <= bounds.top) return null
    val measuredByKey = layout.visibleItemsInfo.associateBy { it.key }
    val measured = rows.mapIndexedNotNull { slot, anchor ->
        measuredByKey[anchor.key]?.size?.takeIf { it > 0 }?.let { LinearScrollItem(slot, it + layout.mainAxisItemSpacing) }
    }
    val viewport = (bounds.bottom - bounds.top).roundToInt().coerceAtLeast(1)
    val firstSlot = rows.indexOfLast { it.index <= firstVisibleItemIndex }.coerceAtLeast(0)
    val snapshot = LinearScrollSnapshot(
        visibleItems = measured.ifEmpty { listOf(LinearScrollItem(firstSlot, viewport)) },
        totalItemsCount = rows.size,
        viewportSizePx = viewport,
        viewportEndOffsetPx = viewport,
        firstVisibleItemIndex = firstSlot,
        firstVisibleItemScrollOffset = if (rows[firstSlot].index == firstVisibleItemIndex) firstVisibleItemScrollOffset else 0,
    )
    val model = LinearScrollModel().apply { update(snapshot) }
    val total = model.totalPx(snapshot)
    val range = (total - viewport).takeIf { it > 0f } ?: total.coerceAtLeast(1f)
    val start = when {
        !canScrollBackward -> 0f
        !canScrollForward -> 1f
        else -> (model.scrolledPx(snapshot) / range).coerceIn(0f, 1f)
    }
    return JumpRailDrag(start, layout.reverseLayout, rows, model, range)
}

private suspend fun LazyListState.seekRailEdge(first: Boolean) {
    val last = layoutInfo.totalItemsCount - 1
    if (last < 0) return
    if (first && canScrollBackward) scrollToItem(0)
    if (!first && canScrollForward) scrollToItem(last, scrollOffset = Int.MAX_VALUE / 2)
}
