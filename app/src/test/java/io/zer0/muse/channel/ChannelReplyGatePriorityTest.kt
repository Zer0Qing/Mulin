package io.zer0.muse.channel

import io.zer0.common.AppJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 渠道自动回复的优先级回归：策略 → 路由 → 人工接管 → 静默 → 群聊触发 → 命令和回复。
 *
 * 这里钉的是最容易出现“谁先判谁赢”的边界，而不是模型生成本身。
 */
class ChannelReplyGatePriorityTest {

    // 测试构造器把所有可调开关摊平成默认参数：每个用例只写它真正关心的那几项。
    @Suppress("LongParameterList")
    private fun config(
        id: String = "ch-1",
        platform: ChannelPlatform = ChannelPlatform.QQ,
        route: String = "route-a",
        policyMode: String = ChannelPolicy.MODE_OPEN,
        policyTargets: List<String> = emptyList(),
        groupTriggerMode: String = ChannelConfig.GROUP_TRIGGER_ALL,
        quietEnabled: Boolean = false,
        quietStart: Int = 22,
        quietEnd: Int = 8,
        quietAllowMention: Boolean = true,
        botName: String = "",
    ) = ChannelConfig(
        id = id,
        platform = platform,
        autoReply = true,
        replyRouteId = route,
        policyMode = policyMode,
        policyTargets = policyTargets,
        groupTriggerMode = groupTriggerMode,
        quietHoursEnabled = quietEnabled,
        quietHoursStart = quietStart,
        quietHoursEnd = quietEnd,
        quietHoursAllowMention = quietAllowMention,
        botDisplayName = botName,
    )

    private fun inbound(
        platform: String = "QQ",
        from: String = "user-1",
        channelId: String = "ch-1",
        route: String = "route-a",
        text: String = "你好",
        isGroup: Boolean = false,
        isMentioned: Boolean = false,
    ) = ChannelInbox.Inbound(
        platform = platform,
        from = from,
        sourceChannelId = channelId,
        replyRouteId = route,
        summary = text,
        isGroup = isGroup,
        isMentioned = isMentioned,
    )

    @Test
    fun `only the connected Feishu bot open id bypasses group mention and quiet hours gates`() {
        val cfg = config(
            id = "feishu-mention",
            platform = ChannelPlatform.FEISHU,
            groupTriggerMode = ChannelConfig.GROUP_TRIGGER_MENTION,
            quietEnabled = true,
            botName = "Muse",
        ).copy(appId = "test-app")
        val other = inbound(
            platform = "FEISHU",
            from = "chat",
            channelId = cfg.id,
            text = "@Muse",
            isGroup = true,
            isMentioned = true,
        ).copy(
            feishuMentionedOpenIds = FeishuBotIdentity.webhookMentions(
                """{"event":{"message":{"mentions":[{"id":{"open_id":"ou_other"}}]}}}""",
            ),
        )
        val identity = "ou_current"
        FeishuBotIdentity.remember(cfg, identity)
        try {
            assertEquals(ChannelReplyDecision.GROUP_TRIGGER_MISSED, ChannelReplyGate.decide(cfg, other, other.summary, false, 12))
            assertEquals(ChannelReplyDecision.QUIET_HOURS, ChannelReplyGate.decide(cfg, other, other.summary, false, 23))
            val actual = other.copy(
                feishuMentionedOpenIds = FeishuBotIdentity.webhookMentions(
                    """{"event":{"message":{"mentions":[{"id":{"open_id":"ou_other"}},{"id":{"open_id":"ou_current"}}]}}}""",
                ),
            )
            assertEquals(ChannelReplyDecision.REPLY, ChannelReplyGate.decide(cfg, actual, "", false, 23))
            val replacedApp = cfg.copy(appId = "replacement-app")
            assertEquals(ChannelReplyDecision.QUIET_HOURS, ChannelReplyGate.decide(replacedApp, actual, "", false, 23))
        } finally {
            FeishuBotIdentity.forget(cfg.id)
        }
    }

    @Test
    fun `policy blocks before a command can run`() {
        val cfg = config(policyMode = ChannelPolicy.MODE_ALLOWLIST)
        val decision = ChannelReplyGate.decide(cfg, inbound(text = "/resume"), "/resume", aiPaused = true, currentHour = 23)
        assertEquals(ChannelReplyDecision.POLICY_BLOCKED, decision)
    }

    @Test
    fun `route mismatch is reported before command handling`() {
        val cfg = config(route = "old-route")
        val decision = ChannelReplyGate.decide(
            cfg,
            inbound(route = "new-route", text = "/status"),
            "/status",
            aiPaused = false,
            currentHour = 12,
        )
        assertEquals(ChannelReplyDecision.ROUTE_CHANGED, decision)
    }

    @Test
    fun `commands cannot bypass manual takeover`() {
        val cfg = config(quietEnabled = true, quietStart = 0, quietEnd = 23)
        val decision = ChannelReplyGate.decide(cfg, inbound(text = "/resume"), "/resume", aiPaused = true, currentHour = 23)
        assertEquals(ChannelReplyDecision.MANUAL_TAKEOVER, decision)
    }

