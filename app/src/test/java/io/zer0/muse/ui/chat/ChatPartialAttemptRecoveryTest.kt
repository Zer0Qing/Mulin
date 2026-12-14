package io.zer0.muse.ui.chat

import io.zer0.ai.core.ChatStreamEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPartialAttemptRecoveryTest {
    @Test
    fun beforeOutputNetworkAndRateLimitFailuresCanUseExistingBudgets() {
        val boundary = ChatRoundRetryBoundary(carriesToolWork = false, hasEarlierBody = false)
        boundary.observe(ChatStreamEvent.ContentDelta(""))
        boundary.observe(ChatStreamEvent.Error("Early failure"))
        assertTrue(boundary.mayRetry(hasUnreplayableWork = false))
    }

    @Test
    fun receivedBodyStopsReplayEvenIfTheTerminalArrivesAsAnError() {
        for (terminal in listOf(ChatStreamEvent.Error("IO error"), ChatStreamEvent.StreamInterrupted("Disconnected"))) {
            val boundary = ChatRoundRetryBoundary(carriesToolWork = false, hasEarlierBody = false)
            boundary.observe(ChatStreamEvent.ContentDelta("Visible part"))
            boundary.observe(terminal)
            assertFalse(boundary.mayRetry(hasUnreplayableWork = false))
        }
    }

    @Test
    fun toolPhasesAndUnknownWorkDoNotAutomaticallyReplay() {
        assertFalse(ChatRoundRetryBoundary(carriesToolWork = true, hasEarlierBody = false).mayRetry(false))
        assertFalse(ChatRoundRetryBoundary(carriesToolWork = false, hasEarlierBody = true).mayRetry(false))
        assertFalse(ChatRoundRetryBoundary(carriesToolWork = false, hasEarlierBody = false).mayRetry(true))

        val boundary = ChatRoundRetryBoundary(carriesToolWork = false, hasEarlierBody = false)
        boundary.observe(ChatStreamEvent.ToolCallDelta(index = 0, argumentsDelta = "{"))
        assertFalse(boundary.mayRetry(false))
    }

    @Test
    fun nonTextOutputAndEarlierProviderAttemptsAlsoStopReplay() {
        val events = listOf(
            ChatStreamEvent.ReasoningDelta("", signature = "synthetic"),
            ChatStreamEvent.ImageDelta("synthetic"),
            ChatStreamEvent.CitationDelta(listOf("synthetic")),
            ChatStreamEvent.FallbackNotice("already changed request"),
            ChatStreamEvent.Done("stop"),
        )
        for (event in events) {
            val boundary = ChatRoundRetryBoundary(carriesToolWork = false, hasEarlierBody = false)
            boundary.observe(event)
            assertFalse(boundary.mayRetry(false))
        }
    }
}
