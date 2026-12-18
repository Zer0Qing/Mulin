package io.zer0.muse.data.memory

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 出处来源类型。 */
@Serializable
enum class ProvenanceSourceKind {
    CONVERSATION_TURN,
    KNOWLEDGE_EXCERPT,
    MANUAL_ENTRY,
}

/**
 * 稳定的出处坐标：绑定 `(sessionId, messageId, variantIndex, sourceVersion)`。
 *
 * 重试树切换分支或源内容更新版本后，旧引用仍能精确指向当时形成该记忆的具体分支与版本。
 */
@Serializable
data class ProvenanceSourceRef(
    val sessionId: String,
    val messageId: String,
    val variantIndex: Int = 0,
    val sourceVersion: Long = 1L,
    val sourceKind: ProvenanceSourceKind = ProvenanceSourceKind.CONVERSATION_TURN,
    val assistantId: String,
    val spaceId: String = DEFAULT_PROVENANCE_SPACE_ID,
) {
    init {
        require(sessionId.isNotBlank()) { "sessionId must not be blank" }
        require(messageId.isNotBlank()) { "messageId must not be blank" }
        require(variantIndex >= 0) { "variantIndex must be non-negative" }
        require(sourceVersion >= 1L) { "sourceVersion must be >= 1" }
        require(assistantId.isNotBlank()) { "assistantId must not be blank" }
        require(spaceId.isNotBlank()) { "spaceId must not be blank" }
    }

    /** 精确证据键：用于防复活比对与历史审计去重。 */
    fun evidenceKey(): String = "$sessionId|$messageId|$variantIndex|$sourceVersion"

    /** 同一条消息分支键（不区分版本号），用于判断旧版本证据是否已被更高版本覆盖。 */
    fun turnVariantKey(): String = "$sessionId|$messageId|$variantIndex"
}

private const val DEFAULT_PROVENANCE_SPACE_ID = "default"

/** 事实出处演化阶段：`ORIGINAL_QUOTE -> ADOPTED -> EDITED -> UNDONE`。 */
@Serializable
enum class ProvenanceChainStage {
    ORIGINAL_QUOTE,
    ADOPTED,
    EDITED,
    UNDONE,
}

/** 记录该步变更的执行主体。 */
@Serializable
enum class ProvenanceActor {
    SYSTEM_CONSOLIDATION,
    USER,
}

/** 历史演化链上的单条审计节点。 */
@Serializable
data class ProvenanceHistoryEntry(
    val entryId: String,
    val factId: String,
    val stage: ProvenanceChainStage,
    val sourceRef: ProvenanceSourceRef,
    val previousValue: String? = null,
    val currentValue: String,
    val recordedAtMs: Long,
    val actor: ProvenanceActor,
    val note: String = "",
) {
    init {
        require(entryId.isNotBlank()) { "entryId must not be blank" }
        require(factId.isNotBlank()) { "factId must not be blank" }
        require(recordedAtMs >= 0L) { "recordedAtMs must be non-negative" }
    }
}

/**
 * 校验单条记忆出处链的合法流转。
 *
 * - 链首必须从 [ProvenanceChainStage.ORIGINAL_QUOTE] 起步；
 * - 已进入 [ProvenanceChainStage.UNDONE] 的链不允许由后台整理静默重新采纳，
 *   只允许用户显式发起新一轮编辑/确认。
 */
fun isValidProvenanceTransition(
    from: ProvenanceChainStage?,
    to: ProvenanceChainStage,
    actor: ProvenanceActor,
): Boolean = when (from) {
    null -> to == ProvenanceChainStage.ORIGINAL_QUOTE
    ProvenanceChainStage.ORIGINAL_QUOTE -> to == ProvenanceChainStage.ADOPTED || to == ProvenanceChainStage.UNDONE
    ProvenanceChainStage.ADOPTED -> to == ProvenanceChainStage.EDITED || to == ProvenanceChainStage.UNDONE
    ProvenanceChainStage.EDITED -> to == ProvenanceChainStage.EDITED || to == ProvenanceChainStage.UNDONE
    ProvenanceChainStage.UNDONE -> actor == ProvenanceActor.USER && to == ProvenanceChainStage.EDITED
}

