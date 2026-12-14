package io.zer0.muse.channel

import io.zer0.common.AppJson
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelProtocolContractsTest {
    @Test
    fun `private material requires a bound bot and an explicitly permitted private peer`() {
        val config = ChannelConfig(
            "knowledge",
            ChannelPlatform.QQ,
            assistantId = "bot-a",
            policyMode = ChannelPolicy.MODE_ALLOWLIST,
            policyTargets = listOf("peer", "group:room"),
        )
        assertTrue(canAuthorizeChannelContext(config, "peer", isGroup = false))
        assertFalse(canAuthorizeChannelContext(config, "another-peer", isGroup = false))
        assertFalse(canAuthorizeChannelContext(config, "group:room", isGroup = true))
        assertFalse(canAuthorizeChannelContext(config.copy(assistantId = ""), "peer", isGroup = false))
        assertFalse(canAuthorizeChannelContext(config.copy(accountDisconnected = true), "peer", isGroup = false))
    }

    @Test
    fun `Telegram topic targets preserve chat authorization and only match the intended mention`() {
        val first = telegramDestination(-1234, 7)
        val second = telegramDestination(-1234, 8)
        assertEquals("-1234", telegramChatId(first))
        assertEquals(8L, telegramTopicId(second))
        val config =
            ChannelConfig("telegram", ChannelPlatform.TELEGRAM, policyMode = ChannelPolicy.MODE_ALLOWLIST, policyTargets = listOf(first))
        assertTrue(ChannelPolicy.allows(config, first))
        assertFalse(ChannelPolicy.allows(config, second))
        assertTrue(ChannelPolicy.allows(config.copy(policyTargets = listOf("-1234")), second))
        val mention = AppJson.parseToJsonElement("""[{"type":"mention","offset":0,"length":10}]""").jsonArray
        assertTrue(telegramBotMentioned("@targetBot hello", mention, "@targetBot", "101"))
        assertFalse(telegramBotMentioned("@otherName hello", mention, "@targetBot", "101"))
    }

    @Test
    fun `WeChat redirect only permits HTTPS origins in its own domain`() {
        assertNotNull(weClawApiOrigin("https://ilinkai.weixin.qq.com/"))
        assertNull(weClawApiOrigin("http://ilinkai.weixin.qq.com"))
        assertNull(weClawApiOrigin("https://ilinkai.weixin.qq.com.example.org"))
        assertNull(weClawApiOrigin("https://ilinkai.weixin.qq.com/poll"))
        assertNull(weClawApiOrigin("https://other.invalid@ilinkai.weixin.qq.com"))
    }

    @Test
    fun `enterprise account types use separate identity and direction grants`() {
        val notify = WeChatAccountScope(WeChatProduct.WORK_GROUP_NOTIFICATION, "tenant", "integration")
        val bot = notify.copy(product = WeChatProduct.WORK_AI_BOT)
        val grant = WeChatAccountGrant(notify, WeChatAction.entries.toSet(), setOf("room"))
        assertTrue(grant.allows(WeChatConversationScope(notify, "room"), WeChatAction.PUSH))
        assertFalse(grant.allows(WeChatConversationScope(notify, "room"), WeChatAction.REPLY))
        assertFalse(grant.allows(WeChatConversationScope(bot, "room"), WeChatAction.PUSH))
        assertFalse(grant.allows(WeChatConversationScope(notify.copy(tenantId = "another"), "room"), WeChatAction.PUSH))
    }

    @Test
    fun `service message quota and invitation deadline stay distinct`() {
        val now = 1_800_000_000_000L
        val service = weChatReplyWindow(WeChatReplyMode.CUSTOMER_MESSAGE, now)
        val welcome = weChatReplyWindow(WeChatReplyMode.CUSTOMER_EVENT, now)
        assertTrue(service.allows(now + 48 * 3_600_000L - 1, 4))
        assertFalse(service.allows(now, 5))
        assertFalse(service.allows(now + 48 * 3_600_000L, 0))
        assertTrue(welcome.allows(now + 19_999L, 0))
        assertFalse(welcome.allows(now + 20_000L, 0))
        assertFalse(welcome.allows(now, 1))
    }

    @Test
    fun `Retry After supports server delays without permitting a negative interval`() {
        val now = java.time.Instant.parse("2026-12-10T00:00:00Z").toEpochMilli()
        assertEquals(3_000L, parseChannelRetryAfter("3", now))
        assertEquals(9_000L, parseChannelRetryAfter("Thu, 10 Dec 2026 00:00:09 GMT", now))
        assertEquals(0L, parseChannelRetryAfter("-1", now))
        assertNull(parseChannelRetryAfter("invalid", now))
    }
}
