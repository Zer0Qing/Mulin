package io.zer0.muse.data.memory

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 记忆暂停作用域。
 *
 * 全局、助手、空间与会话四个层级可以各自独立暂停和恢复，任一层级在消息发生时刻处于暂停区间内，
 * 都会阻断后续提取、回填、摘要、简报与恢复写入。
 */
@Serializable
sealed interface MemoryPauseScope {
    @Serializable
    @SerialName("global")
    data object Global : MemoryPauseScope

    @Serializable
    @SerialName("assistant")
    data class Assistant(val assistantId: String) : MemoryPauseScope {
        init {
            require(assistantId.isNotBlank()) { "assistantId must not be blank" }
        }
    }

    @Serializable
    @SerialName("space")
    data class Space(val spaceId: String) : MemoryPauseScope {
        init {
            require(spaceId.isNotBlank()) { "spaceId must not be blank" }
        }
    }

    @Serializable
    @SerialName("session")
    data class Session(val sessionId: String) : MemoryPauseScope {
        init {
            require(sessionId.isNotBlank()) { "sessionId must not be blank" }
        }
    }
}

/**
 * 单段暂停区间，采用左闭右开 `[startMs, endMs)` 语义。
 *
 * - `endMs == null` 表示仍处于暂停状态，进程重启后区间依然生效；
 * - 恢复后写入 `endMs` 且保留该历史区间，确保多次「暂停-恢复-再暂停」的历史边界不会丢失。
 */
@Serializable
data class MemoryPauseInterval(
    val scope: MemoryPauseScope,
    val startMs: Long,
    val endMs: Long? = null,
) {
    init {
        require(startMs >= 0L) { "startMs must be non-negative" }
        if (endMs != null) {
            require(endMs >= startMs) { "endMs ($endMs) must be >= startMs ($startMs)" }
        }
    }

    val isOpen: Boolean
        get() = endMs == null

    /**
     * 判断给定时间戳是否落在当前暂停区间内。
     *
     * 采用左闭右开区间：暂停时刻本身已被阻断，而恢复时刻及之后的新消息不再被旧区间误伤。
     */
    fun contains(timestampMs: Long): Boolean {
        if (timestampMs < startMs) return false
        val closedAt = endMs ?: return true
        return timestampMs < closedAt
    }
}

/** 消费同一份暂停区间账本的记忆写入通路。 */
@Serializable
enum class MemoryRecordingConsumer {
    EXTRACTION,
    BACKFILL,
    SUMMARY,
    DAILY_BRIEFING,
    RESTORE,
}

/** 单条消息是否允许被记入记忆的判定结论。 */
@Serializable
enum class MemoryRecordingOutcome {
    ALLOWED,
    PAUSED_IN_INTERVAL,
    UNKNOWN_HISTORY_BLOCKED,
    INVALID_TIMESTAMP,
}

/** 暂停区间门禁判定结果。 */
@Serializable
data class MemoryRecordingDecision(
    val allowed: Boolean,
    val outcome: MemoryRecordingOutcome,
    val blockingInterval: MemoryPauseInterval? = null,
)

/**
 * 多段暂停区间账本。
 *
 * 账本以不可变值对象承载，支持序列化持久化，保证跨进程重启后仍能追溯全部历史暂停窗口。
 */
