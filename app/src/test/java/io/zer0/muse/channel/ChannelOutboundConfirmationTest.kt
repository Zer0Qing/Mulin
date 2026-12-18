package io.zer0.muse.channel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * H78：渠道外发确认：平台、账号、收件人、附件与人工接管状态逐项确认；
 * 同名联系人、群转私聊、用户手工回复、平台重推都不得重复发送。
 */
class ChannelOutboundConfirmationTest {

    private fun request(
        deliveryId: String = "dlv-1",
        recipientId: String = "ou_zhangsan",
        displayName: String = "张三",
        isGroup: Boolean = false,
        humanTakeoverActive: Boolean = false,
        senderRole: OutboundSenderRole = OutboundSenderRole.ASSISTANT_AUTO,
        confirmedKey: String? = null,
    ) = OutboundSendConfirmation(
        deliveryId = deliveryId,
        platform = ChannelPlatform.FEISHU,
        channelId = "ch-1",
        accountId = "bot-account-1",
        recipientId = recipientId,
        recipientDisplayName = displayName,
        isGroup = isGroup,
        attachments = listOf(OutboundAttachmentPreview("report.pdf", 12_000L, "application/pdf")),
        humanTakeoverActive = humanTakeoverActive,
        senderRole = senderRole,
        confirmedKey = confirmedKey,
    )

    @Test
    fun `same name contacts own different confirmation keys`() {
        val guard = ChannelOutboundConfirmationGuard()
        val first = guard.review(request(recipientId = "ou_zhangsan_1", displayName = "张三"))
        val second = guard.review(request(recipientId = "ou_zhangsan_2", displayName = "张三"))

        val key1 = (first as? OutboundConfirmationVerdict.Confirmed)?.confirmationKey ?: error("同名联系人第一人应可确认")
        val key2 = (second as? OutboundConfirmationVerdict.Confirmed)?.confirmationKey ?: error("同名联系人第二人应可确认")
        assertNotEquals("同名不同人是不同收件身份", key1, key2)
    }

    @Test
    fun `name only recipient is blocked with candidate ids`() {
        val guard = ChannelOutboundConfirmationGuard()
        val verdict = guard.review(
            request(recipientId = "", displayName = "张三"),
            candidates = listOf(
                OutboundContactCandidate("ou_zhangsan_1", "张三"),
                OutboundContactCandidate("ou_zhangsan_2", "张三"),
                OutboundContactCandidate("ou_lisi", "李四"),
            ),
        )
        val ambiguous = verdict as? OutboundConfirmationVerdict.BlockedAmbiguousRecipient
            ?: error("只给显示名必须拦下")
        assertEquals(listOf("ou_zhangsan_1", "ou_zhangsan_2"), ambiguous.candidateIds)
    }

    @Test
    fun `group confirmation cannot be reused after switching to private chat`() {
        val guard = ChannelOutboundConfirmationGuard()
        val group = request(recipientId = "oc_group_1", displayName = "项目群", isGroup = true)
        val groupKey = (guard.review(group) as? OutboundConfirmationVerdict.Confirmed)?.confirmationKey
            ?: error("群聊确认单应可生成")

        val private = request(recipientId = "ou_zhangsan_1", displayName = "张三", isGroup = false, confirmedKey = groupKey)
        val verdict = guard.authorize(private, contentDigest = "hello")
        val changed = verdict as? OutboundConfirmationVerdict.BlockedConversationChanged
            ?: error("群转私聊必须重新确认")
        assertEquals(groupKey, changed.confirmedKey)
        assertNotEquals(groupKey, changed.currentKey)
    }

    @Test
    fun `assistant auto send is blocked after human replied manually`() {
        val guard = ChannelOutboundConfirmationGuard()
        val key = guard.markHumanReplied(ChannelPlatform.FEISHU, "ch-1", "bot-account-1", "ou_zhangsan_3", isGroup = false)

        val blocked = guard.authorize(request(recipientId = "ou_zhangsan_3"), contentDigest = "auto reply")
        assertTrue(blocked == OutboundConfirmationVerdict.BlockedHumanTakeover)

        val manual = guard.authorize(
            request(recipientId = "ou_zhangsan_3", senderRole = OutboundSenderRole.HUMAN_OPERATOR),
            contentDigest = "manual reply",
        )
        assertTrue(manual is OutboundConfirmationVerdict.Confirmed)

        guard.releaseHumanReplied(key)
        assertTrue(guard.review(request(recipientId = "ou_zhangsan_3")) is OutboundConfirmationVerdict.Confirmed)
    }

    @Test
    fun `platform redelivery of the same content is not sent twice within window`() {
        var now = 1_000_000L
        val guard = ChannelOutboundConfirmationGuard(clock = { now }, redeliveryWindowMs = 60_000L)
        val first = guard.authorize(request(deliveryId = "dlv-1"), contentDigest = "hello")
        assertTrue(first is OutboundConfirmationVerdict.Confirmed)

        val duplicate = guard.authorize(request(deliveryId = "dlv-2"), contentDigest = "hello")
        val blocked = duplicate as? OutboundConfirmationVerdict.BlockedDuplicateDelivery
            ?: error("平台重推同内容不能重复发出")
        assertEquals("dlv-2", blocked.deliveryId)

        val different = guard.authorize(request(deliveryId = "dlv-3"), contentDigest = "another message")
        assertTrue(different is OutboundConfirmationVerdict.Confirmed)

        now += 61_000L
        val afterWindow = guard.authorize(request(deliveryId = "dlv-4"), contentDigest = "hello")
        assertTrue("窗口期过后重新允许发送", afterWindow is OutboundConfirmationVerdict.Confirmed)
    }

    @Test
    fun `confirmation carries takeover status and attachments for the prompt`() {
        val guard = ChannelOutboundConfirmationGuard()
        val verdict = guard.review(request(humanTakeoverActive = true, senderRole = OutboundSenderRole.HUMAN_OPERATOR))
        assertTrue("人工操作时确认单仍可生成", verdict is OutboundConfirmationVerdict.Confirmed)

        val auto = guard.review(request(humanTakeoverActive = true))
        assertTrue("人工接管中助手自动发送被拦", auto == OutboundConfirmationVerdict.BlockedHumanTakeover)
    }
}
