package io.zer0.muse.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 恢复的回复占位通过 CAS 合并，避免覆盖并行写入的消息。
 * 回执仅交给续写请求，避免往历史插入无法与原调用配对的工具消息。
 */
class ChatToolResumeCasWiringTest {

    private fun source(): String = java.io.File("src/main/java/io/zer0/muse/ui/chat/ChatToolResumeCoordinator.kt").readText()

    @Test
    fun `resume sends receipts to the continuation without inserting tool messages`() {
        val src = source()
        assertTrue(
            src.contains("host.launchRecoveredToolReply(placeholder, chatId, RecoveredChatTools(context, callIds))"),
        )
        assertFalse(src.contains("MessageRole.TOOL"))
    }

    @Test
    fun `resume appends assistant placeholder through CAS accessor`() {
        val src = source()
        assertTrue(
            "ASSISTANT 占位消息必须通过 stateAccessor.updateMessages 追加",
            src.contains("host.stateAccessor.updateMessages { messages -> messages.filterNot { it.id == assistantId } + placeholder }"),
        )
    }

    @Test
    fun `resume path no longer overwrites messages state directly`() {
        val src = source()
        assertFalse(
            "恢复路径不应再出现 messages.value = 整体覆盖",
            Regex("""messages\.value\s*=""").containsMatchIn(src),
        )
    }
}