/**
 * 单条事实的完整出处与更正历史链。
 */
@Serializable
data class ProvenanceHistoryChain(
    val factId: String,
    val factKey: String = factId,
    val entries: List<ProvenanceHistoryEntry>,
) {
    init {
        require(factId.isNotBlank()) { "factId must not be blank" }
        require(factKey.isNotBlank()) { "factKey must not be blank" }
        require(entries.isNotEmpty()) { "entries must not be empty" }
        var previousStage: ProvenanceChainStage? = null
        entries.forEach { entry ->
            require(entry.factId == factId) { "entry factId (${entry.factId}) must match chain factId ($factId)" }
            require(isValidProvenanceTransition(previousStage, entry.stage, entry.actor)) {
                "Invalid provenance transition from $previousStage to ${entry.stage} by ${entry.actor}"
            }
            previousStage = entry.stage
        }
    }

    val currentStage: ProvenanceChainStage
        get() = entries.last().stage

    val originalQuote: ProvenanceHistoryEntry
        get() = entries.first()

    val currentValue: String
        get() = entries.last().currentValue

    val isUndone: Boolean
        get() = currentStage == ProvenanceChainStage.UNDONE

    val isSupersededByUser: Boolean
        get() = entries.any { it.stage == ProvenanceChainStage.EDITED && it.actor == ProvenanceActor.USER }

    fun append(entry: ProvenanceHistoryEntry): ProvenanceHistoryChain {
        require(entry.factId == factId) { "entry factId (${entry.factId}) must match chain factId ($factId)" }
        require(isValidProvenanceTransition(currentStage, entry.stage, entry.actor)) {
            "Invalid provenance transition from $currentStage to ${entry.stage} by ${entry.actor}"
        }
        return copy(entries = entries + entry)
    }

    fun sourceRefs(): List<ProvenanceSourceRef> = entries.map { it.sourceRef }
}

/** 后台整理生成的待合入事实候选。 */
@Serializable
data class ConsolidationCandidate(
    val factKey: String,
    val proposedValue: String,
    val sourceRef: ProvenanceSourceRef,
) {
    init {
        require(factKey.isNotBlank()) { "factKey must not be blank" }
        require(proposedValue.isNotBlank()) { "proposedValue must not be blank" }
    }
}

/** 防复活守卫的判定原因。 */
@Serializable
enum class ConsolidationGuardDecision {
    ALLOWED,
    BLOCKED_USER_UNDONE_EVIDENCE,
    BLOCKED_USER_SUPERSEDED_EVIDENCE,
    NEEDS_CONFLICT_CONFIRMATION,
}

/** 防复活守卫返回结果。 */
@Serializable
data class ConsolidationGuardResult(
    val allowed: Boolean,
    val decision: ConsolidationGuardDecision,
    val matchedFactId: String? = null,
)

/**
 * 防复活与防静默覆盖守卫。
 *
 * 重复整理同一批源证据时：
 * 1. 若该来源证据（或更高版本同分支证据）对应的事实已被用户撤销，拒绝重新写入；
 * 2. 若该来源证据对应的事实已被用户手动更正，拒绝用旧证据将其覆写回旧值；
 * 3. 若新来源与用户已更正的现行事实内容冲突，不自动覆盖，转交冲突确认。
 */
