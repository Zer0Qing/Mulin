package io.zer0.muse.ui.agentbot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PendingMessageHandoffBusTest {
    @Before
    fun reset() {
        PendingMessageHandoffBus.clear()
    }

    @Test
    fun rejectsBlankIdsAndPreservesLegacyNonUuidSourceId() {
        assertFalse(PendingMessageHandoffBus.publish("", "s1", "m1"))
        assertFalse(PendingMessageHandoffBus.publish("bot-1", "", "m1"))
        assertFalse(PendingMessageHandoffBus.publish("bot-1", "s1", ""))

        assertTrue(PendingMessageHandoffBus.publish("bot-1", "legacy-session-42", "legacy_msg_007"))
        assertNull(PendingMessageHandoffBus.consumeFor("bot-2"))
        val consumed = PendingMessageHandoffBus.consumeFor("bot-1")
        assertEquals("legacy-session-42", consumed?.sourceSessionId)
        assertEquals("legacy_msg_007", consumed?.sourceMessageId)
        assertNull(PendingMessageHandoffBus.consumeFor("bot-1"))
    }
}
