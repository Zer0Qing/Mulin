package io.zer0.muse.transformer

import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.ai.ChatService
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.memory.summary.ContextCheckpointEntity
import io.zer0.muse.ui.common.ManualCompressionPhase
import io.zer0.muse.ui.common.runManualCompressionStages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * H45 阶段中断回归：压缩的三个阶段各中断一次，已成功的摘要不重写，未提交的原文可见。
 */
class CompressionPhaseInterruptionRegressionTest {

    private fun message(role: MessageRole, text: String): UIMessage =
        UIMessage(role = role, content = text)

    private fun existingCheckpoint(boundaryId: String, summary: String): ContextCheckpointEntity =
        ContextCheckpointEntity(
            sessionId = "s-interrupt",
            coveredSeq = 1L,
            lastCoveredMessageId = boundaryId,
            coveredCount = 1,
            totalCoveredCount = 1,
            summary = summary,
            tokensBefore = 1_000,
            tokensAfter = 100,
            strategy = ContextCheckpointEntity.STRATEGY_SUMMARY,
            updatedAt = 1L,
        )

    @Before
    fun setUp() {
        CompressionSummaryStore.clearAllForTest()
    }

    @After
    fun tearDown() {
        CompressionSummaryStore.clearAllForTest()
    }

    @Test
    fun `interrupt during memory update leaves checkpoint raw history and compress untouched`() = runTest {
        val existingSummary = "### 关键约束\n- 用户目标：保留旧摘要"
        val existing = existingCheckpoint("boundary", existingSummary)
        val phases = mutableListOf<ManualCompressionPhase>()
        var compressCalled = false
        var thrown: Throwable? = null

        try {
            runManualCompressionStages(
                updateMemoryFirst = true,
                onPhase = { phases += it },
                updateMemory = { throw CancellationException("interrupted in memory update") },
                compress = {
                    compressCalled = true
                    "should not run"
                },
            )
        } catch (t: Throwable) {
            thrown = t
        }

        assertTrue(thrown is CancellationException)
        assertFalse("记忆更新中断后不得继续生成摘要", compressCalled)
        assertEquals(listOf(ManualCompressionPhase.UPDATING_MEMORY), phases)
        assertTrue(ContextCheckpointMerge.shouldPreserveExistingSummary(existing))
        assertFalse(
            ContextCheckpointMerge.canReplaceExistingSummary(
                existing = existing,
                incomingSummary = null,
                incomingStrategy = ContextCheckpointEntity.STRATEGY_LOCAL,
            ),
        )
        val commit = StructuredContextCheckpointContract.resolveCompressionCommit(
            existingValidSummary = existing.summary,
            generatedSummary = null,
            interruptedAt = CompressionCommitStage.MEMORY_UPDATE,
        )
        assertEquals(existingSummary, commit.retainedSummary)
        assertNull(commit.committedSummary)
        assertTrue(commit.rawHistoryVisible)
    }