fun canConsolidateCandidate(
    candidate: ConsolidationCandidate,
    existingChains: List<ProvenanceHistoryChain>,
): ConsolidationGuardResult {
    val candidateEvidenceKey = candidate.sourceRef.evidenceKey()
    val candidateTurnKey = candidate.sourceRef.turnVariantKey()
    val normalizedProposed = normalizeFactValue(candidate.proposedValue)

    val sameEvidenceBlocked = existingChains.firstNotNullOfOrNull { chain ->
        val matchesSameOrOlderEvidence = chain.sourceRefs().any { ref ->
            ref.evidenceKey() == candidateEvidenceKey ||
                (ref.turnVariantKey() == candidateTurnKey && ref.sourceVersion >= candidate.sourceRef.sourceVersion)
        }
        when {
            !matchesSameOrOlderEvidence -> null
            chain.isUndone -> ConsolidationGuardResult(
                allowed = false,
                decision = ConsolidationGuardDecision.BLOCKED_USER_UNDONE_EVIDENCE,
                matchedFactId = chain.factId,
            )

            chain.isSupersededByUser -> ConsolidationGuardResult(
                allowed = false,
                decision = ConsolidationGuardDecision.BLOCKED_USER_SUPERSEDED_EVIDENCE,
                matchedFactId = chain.factId,
            )

            else -> null
        }
    }
    if (sameEvidenceBlocked != null) return sameEvidenceBlocked

    val activeUserEditedSameKey = existingChains.firstOrNull { chain ->
        chain.factKey == candidate.factKey && !chain.isUndone && chain.isSupersededByUser
    }
    return if (activeUserEditedSameKey != null &&
        normalizeFactValue(activeUserEditedSameKey.currentValue) != normalizedProposed
    ) {
        ConsolidationGuardResult(
            allowed = false,
            decision = ConsolidationGuardDecision.NEEDS_CONFLICT_CONFIRMATION,
            matchedFactId = activeUserEditedSameKey.factId,
        )
    } else {
        ConsolidationGuardResult(
            allowed = true,
            decision = ConsolidationGuardDecision.ALLOWED,
        )
    }
}

private fun normalizeFactValue(raw: String): String =
    raw.trim().replace(Regex("\\s+"), " ").lowercase()

/** 打开出处原文时的实时权限与存在性状态。 */
@Serializable
enum class ProvenanceSourceStatus {
    DELETED,
    REVOKED,
    WRONG_ASSISTANT,
    READABLE,
}

/** 发起「查看出处」或记忆搜索的查看者上下文。 */
@Serializable
data class ProvenanceViewerContext(
    val assistantId: String,
    val spaceId: String = DEFAULT_PROVENANCE_SPACE_ID,
    val authorizedSpaces: Set<String> = setOf(spaceId),
    val allowedGlobalMemory: Boolean = false,
    val revokedSessionIds: Set<String> = emptySet(),
    val isScopeRevoked: Boolean = false,
)

/** 被查看出处记录的当前实态。 */
@Serializable
data class ProvenanceSourceState(
    val exists: Boolean,
    val deleted: Boolean = false,
    val ownerAssistantId: String,
    val ownerSpaceId: String = DEFAULT_PROVENANCE_SPACE_ID,
    val isGlobalShared: Boolean = false,
    val activeVariantIndex: Int = 0,
    val quotePreview: String? = null,
)

/** 实时重验出处权限后的解析结果；未通过校验时 `quote` 恒为空。 */
@Serializable
data class ProvenanceSourceResolution(
    val status: ProvenanceSourceStatus,
    val quote: String? = null,
    val variantSwitched: Boolean = false,
)

/**
 * 点击「查看出处」前的实时权限与删除态重验。
 *
 * 校验顺序先鉴权再查存在性：跨助手或已被撤权的调用方无法通过状态差异探测原记录是否存在；
 * 具备权限的所有者在源消息删除后获得明确的 [ProvenanceSourceStatus.DELETED]。
 */
fun resolveProvenanceSource(
    sourceRef: ProvenanceSourceRef,
    viewer: ProvenanceViewerContext,
    sourceState: ProvenanceSourceState,
): ProvenanceSourceResolution {
    val assistantAuthorized = viewer.assistantId.isNotBlank() && (
        sourceState.ownerAssistantId == viewer.assistantId ||
            (sourceState.isGlobalShared && viewer.allowedGlobalMemory)
        )
    val spaceAndSessionAuthorized = !viewer.isScopeRevoked &&
        sourceRef.sessionId !in viewer.revokedSessionIds &&
        sourceState.ownerSpaceId in viewer.authorizedSpaces &&
        (viewer.spaceId == sourceState.ownerSpaceId || (sourceState.isGlobalShared && viewer.allowedGlobalMemory))

    return when {
        !assistantAuthorized -> ProvenanceSourceResolution(status = ProvenanceSourceStatus.WRONG_ASSISTANT)
        !spaceAndSessionAuthorized -> ProvenanceSourceResolution(status = ProvenanceSourceStatus.REVOKED)
        sourceState.deleted || !sourceState.exists -> ProvenanceSourceResolution(status = ProvenanceSourceStatus.DELETED)
        else -> ProvenanceSourceResolution(
            status = ProvenanceSourceStatus.READABLE,
            quote = sourceState.quotePreview,
            variantSwitched = sourceState.activeVariantIndex != sourceRef.variantIndex,
        )
    }
}