@Serializable
data class MemoryPauseLedger(
    val intervals: List<MemoryPauseInterval> = emptyList(),
) {
    /**
     * 打开指定作用域的暂停区间。
     *
     * 若该作用域已有未关闭区间，保持原 `startMs` 不变，避免重复点击暂停把起始时间往后推窄。
     */
    fun pause(scope: MemoryPauseScope, atMs: Long): MemoryPauseLedger {
        require(atMs >= 0L) { "atMs must be non-negative" }
        val alreadyOpen = intervals.any { it.scope == scope && it.isOpen }
        if (alreadyOpen) return this
        return copy(intervals = intervals + MemoryPauseInterval(scope = scope, startMs = atMs, endMs = null))
    }

    /**
     * 关闭指定作用域的开放暂停区间，并保留历史记录供回填、摘要与简报核对。
     */
    fun resume(scope: MemoryPauseScope, atMs: Long): MemoryPauseLedger {
        require(atMs >= 0L) { "atMs must be non-negative" }
        var changed = false
        val updated = intervals.map { interval ->
            if (interval.scope == scope && interval.isOpen) {
                changed = true
                interval.copy(endMs = maxOf(interval.startMs, atMs))
            } else {
                interval
            }
        }
        return if (changed) copy(intervals = updated) else this
    }

    /** 判断指定作用域在给定时刻是否处于暂停中。 */
    fun isPausedAt(scope: MemoryPauseScope, atMs: Long): Boolean =
        intervals.any { it.scope == scope && it.contains(atMs) }

    /** 返回给定作用域集合在当前账本下对某条消息的写入判定。 */
    fun evaluateRecording(
        timestampMs: Long,
        scopes: Set<MemoryPauseScope>,
        legacyHistoryKnown: Boolean,
    ): MemoryRecordingDecision = shouldRecordMessage(
        timestampMs = timestampMs,
        scopes = scopes,
        intervals = intervals,
        legacyHistoryKnown = legacyHistoryKnown,
    )
}

/**
 * 提取、回填、摘要、每日简报与恢复共用的暂停边界判定入口。
 *
 * - 即使调用方未显式传入 [MemoryPauseScope.Global]，也会自动纳入全局暂停区间核验；
 * - 对停用历史不明的旧消息（`legacyHistoryKnown == false`）一律保守返回
 *   [MemoryRecordingOutcome.UNKNOWN_HISTORY_BLOCKED]，避免静默补记未授权历史。
 */
fun shouldRecordMessage(
    timestampMs: Long,
    scopes: Set<MemoryPauseScope>,
    intervals: List<MemoryPauseInterval>,
    legacyHistoryKnown: Boolean,
): MemoryRecordingDecision {
    if (timestampMs < 0L) {
        return MemoryRecordingDecision(
            allowed = false,
            outcome = MemoryRecordingOutcome.INVALID_TIMESTAMP,
        )
    }
    if (!legacyHistoryKnown) {
        return MemoryRecordingDecision(
            allowed = false,
            outcome = MemoryRecordingOutcome.UNKNOWN_HISTORY_BLOCKED,
        )
    }

    val effectiveScopes = scopes + MemoryPauseScope.Global
    val matchingIntervals = intervals.filter { interval ->
        interval.scope in effectiveScopes && interval.contains(timestampMs)
    }
    val primaryBlocker = matchingIntervals.minWithOrNull(
        compareBy<MemoryPauseInterval> { scopePriority(it.scope) }
            .thenBy { it.startMs },
    )
    return if (primaryBlocker == null) {
        MemoryRecordingDecision(
            allowed = true,
            outcome = MemoryRecordingOutcome.ALLOWED,
        )
    } else {
        MemoryRecordingDecision(
            allowed = false,
            outcome = MemoryRecordingOutcome.PAUSED_IN_INTERVAL,
            blockingInterval = primaryBlocker,
        )
    }
}

/**
 * 带消费通路语义的重载：保证所有写入通路复用完全一致的判定规则。
 */
fun shouldRecordMessage(
    consumer: MemoryRecordingConsumer,
    timestampMs: Long,
    scopes: Set<MemoryPauseScope>,
    intervals: List<MemoryPauseInterval>,
    legacyHistoryKnown: Boolean,
): MemoryRecordingDecision = when (consumer) {
    MemoryRecordingConsumer.EXTRACTION,
    MemoryRecordingConsumer.BACKFILL,
    MemoryRecordingConsumer.SUMMARY,
    MemoryRecordingConsumer.DAILY_BRIEFING,
    MemoryRecordingConsumer.RESTORE,
    -> shouldRecordMessage(
        timestampMs = timestampMs,
        scopes = scopes,
        intervals = intervals,
        legacyHistoryKnown = legacyHistoryKnown,
    )
}

private fun scopePriority(scope: MemoryPauseScope): Int = when (scope) {
    MemoryPauseScope.Global -> 0
    is MemoryPauseScope.Assistant -> 1
    is MemoryPauseScope.Space -> 2
    is MemoryPauseScope.Session -> 3
}

