package io.zer0.muse.ui.chat

internal fun List<String>.movePendingImage(from: Int, to: Int): List<String>? {
    if (from !in indices || to !in indices || kotlin.math.abs(to - from) != 1 || this[from] == this[to]) return null
    return toMutableList().apply {
        val image = this[from]
        this[from] = this[to]
        this[to] = image
    }
}