/** 分层记忆搜索的三个目标类别。 */
@Serializable
enum class MemorySearchTier {
    FACT,
    CONVERSATION,
    EXPERIENCE,
}

/** 参与分层搜索的可检索条目。 */
@Serializable
data class MemorySearchCandidate(
    val id: String,
    val tier: MemorySearchTier,
    val text: String,
    val timestampMs: Long,
    val sourceRef: ProvenanceSourceRef,
    val isGlobalShared: Boolean = false,
    val deleted: Boolean = false,
)

/** 分层记忆搜索查询参数。 */
@Serializable
data class MemorySearchQuery(
    val rawQuery: String,
    val tiers: Set<MemorySearchTier> = MemorySearchTier.entries.toSet(),
    val viewer: ProvenanceViewerContext,
    val fromTimestampMs: Long? = null,
    val toTimestampMs: Long? = null,
    val allowPartialRelaxation: Boolean = true,
)

/** 单条命中结果及其匹配的词项明细。 */
@Serializable
data class MemorySearchHit(
    val candidate: MemorySearchCandidate,
    val matchedTerms: List<String>,
    val unmatchedTerms: List<String>,
)

/** 分层搜索结果，显式披露是否触发了部分词放宽。 */
@Serializable
data class MemorySearchResult(
    val queryTerms: List<String>,
    val relaxedToPartialMatch: Boolean,
    val hits: List<MemorySearchHit>,
)

private val SEARCH_TERM_DELIMITER = Regex("[\\s,，、;；/|]+")

/**
 * 分层记忆搜索（事实 / 对话 / 经验）。
 *
 * - 先逐条执行与「查看出处」同口径的权限与删除态过滤，避免跨助手或撤权空间泄漏；
 * - 优先执行全词命中（AND）；当多词查询无全词结果且允许放宽时，回退至部分词命中（OR），
 *   并在 [MemorySearchResult.relaxedToPartialMatch] 与每条命中的 `matchedTerms` / `unmatchedTerms` 中明示。
 */
fun searchTieredMemory(
    query: MemorySearchQuery,
    candidates: List<MemorySearchCandidate>,
): MemorySearchResult {
    val terms = query.rawQuery
        .trim()
        .split(SEARCH_TERM_DELIMITER)
        .asSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinctBy { it.lowercase() }
        .toList()

    if (terms.isEmpty() || query.tiers.isEmpty()) {
        return MemorySearchResult(
            queryTerms = terms,
            relaxedToPartialMatch = false,
            hits = emptyList(),
        )
    }

    val eligible = candidates.filter { candidate -> isSearchCandidateReadable(query, candidate) }
    val evaluated = eligible.map { candidate ->
        val loweredText = candidate.text.lowercase()
        val matched = terms.filter { loweredText.contains(it.lowercase()) }
        val unmatched = terms.filterNot { term -> matched.any { it.equals(term, ignoreCase = true) } }
        MemorySearchHit(
            candidate = candidate,
            matchedTerms = matched,
            unmatchedTerms = unmatched,
        )
    }

    val exactHits = evaluated
        .filter { it.matchedTerms.size == terms.size }
        .sortedByDescending { it.candidate.timestampMs }
    return if (exactHits.isNotEmpty() || terms.size <= 1 || !query.allowPartialRelaxation) {
        MemorySearchResult(
            queryTerms = terms,
            relaxedToPartialMatch = false,
            hits = exactHits,
        )
    } else {
        val partialHits = evaluated
            .filter { it.matchedTerms.isNotEmpty() }
            .sortedWith(
                compareByDescending<MemorySearchHit> { it.matchedTerms.size }
                    .thenByDescending { it.candidate.timestampMs },
            )
        MemorySearchResult(
            queryTerms = terms,
            relaxedToPartialMatch = partialHits.isNotEmpty(),
            hits = partialHits,
        )
    }
}

