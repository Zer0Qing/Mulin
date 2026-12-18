package io.zer0.muse.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

class ChatFirstVisibleReplyTest {
    @Test
    fun firstBodyBypassesTheThrottleEvenAfterThinkingWasShown() {
        val clock = TestTimeSource()
        val reply = ChatFirstVisibleBody(streaming = true, timeSource = clock)
        clock += 10.milliseconds
        assertFalse(reply.shouldPublish { "<think>thinking</think>" })
        clock += 1.milliseconds
        assertTrue(reply.shouldPublish { "<think>thinking</think>答" })
        assertEquals(11L, reply.markPublished())
        assertFalse(reply.shouldPublish { error("Later updates use normal throttling") })
    }

    @Test
    fun blankAndInternalMarkupDoNotMarkTheFirstBody() {
        val reply = ChatFirstVisibleBody(streaming = true)
        assertFalse(reply.shouldPublish { " \n\t" })
        assertFalse(reply.shouldPublish { "<analysis>hidden</analysis>" })
        assertTrue(reply.shouldPublish { "Yes." })
    }

    @Test
    fun nonStreamingNeverRunsTheVisibilityCheck() {
        val reply = ChatFirstVisibleBody(streaming = false)
        assertFalse(reply.shouldPublish { error("A non-streaming response publishes at completion") })
    }
}