/**
 * 明确区分「旧记忆是否可读」与「新消息是否写入」的供稿边界。
 *
 * 暂停记忆后，既有记忆仍可按原授权读取，仅停止新增写入；会话关闭记忆读取时，两者可分别呈现。
 */
@Serializable
data class MemoryContributionBoundary(
    val canReadExistingMemory: Boolean,
    val canRecordNewMemory: Boolean,
    val blockingOutcome: MemoryRecordingOutcome? = null,
)

/** 计算指定会话在当前时刻的读写分离状态。 */
fun resolveMemoryContributionBoundary(
    existingMemoryReadable: Boolean,
    nowMs: Long,
    scopes: Set<MemoryPauseScope>,
    intervals: List<MemoryPauseInterval>,
    legacyHistoryKnown: Boolean = true,
): MemoryContributionBoundary {
    val writeDecision = shouldRecordMessage(
        timestampMs = nowMs,
        scopes = scopes,
        intervals = intervals,
        legacyHistoryKnown = legacyHistoryKnown,
    )
    return MemoryContributionBoundary(
        canReadExistingMemory = existingMemoryReadable,
        canRecordNewMemory = writeDecision.allowed,
        blockingOutcome = if (writeDecision.allowed) null else writeDecision.outcome,
    )
}

/** 记忆派生数据类别，用于回执中精确列出已清理与待处理项。 */
@Serializable
enum class DerivedMemoryCategory {
    FACTS,
    SUMMARIES,
    CHECKPOINTS,
    COMPILED_SECTIONS,
    MEMORY_GRAPH,
    PINNED_MEMORIES,
    DREAM_SNAPSHOTS,
    DAILY_BRIEFINGS,
}

/** 尚未完成、需要重试或用户确认的清理项。 */
@Serializable
data class PendingCleanupItem(
    val category: DerivedMemoryCategory,
    val targetId: String,
    val reason: String,
    val retryable: Boolean = true,
)

/** 远端配对设备待清缓存的状态。 */
@Serializable
enum class RemoteCacheClearStatus {
    PENDING,
    ACKNOWLEDGED,
    MANUAL_ACTION_REQUIRED,
}

/**
 * 暂停、清派生、永久删对话与配对设备撤销四类独立操作回执。
 *
 * 将四类动作拆为密封类型，避免在界面或上层逻辑里把「暂停新记」「清除派生」「永久删对话」
 * 与「撤销远端设备授权」混为同一种模糊提示。
 */
@Serializable
sealed interface MemoryBoundaryReceipt {
    /** 仅暂停写入：保留原聊天与既有记忆，旧记忆继续可读，停止记录新内容。 */
    @Serializable
    @SerialName("pause_only")
    data class PauseOnlyReceipt(
        val scope: MemoryPauseScope,
        val pausedAtMs: Long,
        val existingMemoriesReadable: Boolean = true,
        val newMessagesRecorded: Boolean = false,
        val rawChatsPreserved: Boolean = true,
        val derivedRecordsDeleted: Boolean = false,
    ) : MemoryBoundaryReceipt

    /** 仅清除派生整理结果：保留原始聊天记录，但不再静默补记被清前的旧消息。 */
    @Serializable
    @SerialName("clear_derived")
    data class ClearDerivedRecordsReceipt(
        val scope: MemoryPauseScope,
        val clearedAtMs: Long,
        val rawChatsPreserved: Boolean = true,
        val clearedCategories: Set<DerivedMemoryCategory>,
        val pendingCategories: Set<DerivedMemoryCategory> = emptySet(),
        val legacyAutoBackfillBlocked: Boolean = true,
        val externalBackupsUnaffected: Boolean = true,
        val backupRestoreWarningRequired: Boolean = true,
    ) : MemoryBoundaryReceipt {
        val isComplete: Boolean
            get() = pendingCategories.isEmpty()
    }

    /** 永久删除对话：原始消息与派生记忆级联清理，并明示尚未完成的残留与独立外部备份。 */
    @Serializable
    @SerialName("permanent_chat_delete")
    data class PermanentChatDeleteReceipt(
        val sessionIds: Set<String>,
        val deletedAtMs: Long,
        val rawChatsDeleted: Boolean = true,
        val completedDerivedCleanup: Set<DerivedMemoryCategory>,
        val pendingCleanupItems: List<PendingCleanupItem> = emptyList(),
        val tombstonesWrittenCount: Int = 0,
        val unaffectedExternalBackups: List<String> = emptyList(),
    ) : MemoryBoundaryReceipt {
        val isComplete: Boolean
            get() = pendingCleanupItems.isEmpty()
    }