private fun isSearchCandidateReadable(
    query: MemorySearchQuery,
    candidate: MemorySearchCandidate,
): Boolean {
    val withinTier = candidate.tier in query.tiers
    val afterFrom = query.fromTimestampMs == null || candidate.timestampMs >= query.fromTimestampMs
    val beforeTo = query.toTimestampMs == null || candidate.timestampMs <= query.toTimestampMs
    if (!withinTier || !afterFrom || !beforeTo) return false
    val resolution = resolveProvenanceSource(
        sourceRef = candidate.sourceRef,
        viewer = query.viewer,
        sourceState = ProvenanceSourceState(
            exists = !candidate.deleted,
            deleted = candidate.deleted,
            ownerAssistantId = candidate.sourceRef.assistantId,
            ownerSpaceId = candidate.sourceRef.spaceId,
            isGlobalShared = candidate.isGlobalShared,
            activeVariantIndex = candidate.sourceRef.variantIndex,
            quotePreview = candidate.text,
        ),
    )
    return resolution.status == ProvenanceSourceStatus.READABLE
}

/** 事实在时间线上的生命周期状态。 */
@Serializable
enum class FactLifecycleStatus {
    ACTIVE,
    SUPERSEDED,
    HISTORICAL,
    UNDONE,
}

/** 用于时间线与「当前情况 / 以往经历」投影的事实条目。 */
@Serializable
data class TimelineFactRecord(
    val factId: String,
    val subjectKey: String,
    val content: String,
    val effectiveAtMs: Long,
    val endedAtMs: Long? = null,
    val status: FactLifecycleStatus = FactLifecycleStatus.ACTIVE,
    val sourceRef: ProvenanceSourceRef,
) {
    init {
        require(factId.isNotBlank()) { "factId must not be blank" }
        require(effectiveAtMs >= 0L) { "effectiveAtMs must be non-negative" }
        if (endedAtMs != null) {
            require(endedAtMs >= effectiveAtMs) { "endedAtMs ($endedAtMs) must be >= effectiveAtMs ($effectiveAtMs)" }
        }
    }
}

/** 「当前情况」与「以往经历」分离投影结果，每条保留 `factId` 与 `sourceRef` 供回查源事实。 */
@Serializable
data class CurrentAndPastFactsProjection(
    val currentFacts: List<TimelineFactRecord>,
    val pastExperiences: List<TimelineFactRecord>,
)

/**
 * 从事实与历史记录派生「当前情况」与「以往经历」。
 *
 * - 已撤销（[FactLifecycleStatus.UNDONE]）事实不进入任一栏目；
 * - 显式标记为 `SUPERSEDED`、`HISTORICAL` 或带 `endedAtMs` 的记录归入以往经历；
 * - 同一非空 `subjectKey` 下若存在多条 `ACTIVE` 记录（例如先住 A 后迁 B），仅最新一条留在当前情况，
 *   较早记录自动下沉至以往经历并保留原日期与出处引用。
 */
fun splitCurrentAndPastFacts(records: List<TimelineFactRecord>): CurrentAndPastFactsProjection {
    val activeCandidates = mutableListOf<TimelineFactRecord>()
    val past = mutableListOf<TimelineFactRecord>()

    records.forEach { record ->
        when (record.status) {
            FactLifecycleStatus.UNDONE -> Unit
            FactLifecycleStatus.SUPERSEDED,
            FactLifecycleStatus.HISTORICAL,
            -> past += record

            FactLifecycleStatus.ACTIVE -> {
                if (record.endedAtMs != null) {
                    past += record
                } else {
                    activeCandidates += record
                }
            }
        }
    }

    val current = mutableListOf<TimelineFactRecord>()
    val groupedBySubject = activeCandidates.groupBy { it.subjectKey.trim() }
    groupedBySubject.forEach { (subjectKey, group) ->
        if (subjectKey.isEmpty() || group.size == 1) {
            current += group
        } else {
            val ordered = group.sortedWith(
                compareByDescending<TimelineFactRecord> { it.effectiveAtMs }
                    .thenByDescending { it.sourceRef.sourceVersion },
            )
            current += ordered.first()
            past += ordered.drop(1)
        }
    }

    return CurrentAndPastFactsProjection(
        currentFacts = current.sortedByDescending { it.effectiveAtMs },
        pastExperiences = past.sortedByDescending { it.effectiveAtMs },
    )
}

