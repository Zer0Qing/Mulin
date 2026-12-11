package io.zer0.muse.channel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 排队超窗预检：入站消息在队列里排到被动回复窗口关闭之后，不应该再跑一轮模型。
 *
 * 原实现的窗口判断只在 runAgent 内部做，于是「排到超窗」的消息照样跑完整轮对话，
 * 烧完 token 才发现发不出去；退避重试还会把这条消息反复拉回来再烧一遍。
 */
class ChannelReplyWindowPrecheckTest {
    private val receivedAt = 1_800_000_000_000L

    @Test
    fun `QQ text uses original platform time and conservative group window`() {
        val inbound = ChannelInbox.Inbound(
            platform = ChannelPlatform.QQ.name,
            from = "member",
            timestamp = receivedAt,
            anchor = ChannelMessageAnchor("event", platformTimeMillis = receivedAt - 5_000L),
        )
        val directDeadline = receivedAt - 5_000L + 3_600_000L
        assertEquals(directDeadline, ChannelReplyWindow.deadline(inbound))
        assertFalse(queuedReplyWindowExpired(inbound, directDeadline - 1_000L))
        assertTrue(queuedReplyWindowExpired(inbound, directDeadline))
        assertTrue(queuedReplyWindowExpired(inbound, directDeadline + 1_000L))
        val group = inbound.copy(from = "group:room", isGroup = true)
        assertEquals(receivedAt - 5_000L + 300_000L, ChannelReplyWindow.deadline(group))
        assertTrue(queuedReplyWindowExpired(group, receivedAt + 6 * 60 * 1000L))
    }

    @Test
    fun `missing anchor cannot reuse a newer message and untrusted timestamp permits immediate reply`() {
        val unanchored = ChannelInbox.Inbound(platform = "QQ", timestamp = receivedAt)
        assertTrue(queuedReplyWindowExpired(unanchored, receivedAt))
        val future = unanchored.copy(anchor = ChannelMessageAnchor("future", platformTimeMillis = receivedAt + 600_000L))
        assertEquals(receivedAt + 120_000L, ChannelReplyWindow.deadline(future))
    }

    @Test
    fun `DingTalk honors its per event expiry and Feishu has no local passive timeout`() {
        val inbound = ChannelInbox.Inbound(
            platform = "DINGTALK",
            timestamp = receivedAt,
            anchor = ChannelMessageAnchor("message", expiresAtMillis = receivedAt + 1_000L),
        )
        assertFalse(queuedReplyWindowExpired(inbound, receivedAt + 999L))
        assertTrue(queuedReplyWindowExpired(inbound, receivedAt + 1_000L))
        assertEquals(Long.MAX_VALUE, ChannelReplyWindow.deadline(inbound.copy(platform = "FEISHU", anchor = null)))
    }
}
