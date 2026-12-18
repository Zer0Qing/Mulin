package io.zer0.muse.proactive

import io.zer0.common.Logger
import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.data.HomeSummaryRecord
import io.zer0.muse.data.proactive.PendingThoughtEntity
import io.zer0.muse.data.proactive.ProactiveThoughtRepository

/**
 * 首页「助手留言 / 牵挂小笺」服务。
 *
 * 将牵挂账本（[PendingThoughtEntity]）与主动消息周期里生成的暖心话，
 * 按冷却节流、去重、不发系统通知的方式落盘到单一 [HomeSummaryRecord] 通道，
 * 供首页问候语下方静默展示。
 */
internal object HomeCareNoteService {
    private const val TAG = "HomeCareNoteService"
    internal const val DEFAULT_COOLDOWN_MS = 4L * 3_600_000L
    internal const val MIN_THOUGHT_WEIGHT = 0.6f
    private const val MAX_NOTE_LENGTH = 220

    /**
     * 将主动消息链路生成的暖心话同步投影为首页小笺。
     * 同一助手、同一牵挂在同一 4 小时窗口内幂等去重。
     */
    suspend fun recordFromProactiveMessage(
        assistantId: String,
        assistantName: String,
        content: String,
        selectedThought: PendingThoughtEntity?,
        spaceId: String?,
        now: Long = System.currentTimeMillis(),
        save: suspend (HomeSummaryRecord) -> Unit,
    ): HomeSummaryRecord? {
        val cleaned = normalizeCareNote(content) ?: return null
        val windowBucket = now / DEFAULT_COOLDOWN_MS
        val thoughtKey = selectedThought?.id ?: "general"
        val id = DailyBriefingRecord.stableUuid("care-note:$assistantId:$thoughtKey:$windowBucket")
        val record = HomeSummaryRecord(
            id = id,
            assistantId = assistantId,
            assistantName = assistantName.ifBlank { assistantId },
            createdAt = now,
            text = cleaned,
            spaceId = spaceId,
            thoughtId = selectedThought?.id,
            thoughtKind = selectedThought?.kind,
        )
        runCatching { save(record) }.onFailure { error ->
            Logger.w(TAG, "Failed to persist home care note", error)
            return null
        }
        return record
    }

    /**
     * 从牵挂账本中挑选一条高权重且未过期的开放牵挂，在满足冷却窗口时生成首页暖心留言。
     * 账本为空或尚在冷却期时返回 null，绝不编造空洞寒暄。
     */
    suspend fun surfaceFromCareLedger(
        assistantId: String,
        assistantName: String,
        spaceId: String?,
        thoughts: ProactiveThoughtRepository,
        lastNoteAt: Long?,
        now: Long = System.currentTimeMillis(),
        cooldownMs: Long = DEFAULT_COOLDOWN_MS,
        composeNote: suspend (PendingThoughtEntity) -> String?,
        save: suspend (HomeSummaryRecord) -> Unit,
    ): HomeSummaryRecord? {
        if (lastNoteAt != null && now - lastNoteAt < cooldownMs) return null
        val candidate = selectTopCareThought(thoughts.getOpen(assistantId), now) ?: return null
        val composed = composeNote(candidate)?.let(::normalizeCareNote) ?: return null
        return recordFromProactiveMessage(
            assistantId = assistantId,
            assistantName = assistantName,
            content = composed,
            selectedThought = candidate,
            spaceId = spaceId,
            now = now,
            save = save,
        )
    }

    internal fun selectTopCareThought(
        openThoughts: List<PendingThoughtEntity>,
        now: Long,
    ): PendingThoughtEntity? = openThoughts
        .asSequence()
        .filter { thought ->
            thought.seed.isNotBlank() &&
                thought.weight >= MIN_THOUGHT_WEIGHT &&
                (thought.expiresAt == null || thought.expiresAt > now)
        }
        .sortedWith(
            compareByDescending<PendingThoughtEntity> { it.weight }
                .thenByDescending { it.createdAt },
        )
        .firstOrNull()

    internal fun normalizeCareNote(raw: String): String? {
        val collapsed = raw.trim().replace(Regex("\\s+"), " ")
        if (collapsed.isBlank()) return null
        return if (collapsed.length <= MAX_NOTE_LENGTH) collapsed else collapsed.take(MAX_NOTE_LENGTH - 1).trimEnd() + "…"
    }
}
