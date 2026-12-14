package io.zer0.muse.data.plugin

import io.zer0.ai.core.ChatStreamEvent
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolPkgChatBridgeTest {
    @Test
    fun collectsOnlyVisibleTextAndRequiresATerminalEvent() = runBlocking {
        val seen = mutableListOf<String>()
        val result = collectToolPkgChatReply(
            flowOf(
                ChatStreamEvent.ReasoningDelta("private reasoning"),
                ChatStreamEvent.ContentDelta("Hello "),
                ChatStreamEvent.ContentDelta("world"),
                ChatStreamEvent.Done("stop"),
            ),
            seen::add,
        )
        assertEquals("Hello world", result)
        assertEquals(listOf("Hello ", "world"), seen)
        val incomplete = runCatching {
            collectToolPkgChatReply(flowOf(ChatStreamEvent.ContentDelta("partial"))) {}
        }
        assertTrue(incomplete.isFailure)
        val tool = runCatching {
            collectToolPkgChatReply(flowOf(ChatStreamEvent.ToolCallDelta(0), ChatStreamEvent.Done("tool_calls"))) {}
        }
        assertTrue(tool.isFailure)
    }

    @Test
    fun respectsBridgeBudgetWithoutLosingOrRepeatingChunks() = runBlocking {
        val events = mutableListOf<JsonObject>()
        val stream = ToolPkgChatChunks("fixture-room", "synthetic question", false, events::add)
        stream.start()
        val deltas = listOf("a", "b", "c", "d", "e", "f", "g")
        for (text in deltas) stream.add(text)
        stream.finish()
        val chunks = events.drop(1)
        assertEquals("start", events.first().string("type"))
        assertEquals(5, chunks.size)
        assertEquals(deltas.joinToString(""), chunks.joinToString("") { it.string("chunk").orEmpty() })
        assertEquals((0..4).toList(), chunks.map { it.int("chunkIndex") })
        assertEquals(7, chunks.last().int("receivedChars"))
    }

    @Test
    fun ordinaryPackagesRequestSeparateChatPermissions() {
        val features = ToolPkgFeatures(
            listOf("Tools.Chat.startService(); Tools.Chat['sendMessageStreaming']('fixture'); Tools.Chat.agentStatus(id)"),
            "1.0.0",
            true,
        )
        assertTrue(
            features.capabilities.containsAll(
                setOf(ToolPkgChatBridge.MANAGE, ToolPkgChatBridge.SEND, ToolPkgFeatures.SESSION, "chat.read"),
            ),
        )
        assertFalse(PluginCapabilityGateway.APP_MESSAGES in features.capabilities)
    }
}
