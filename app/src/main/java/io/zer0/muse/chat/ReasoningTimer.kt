package io.zer0.muse.chat

import android.os.SystemClock
import io.zer0.ai.core.ChatStreamEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach

/** Observed reasoning-stream intervals for one displayed reply. Provider compute time is unknown. */
internal class ReasoningTimer(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private var segmentStart: Long? = null
    private var completedMs: Long? = null

    // A live UI can subtract this origin from elapsedRealtime to include earlier segments.
    val liveOriginMs: Long? get() = segmentStart?.minus(completedMs ?: 0L)
    val frozenMs: Long? get() = completedMs.takeIf { segmentStart == null }
    var startedOnEvent: Boolean = false
        private set
    var endedOnEvent: Boolean = false
        private set

    fun observe(event: ChatStreamEvent) {
        startedOnEvent = false
        endedOnEvent = false
        when (event) {
            is ChatStreamEvent.ReasoningDelta ->
                if (segmentStart == null && event.delta.isNotBlank()) {
                    segmentStart = now()
                    startedOnEvent = true
                }
            is ChatStreamEvent.ContentDelta -> if (event.delta.isNotEmpty()) finishSegment()
            is ChatStreamEvent.ImageDelta, is ChatStreamEvent.ToolCallDelta, is ChatStreamEvent.Done,
            is ChatStreamEvent.Error, is ChatStreamEvent.StreamInterrupted, is ChatStreamEvent.FallbackNotice,
            -> finishSegment()
            else -> Unit
        }
    }

    fun finishSegment() {
        val start = segmentStart ?: return
        completedMs = (completedMs ?: 0L) + (now() - start).coerceAtLeast(0L)
        segmentStart = null
        endedOnEvent = true
    }
}

internal fun Flow<ChatStreamEvent>.timeReasoning(timer: ReasoningTimer): Flow<ChatStreamEvent> =
    onEach { timer.observe(it) }.onCompletion { timer.finishSegment() }
