package io.zer0.muse.data.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class MemoryProvenanceAndCorrectionContractTest {

    private fun ref(
        sessionId: String = "session-1",
        messageId: String = "msg-1",
        variantIndex: Int = 0,
        sourceVersion: Long = 1L,
        assistantId: String = "assistant-a",
        spaceId: String = "default",
    ) = ProvenanceSourceRef(
        sessionId = sessionId,
        messageId = messageId,
        variantIndex = variantIndex,
        sourceVersion = sourceVersion,
        assistantId = assistantId,
        spaceId = spaceId,
    )

    @Test
    fun `provenance chain tracks original quote adopted edited and undone stages`() {
        val source = ref(variantIndex = 1, sourceVersion = 2L)
        val chain = ProvenanceHistoryChain(
            factId = "fact-1",
            factKey = "city",
            entries = listOf(
                ProvenanceHistoryEntry(
                    entryId = "e-1",
                    factId = "fact-1",
                    stage = ProvenanceChainStage.ORIGINAL_QUOTE,
                    sourceRef = source,
                    currentValue = "用户说最近搬到了杭州",
                    recordedAtMs = 1_000L,
                    actor = ProvenanceActor.SYSTEM_CONSOLIDATION,
                ),
            ),
        ).append(
            ProvenanceHistoryEntry(
                entryId = "e-2",
                factId = "fact-1",
                stage = ProvenanceChainStage.ADOPTED,
                sourceRef = source,
                previousValue = "用户说最近搬到了杭州",
                currentValue = "居住在杭州",
                recordedAtMs = 1_100L,
                actor = ProvenanceActor.SYSTEM_CONSOLIDATION,
            ),
        ).append(
            ProvenanceHistoryEntry(
                entryId = "e-3",
                factId = "fact-1",
                stage = ProvenanceChainStage.EDITED,
                sourceRef = source,
                previousValue = "居住在杭州",
                currentValue = "短期出差在杭州，常住上海",
                recordedAtMs = 2_000L,
                actor = ProvenanceActor.USER,
            ),
        ).append(
            ProvenanceHistoryEntry(
                entryId = "e-4",
                factId = "fact-1",
                stage = ProvenanceChainStage.UNDONE,
                sourceRef = source,
                previousValue = "短期出差在杭州，常住上海",
                currentValue = "",
                recordedAtMs = 3_000L,
                actor = ProvenanceActor.USER,
            ),
        )

        assertEquals(ProvenanceChainStage.UNDONE, chain.currentStage)
        assertEquals("用户说最近搬到了杭州", chain.originalQuote.currentValue)
        assertTrue(chain.isUndone)
        assertTrue(chain.isSupersededByUser)
        assertEquals("session-1|msg-1|1|2", source.evidenceKey())
        assertFalse(
            isValidProvenanceTransition(
                from = ProvenanceChainStage.UNDONE,
                to = ProvenanceChainStage.ADOPTED,
                actor = ProvenanceActor.SYSTEM_CONSOLIDATION,
            ),
        )
    }

    @Test
    fun `anti-resurrection guard blocks re-consolidating undone or user-superseded evidence`() {
        val sourceV2 = ref(sessionId = "s-1", messageId = "m-1", variantIndex = 0, sourceVersion = 2L)
        val undoneChain = ProvenanceHistoryChain(
            factId = "fact-undone",
            factKey = "diet",
            entries = listOf(
                ProvenanceHistoryEntry(
                    entryId = "u-1",
                    factId = "fact-undone",
                    stage = ProvenanceChainStage.ORIGINAL_QUOTE,
                    sourceRef = sourceV2,
                    currentValue = "我不喝咖啡",
                    recordedAtMs = 100L,
                    actor = ProvenanceActor.SYSTEM_CONSOLIDATION,
                ),
                ProvenanceHistoryEntry(
                    entryId = "u-2",
                    factId = "fact-undone",
                    stage = ProvenanceChainStage.ADOPTED,
                    sourceRef = sourceV2,
                    previousValue = "我不喝咖啡",
                    currentValue = "不喝咖啡",
                    recordedAtMs = 110L,
                    actor = ProvenanceActor.SYSTEM_CONSOLIDATION,
                ),
                ProvenanceHistoryEntry(
                    entryId = "u-3",
                    factId = "fact-undone",
                    stage = ProvenanceChainStage.UNDONE,
                    sourceRef = sourceV2,
                    previousValue = "不喝咖啡",
                    currentValue = "",
                    recordedAtMs = 200L,
                    actor = ProvenanceActor.USER,
                ),
            ),
        )

        val editedSource = ref(sessionId = "s-2", messageId = "m-2", variantIndex = 0, sourceVersion = 1L)
        val editedChain = ProvenanceHistoryChain(
            factId = "fact-edited",
            factKey = "residence",
            entries = listOf(
                ProvenanceHistoryEntry(
                    entryId = "c-1",
                    factId = "fact-edited",
                    stage = ProvenanceChainStage.ORIGINAL_QUOTE,
                    sourceRef = editedSource,
                    currentValue = "住在成都",
                    recordedAtMs = 300L,
                    actor = ProvenanceActor.SYSTEM_CONSOLIDATION,
                ),
                ProvenanceHistoryEntry(
                    entryId = "c-2",
                    factId = "fact-edited",
                    stage = ProvenanceChainStage.ADOPTED,
                    sourceRef = editedSource,
                    previousValue = "住在成都",
                    currentValue = "住在成都",
                    recordedAtMs = 310L,
                    actor = ProvenanceActor.SYSTEM_CONSOLIDATION,
                ),
                ProvenanceHistoryEntry(
                    entryId = "c-3",
                    factId = "fact-edited",
                    stage = ProvenanceChainStage.EDITED,
                    sourceRef = editedSource,
                    previousValue = "住在成都",
                    currentValue = "住在深圳",
                    recordedAtMs = 400L,
                    actor = ProvenanceActor.USER,
                ),
            ),
        )

        val chains = listOf(undoneChain, editedChain)

        // 同证据重跑整理不得复活已撤销事实
        val retryUndoneSame = canConsolidateCandidate(
            ConsolidationCandidate("diet", "不喝咖啡", sourceV2),
            chains,
        )
        assertFalse(retryUndoneSame.allowed)
        assertEquals(ConsolidationGuardDecision.BLOCKED_USER_UNDONE_EVIDENCE, retryUndoneSame.decision)
        assertEquals("fact-undone", retryUndoneSame.matchedFactId)

        // 同分支更旧版本证据也不得复活已撤销事实
        val retryUndoneOlder = canConsolidateCandidate(
            ConsolidationCandidate("diet", "不喝咖啡", sourceV2.copy(sourceVersion = 1L)),
            chains,
        )
        assertFalse(retryUndoneOlder.allowed)
        assertEquals(ConsolidationGuardDecision.BLOCKED_USER_UNDONE_EVIDENCE, retryUndoneOlder.decision)

        // 同证据重跑不得把用户更正过的事实覆写回旧值
        val retrySuperseded = canConsolidateCandidate(
            ConsolidationCandidate("residence", "住在成都", editedSource),
            chains,
        )
        assertFalse(retrySuperseded.allowed)
        assertEquals(ConsolidationGuardDecision.BLOCKED_USER_SUPERSEDED_EVIDENCE, retrySuperseded.decision)

        // 不同新来源与用户手动更正的现行事实冲突时，必须交由冲突确认而非静默覆盖
        val conflictingNewSource = canConsolidateCandidate(
            ConsolidationCandidate(
                factKey = "residence",
                proposedValue = "住在广州",
                sourceRef = ref(sessionId = "s-3", messageId = "m-9"),
            ),
            chains,
        )
        assertFalse(conflictingNewSource.allowed)
        assertEquals(ConsolidationGuardDecision.NEEDS_CONFLICT_CONFIRMATION, conflictingNewSource.decision)

        // 无关的新事实与新证据正常放行
        val unrelatedNew = canConsolidateCandidate(
            ConsolidationCandidate(
                factKey = "hobby",
                proposedValue = "喜欢徒步",
                sourceRef = ref(sessionId = "s-4", messageId = "m-10"),
            ),
            chains,
        )
        assertTrue(unrelatedNew.allowed)
        assertEquals(ConsolidationGuardDecision.ALLOWED, unrelatedNew.decision)
    }

    @Test
    fun `resolveProvenanceSource re-verifies assistant revocation deletion and retry variant switch`() {
        val sourceRef = ref(sessionId = "s-1", messageId = "m-1", variantIndex = 0, assistantId = "assistant-a", spaceId = "work")
        val ownerViewer = ProvenanceViewerContext(
            assistantId = "assistant-a",
            spaceId = "work",
            authorizedSpaces = setOf("work"),
        )

        val readable = resolveProvenanceSource(
            sourceRef = sourceRef,
            viewer = ownerViewer,
            sourceState = ProvenanceSourceState(
                exists = true,
                ownerAssistantId = "assistant-a",
                ownerSpaceId = "work",
                activeVariantIndex = 2,
                quotePreview = "原始引用内容",
            ),
        )
        assertEquals(ProvenanceSourceStatus.READABLE, readable.status)
        assertEquals("原始引用内容", readable.quote)
        assertTrue("Retry-tree branch switch must be surfaced", readable.variantSwitched)

        val deleted = resolveProvenanceSource(
            sourceRef = sourceRef,
            viewer = ownerViewer,
            sourceState = ProvenanceSourceState(
                exists = true,
                deleted = true,
                ownerAssistantId = "assistant-a",
                ownerSpaceId = "work",
                quotePreview = "不该泄露的已删内容",
            ),
        )
        assertEquals(ProvenanceSourceStatus.DELETED, deleted.status)
        assertNull(deleted.quote)

        val revoked = resolveProvenanceSource(
            sourceRef = sourceRef,
            viewer = ownerViewer.copy(authorizedSpaces = setOf("default")),
            sourceState = ProvenanceSourceState(
                exists = true,
                ownerAssistantId = "assistant-a",
                ownerSpaceId = "work",
                quotePreview = "不该泄露的撤权内容",
            ),
        )
        assertEquals(ProvenanceSourceStatus.REVOKED, revoked.status)
        assertNull(revoked.quote)

        val wrongAssistantOnDeleted = resolveProvenanceSource(
            sourceRef = sourceRef,
            viewer = ownerViewer.copy(assistantId = "assistant-b"),
            sourceState = ProvenanceSourceState(
                exists = false,
                deleted = true,
                ownerAssistantId = "assistant-a",
                ownerSpaceId = "work",
                quotePreview = "绝不能泄露",
            ),
        )
        assertEquals(ProvenanceSourceStatus.WRONG_ASSISTANT, wrongAssistantOnDeleted.status)
        assertNull(wrongAssistantOnDeleted.quote)
    }

    @Test
    fun `tiered memory search filters by tier isolates assistants and discloses partial relaxation`() {
        val viewerA = ProvenanceViewerContext(
            assistantId = "assistant-a",
            spaceId = "default",
            authorizedSpaces = setOf("default"),
        )
        val candidates = listOf(
            MemorySearchCandidate(
                id = "f-1",
                tier = MemorySearchTier.FACT,
                text = "项目部署 使用 Gradle 构建",
                timestampMs = 1_000L,
                sourceRef = ref(sessionId = "s-a1", messageId = "m-1", assistantId = "assistant-a"),
            ),
            MemorySearchCandidate(
                id = "c-1",
                tier = MemorySearchTier.CONVERSATION,
                text = "上次讨论了 发布 清单",
                timestampMs = 2_000L,
                sourceRef = ref(sessionId = "s-a2", messageId = "m-2", assistantId = "assistant-a"),
            ),
            MemorySearchCandidate(
                id = "e-1",
                tier = MemorySearchTier.EXPERIENCE,
                text = "Gradle 缓存清理 经验与 发布 检查",
                timestampMs = 3_000L,
                sourceRef = ref(sessionId = "s-a3", messageId = "m-3", assistantId = "assistant-a"),
            ),
            MemorySearchCandidate(
                id = "other-assistant",
                tier = MemorySearchTier.FACT,
                text = "Gradle 发布 权限隔离测试",
                timestampMs = 4_000L,
                sourceRef = ref(sessionId = "s-b1", messageId = "m-4", assistantId = "assistant-b"),
            ),
            MemorySearchCandidate(
                id = "revoked-space",
                tier = MemorySearchTier.EXPERIENCE,
                text = "Gradle 发布 私有空间经验",
                timestampMs = 5_000L,
                sourceRef = ref(sessionId = "s-a4", messageId = "m-5", assistantId = "assistant-a", spaceId = "secret"),
            ),
        )

        // 精确全词命中，且隔离 assistant-b 与未授权 space
        val exact = searchTieredMemory(
            query = MemorySearchQuery(
                rawQuery = "Gradle，发布",
                tiers = setOf(MemorySearchTier.FACT, MemorySearchTier.EXPERIENCE),
                viewer = viewerA,
            ),
            candidates = candidates,
        )
        assertFalse(exact.relaxedToPartialMatch)
        assertEquals(listOf("e-1"), exact.hits.map { it.candidate.id })

        // 无全词结果时放宽为部分词命中并明确披露未匹配词
        val relaxed = searchTieredMemory(
            query = MemorySearchQuery(
                rawQuery = "Gradle 不存在的词",
                tiers = setOf(MemorySearchTier.FACT, MemorySearchTier.EXPERIENCE),
                viewer = viewerA,
                allowPartialRelaxation = true,
            ),
            candidates = candidates,
        )
        assertTrue(relaxed.relaxedToPartialMatch)
        assertEquals(listOf("e-1", "f-1"), relaxed.hits.map { it.candidate.id })
        assertEquals(listOf("Gradle"), relaxed.hits.first().matchedTerms)
        assertEquals(listOf("不存在的词"), relaxed.hits.first().unmatchedTerms)

        // 禁用放宽时返回空结果
        val strict = searchTieredMemory(
            query = MemorySearchQuery(
                rawQuery = "Gradle 不存在的词",
                tiers = setOf(MemorySearchTier.FACT, MemorySearchTier.EXPERIENCE),
                viewer = viewerA,
                allowPartialRelaxation = false,
            ),
            candidates = candidates,
        )
        assertFalse(strict.relaxedToPartialMatch)
        assertTrue(strict.hits.isEmpty())
    }

    @Test
    fun `splitCurrentAndPastFacts moves earlier residence to past experiences and excludes undone facts`() {
        val records = listOf(
            TimelineFactRecord(
                factId = "fact-city-a",
                subjectKey = "residence",
                content = "曾居住在城市 A",
                effectiveAtMs = 1_000L,
                status = FactLifecycleStatus.ACTIVE,
                sourceRef = ref(sessionId = "s-1", messageId = "m-1"),
            ),
            TimelineFactRecord(
                factId = "fact-city-b",
                subjectKey = "residence",
                content = "现在居住在城市 B",
                effectiveAtMs = 5_000L,
                status = FactLifecycleStatus.ACTIVE,
                sourceRef = ref(sessionId = "s-2", messageId = "m-2"),
            ),
            TimelineFactRecord(
                factId = "fact-old-job",
                subjectKey = "job",
                content = "曾在旧公司实习",
                effectiveAtMs = 2_000L,
                endedAtMs = 3_000L,
                status = FactLifecycleStatus.ACTIVE,
                sourceRef = ref(sessionId = "s-3", messageId = "m-3"),
            ),
            TimelineFactRecord(
                factId = "fact-undone",
                subjectKey = "pet",
                content = "已撤销的错误记录",
                effectiveAtMs = 6_000L,
                status = FactLifecycleStatus.UNDONE,
                sourceRef = ref(sessionId = "s-4", messageId = "m-4"),
            ),
        )

        val projection = splitCurrentAndPastFacts(records)
        assertEquals(listOf("fact-city-b"), projection.currentFacts.map { it.factId })
        assertEquals(listOf("fact-old-job", "fact-city-a"), projection.pastExperiences.map { it.factId })
        assertEquals(1_000L, projection.pastExperiences.last().effectiveAtMs)
        assertEquals("m-1", projection.pastExperiences.last().sourceRef.messageId)
    }

    @Test
    fun `groupMemoriesByLogicalDay groups cross-midnight turns accurately under logical day cutoff`() {
        val zone = ZoneId.of("Asia/Shanghai")
        fun epochMs(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
            ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

        val day1Evening = epochMs(2026, 12, 10, 23, 15)
        val day2LateNight = epochMs(2026, 12, 11, 2, 30) // 4 点换日口径下仍属 12-10 逻辑日
        val day2Morning = epochMs(2026, 12, 11, 9, 0)
        val nowMs = epochMs(2026, 12, 11, 18, 0)

        val records = listOf(
            TimelineFactRecord("f-1", "k1", "昨晚决定升级工具链", day1Evening, sourceRef = ref(messageId = "m-1")),
            TimelineFactRecord("f-2", "k2", "凌晨两点半补充的配置项", day2LateNight, sourceRef = ref(messageId = "m-2")),
            TimelineFactRecord("f-3", "k3", "今天上午确认的发布窗口", day2Morning, sourceRef = ref(messageId = "m-3")),
            TimelineFactRecord(
                factId = "f-undone",
                subjectKey = "k4",
                content = "已撤销的今日记录",
                effectiveAtMs = day2Morning + 60_000L,
                status = FactLifecycleStatus.UNDONE,
                sourceRef = ref(messageId = "m-4"),
            ),
        )

        val projection = groupMemoriesByLogicalDay(
            records = records,
            nowMs = nowMs,
            zoneId = zone,
            dayCutoffHour = 4,
        )

        assertEquals(LocalDate.of(2026, 12, 11), projection.todayLogicalDate)
        assertEquals(listOf("f-3"), projection.todayMemories.map { it.factId })
        assertEquals(2, projection.dayGroups.size)
        assertEquals(LocalDate.of(2026, 12, 11), projection.dayGroups[0].logicalDate)
        assertTrue(projection.dayGroups[0].isToday)
        assertEquals(LocalDate.of(2026, 12, 10), projection.dayGroups[1].logicalDate)
        assertFalse(projection.dayGroups[1].isToday)
        assertEquals(listOf("f-2", "f-1"), projection.dayGroups[1].items.map { it.factId })
    }
}
