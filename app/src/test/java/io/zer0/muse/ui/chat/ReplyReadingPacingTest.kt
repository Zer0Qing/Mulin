package io.zer0.muse.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class ReplyReadingPacingTest {
    @Test
    fun `consecutive short sentences share one reveal group`() {
        val groups = replyRevealGroups(listOf("好呀。", "马上来。", "等我一下。"))
        assertEquals(listOf(3), groups)
    }

    @Test
    fun `code money and urls are never merged into a short group`() {
        val groups = replyRevealGroups(
            listOf("好。", "金额是 128 元。", "看 https://example.com/a。", "用 `foo.bar()`。", "结束。"),
        )
        assertEquals(listOf(1, 1, 1, 1, 1), groups)
    }

    @Test
    fun `visible parts follow whole groups only`() {
        val groups = listOf(2, 1, 2)
        assertEquals(2, visibleReplyPartsInGroups(groups, cadenceMs = 100, elapsedMs = 0))
        assertEquals(3, visibleReplyPartsInGroups(groups, cadenceMs = 100, elapsedMs = 100))
        assertEquals(5, visibleReplyPartsInGroups(groups, cadenceMs = 100, elapsedMs = 250))
    }
}