    /** 配对设备撤销：立即阻断后续访问，但如实声明已下载副本另管与待清缓存状态。 */
    @Serializable
    @SerialName("paired_device_revocation")
    data class PairedDeviceRevocationReceipt(
        val deviceId: String,
        val revokedAtMs: Long,
        val futureAccessBlocked: Boolean = true,
        val alreadyDownloadedCopiesSeparate: Boolean = true,
        val remoteCacheClearStatus: RemoteCacheClearStatus = RemoteCacheClearStatus.PENDING,
        val localHistoryPreserved: Boolean = true,
    ) : MemoryBoundaryReceipt
}

/** 构造「仅暂停」回执，强制保持只停新记、不删旧数据的语义。 */
fun buildPauseOnlyReceipt(
    scope: MemoryPauseScope,
    pausedAtMs: Long,
    existingMemoriesReadable: Boolean = true,
): MemoryBoundaryReceipt.PauseOnlyReceipt = MemoryBoundaryReceipt.PauseOnlyReceipt(
    scope = scope,
    pausedAtMs = pausedAtMs,
    existingMemoriesReadable = existingMemoriesReadable,
    newMessagesRecorded = false,
    rawChatsPreserved = true,
    derivedRecordsDeleted = false,
)

/** 构造「仅清除派生结果」回执，明确原聊天保留且不静默回填旧消息。 */
fun buildClearDerivedRecordsReceipt(
    scope: MemoryPauseScope,
    clearedAtMs: Long,
    clearedCategories: Set<DerivedMemoryCategory>,
    pendingCategories: Set<DerivedMemoryCategory> = emptySet(),
): MemoryBoundaryReceipt.ClearDerivedRecordsReceipt = MemoryBoundaryReceipt.ClearDerivedRecordsReceipt(
    scope = scope,
    clearedAtMs = clearedAtMs,
    rawChatsPreserved = true,
    clearedCategories = clearedCategories,
    pendingCategories = pendingCategories,
    legacyAutoBackfillBlocked = true,
    externalBackupsUnaffected = true,
    backupRestoreWarningRequired = true,
)

/** 构造「永久删除对话」回执，区分已完成级联清理、未完成项与独立备份。 */
fun buildPermanentChatDeleteReceipt(
    sessionIds: Set<String>,
    deletedAtMs: Long,
    completedDerivedCleanup: Set<DerivedMemoryCategory>,
    pendingCleanupItems: List<PendingCleanupItem> = emptyList(),
    tombstonesWrittenCount: Int = 0,
    unaffectedExternalBackups: List<String> = emptyList(),
): MemoryBoundaryReceipt.PermanentChatDeleteReceipt = MemoryBoundaryReceipt.PermanentChatDeleteReceipt(
    sessionIds = sessionIds.filter { it.isNotBlank() }.toSet(),
    deletedAtMs = deletedAtMs,
    rawChatsDeleted = true,
    completedDerivedCleanup = completedDerivedCleanup,
    pendingCleanupItems = pendingCleanupItems,
    tombstonesWrittenCount = tombstonesWrittenCount,
    unaffectedExternalBackups = unaffectedExternalBackups,
)

/** 构造「配对设备撤销」回执，如实区分未来阻断、已下载副本与待清缓存。 */
fun buildPairedDeviceRevocationReceipt(
    deviceId: String,
    revokedAtMs: Long,
    remoteCacheClearStatus: RemoteCacheClearStatus = RemoteCacheClearStatus.PENDING,
): MemoryBoundaryReceipt.PairedDeviceRevocationReceipt {
    require(deviceId.isNotBlank()) { "deviceId must not be blank" }
    return MemoryBoundaryReceipt.PairedDeviceRevocationReceipt(
        deviceId = deviceId,
        revokedAtMs = revokedAtMs,
        futureAccessBlocked = true,
        alreadyDownloadedCopiesSeparate = true,
        remoteCacheClearStatus = remoteCacheClearStatus,
        localHistoryPreserved = true,
    )
}

