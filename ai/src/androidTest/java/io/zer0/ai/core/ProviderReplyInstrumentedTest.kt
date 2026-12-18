package io.zer0.ai.core

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProviderReplyInstrumentedTest {
    @Test
    fun explicitReasoningOnlyStopSurvivesNormalizationAndWatchdog() = runBlocking {
        val events = ChatCompletion(text = "", finishReason = "STOP", reasoningContent = "fixture", thinkingSignature = "sig")
            .toEventSequence().asFlow()
            .withFirstEventWatchdog(fallback = { error("A completed generation must not be resent") })
            .toList()

        assertEquals(1, events.count { it is ChatStreamEvent.ReasoningDelta })
        assertFalse(events.any { it is ChatStreamEvent.ContentDelta || it is ChatStreamEvent.FallbackNotice })
        assertEquals(ChatStreamEvent.Done("STOP"), events.last())
    }

    @Test
    fun normalizedImageAndToolDeltaKeepTheirPayloadsBeforeDone() {
        val image = ChatStreamEvent.ImageDelta("AA==")
        val events = ChatCompletion(
            text = "",
            finishReason = "tool_use",
            images = listOf(image),
            toolCalls = listOf(ToolCall("call_fixture", "echo", "{}")),
        ).toEventSequence()

        assertEquals(image, events.filterIsInstance<ChatStreamEvent.ImageDelta>().single())
        val tool = events.filterIsInstance<ChatStreamEvent.ToolCallDelta>().single()
        assertEquals("call_fixture", tool.id)
        assertTrue(tool.isSnapshot)
        assertEquals(ChatStreamEvent.Done("tool_use"), events.last())
    }
}
