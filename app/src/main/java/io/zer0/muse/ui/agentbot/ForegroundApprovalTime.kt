package io.zer0.muse.ui.agentbot

internal fun foregroundSecondsLeft(deadlineMs: Long, nowMs: Long = System.nanoTime() / 1_000_000L): Long {
    val remaining = (deadlineMs - nowMs).coerceAtLeast(0L)
    return if (remaining == 0L) 0L else (remaining - 1L) / 1_000L + 1L
}
