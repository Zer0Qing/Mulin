package io.zer0.muse.chat

import io.zer0.ai.core.ChatStreamEvent
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReasoningTimerTest {
    @Test fun accumulatesSegmentsAndExcludesWaitingAndToolExecution() {
        var now = 5_000L
        val timer = ReasoningTimer { now }
        timer.observe(ChatStreamEvent.ReasoningDelta("first"))
        now += 850
        timer.observe(ChatStreamEvent.ToolCallDelta(0))
        assertEquals(850L, timer.frozenMs)
        now += 50_000
        timer.observe(ChatStreamEvent.ReasoningDelta("second"))
        assertEquals(850L, now - requireNotNull(timer.liveOriginMs))
        now += 1_010
        timer.observe(ChatStreamEvent.ContentDelta("answer"))
        now += 3_000
        timer.observe(ChatStreamEvent.Done())
        assertEquals(1_860L, timer.frozenMs)
    }

    @Test fun noVisibleReasoningHasUnknownDuration() {
        val timer = ReasoningTimer { 123L }
        timer.observe(ChatStreamEvent.ReasoningDelta("", signature = "sig"))
        timer.observe(ChatStreamEvent.ContentDelta("answer"))
        assertNull(timer.liveOriginMs)
        assertNull(timer.frozenMs)
    }

    @Test fun streamCompletionWithoutDoneFreezesAndAllowsZero() = runBlocking {
        var now = 100L
        val timer = ReasoningTimer { now }
        flow<ChatStreamEvent> { emit(ChatStreamEvent.ReasoningDelta("summary")) }.timeReasoning(timer).toList()
        now += 200
        assertNull(timer.liveOriginMs)
        assertEquals(0L, timer.frozenMs)
    }
}
