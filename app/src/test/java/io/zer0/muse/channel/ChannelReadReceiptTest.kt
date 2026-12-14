package io.zer0.muse.channel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ChannelReadReceiptTest {
    @Test
    fun `receipts and inbound batches retain their exact position through shard serialization`() {
        val legacy = requireNotNull(
            ChannelConversationFiles.decode(
                """{"key":"legacy|peer","conversation":{"turns":[{"role":"user","text":"Earlier message"}]}}""",
            ),
        ).second
        assertNull(legacy.readLedger.unreadPosition())

        val scope = UUID.randomUUID().toString()
        val peer = "fixture-peer"
        try {
            val batch = ChannelConversationStore.Turn("user", "First batch", dispatchId = "batch")
            ChannelConversationStore.appendTurn(scope, peer, batch, inboundCount = 3)
            ChannelConversationStore.appendTurn(scope, peer, batch, inboundCount = 3)
            ChannelConversationStore.appendTurn(scope, peer, batch.copy(role = "assistant"))
            val first = requireNotNull(ChannelConversationStore.conversation(scope, peer))
            assertEquals(3L, first.readLedger.unreadCount)

            val position = requireNotNull(first.readLedger.unreadPosition())
            ChannelConversationStore.appendTurn(scope, peer, batch.copy(dispatchId = "later", text = "Later"))
            assertTrue(ChannelConversationStore.acknowledgeRead(scope, peer, position))
            val snapshot = requireNotNull(ChannelConversationStore.conversation(scope, peer))
            assertEquals(1L, snapshot.readLedger.unreadCount)
            assertTrue(snapshot.readLedger.readAt > 0L)
            assertTrue(ChannelConversationStore.acknowledgeRead(scope, peer, position))
            assertEquals(snapshot, ChannelConversationStore.conversation(scope, peer))

            val key = ChannelConversationStore.key(scope, peer)
            val roundTrip = ChannelConversationFiles.decode(ChannelConversationFiles.encode(key, snapshot))
            assertEquals(key to snapshot, roundTrip)
        } finally {
            ChannelConversationStore.clear(scope, peer)
        }
    }

    @Test
    fun `a stale receipt cannot mark a recreated conversation or another route read`() {
        val firstRoute = channelReplyScope("binding", "first")
        val secondRoute = channelReplyScope("binding", "second")
        val peer = UUID.randomUUID().toString()
        val inbound = ChannelConversationStore.Turn("user", "Message", dispatchId = "incoming")
        try {
            ChannelConversationStore.appendTurn(firstRoute, peer, inbound)
            val first = requireNotNull(ChannelConversationStore.conversation(firstRoute, peer))
            val position = requireNotNull(first.readLedger.unreadPosition())
            ChannelConversationStore.appendTurn(secondRoute, peer, inbound)
            assertTrue(ChannelConversationStore.acknowledgeRead(secondRoute, peer, position))
            assertEquals(1L, ChannelConversationStore.conversation(secondRoute, peer)?.readLedger?.unreadCount)

            assertTrue(ChannelConversationStore.clear(firstRoute, peer))
            ChannelConversationStore.appendTurn(firstRoute, peer, inbound)
            assertTrue(ChannelConversationStore.acknowledgeRead(firstRoute, peer, position))
            assertEquals(1L, ChannelConversationStore.conversation(firstRoute, peer)?.readLedger?.unreadCount)
        } finally {
            ChannelConversationStore.clear(firstRoute, peer)
            ChannelConversationStore.clear(secondRoute, peer)
        }
    }

    @Test
    fun `archived routes keep their original assistant after reassignment`() {
        val original = ChannelConfig(
            id = "fixture",
            platform = ChannelPlatform.FEISHU,
            assistantId = "first-assistant",
            replyRouteId = "first-route",
        )
        val reassigned = original.copy(assistantId = "second-assistant").withReplyRouteFrom(original)
        assertEquals("first-assistant", reassigned.conversationRouteOwner(original.replyRouteId))
        assertEquals("second-assistant", reassigned.conversationRouteOwner(reassigned.replyRouteId))
        assertFalse(reassigned.canViewConversationRoute(original.replyRouteId))
        assertTrue(reassigned.canViewConversationRoute(reassigned.replyRouteId))
        assertNull(reassigned.conversationRouteOwner("arbitrary-route"))
    }
}
