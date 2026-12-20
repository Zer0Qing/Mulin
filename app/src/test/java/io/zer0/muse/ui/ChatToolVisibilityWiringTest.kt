package io.zer0.muse.ui

import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.ui.common.forReading
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * v2.4.5 fix 回归: 「显示工具调用过程」开关必须同时管住两条渲染路径。
 *
 * 背景:开关关闭时 ChatScreen 把 taskCard 置 null,若 MessageBubble 内部那条
 * `toolInfo != null` 分支不受控,渲染就会落到它上面,工具卡片照旧弹出
 * (用户实机反馈:关掉开关仍看到「调用了工具」卡片)。
 */
class ChatToolVisibilityWiringTest {

    @Test
    fun `tool detail preference is consumed by chat rendering`() {
        val source = readChatSource("ChatScreen.kt")
        assertTrue(source.contains("val preferences = state.chatPreferences"))
        assertTrue(source.contains("val messagePreferences = remember(preferences) { preferences.forReading() }"))
        assertTrue(source.contains("val showToolCallDetails = messagePreferences.showToolCallDetails"))
        // 开关必须门控任务卡与过程回执，并透传给 MessageBubble，否则气泡内路径仍然不受控。
        assertTrue(source.contains("(role == MessageRole.ASSISTANT || !showProcess) && hasEssentialToolResult()"))
        assertTrue(source.contains("pinnedReceiptIds = nonNullPlanMessageIds + multiBranchIds + requiredCards"))
        assertTrue(source.contains("val showToolDetailsForMessage = showToolCallDetails ||"))
        assertTrue(source.contains("msg.needsToolCard(preferences.showProcess)"))
        assertTrue(source.contains("state.taskCards[msg.id.toString()].takeIf { showToolDetailsForMessage }"))
        assertTrue(source.contains("if (state.selectionMode || (!showToolCallDetails && !showReasoning)) emptyMap()"))
        assertTrue(source.contains("toolReceiptParents(messages, includeOperations = showToolCallDetails, includeReasoning = showReasoning)"))
        assertTrue(
            source.contains(
                "isRenderableChatMessage(message, showToolCallDetails || message.needsToolCard(preferences.showProcess), messagePreferences)",
            ),
        )
        assertTrue(source.contains("val aggregated = traceIndex.receiptsByOwner[msg.id.toString()].orEmpty()"))
        assertTrue(source.contains("showToolCallDetails = showToolDetailsForMessage"))
        assertTrue(source.contains("chatPrefs = messagePreferences,"))
        assertFalse(source.contains("chatPrefs = state.chatPreferences,"))
    }

    @Test
    fun `reading density preserves the explicit tool detail preference outside quiet preset`() {
        assertFalse(ChatPreferences(showProcess = true, showToolCallDetails = false).forReading().showToolCallDetails)
        assertTrue(ChatPreferences(showProcess = true, showToolCallDetails = true).forReading().showToolCallDetails)
        assertFalse(ChatPreferences(showProcess = false, showToolCallDetails = true).forReading().showToolCallDetails)
    }

    @Test
    fun `message bubble gates its own tool call card behind the preference`() {
        val bubble = readChatSource("MessageBubble.kt")
        assertTrue(
            "MessageBubble 需要接收 showToolCallDetails 参数",
            bubble.contains("showToolCallDetails: Boolean"),
        )
        assertTrue(
            "气泡内孤立工具卡必须受开关门控",
            bubble.contains("toolPayloadShowing(toolInfo.toolName, showToolCallDetails)"),
        )
        // v2.6.0: show_card 是内容卡,豁免开关;门控函数自身仍需保留开关判断。
        assertTrue(
            "工具卡门控函数必须含开关判断",
            bubble.contains("showToolCallDetails || toolName == \"show_card\""),
        )
    }

    @Test
    fun `plan card is hidden when an execution task card already owns the same turn`() {
        val source = readChatSource("MessageBubble.kt")
        val planBlock = source.substringAfter("agentPlan != null")
            .substringBefore("} // closes AI bubble Surface Column")
        assertTrue(planBlock.contains("taskCard == null"))
        assertTrue(planBlock.contains("msg.toolCallInfo == null"))
        assertTrue(planBlock.contains("msg.toolCalls.isNullOrEmpty()"))
    }

    private fun readChatSource(fileName: String): String {
        val candidates =
            listOf(
                Path.of("src/main/java/io/zer0/muse/ui/$fileName"),

                Path.of("src/main/java/io/zer0/muse/ui/chat/$fileName"),

                Path.of("app/src/main/java/io/zer0/muse/ui/chat/$fileName"),
                Path.of("src/main/java/io/zer0/muse/ui/chat/$fileName"),
                Path.of("app/src/main/java/io/zer0/muse/ui/$fileName"),

                Path.of("src/main/java/io/zer0/muse/ui/chat/$fileName"),

                Path.of("app/src/main/java/io/zer0/muse/ui/chat/$fileName"),
                Path.of("app/src/main/java/io/zer0/muse/ui/chat/$fileName"),
            )
        val path = candidates.firstOrNull(Files::exists)
            ?: error("Unable to locate $fileName from ${System.getProperty("user.dir")}")
        return Files.newBufferedReader(path).use { it.readText() }
    }
}
