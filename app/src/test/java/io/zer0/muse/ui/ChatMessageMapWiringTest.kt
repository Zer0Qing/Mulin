package io.zer0.muse.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class ChatMessageMapWiringTest {
    @Test
    fun `both message lists attach the shared rail to their own lazy list`() {
        val chat = readUi("chat/ChatScreen.kt")
        val agent = readUi("agentbot/AgentBotScreen.kt")
        val chatRail = chat.substringAfter(".museJumpRail(").substringBefore("onNavigationChanged =")
        val agentRail = agent.substringAfter(".museJumpRail(").substringBefore("onNavigationChanged =")

        assertTrue(chatRail.contains("listState = listState"))
        assertTrue(chatRail.contains("sessionId = effectiveSessionId"))
        assertTrue(agentRail.contains("listState = transcriptListState"))
        assertTrue(agentRail.contains("sessionId = boundSessionId"))
        assertTrue(chat.indexOf(".museJumpRail(") in 0 until chat.indexOf("forwardDraft?.let { draft ->"))
        assertFalse(chat.contains("MESSAGE_MAP_RESERVED_WIDTH"))
        assertFalse(chat.contains("showMessageMap"))
    }

    @Test
    fun `both lists supply stable render keys and exclude auxiliary rows from intermediate targets`() {
        val chat = readUi("chat/ChatScreen.kt")
        val agent = readUi("agentbot/AgentBotScreen.kt")
        assertTrue(chat.contains("index = messageStartIndex + index"))
        assertTrue(chat.contains("key = row.key"))
        assertTrue(chat.contains("message.variantGroupId?.toString()"))
        val anchors = chat.substringAfter("val jumpRailAnchors by")
            .substringBefore("val latestJumpRailAnchors")
        assertTrue(anchors.contains("if (message.id.toString() in traceOwnerByHiddenReceipt) return@mapIndexedNotNull null"))
        val hiddenReceipts = chat.substringAfter("val traceOwnerByHiddenReceipt =")
            .substringBefore("val latestMessageId")
        assertTrue(hiddenReceipts.contains("receipts.filter(::isReplyTraceOnlyReceipt)"))
        assertTrue(chat.contains("state.isLoadingMore || state.hasMoreHistory"))
        assertTrue(chat.contains("state.pinnedMessageContent != null"))
        assertTrue(agent.contains("index = transcriptStartIndex + index"))
        assertTrue(agent.contains("key = message.messageId"))
        assertTrue(agent.contains("retrySources[message.messageId]?.messageId"))
    }

    private fun readUi(relativePath: String): String {
        val roots = listOf(
            Path.of("src/main/java/io/zer0/muse/ui"),
            Path.of("app/src/main/java/io/zer0/muse/ui"),
        )
        val path = roots.map { it.resolve(relativePath) }.firstOrNull(Files::exists)
            ?: error("Unable to locate $relativePath from ${System.getProperty("user.dir")}")
        return Files.newBufferedReader(path).use { it.readText() }
    }
}
