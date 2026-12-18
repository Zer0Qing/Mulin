package io.zer0.muse.channel

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class ChannelRuntimeRegistryTest {

    @After
    fun tearDown() {
        ChannelRuntimeRegistry.resetForTest()
    }

    @Test
    fun streamRegistrationWaitsForOpenAndIgnoresLateCallbacks() {
        val cfg = ChannelConfig("stream", ChannelPlatform.DINGTALK, assistantId = "bot")
        var current = true
        fun begin(): DingtalkStreamStatus {
            ChannelRuntimeRegistry.markConnecting(cfg.id, cfg.platform)
            return DingtalkStreamStatus(cfg) { publish -> if (current) publish() }
        }
        val first = begin()
        assertEquals(0, ChannelRuntimeRegistry.onlineCount(listOf(cfg)))
        first.ended("handshake")
        first.opened()
        assertEquals(ChannelConnectionState.RECONNECTING, ChannelRuntimeRegistry.statuses.value[cfg.id]?.state)
        val second = begin()
        second.opened()
        assertEquals(1, ChannelRuntimeRegistry.onlineCount(listOf(cfg)))
        current = false
        ChannelRuntimeRegistry.markStopped(cfg.id, cfg.platform)
        second.ended("cancel")
        second.opened()
        assertEquals(ChannelConnectionState.STOPPED, ChannelRuntimeRegistry.statuses.value[cfg.id]?.state)
    }

    @Test
    fun `state transitions track online and issue counts accurately`() {
        val feishu = ChannelConfig(id = "ch-feishu", platform = ChannelPlatform.FEISHU, assistantId = "fixture-bot")
        val tg = ChannelConfig(id = "ch-tg", platform = ChannelPlatform.TELEGRAM, assistantId = "fixture-bot")
        val disabled = ChannelConfig(id = "ch-off", platform = ChannelPlatform.QQ, enabled = false)
        val channels = listOf(feishu, tg, disabled)

        ChannelRuntimeRegistry.markConnecting(feishu.id, feishu.platform)
        assertEquals(0, ChannelRuntimeRegistry.onlineCount(channels))

        ChannelRuntimeRegistry.markConnected(feishu.id, feishu.platform, "FeishuBot")
        ChannelRuntimeRegistry.markAuthError(tg.id, tg.platform, "HTTP 401 Unauthorized")
        assertEquals(1, ChannelRuntimeRegistry.onlineCount(channels))
        assertEquals(1, ChannelRuntimeRegistry.issueCount(channels))

        ChannelRuntimeRegistry.markStopped(feishu.id, feishu.platform)
        assertEquals(0, ChannelRuntimeRegistry.onlineCount(channels))

        ChannelRuntimeRegistry.prune(setOf(feishu.id))
        assertEquals(setOf(feishu.id), ChannelRuntimeRegistry.statuses.value.keys)
    }

    @Test
    fun `markInbound recovers reconnecting channel to connected`() {
        val ch = ChannelConfig(id = "ch-1", platform = ChannelPlatform.DINGTALK, assistantId = "fixture-bot")
        ChannelRuntimeRegistry.markReconnecting(ch.id, ch.platform, "timeout")
        assertEquals(ChannelConnectionState.RECONNECTING, ChannelRuntimeRegistry.statuses.value[ch.id]?.state)

        ChannelRuntimeRegistry.markInbound(ch.id, ch.platform)
        val status = ChannelRuntimeRegistry.statuses.value[ch.id]
        assertEquals(ChannelConnectionState.CONNECTED, status?.state)
        assertEquals("", status?.lastError)
        assertEquals(1, ChannelRuntimeRegistry.onlineCount(listOf(ch)))
    }
}
