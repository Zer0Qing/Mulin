package io.zer0.muse.ui.common.form

import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseSheetSizes
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val UPPER_DRAG_RESISTANCE = 0.25f
private const val SHEET_FLING_VELOCITY_PX_PER_SEC = 1200f

internal fun sheetDragPosition(raw: Float, rubberCapPx: Float): Float =
    if (raw < 0f) (raw * UPPER_DRAG_RESISTANCE).coerceAtLeast(-rubberCapPx) else raw

@Composable
internal fun Modifier.museBottomSheetDrag(offset: MutableFloatState, onDismiss: () -> Unit): Modifier {
    val density = LocalDensity.current
    val threshold = with(density) { (MuseSheetSizes.dragDismissThreshold * 2.25f).toPx() }
    val rubberCap = with(density) { MuseSheetSizes.rubberBandMax.toPx() }
    val reduced = MuseMotion.isReducedMotion()
    val settleSpec = MuseMotion.tween<Float>(MuseAnimation.NAV_VERTICAL_EXIT_MS, easing = MuseAnimation.EaseOutCubic)
    val latestDismiss by rememberUpdatedState(onDismiss)
    val scope = rememberCoroutineScope()

    return pointerInput(threshold, rubberCap, reduced, settleSpec) {
        var settling: Job? = null
        fun settle() {
            if (reduced) {
                offset.floatValue = 0f
            } else {
                settling = scope.launch {
                    animate(offset.floatValue, 0f, animationSpec = settleSpec) { value, _ ->
                        offset.floatValue = value
                    }
                }
            }
        }

        try {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                settling?.cancel()
                var raw = offset.floatValue.let { if (it < 0f) it / UPPER_DRAG_RESISTANCE else it }
                val minimumRaw = -rubberCap / UPPER_DRAG_RESISTANCE
                val velocity = VelocityTracker()
                velocity.addPosition(down.uptimeMillis, Offset(x = 0f, y = raw))

                val drag = awaitVerticalTouchSlopOrCancellation(down.id) { change, overSlop ->
                    change.consume()
                    raw = (raw + overSlop).coerceAtLeast(minimumRaw)
                    offset.floatValue = sheetDragPosition(raw, rubberCap)
                    velocity.addPosition(change.uptimeMillis, Offset(x = 0f, y = raw))
                }
                if (drag == null) {
                    settle()
                    return@awaitEachGesture
                }
                val released = verticalDrag(drag.id) { change ->
                    raw = (raw + change.positionChange().y).coerceAtLeast(minimumRaw)
                    change.consume()
                    offset.floatValue = sheetDragPosition(raw, rubberCap)
                    velocity.addPosition(change.uptimeMillis, Offset(x = 0f, y = raw))
                }
                currentEvent.changes.firstOrNull { it.id == drag.id }?.let { end ->
                    velocity.addPosition(end.uptimeMillis, Offset(x = 0f, y = raw))
                }
                val target = sheetSettleDecision(
                    dragPx = offset.floatValue,
                    velocityPxPerSec = velocity.calculateVelocity().y,
                    dismissThresholdPx = threshold,
                    flingVelocityPxPerSec = SHEET_FLING_VELOCITY_PX_PER_SEC,
                )
                if (released && target == SheetSettleTarget.DISMISS) latestDismiss()
                settle()
            }
        } finally {
            settling?.cancel()
            offset.floatValue = 0f
        }
    }
}