/** 归档自动删除配置；默认关闭，且默认保护置顶与被活跃任务/引用关联的会话。 */
@Serializable
data class ArchiveAutoDeletePolicy(
    val enabled: Boolean = false,
    val retainArchivedDays: Int = 30,
    val protectPinned: Boolean = true,
    val protectActiveLinked: Boolean = true,
) {
    init {
        require(retainArchivedDays >= 1) { "retainArchivedDays must be >= 1" }
    }
}

/** 归档自动删除预演的会话输入项。 */
@Serializable
data class ArchiveSessionCandidate(
    val sessionId: String,
    val assistantId: String,
    val archivedAtMs: Long?,
    val isPinned: Boolean = false,
    val hasActiveLink: Boolean = false,
    val lastActiveAtMs: Long = 0L,
)

/** 会话被归档自动删除排除的理由。 */
@Serializable
enum class ArchiveProtectionReason {
    NOT_ARCHIVED,
    WITHIN_RETENTION_WINDOW,
    PINNED,
    ACTIVE_LINKED,
}

/** 受保护而不会被自动删除的会话说明。 */
@Serializable
data class ProtectedArchiveSession(
    val session: ArchiveSessionCandidate,
    val reason: ArchiveProtectionReason,
)

/** 归档自动删除预演结果。 */
@Serializable
data class ArchiveAutoDeletePreview(
    val policyEnabled: Boolean,
    val eligibleForDeletion: List<ArchiveSessionCandidate>,
    val protectedSessions: List<ProtectedArchiveSession>,
) {
    /** 仅当策略已显式启用且存在命中会话时才会真正自动执行删除。 */
    val willExecuteAutomatically: Boolean
        get() = policyEnabled && eligibleForDeletion.isNotEmpty()
}

private const val MILLIS_PER_DAY = 86_400_000L

/**
 * 预演归档自动删除受影响的会话范围。
 *
 * 即使策略尚处于默认关闭态，也可在启用前展示「若开启该规则，将命中哪些已归档会话」，
 * 并显式列出未归档、保留期内、置顶与活跃关联的受保护会话。
 */
fun previewArchiveAutoDelete(
    candidates: List<ArchiveSessionCandidate>,
    policy: ArchiveAutoDeletePolicy,
    nowMs: Long,
): ArchiveAutoDeletePreview {
    val retentionWindowMs = policy.retainArchivedDays.toLong() * MILLIS_PER_DAY
    val eligible = mutableListOf<ArchiveSessionCandidate>()
    val protected = mutableListOf<ProtectedArchiveSession>()

    candidates.forEach { candidate ->
        val protectionReason = resolveArchiveProtection(candidate, policy, nowMs, retentionWindowMs)
        if (protectionReason != null) {
            protected += ProtectedArchiveSession(session = candidate, reason = protectionReason)
        } else {
            eligible += candidate
        }
    }

    return ArchiveAutoDeletePreview(
        policyEnabled = policy.enabled,
        eligibleForDeletion = eligible,
        protectedSessions = protected,
    )
}

/**
 * 计算实际可执行自动删除的会话集合；当策略未启用时恒为空列表。
 */
fun selectSessionsToAutoDelete(
    candidates: List<ArchiveSessionCandidate>,
    policy: ArchiveAutoDeletePolicy,
    nowMs: Long,
): List<ArchiveSessionCandidate> {
    if (!policy.enabled) return emptyList()
    return previewArchiveAutoDelete(candidates, policy, nowMs).eligibleForDeletion
}

private fun resolveArchiveProtection(
    candidate: ArchiveSessionCandidate,
    policy: ArchiveAutoDeletePolicy,
    nowMs: Long,
    retentionWindowMs: Long,
): ArchiveProtectionReason? {
    val archivedAt = candidate.archivedAtMs
    return when {
        archivedAt == null -> ArchiveProtectionReason.NOT_ARCHIVED
        policy.protectPinned && candidate.isPinned -> ArchiveProtectionReason.PINNED
        policy.protectActiveLinked && candidate.hasActiveLink -> ArchiveProtectionReason.ACTIVE_LINKED
        nowMs - archivedAt < retentionWindowMs -> ArchiveProtectionReason.WITHIN_RETENTION_WINDOW
        else -> null
    }
}

