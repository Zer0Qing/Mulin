package io.zer0.muse.ui.chat

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.ui.markdown.IncrementalMarkdownParser
import io.zer0.muse.ui.markdown.parseMarkdown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatStreamingMotionTest {
    @Test
    fun streamingBodiesAppearBeforePublicationAndNeverReplay() {
        for (interval in listOf(5L, 16L, 50L, 130L)) {
            for (reduced in listOf(false, true)) {
                var state = AssistantReplyRevealState(false, "history")
                val parser = IncrementalMarkdownParser()
                val chunks = listOf("<thi", "nk>hidden", "</think>答", "案。", "下一句。", "再来。")
                var raw = ""
                var firstVisible: Long? = null
                for ((index, chunk) in chunks.withIndex()) {
                    val now = index * interval
                    raw += chunk
                    val body = InternalMarkupSanitizer.displayContent(raw).withoutPendingReplyMarker()
                    assertFalse(body.contains("hidden") || body.contains("<"))
                    if (body.isNotEmpty() && firstVisible == null) firstVisible = now
                    assertEquals(parseMarkdown(body), parser.parse(body))
                    val parts = splitChatBubbleText(body)
                    assertEquals(body, parts.joinToString(""))
                    if (index >= 4) assertEquals("答案。", parts.first())
                    state = state.update(now, true, "history", null, true, false, reducedMotion = reduced, hasStreamingBody = body.isNotBlank())
                }
                assertEquals(2 * interval, firstVisible)
                val end = state.update(6 * interval, false, "history", null, true, false)
                val committed = end.update(6 * interval + 500, false, "reply", null, true, false)
                assertEquals(AssistantReplyReveal("reply", null), committed.reveal)
            }
        }
    }

    @Test
    fun cancellationFailureReplacementAndNextSpeakerKeepSeparateState() {
        val active = AssistantReplyRevealState(false, null).update(0, true, null, null, true, false, "a", hasStreamingBody = true)
        val stopped = active.update(50, false, "partial", null, false, true)
        assertNull(stopped.reveal)
        assertNull(stopped.update(200, false, "late", null, true, false).reveal)
        val next = active.update(50, true, "answer-a", null, true, false, "b")
        assertEquals(AssistantReplyReveal("answer-a", null), next.reveal)
        assertEquals(AssistantReplyReveal("answer-b", 90), next.update(90, false, "answer-b", null, true, false).reveal)
        val parser = IncrementalMarkdownParser()
        for (body in listOf("原文。", "原文。\n```kt\nval x = 1", "改写。", "改写。\n```kt\nval y = 2\n```")) {
            assertEquals(parseMarkdown(body), parser.parse(body))
        }
    }

    @Test
    fun ambiguousSuffixResolvesToOrdinaryTextOrHiddenMarkup() {
        for (suffix in listOf("<", "<!--", "[thi", "</rea", "[card_sta", "<MOOD")) {
            assertEquals("已显示", ("已显示" + suffix).withoutPendingReplyMarker())
        }
        for (body in listOf("1 < 2", "[文档](link)", "a[20]", "`<think>`")) {
            assertEquals(body, body.withoutPendingReplyMarker())
        }
    }

    @Test
    fun shortGestureImmediatelyWinsAtEverySampleOffset() = runTest {
        for (ms in listOf(0, 100, 240, 300)) {
            val demand = ChatHistoryPagingDemand()
            val previous = demand.capture()
            delay(ms.toLong())
            var reading = readingAfterScroll(false, 1f, canScrollForward = false)
            demand.userScroll(towardsEarlier = true)
            demand.finishScroll(atEarlierEdge = false)
            repeat(3) {
                delay(300)
                reading = readingAfterScroll(reading, 0f, canScrollForward = true)
                assertTrue("offset $ms", reading)
                assertFalse("offset $ms", demand.mayRestore(previous))
            }
            assertTrue(readingAfterScroll(reading, -1f, canScrollForward = true))
            assertFalse(readingAfterScroll(reading, -1f, canScrollForward = false))
            demand.navigate()
            assertTrue(demand.mayRestore(demand.capture()))
        }
    }
}
