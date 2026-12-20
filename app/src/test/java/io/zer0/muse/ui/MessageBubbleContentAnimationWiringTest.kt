package io.zer0.muse.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class MessageBubbleContentAnimationWiringTest {
    @Test
    fun streamingAndHistoryColumnsUseMeasuredHeightWithoutASizeTween() {
        val source = readUi("chat/MessageBubble.kt")
        assertFalse("no whole-column size animation in either state", source.contains("animateContentSize"))
        assertFalse("no substitute layout tween on each line", source.contains("animateDpAsState"))
        assertFalse("do not keep a redundant animation switch", source.contains("val isAnimating ="))
        assertTrue("the measured column is shared", source.contains("horizontalAlignment = horizontalAlignment"))
        assertTrue("the cursor belongs only to the live assistant tail",
            source.contains("val showStreamingCursor = !isUser && isLastAssistant && isStreaming"))
        assertTrue("the cursor is still rendered", source.substringAfter("if (showStreamingCursor) {", "")
            .trimStart().startsWith("StreamingCursor("))
        assertTrue("the streaming surface tracks the message version", source.contains("messageKey = msg.id.toString()"))
        assertTrue("the live split body uses the same tail predicate", source.contains("streaming = showStreamingCursor"))
        val screen = readUi("chat/ChatScreen.kt")
        assertTrue(screen.contains("isLastAssistant = isLast && msg.role == MessageRole.ASSISTANT"))
        assertTrue(screen.contains("selectedRow.messageId == message.id.toString()"))
        assertTrue(screen.contains("idleOverflow = listState.canScrollForward && !listState.isScrollInProgress"))
        val rows = readUi("chat/ChatMessageRenderRows.kt")
        assertTrue(rows.contains("if (isStreaming && isLastMessage)"))
        assertTrue(rows.contains("\$messageId:message"))
    }

    private fun readUi(relative: String): String {
        val candidates =
            listOf(
                Path.of("src/main/java/io/zer0/muse/ui/$relative"),

                Path.of("src/main/java/io/zer0/muse/ui/chat/$relative"),

                Path.of("app/src/main/java/io/zer0/muse/ui/chat/$relative"),
                Path.of("app/src/main/java/io/zer0/muse/ui/$relative"),

                Path.of("src/main/java/io/zer0/muse/ui/chat/$relative"),

                Path.of("app/src/main/java/io/zer0/muse/ui/chat/$relative"),
            )
        val path =
            candidates.firstOrNull(Files::exists)
                ?: error("Unable to locate ui/$relative from ${System.getProperty("user.dir")}")
        return Files.newBufferedReader(path).use { it.readText() }
    }
}