    @Test
    fun `interrupt during summary generation keeps existing summary and raw messages visible`() = runTest {
        val existingSummary = "### 关键约束\n- 禁止项：不得覆盖旧摘要"
        val boundary = message(MessageRole.ASSISTANT, "边界消息")
        val existing = existingCheckpoint(boundary.id.toString(), existingSummary)
        val compressor = mockk<ConversationCompressor>()
        coEvery { compressor.compress(any(), any(), any()) } throws CancellationException("interrupted in summary")
        val transformer = ContextCompressTransformer(
            chatService = mockk<ChatService>(relaxed = true),
            compressor = compressor,
        )
        val messages = listOf(
            message(MessageRole.USER, "目标：修复压缩"),
            message(MessageRole.ASSISTANT, "旧回复"),
            boundary,
            message(MessageRole.USER, "未提交的原文"),
        )
        val summaries = mutableListOf<CompressionSummaryStore.Entry>()
        var thrown: Throwable? = null

        try {
            transformer.transformWithCoverage(
                messages = messages,
                context = TransformContext(
                    sessionId = "s-interrupt",
                    extras = mapOf(
                        "compress_enabled" to true,
                        "compress_threshold" to 2,
                        "compress_keep_recent" to 1,
                        "compress_char_budget" to 100_000,
                        EXTRA_COMPRESS_PREVIOUS_SUMMARY to existingSummary,
                    ),
                ),
            ) { summaries += it }
        } catch (t: Throwable) {
            thrown = t
        }

        assertTrue(thrown is CancellationException)
        assertTrue("中断的摘要不得回调写入", summaries.isEmpty())
        assertNull("中断的摘要不得留下覆盖边界", transformer.lastCoveredBoundaryId)
        assertNull("中断的摘要不得进入进程内摘要缓存", CompressionSummaryStore.entry("s-interrupt"))
        assertTrue(ContextCheckpointMerge.shouldPreserveExistingSummary(existing))
        val merged = ContextCheckpointMerge.apply(messages, existing)
        assertTrue(merged.applied)
        assertTrue("旧摘要仍生效", merged.messages.first().content.contains(existingSummary))
        assertTrue("未提交原文仍可见", merged.messages.any { it.content == "未提交的原文" })
    }

    @Test
    fun `interrupt during checkpoint save keeps successful summary and raw history visible`() = runTest {
        val existingSummary = "### 关键约束\n- 用户目标：保持目标"
        val boundary = message(MessageRole.ASSISTANT, "边界消息")
        val existing = existingCheckpoint(boundary.id.toString(), existingSummary)
        val snapshot = StructuredContextCheckpointContract.resolveCompressionCommit(
            existingValidSummary = existing.summary,
            generatedSummary = "新摘要",
            interruptedAt = CompressionCommitStage.CHECKPOINT_SAVE,
        )

        assertNull(snapshot.committedSummary)
        assertEquals(existingSummary, snapshot.retainedSummary)
        assertEquals(CompressionCommitStage.CHECKPOINT_SAVE, snapshot.interruptedStage)
        assertTrue(snapshot.rawHistoryVisible)
        assertFalse(
            "保存中断后的旧检查点不得被本地重建覆盖",
            ContextCheckpointMerge.canReplaceExistingSummary(
                existing = existing,
                incomingSummary = "本地摘录",
                incomingStrategy = ContextCheckpointEntity.STRATEGY_LOCAL,
            ),
        )
        assertTrue(
            "后续真正生成并合并的模型摘要仍可滚动更新",
            ContextCheckpointMerge.canReplaceExistingSummary(
                existing = existing,
                incomingSummary = "合并后的模型摘要",
                incomingStrategy = ContextCheckpointEntity.STRATEGY_SUMMARY,
            ),
        )

        val messages = listOf(
            boundary,
            message(MessageRole.USER, "未提交的原文"),
        )
        val merged = ContextCheckpointMerge.apply(messages, existing)
        assertTrue(merged.applied)
        assertTrue("已成功的摘要不被重写", merged.messages.first().content.contains(existingSummary))
        assertTrue("未提交的原文可见", merged.messages.any { it.content == "未提交的原文" })
    }

    @Test
    fun `compression wiring passes previous summary and guards checkpoint replacement`() {
        val source = java.io.File(
            "src/main/java/io/zer0/muse/ui/chat/ChatCompressionCoordinator.kt",
        ).readText()
        assertTrue("自动压缩需把旧摘要带入增量摘要", source.contains("EXTRA_COMPRESS_PREVIOUS_SUMMARY"))
        assertTrue("手动压缩需把旧摘要带入增量摘要", source.contains("previousSummary = manualPreviousSummary"))
        assertTrue("写入前需校验不得覆盖已成功摘要", source.contains("canReplaceExistingSummary"))
        assertTrue("读取检查点失败时不得本地重建覆盖旧摘要", source.contains("checkpointReadFailed"))
    }
}
