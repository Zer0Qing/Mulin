package io.zer0.muse.ui.chat

internal data class PinnedDrop(val index: Int, val shift: Int)

// Compare the moving edge with each neighbour's midpoint. The source row
// can have a different height from every row it crosses.
internal fun pinnedDrop(from: Int, distance: Float, heights: Map<Int, Int>): PinnedDrop {
    val direction = if (distance > 0f) 1 else -1
    var index = from
    var shift = 0
    while (true) {
        val height = heights[index + direction] ?: break
        if (height <= 0 || (distance - shift) * direction < height / 2f) break
        shift += height * direction
        index += direction
    }
    return PinnedDrop(index, shift)
}

internal fun List<String>.movingPin(from: Int, to: Int): List<String> =
    if (from == to || from !in indices || to !in indices) this
    else toMutableList().apply { add(to, removeAt(from)) }
