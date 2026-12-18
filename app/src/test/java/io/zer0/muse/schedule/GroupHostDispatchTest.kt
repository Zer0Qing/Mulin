package io.zer0.muse.schedule

import io.zer0.ai.core.ChatStreamEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class GroupHostDispatchTest {
    @Test
    fun acceptsACompleteRosterAndAllowsTheCallerToHandleCompletedBlankText() = runBlocking {
        assertEquals(
            "甲\n乙",
            flowOf(
                ChatStreamEvent.ReasoningDelta("plan"),
                ChatStreamEvent.ContentDelta("甲\n"),
                ChatStreamEvent.ContentDelta("乙"),
                ChatStreamEvent.Done("stop"),
            ).readGroupHostDispatchText(),
        )
        assertEquals("", flowOf(ChatStreamEvent.Done()).readGroupHostDispatchText())
    }

    @Test
    fun badTerminalsNeverReturnPartialTextToTheDispatchDecision() = runBlocking {
        val firstMember = ChatStreamEvent.ContentDelta("甲")
        val cases = listOf(
            listOf(firstMember),
            listOf(firstMember, ChatStreamEvent.StreamInterrupted("Disconnected")),
            listOf(firstMember, ChatStreamEvent.Error("Network")),
            listOf(firstMember, ChatStreamEvent.Done("content_filter")),
            listOf(firstMember, ChatStreamEvent.Done("length")),
            listOf(firstMember, ChatStreamEvent.Done("tool_calls")),
            listOf(firstMember, ChatStreamEvent.ToolCallDelta(index = 0), ChatStreamEvent.Done("stop")),
            listOf(firstMember, ChatStreamEvent.Done("stop"), ChatStreamEvent.ContentDelta("乙")),
            listOf(firstMember, ChatStreamEvent.Done("stop"), ChatStreamEvent.Done("stop")),
            listOf(firstMember, ChatStreamEvent.FallbackNotice("changed request"), ChatStreamEvent.Done("stop")),
        )
        for (events in cases) {
            var roster: String? = null
            try {
                roster = flowOf(*events.toTypedArray()).readGroupHostDispatchText()
            } catch (_: IllegalStateException) {
                // A failed plan must exit before it can start a member request.
                assertNull(roster)
            }
            assertNull(roster)
        }
    }

    @Test
    fun cancellationPropagatesWithoutReturningARoster() = runBlocking {
        val cancelled = CancellationException("Synthetic stop")
        val thrown = runCatching {
            flow {
                emit(ChatStreamEvent.ContentDelta("甲"))
                throw cancelled
            }.readGroupHostDispatchText()
        }.exceptionOrNull()
        assertSame(cancelled, thrown)
    }
}
