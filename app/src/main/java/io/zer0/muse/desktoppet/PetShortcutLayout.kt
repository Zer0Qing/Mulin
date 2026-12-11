package io.zer0.muse.desktoppet

import android.graphics.Rect
import android.util.Size
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal fun petShortcutSide(frame: Rect, pet: Rect, rightEdge: Boolean, gap: Int): Rect =
    if (rightEdge) Rect(frame.left, frame.top, pet.left - gap, frame.bottom)
    else Rect(pet.right + gap, frame.top, frame.right, frame.bottom)

internal fun petShortcutArc(
    side: Rect,
    petCenterY: Int,
    rightEdge: Boolean,
    buttons: List<Size>,
    gap: Int,
    maxSweep: Int,
): List<Rect> {
    if (buttons.isEmpty()) return emptyList()
    val extraWidth = side.width() - buttons.maxOf { it.width }
    val extraHeight = side.height() - buttons.sumOf { it.height }
    if (extraWidth < 0 || extraHeight < 0) return emptyList()

    val intervals = buttons.lastIndex.coerceAtLeast(1)
    val rowGap = minOf(gap, extraHeight / intervals)
    val totalHeight = buttons.sumOf { it.height } + rowGap * buttons.lastIndex
    val sweep = minOf(maxSweep, extraWidth)
    val arcTop = (petCenterY - totalHeight / 2).coerceIn(side.top, side.bottom - totalHeight)
    var top = arcTop
    return buttons.map { size ->
        // Each measured button center samples the inward half ellipse without crowding adjacent targets.
        val vertical = 2.0 * (top - arcTop + size.height / 2.0) / totalHeight - 1.0
        val inward = (sweep * sqrt(1.0 - vertical * vertical)).roundToInt()
        val left = if (rightEdge) side.right - inward - size.width else side.left + inward
        Rect(left, top, left + size.width, top + size.height).also { top = it.bottom + rowGap }
    }
}

internal fun petShortcutFallback(frame: Rect, pet: Rect, side: Rect, touchTarget: Int, gap: Int): Rect {
    if (side.width() >= touchTarget) return side
    val above = Rect(frame.left, frame.top, frame.right, pet.top - gap)
    val below = Rect(frame.left, pet.bottom + gap, frame.right, frame.bottom)
    return (if (above.height() > below.height()) above else below).takeIf { it.height() >= touchTarget } ?: frame
}
