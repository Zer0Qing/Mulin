package io.zer0.muse.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class ToolReasoningVisibilityWiringTest {
    private fun read(relative: String): String = listOf(Path.of("src", "main", "java"), Path.of("app", "src", "main", "java"))
        .map { it.resolve("io/zer0/muse/ui").resolve(relative) }
        .first(Files::exists)
        .let { Files.readAllBytes(it).decodeToString() }

    @Test
    fun conversationUsesTheDisplayPreferenceWhenProjectingReasoning() {
        val source = read("chat/MessageBubble.kt")
        assertTrue(source.contains("projectChatReplyTrace(msg, it, taskCard?.steps.orEmpty(), chatPrefs.showReasoning"))
    }

    @Test
    fun onlyStableExpandedReasoningAllowsSelectionOutsideMultiSelect() {
        val source = read("common/chat/MuseThinkingPanel.kt")
        val reasoning = source.substringAfter("private fun ReplyReasoningBody(", "")
            .substringBefore("is ReplyProcessEntry.Operation ->", "")
        assertTrue(reasoning.contains("SelectableMessageBody(enabled = !segment.active)"))
        assertFalse(reasoning.contains("DisableSelection"))
        val body = read("common/chat/SelectableMessageBody.kt")
        assertTrue(body.contains("if (!enabled || LocalMessageMultiSelect.current)"))
        assertTrue(body.contains("SelectionContainer("))
        assertTrue(read("chat/ChatScreen.kt").contains("LocalMessageMultiSelect provides state.selectionMode"))
        assertTrue(read("groupchat/GroupChatDetailScreen.kt").contains("LocalMessageMultiSelect provides selectionMode"))
        assertTrue(reasoning.contains("ReplyBackdropText(segment.text"))
        assertFalse(reasoning.contains("maxLines"))
        assertFalse(reasoning.contains("TextOverflow.Ellipsis"))
    }

    @Test
    fun combinedProcessHidesDuplicateReceiptRowsButKeepsVersionSwitching() {
        val source = read("chat/ChatScreen.kt")
        val receipt = source.substringAfter("if (msg.id.toString() in traceOwnerByHiddenReceipt)")
            .substringBefore("// 日期分隔线")
        assertTrue(receipt.contains("MessageVersionSelector"))
        assertTrue(receipt.contains("return@itemsIndexed"))
        assertTrue(source.contains("replyTrace ="))
    }
}
