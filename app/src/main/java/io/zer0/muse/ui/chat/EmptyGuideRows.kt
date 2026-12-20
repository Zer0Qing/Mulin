package io.zer0.muse.ui.chat

/** Rows are kept from the bottom up. Never place a partial control. */
internal fun emptyGuideRows(available: Int, avatar: Int, opening: Int, memory: Int, gap: Int): Int = when {
    available < memory -> 0
    available < memory + gap + opening -> 1
    available < memory + gap + opening + gap + avatar -> 2
    else -> 3
}
