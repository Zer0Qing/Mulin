package io.zer0.muse.channel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelAutoReplyConfigTest {
    @Test
    fun `a connected channel keeps its attachments for manual use while automatic replies are off`() {
        for (platform in listOf(ChannelPlatform.FEISHU, ChannelPlatform.WECLAW)) {
            val config = ChannelConfig("channel", platform, enabled = true, autoReply = false, replyRouteId = "account-a")
            val file = ChannelInbox.Inbound(
                platform = platform.name,
                sourceChannelId = config.id,
                replyRouteId = config.replyRouteId,
                mediaKind = "file",
            )
            assertTrue(config.recordsInboundForConversation(file))
            assertNull(selectAutoReplyConfig(listOf(config), file))
            assertTrue(config.recordsInboundForConversation(file.copy(mediaKind = "")))
            assertFalse(config.recordsInboundForConversation(file.copy(replyRouteId = "account-b")))
            assertFalse(config.copy(enabled = false).recordsInboundForConversation(file))
        }
    }

    @Test
    fun `changing credentials isolates queued events while editing the name keeps their route`() {
        val legacy = ChannelConfig("shared-id", ChannelPlatform.QQ, appId = "old-app", autoReply = true, assistantId = "fixture-bot")
        val renamed = legacy.copy(name = "New display name").withReplyRouteFrom(legacy)
        val changed = renamed.copy(appId = "another-app").withReplyRouteFrom(renamed)
        val queued = ChannelInbox.Inbound(platform = "QQ", sourceChannelId = legacy.id, replyRouteId = legacy.replyRouteId)

        assertEquals(legacy.id, legacy.replyScope)
        assertEquals(legacy.replyScope, renamed.replyScope)
        assertEquals(renamed, selectAutoReplyConfig(listOf(renamed), queued))
        assertNotEquals(renamed.replyScope, changed.replyScope)
        assertNull(selectAutoReplyConfig(listOf(changed), queued))
        assertFalse(changed.acceptsReplyRoute(queued.replyRouteId, automatic = true))
        assertTrue(changed.acceptsReplyRoute(changed.replyRouteId, automatic = true))
        assertFalse(changed.copy(autoReply = false).acceptsReplyRoute(changed.replyRouteId, automatic = true))
        assertTrue(changed.copy(autoReply = false).acceptsReplyRoute(changed.replyRouteId, automatic = false))
    }

    @Test
    fun `access token cache does not return another channels token`() {
        var now = 100L
        val cache = ChannelAccessTokenCache { now }
        val account = ChannelConfig("first", ChannelPlatform.FEISHU, appId = "app", appSecret = "fixture")
        val other = account.copy(id = "second", appId = "other-app")
        val rotated = account.copy(appSecret = "changed").withReplyRouteFrom(account)
        cache.put(account, "first-token", 120L)

        assertEquals("first-token", cache.get(account.copy(name = "Renamed")))
        assertNull(cache.get(other))
        assertNull(cache.get(rotated))
        cache.put(other, "other-token", 120L)
        assertEquals("first-token", cache.get(account))
        assertEquals("other-token", cache.get(other))
        now += 120_000L
        assertNull(cache.get(account))
    }

    @Test
    fun `webhook reply uses the channel whose credentials authenticated the event`() {
        val first = ChannelConfig("feishu-a", ChannelPlatform.FEISHU, autoReply = true, assistantId = "fixture-bot")
        val second = ChannelConfig("feishu-b", ChannelPlatform.FEISHU, autoReply = true, assistantId = "fixture-bot")
        val inbound = ChannelInbox.Inbound(
            platform = ChannelPlatform.FEISHU.name,
            sourceChannelId = second.id,
        )

        assertEquals(second, selectAutoReplyConfig(listOf(first, second), inbound))
    }

    @Test
    fun `missing authenticated channel id does not fall through to another channel`() {
        val channel = ChannelConfig("qq-a", ChannelPlatform.QQ, autoReply = true, assistantId = "fixture-bot")
        val inbound = ChannelInbox.Inbound(
            platform = ChannelPlatform.QQ.name,
            sourceChannelId = "qq-removed",
        )

        assertNull(selectAutoReplyConfig(listOf(channel), inbound))
    }

    @Test
    fun `legacy inbound without a source channel does not pick an arbitrary account`() {
        val channel = ChannelConfig("qq-a", ChannelPlatform.QQ, autoReply = true, assistantId = "fixture-bot")
        val inbound = ChannelInbox.Inbound(platform = ChannelPlatform.QQ.name)

        assertNull(selectAutoReplyConfig(listOf(channel), inbound))
    }

}
