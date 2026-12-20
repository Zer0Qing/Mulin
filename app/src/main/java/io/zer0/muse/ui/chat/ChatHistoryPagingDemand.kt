package io.zer0.muse.ui.chat

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal class ChatHistoryPagingDemand {
    private val pending = MutableStateFlow(false)
    val earlierRequested: StateFlow<Boolean> = pending
    private var consumed = false
    private var readingRevision = 0L

    fun userScroll(towardsEarlier: Boolean) {
        readingRevision++
        pending.value = towardsEarlier && !consumed
    }

    fun finishScroll(atEarlierEdge: Boolean) {
        consumed = false
        if (!atEarlierEdge) pending.value = false
    }

    fun claimEarlier(): Boolean {
        if (!pending.value) return false
        pending.value = false
        consumed = true
        return true
    }

    fun navigate() {
        readingRevision++
        pending.value = false
    }

    fun capture(): Long = readingRevision

    fun mayRestore(revision: Long): Boolean = revision == readingRevision
}

/** Only user movement towards the end may unlock a previous reading gesture. */
internal fun readingAfterScroll(reading: Boolean, deltaY: Float, canScrollForward: Boolean): Boolean = when {
    deltaY > 0f -> true
    deltaY < 0f && !canScrollForward -> false
    else -> reading
}