/** 存储清理的三类资产边界：消息正文、工具过程与临时暂存产物。 */
@Serializable
enum class StorageArtifactCategory {
    MESSAGE_BODY,
    TOOL_PROCESS,
    TEMP_ARTIFACT,
}

/** 单条存储占用项。 */
@Serializable
data class StorageCleanupEntry(
    val entryId: String,
    val category: StorageArtifactCategory,
    val sizeBytes: Long,
    val isReferencedByActiveContent: Boolean = false,
) {
    init {
        require(entryId.isNotBlank()) { "entryId must not be blank" }
        require(sizeBytes >= 0L) { "sizeBytes must be non-negative" }
    }
}

/** 存储清理预演结果，保证正文与仍被引用的文件只保留不误删。 */
@Serializable
data class StorageCleanupPreview(
    val messageBodyBytes: Long,
    val toolProcessTotalBytes: Long,
    val tempArtifactTotalBytes: Long,
    val toolProcessReclaimableBytes: Long,
    val tempArtifactReclaimableBytes: Long,
    val protectedReferencedBytes: Long,
    val reclaimableEntryIds: List<String>,
    val preservedEntryIds: List<String>,
) {
    val totalReclaimableBytes: Long
        get() = toolProcessReclaimableBytes + tempArtifactReclaimableBytes
}

/**
 * 计算存储清理预演：
 * - [StorageArtifactCategory.MESSAGE_BODY] 永不进入存储清理可回收列表；
 * - 仍被消息或活跃内容引用的文件（`isReferencedByActiveContent == true`）一律受保护；
 * - 仅回收用户勾选且无活跃引用的工具过程与临时产物。
 */
fun previewStorageCleanup(
    entries: List<StorageCleanupEntry>,
    cleanToolProcess: Boolean = true,
    cleanTempArtifacts: Boolean = true,
): StorageCleanupPreview {
    var messageBodyBytes = 0L
    var toolProcessTotalBytes = 0L
    var tempArtifactTotalBytes = 0L
    var toolProcessReclaimableBytes = 0L
    var tempArtifactReclaimableBytes = 0L
    var protectedReferencedBytes = 0L
    val reclaimableIds = mutableListOf<String>()
    val preservedIds = mutableListOf<String>()

    entries.forEach { entry ->
        when (entry.category) {
            StorageArtifactCategory.MESSAGE_BODY -> {
                messageBodyBytes += entry.sizeBytes
                preservedIds += entry.entryId
            }

            StorageArtifactCategory.TOOL_PROCESS -> {
                toolProcessTotalBytes += entry.sizeBytes
                if (entry.isReferencedByActiveContent) {
                    protectedReferencedBytes += entry.sizeBytes
                    preservedIds += entry.entryId
                } else if (cleanToolProcess) {
                    toolProcessReclaimableBytes += entry.sizeBytes
                    reclaimableIds += entry.entryId
                } else {
                    preservedIds += entry.entryId
                }
            }

            StorageArtifactCategory.TEMP_ARTIFACT -> {
                tempArtifactTotalBytes += entry.sizeBytes
                if (entry.isReferencedByActiveContent) {
                    protectedReferencedBytes += entry.sizeBytes
                    preservedIds += entry.entryId
                } else if (cleanTempArtifacts) {
                    tempArtifactReclaimableBytes += entry.sizeBytes
                    reclaimableIds += entry.entryId
                } else {
                    preservedIds += entry.entryId
                }
            }
        }
    }

    return StorageCleanupPreview(
        messageBodyBytes = messageBodyBytes,
        toolProcessTotalBytes = toolProcessTotalBytes,
        tempArtifactTotalBytes = tempArtifactTotalBytes,
        toolProcessReclaimableBytes = toolProcessReclaimableBytes,
        tempArtifactReclaimableBytes = tempArtifactReclaimableBytes,
        protectedReferencedBytes = protectedReferencedBytes,
        reclaimableEntryIds = reclaimableIds,
        preservedEntryIds = preservedIds,
    )
}
