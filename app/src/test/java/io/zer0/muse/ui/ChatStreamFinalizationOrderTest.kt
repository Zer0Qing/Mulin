package io.zer0.muse.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class ChatStreamFinalizationOrderTest {

    @Test
    fun `supersede replacement resets every content throttle and persists immediately`() {
        val source =
            listOf(
                Path.of("src/main/java/io/zer0/muse/ui/chat/ChatToolLoopRunner.kt"),
                Path.of("app/src/main/java/io/zer0/muse/ui/chat/ChatToolLoopRunner.kt"),
            )
                .firstOrNull(Files::exists)
                ?.let { Files.newBufferedReader(it).use { reader -> reader.readText() } }
                ?: error("ChatToolLoopRunner.kt not found")

        val supersedeBlock =
            source.substringAfter("// v2.0: 续传重写兑底")
                .substringBefore("// Final content mutations")
        listOf("lastUiUpdateChars", "lastPersistChars", "lastNotifChars", "lastTokenUpdateChars")
            .forEach { counter -> assertTrue(supersedeBlock.contains("$counter = params.builder.length")) }
        assertTrue(supersedeBlock.contains("throttledPersist()"))
    }

    @Test
    fun `done event records terminal reason without mutating content before pending flush joins`() {
        // v2.x 重构 S1: 工具循环体(streamRound)已整体提取到 ChatToolLoopRunner,
        // 终态顺序的源码接线断言改为扫描新文件(两处路径兼容不同执行目录)。
        val source =
            listOf(
                Path.of("src/main/java/io/zer0/muse/ui/chat/ChatToolLoopRunner.kt"),
                Path.of("app/src/main/java/io/zer0/muse/ui/chat/ChatToolLoopRunner.kt"),
            )
                .firstOrNull(Files::exists)
                ?.let { Files.newBufferedReader(it).use { reader -> reader.readText() } }
                ?: error("ChatToolLoopRunner.kt not found")

        val doneBody = source.substringAfter("is ChatStreamEvent.Done ->")
            .substringBefore("is ChatStreamEvent.Error ->")
        assertTrue(doneBody.contains("doneFinishReason = event.finishReason"))
        assertFalse(doneBody.contains("params.builder.append"))
        assertFalse(doneBody.contains("params.reasoningBuilder.setLength"))

        val finalizationBody = source.substringAfter("is ChatStreamEvent.Done ->")
        val joinIndex = finalizationBody.indexOf("pendingFlushJob.cancelAndJoin()")
        val flushIndex = finalizationBody.indexOf("params.builder.append(pendingBuilder)")
        val visibleAnswerIndex = finalizationBody.indexOf("val visibleAnswer = evidence.answer.takeIf(VisibleReplyPolicy::hasText)")
        val truncationIndex = finalizationBody.indexOf("ChatStopReason.isLengthLimited(doneFinishReason) && visibleAnswer.isNotBlank()")
        assertTrue(joinIndex >= 0)
        assertTrue(flushIndex > joinIndex)
        assertTrue(visibleAnswerIndex > flushIndex)
        assertTrue(truncationIndex > visibleAnswerIndex)
        assertTrue(finalizationBody.contains("missingVisibleReply -> MessageMarkers.NO_VISIBLE_REPLY"))
    }
}
