package io.zer0.muse.channel

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.common.ProcessWriteGate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 人工接管与自动回复的撞车回归：用户亲手回一句后，同一个会话必须立刻进入 AI 暂停。
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ChannelManualReplyTakeoverTest {

    @get:Rule
    val directory = TemporaryFolder()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        ChannelContactMetaStore.resetForTest()
        ChannelContactMetaStore.attach(context)
    }

    @Test
    fun `successful manual reply pauses automatic replies for that contact`() = runBlocking {
        val sender = RecordingSender()
        val manager = ChannelManager(context, mapOf(ChannelPlatform.QQ to sender))
        manager.upsert(ChannelConfig(id = "manual-pause", platform = ChannelPlatform.QQ, autoReply = true, assistantId = "fixture-bot"))
        val config = manager.channels.value.single { it.id == "manual-pause" }

        ChannelInbox.attach(context)
        val source = ChannelInbox.Source(
            "QQ",
            "group:target-a",
            config.id,
            "first",
            replyRouteId = config.replyRouteId,
            isGroup = true,
            anchor = ChannelMessageAnchor("first", platformTimeMillis = System.currentTimeMillis()),
        )
        ChannelInbox.record(source, "first", "")
        val result = manager.sendManualReply(
            channelId = config.id,
            targetId = "group:target-a",
            text = "我来回答",
            expectedReplyRouteId = config.replyRouteId,
        )

        assertTrue(result.ok)
        assertTrue(ChannelContactMetaStore.isAiPaused(config.replyScope, "group:target-a"))
        val decision = ChannelReplyGate.decide(
            config = config,
            inbound = ChannelInbox.Inbound(
                platform = ChannelPlatform.QQ.name,
                from = "group:target-a",
                sourceChannelId = config.id,
                replyRouteId = config.replyRouteId,
                summary = "后续消息",
                isGroup = true,
            ),
            text = "后续消息",
            aiPaused = ChannelContactMetaStore.isAiPaused(config.replyScope, "group:target-a"),
            currentHour = 12,
        )
        assertTrue(decision == ChannelReplyDecision.MANUAL_TAKEOVER)
    }

    @Test
    fun `handback allows new turns while rejecting replies from before the handback`() = runBlocking {
        val sender = RecordingSender()
        val manager = ChannelManager(context, mapOf(ChannelPlatform.FEISHU to sender))
        val owner = "fixture-bot"
        manager.upsert(ChannelConfig(id = "handback", platform = ChannelPlatform.FEISHU, autoReply = true, assistantId = owner))
        val config = manager.channels.value.single { it.id == "handback" }
        val route = ManualMediaRoute(config.id, config.replyRouteId, "first-contact")
        val otherRoute = route.copy(target = "second-contact")

        assertFalse(manager.setConversationTakeover(route, "other-bot", paused = true).ok)
        assertTrue(manager.setConversationTakeover(route, owner, paused = true).ok)
        assertTrue(ChannelContactMetaStore.isAiPaused(config.replyScope, route.target))
        assertFalse(ChannelContactMetaStore.isAiPaused(config.replyScope, otherRoute.target))

        assertTrue(manager.setConversationTakeover(route, owner, paused = false).ok)
        val handback = requireNotNull(ChannelContactMetaStore.get(config.replyScope, route.target)).automaticRepliesAfter
        assertTrue(manager.setConversationTakeover(route, owner, paused = false).ok)
        assertEquals(handback, ChannelContactMetaStore.get(config.replyScope, route.target)?.automaticRepliesAfter)
        val manual = manager.sendManualReply(
            config.id,
            route.target,
            "stale manual reply",
            expectedReplyRouteId = route.replyRouteId,
            requireTakeover = true,
        )
        assertFalse(manual.ok)
        val options = ChannelSendOptions(
            targetOverride = route.target,
            expectedReplyRouteId = route.replyRouteId,
            automaticReply = true,
            automaticInboundReceivedAt = handback - 1,
        )
        assertFalse(manager.sendTextWithOptions(config.id, "stale", options).ok)
        assertTrue(manager.sendTextWithOptions(config.id, "current", options.copy(automaticInboundReceivedAt = handback + 1)).ok)
        assertEquals(listOf("current"), sender.sent)
    }

    @Test
    fun `manual takeover after first receipt stops the remaining automatic segments`() = runBlocking {
        val sent = mutableListOf<String>()
        val target = "group:mid-reply-takeover"
        val sender = object : ChannelSender {
            override suspend fun sendText(config: ChannelConfig, text: String, targetOverride: String?): Result<Unit> {
                sent += text
                if (sent.size == 1) ChannelContactMetaStore.setAiPaused(config.replyScope, target, true)
                return Result.success(Unit)
            }
        }
        val manager = ChannelManager(context, mapOf(ChannelPlatform.FEISHU to sender))
        manager.upsert(
            ChannelConfig(id = "mid-reply-takeover", platform = ChannelPlatform.FEISHU, autoReply = true, assistantId = "fixture-bot"),
        )
        val config = manager.channels.value.single { it.id == "mid-reply-takeover" }
        val journal = ChannelInboxJournal()
        journal.attach(directory.root.resolve("inbox.json"), directory.root.resolve("event-ledger.json"))
        val source = ChannelInbox.Source(config.platform.name, target, config.id, replyRouteId = config.replyRouteId)
        val pending = ChannelInbox.Inbound(
            platform = source.platform,
            from = target,
            sourceChannelId = config.id,
            replyRouteId = config.replyRouteId,
            summary = "问题",
            dispatchId = "takeover-inbound",
            dispatchState = ChannelInbox.DispatchState.PENDING,
        )
        assertTrue(journal.record(source, pending))
        val inbound = requireNotNull(journal.claimNextPending())
        assertEquals(pending.dispatchId, inbound.dispatchId)
        val workflows = mockk<ChannelWorkflowService>()
        coEvery { workflows.maySendPreparedResult(any(), any(), any()) } returns true
        val reply = ChannelAutoReply(manager, mockk(), mockk(), context, this, mockk(), mockk(), mockk(), mockk(), workflows)
        val result = reply.deliverSegments(
            inbound,
            config,
            "第一段\n\n第二段",
            null,
            ProcessWriteGate.generation,
            ChannelInbox.ReplyOrigin.ASSISTANT,
            journal,
        )
        assertEquals("投递结果 $result", listOf("第一段"), sent)
        assertEquals(1, journal.replyDelivery(inbound.dispatchId)?.confirmed)
        assertEquals(ChannelAutoReply.HandleResult.Ignored, result)
    }
}

private class RecordingSender : ChannelSender {
    val sent = mutableListOf<String>()

    override suspend fun sendText(config: ChannelConfig, text: String, targetOverride: String?): Result<Unit> {
        sent += text
        return Result.success(Unit)
    }
}