    @Test
    fun `manual takeover wins over quiet hours and group trigger`() {
        val cfg = config(
            groupTriggerMode = ChannelConfig.GROUP_TRIGGER_MENTION,
            quietEnabled = true,
            quietStart = 0,
            quietEnd = 23,
        )
        val decision = ChannelReplyGate.decide(
            cfg,
            inbound(text = "随便聊聊", isGroup = true, isMentioned = false),
            "随便聊聊",
            aiPaused = true,
            currentHour = 23,
        )
        assertEquals(ChannelReplyDecision.MANUAL_TAKEOVER, decision)
    }

    @Test
    fun `quiet hours win over group trigger but direct mention can pass through`() {
        val cfg = config(
            groupTriggerMode = ChannelConfig.GROUP_TRIGGER_MENTION,
            quietEnabled = true,
            quietStart = 22,
            quietEnd = 8,
        )
        val normal = ChannelReplyGate.decide(
            cfg,
            inbound(text = "群里的闲聊", isGroup = true, isMentioned = false),
            "群里的闲聊",
            aiPaused = false,
            currentHour = 23,
        )
        assertEquals(ChannelReplyDecision.QUIET_HOURS, normal)

        val mentioned = ChannelReplyGate.decide(
            cfg,
            inbound(text = "@bot 帮我看看", isGroup = true, isMentioned = true),
            "@bot 帮我看看",
            aiPaused = false,
            currentHour = 23,
        )
        assertEquals(ChannelReplyDecision.REPLY, mentioned)
    }

    @Test
    fun `mention does not pierce quiet hours when the channel disables it`() {
        val cfg = config(
            quietEnabled = true,
            quietStart = 22,
            quietEnd = 8,
            quietAllowMention = false,
            groupTriggerMode = ChannelConfig.GROUP_TRIGGER_MENTION,
        )
        val decision = ChannelReplyGate.decide(
            cfg,
            inbound(text = "@bot 在吗", isGroup = true, isMentioned = true),
            "@bot 在吗",
            aiPaused = false,
            currentHour = 23,
        )
        assertEquals(ChannelReplyDecision.QUIET_HOURS, decision)
    }

    @Test
    fun `group trigger is the last gate for ordinary messages`() {
        val cfg = config(groupTriggerMode = ChannelConfig.GROUP_TRIGGER_MENTION)
        val decision = ChannelReplyGate.decide(
            cfg,
            inbound(text = "没有点名", isGroup = true, isMentioned = false),
            "没有点名",
            aiPaused = false,
            currentHour = 12,
        )
        assertEquals(ChannelReplyDecision.GROUP_TRIGGER_MISSED, decision)
        assertEquals(
            ChannelReplyDecision.REPLY,
            ChannelReplyGate.decide(cfg, inbound(text = "私聊", isGroup = false), "私聊", aiPaused = false, currentHour = 12),
        )
    }

    @Test
    fun `workflow commands keep the group trigger requirement`() {
        val cfg = config(platform = ChannelPlatform.FEISHU, groupTriggerMode = ChannelConfig.GROUP_TRIGGER_MENTION)
        val blocked = ChannelReplyGate.decide(
            cfg,
            inbound(platform = "FEISHU", text = "/task req-1", isGroup = true, isMentioned = false),
            "/task req-1",
            aiPaused = false,
            currentHour = 12,
        )
        assertEquals(ChannelReplyDecision.GROUP_TRIGGER_MISSED, blocked)
        FeishuBotIdentity.remember(cfg, "ou_workflow_bot")
        try {
            val allowed = ChannelReplyGate.decide(
                cfg,
                inbound(platform = "FEISHU", text = "/task req-1", isGroup = true)
                    .copy(feishuMentionedOpenIds = listOf("ou_workflow_bot")),
                "/task req-1",
                aiPaused = false,
                currentHour = 12,
            )
            assertEquals(ChannelReplyDecision.WORKFLOW_COMMAND, allowed)
        } finally {
            FeishuBotIdentity.forget(cfg.id)
        }
    }

    @Test
    fun `quiet window uses the same cross midnight boundaries as proactive messages`() {
        val cfg = config(quietEnabled = true, quietStart = 22, quietEnd = 8)
        assertTrue(ChannelReplyGate.isQuietHours(cfg, 22))
        assertTrue(ChannelReplyGate.isQuietHours(cfg, 23))
        assertTrue(ChannelReplyGate.isQuietHours(cfg, 7))
        assertFalse(ChannelReplyGate.isQuietHours(cfg, 8))
        assertFalse(ChannelReplyGate.isQuietHours(cfg, 21))
        assertTrue("起止相同表示全天静默", ChannelReplyGate.isQuietHours(cfg.copy(quietHoursStart = 22, quietHoursEnd = 22), 12))
        assertFalse("关闭时任何小时都放行", ChannelReplyGate.isQuietHours(cfg.copy(quietHoursEnabled = false), 23))
    }

    @Test
    fun `legacy channel json keeps the old behavior and new fields default off`() {
        val legacy = AppJson.decodeFromString(
            ChannelConfig.serializer(),
            """{"id":"legacy","platform":"QQ","autoReply":true,"replyRouteId":"route-a"}""",
        )
        assertEquals(false, legacy.quietHoursEnabled)
        assertEquals(22, legacy.quietHoursStart)
        assertEquals(8, legacy.quietHoursEnd)
        assertEquals(true, legacy.quietHoursAllowMention)

        val roundTrip = AppJson.decodeFromString(
            ChannelConfig.serializer(),
            AppJson.encodeToString(ChannelConfig.serializer(), legacy),
        )
        assertEquals(legacy, roundTrip)
    }
}