/** 单个逻辑日内的记忆分组。 */
data class LogicalDayMemoryGroup(
    val logicalDate: LocalDate,
    val isToday: Boolean,
    val items: List<TimelineFactRecord>,
)

/** 「今天记住的事」与按逻辑日倒序排列的时间线分组结果。 */
data class TodayMemoriesProjection(
    val todayLogicalDate: LocalDate,
    val todayMemories: List<TimelineFactRecord>,
    val dayGroups: List<LogicalDayMemoryGroup>,
)

/**
 * 计算时间戳所属的逻辑日。
 *
 * 当 `dayCutoffHour > 0`（如凌晨 4 点换日）时，凌晨切点之前的深夜记录仍归入前一个逻辑日。
 */
fun logicalDateOf(
    timestampMs: Long,
    zoneId: ZoneId,
    dayCutoffHour: Int = 0,
): LocalDate {
    require(dayCutoffHour in 0..23) { "dayCutoffHour must be in 0..23" }
    val zoned = Instant.ofEpochMilli(timestampMs).atZone(zoneId)
    return zoned.minusHours(dayCutoffHour.toLong()).toLocalDate()
}

/** 记忆详情中的来源口径：用户原话、助手归纳或外部导入。 */
enum class FactOriginKind {
    USER_QUOTE,
    ASSISTANT_SUMMARY,
    IMPORTED,
}

/**
 * 判断一条事实的出处口径。
 *
 * 明确陈述/用户更正以及带直接原话摘录的事实归为用户原话，其余为助手归纳。
 */
fun factOriginKind(source: String, hasDirectQuote: Boolean): FactOriginKind = when (source) {
    "user_explicit", "user_corrected" -> FactOriginKind.USER_QUOTE
    "imported" -> FactOriginKind.IMPORTED
    else -> if (hasDirectQuote) FactOriginKind.USER_QUOTE else FactOriginKind.ASSISTANT_SUMMARY
}

/** 供撤销版本校验使用的修订快照（新→旧顺序传入）。 */
data class RevisionRestoreSnapshot(
    val revisionId: Long,
    val oldContent: String,
    val newContent: String,
)

/**
 * 恢复前校验版本：只允许撤销最近一次改动内容、且其新值仍等于当前值的修订。
 *
 * 若更晚还有手改，则当前值与该修订的 newContent 不一致，直接拒绝，避免"第一次撤销"
 * 覆盖第二次修改；返回 null 表示没有可撤销的修订。
 */
fun selectLatestUndoableRevision(
    currentValue: String,
    revisionsNewestFirst: List<RevisionRestoreSnapshot>,
): Long? {
    val latest = revisionsNewestFirst.firstOrNull { it.oldContent.trim() != it.newContent.trim() } ?: return null
    val normalizedCurrent = currentValue.trim()
    if (latest.newContent.trim() != normalizedCurrent) return null
    if (latest.oldContent.isBlank() || latest.oldContent.trim() == normalizedCurrent) return null
    return latest.revisionId
}

/**
 * 按逻辑日聚合时间线记忆并提取「今天记住的事」。
 *
 * 已撤销记录自动排除；其余记录按逻辑日倒序分组，组内按生效时间倒序排列，保留源事实与出处。
 */
fun groupMemoriesByLogicalDay(
    records: List<TimelineFactRecord>,
    nowMs: Long,
    zoneId: ZoneId,
    dayCutoffHour: Int = 0,
): TodayMemoriesProjection {
    val today = logicalDateOf(nowMs, zoneId, dayCutoffHour)
    val visible = records.filter { it.status != FactLifecycleStatus.UNDONE }

    val groups = visible
        .groupBy { logicalDateOf(it.effectiveAtMs, zoneId, dayCutoffHour) }
        .entries
        .sortedByDescending { it.key }
        .map { (date, items) ->
            LogicalDayMemoryGroup(
                logicalDate = date,
                isToday = date == today,
                items = items.sortedByDescending { it.effectiveAtMs },
            )
        }

    val todayItems = groups.firstOrNull { it.isToday }?.items.orEmpty()
    return TodayMemoriesProjection(
        todayLogicalDate = today,
        todayMemories = todayItems,
        dayGroups = groups,
    )
}
