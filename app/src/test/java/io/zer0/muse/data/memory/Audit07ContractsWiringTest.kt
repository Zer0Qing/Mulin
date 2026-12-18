package io.zer0.muse.data.memory

import io.zer0.memory.runtime.MemoryRecordingGate
import io.zer0.memory.runtime.filterRecordableItems
import io.zer0.muse.data.stats.UsageRecordEntity
import io.zer0.muse.data.stats.UsageSource
import io.zer0.muse.schedule.DailySummaryWorker
import io.zer0.muse.ui.chat.computeContextCompressionRange
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class Audit07ContractsWiringTest {

    @Test
    fun `origin kind marks user quote versus assistant summary`() {
        assertEquals(FactOriginKind.USER_QUOTE, factOriginKind("user_explicit", hasDirectQuote = false))
        assertEquals(FactOriginKind.USER_QUOTE, factOriginKind("inferred", hasDirectQuote = true))
        assertEquals(FactOriginKind.ASSISTANT_SUMMARY, factOriginKind("inferred", hasDirectQuote = false))
        assertEquals(FactOriginKind.IMPORTED, factOriginKind("imported", hasDirectQuote = false))
    }

    @Test
    fun `undo only targets the latest revision still matching current content`() {
        val revisions = listOf(
            RevisionRestoreSnapshot(revisionId = 2L, oldContent = "B", newContent = "C"),
            RevisionRestoreSnapshot(revisionId = 1L, oldContent = "A", newContent = "B"),
        )
        // 更正后又手改：当前为 C，只能撤销第二次改动（回到 B），第一次撤销不能盖掉第二次
        assertEquals(2L, selectLatestUndoableRevision(currentValue = "C", revisionsNewestFirst = revisions))
        // 面板过期（看到的是 B）时拒绝按旧版本恢复
        assertNull(selectLatestUndoableRevision(currentValue = "B", revisionsNewestFirst = revisions))
        assertNull(selectLatestUndoableRevision(currentValue = "C", revisionsNewestFirst = emptyList()))
    }

    @Test
    fun `background usage details keep unknown cost distinct from zero and skip chat`() {
        val records = listOf(
            UsageRecordEntity(
                createdAt = 1_000L,
                source = UsageSource.MEMORY,
                modelId = "deepseek-v4-flash",
                providerId = "deepseek",
                promptTokens = 120,
                completionTokens = 30,
            ),
            UsageRecordEntity(
                createdAt = 2_000L,
                source = UsageSource.COMPRESS,
                modelId = "local-embed",
                providerId = "local",
                promptTokens = 0,
                completionTokens = 0,
            ),
            UsageRecordEntity(
                createdAt = 3_000L,
                source = UsageSource.CHAT,
                modelId = "deepseek-v4-flash",
                providerId = "deepseek",
                promptTokens = 900,
                completionTokens = 400,
            ),
        )
        val details = backgroundUsageDetails(records) { _, _ -> null }
        assertEquals(listOf(UsageSource.COMPRESS, UsageSource.MEMORY), details.map { it.purpose })
        assertEquals(UsageCostKnowledge.LOCAL_MODEL, details.first().costKnowledge)
        val memoryRow = details.last()
        assertEquals(150L, memoryRow.totalTokens)
        assertEquals(UsageCostKnowledge.UNKNOWN, memoryRow.costKnowledge)
        assertEquals(BackgroundWorkType.SUMMARY, memoryRow.workType)
        assertTrue(details.none { it.purpose == UsageSource.CHAT })
        // 未知价格不得写成 0：本地/免费调用不估算成本
        assertNull(details.first().estimatedCostUsd)
    }

    @Test
    fun `usage source tags distinguish retry interrupted and free calls`() {
        val retry = parseUsageSource(encodeUsageSourceTag(UsageSource.MEMORY, attemptIndex = 3))
        assertEquals(UsageSource.MEMORY, retry.base)
        assertEquals(3, retry.attemptIndex)
        val interrupted = parseUsageSource(encodeUsageSourceTag(UsageSource.CHAT, interrupted = true))
        assertTrue(interrupted.interrupted)
        val free = parseUsageSource(encodeUsageSourceTag(UsageSource.OTHER, freeCall = true))
        assertTrue(free.freeCall)
        assertEquals(UsageSource.MEMORY, parseUsageSource(UsageSource.MEMORY).base)
        assertEquals(1, parseUsageSource(UsageSource.MEMORY).attemptIndex)

        val details = backgroundUsageDetails(
            listOf(
                UsageRecordEntity(
                    createdAt = 10L,
                    source = encodeUsageSourceTag(UsageSource.MEMORY, attemptIndex = 2, interrupted = true),
                    modelId = "m",
                    providerId = "p",
                    promptTokens = 10,
                    completionTokens = 5,
                ),
                UsageRecordEntity(
                    createdAt = 20L,
                    source = encodeUsageSourceTag(UsageSource.OTHER, freeCall = true),
                    modelId = "m",
                    providerId = "p",
                    promptTokens = 1,
                    completionTokens = 1,
                ),
            ),
        ) { _, _ -> "rate limited" }
        val memoryDetail = details.last()
        assertEquals(2, memoryDetail.attemptIndex)
        assertTrue(memoryDetail.interrupted)
        assertEquals(UsageCostKnowledge.UNKNOWN, memoryDetail.costKnowledge)
        // 中断项不再标记为失败，免费调用与未知价格分开
        assertNull(memoryDetail.failureReason)
        assertEquals(UsageCostKnowledge.FREE_CALL, details.first().costKnowledge)
        assertTrue(details.first().freeCall)
        assertEquals("memory", usageSettingsEntryFor(UsageSource.MEMORY))
        assertEquals("settings-model", usageSettingsEntryFor(UsageSource.OTHER))
        assertNull(usageSettingsEntryFor(UsageSource.CHAT))
    }

    @Test
    fun `compression range reports covered and visible counts and degraded fallback`() {
        val range = computeContextCompressionRange(
            coveredCount = 6,
            boundaryMessageId = "m-6",
            strategy = "summary",
            totalMessageCount = 10,
        )
        assertEquals(6, range.coveredCount)
        assertEquals(4, range.visibleAfterCount)
        assertFalse(range.degradedToLocalDigest)
        assertTrue(range.rawHistoryPreserved)

        val degraded = computeContextCompressionRange(
            coveredCount = 6,
            boundaryMessageId = "m-6",
            strategy = "local",
            totalMessageCount = 3,
        )
        assertEquals(0, degraded.visibleAfterCount)
        assertTrue(degraded.degradedToLocalDigest)
        assertNull(computeContextCompressionRange(6, " ", "summary", 10).boundaryMessageId)
    }

    @Test
    fun `daily summary keeps original date rule and does not invent a cutoff`() {
        // 原有行为：仅 0 点整时点归前一天，其他时段（包括凌晨 3 点）保持当天日期
        assertEquals(LocalDate.of(2026, 12, 10), DailySummaryWorker.summaryDateForTarget("2026-12-11", 0))
        assertEquals(LocalDate.of(2026, 12, 11), DailySummaryWorker.summaryDateForTarget("2026-12-11", 3))
        assertEquals(LocalDate.of(2026, 12, 11), DailySummaryWorker.summaryDateForTarget("2026-12-11", 21))
    }

    @Test
    fun `pause blocks new writes while old reads stay allowed and paused messages are filtered`() = runBlocking {
        val scopes = setOf(MemoryPauseScope.Global, MemoryPauseScope.Space("default"))
        val paused = MemoryPauseLedger().pause(MemoryPauseScope.Global, atMs = 1_000L)
        val write = paused.evaluateRecording(1_500L, scopes, legacyHistoryKnown = true)
        assertFalse(write.allowed)
        assertEquals(MemoryRecordingOutcome.PAUSED_IN_INTERVAL, write.outcome)
        val read = resolveMemoryContributionBoundary(true, 1_500L, scopes, paused.intervals)
        assertTrue(read.canReadExistingMemory)
        assertFalse(read.canRecordNewMemory)
        val saved = MemoryPauseLedgerStore.encode(paused.resume(MemoryPauseScope.Global, atMs = 2_000L))
        val ledger = MemoryPauseLedgerStore.decode(saved, enabled = true, changedAt = 2_000L)
        assertTrue(ledger.evaluateRecording(2_000L, scopes, legacyHistoryKnown = true).allowed)
        val messages = listOf(900L to "before", 1_500L to "paused", 2_100L to "after")
        val kept = filterMessagesOutsidePause(messages, ledger, scopes) { it.first }
        assertEquals(listOf("before", "after"), kept.map { it.second })

        // 账本不可读时保守停止历史回填
        val corrupt = MemoryPauseLedgerStore.decode("{not-json", enabled = true, changedAt = 0L)
        assertFalse(corrupt.evaluateRecording(1_500L, scopes, legacyHistoryKnown = true).allowed)
    }

    @Test
    fun `recording gate drops items inside paused window and null gate keeps legacy behavior`() = runBlocking {
        val gate = MemoryRecordingGate { ts, assistantId, spaceId ->
            !(assistantId == "assistant-a" && spaceId == "default" && ts in 1_000L..1_999L)
        }
        val items = listOf(900L, 1_500L, 2_000L)
        assertEquals(listOf(900L, 2_000L), filterRecordableItems(items, "assistant-a", "default", gate) { it })
        assertEquals(items, filterRecordableItems(items, "assistant-a", "default", null) { it })
    }
}
